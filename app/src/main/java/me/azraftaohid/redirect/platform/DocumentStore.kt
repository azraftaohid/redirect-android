package me.azraftaohid.redirect.platform

import android.content.Context
import android.database.Cursor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads and writes user-picked documents, addressed by their URI string (so ViewModels stay free of `android.*`).
 * Every call runs off the main thread and reports I/O and permission failures as a failed [Result].
 */
interface DocumentStore {
  /** The document's display name, or `null` when the provider does not report one. */
  suspend fun displayName(uri: String): Result<String?>

  /** The document as UTF-8 text. Fails without reading when it is larger than [maxBytes]. */
  suspend fun readText(uri: String, maxBytes: Long): Result<String>

  /** Deletes the document. `false` when its provider cannot delete it, for example a URI that is not a document. */
  suspend fun delete(uri: String): Result<Boolean>

  /**
   * Stages new UTF-8 contents for the document in a private temporary file, so the document is only replaced, by
   * [StagedWriter.commit], once the contents are complete.
   */
  suspend fun openStagedWriter(uri: String): Result<StagedWriter>

  /**
   * Contents staged for one document. Ends with exactly one [commit] or [abort]; a failed or cancelled [commit] has
   * already cleaned up, and [abort] after any [commit] does nothing.
   */
  interface StagedWriter {
    /** Writes to the staged file. Blocking: use it off the main thread. Closed by [commit] or [abort]. */
    val writer: Writer

    /** Replaces the document with the staged contents. On failure or cancellation, also deletes the document. */
    suspend fun commit(): Result<Unit>

    /** Discards the staged contents and deletes the document, so no empty or partial file is left behind. */
    suspend fun abort(): Result<Unit>
  }
}

/** [DocumentStore] over the Storage Access Framework. Catches only `IOException` and `SecurityException`. */
class ContentResolverDocumentStore(context: Context) : DocumentStore {
  private val appContext = context.applicationContext
  private val resolver = appContext.contentResolver

  /** Staged files of this process; any other file in the staging directory was left by a process that died. */
  private val activeStagedFiles: MutableSet<File> = ConcurrentHashMap.newKeySet()

  override suspend fun displayName(uri: String): Result<String?> = io {
    queryColumn(uri, OpenableColumns.DISPLAY_NAME) { cursor, idx -> cursor.getString(idx) }
  }

  override suspend fun readText(uri: String, maxBytes: Long): Result<String> = io {
    // Reject by the declared size before reading; the bounded read is the backstop for providers that omit it.
    val declared = queryColumn(uri, OpenableColumns.SIZE) { cursor, idx ->
      if (cursor.isNull(idx)) null else cursor.getLong(idx)
    }
    if (declared != null && declared > maxBytes) throw tooLarge(maxBytes)
    val stream = resolver.openInputStream(uri.toUri()) ?: throw FileNotFoundException("Could not open the file.")
    stream.use { readBounded(it, maxBytes) }.toString(Charsets.UTF_8.name())
  }

  override suspend fun delete(uri: String): Result<Boolean> = io {
    val parsed = uri.toUri()
    // Only ask a provider that says it can delete: on this targetSdk, its "not supported" error would be rethrown.
    val flags = if (DocumentsContract.isDocumentUri(appContext, parsed)) {
      queryColumn(uri, DocumentsContract.Document.COLUMN_FLAGS) { cursor, idx -> cursor.getInt(idx) }
    } else {
      null
    }
    flags != null &&
      (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0 &&
      DocumentsContract.deleteDocument(resolver, parsed)
  }

  override suspend fun openStagedWriter(uri: String): Result<DocumentStore.StagedWriter> = io {
    val dir = File(appContext.cacheDir, STAGING_DIR).apply { mkdirs() }
    val staged = synchronized(activeStagedFiles) {
      dir.listFiles()?.filterNot { it in activeStagedFiles }?.forEach { it.delete() }
      File.createTempFile("export-", ".json", dir).also { activeStagedFiles += it }
    }
    try {
      StagedFile(uri, staged, BufferedWriter(OutputStreamWriter(FileOutputStream(staged), Charsets.UTF_8)))
    } catch (e: IOException) {
      discard(staged, writer = null)
      throw e
    }
  }

  private inner class StagedFile(private val uri: String, private val file: File, override val writer: Writer) :
    DocumentStore.StagedWriter {
    private val ended = AtomicBoolean(false)

    override suspend fun commit(): Result<Unit> {
      if (!ended.compareAndSet(false, true)) {
        return Result.failure(IllegalStateException("The staged document has already been committed or aborted."))
      }
      var committed = false
      try {
        return io {
          writer.close()
          val out = resolver.openOutputStream(uri.toUri(), "wt")
            ?: throw FileNotFoundException("Could not open the destination file.")
          out.use { sink -> file.inputStream().use { source -> copyCancellable(source, sink) } }
        }.also { committed = it.isSuccess }
      } finally {
        withContext(NonCancellable + Dispatchers.IO) {
          discard(file, writer)
          if (!committed) delete(uri)
        }
      }
    }

    override suspend fun abort(): Result<Unit> {
      if (!ended.compareAndSet(false, true)) return Result.success(Unit)
      return withContext(NonCancellable + Dispatchers.IO) {
        discard(file, writer)
        delete(uri).map { }
      }
    }
  }

  /** Closes [writer] if open and deletes the staged [file]. A failed close does not matter: the file is discarded. */
  private fun discard(file: File, writer: Writer?) {
    try {
      writer?.close()
    } catch (_: IOException) {
      // Nothing to keep: the file is deleted below either way.
    } finally {
      file.delete()
      activeStagedFiles -= file
    }
  }

  private fun <T> queryColumn(uri: String, column: String, read: (Cursor, Int) -> T?): T? =
    resolver.query(uri.toUri(), arrayOf(column), null, null, null)?.use { cursor ->
      val idx = cursor.getColumnIndex(column)
      if (idx >= 0 && cursor.moveToFirst()) read(cursor, idx) else null
    }

  /** Checks for cancellation between reads, so a slow provider stream stops promptly when the caller is cancelled. */
  private suspend fun readBounded(input: InputStream, maxBytes: Long): ByteArrayOutputStream {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
      currentCoroutineContext().ensureActive()
      val read = input.read(buffer)
      if (read < 0) return out
      total += read
      if (total > maxBytes) throw tooLarge(maxBytes)
      out.write(buffer, 0, read)
    }
  }

  /** Copies in [DEFAULT_BUFFER_SIZE] chunks, checking for cancellation between them. */
  private suspend fun copyCancellable(input: InputStream, output: OutputStream) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
      currentCoroutineContext().ensureActive()
      val read = input.read(buffer)
      if (read < 0) return
      output.write(buffer, 0, read)
    }
  }

  private fun tooLarge(maxBytes: Long): IOException {
    val limit = when {
      maxBytes >= MIB -> "${maxBytes / MIB} MB"
      maxBytes >= KIB -> "${maxBytes / KIB} KB"
      else -> "$maxBytes bytes"
    }
    return IOException("The file is larger than $limit.")
  }

  private suspend fun <T> io(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
    try {
      Result.success(block())
    } catch (e: IOException) {
      Result.failure(e)
    } catch (e: SecurityException) {
      Result.failure(e)
    }
  }

  private companion object {
    const val KIB = 1024L
    const val MIB = 1024L * 1024L

    /** Under the app's cache directory: private, and reclaimable by the system if a process dies mid-export. */
    const val STAGING_DIR = "export"
  }
}
