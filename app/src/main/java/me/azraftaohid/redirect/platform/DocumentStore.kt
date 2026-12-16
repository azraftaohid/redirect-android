package me.azraftaohid.redirect.platform

import android.content.Context
import android.database.Cursor
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Reads and writes user-picked documents, addressed by their URI string (so ViewModels stay free of `android.*`).
 * Every call runs off the main thread and reports I/O and permission failures as a failed [Result].
 */
interface DocumentStore {
  /** The document's display name, or `null` when the provider does not report one. */
  suspend fun displayName(uri: String): Result<String?>

  /** The document as UTF-8 text. Fails without reading when it is larger than [maxBytes]. */
  suspend fun readText(uri: String, maxBytes: Long): Result<String>

  /** Replaces the document's contents with [text] as UTF-8. */
  suspend fun writeText(uri: String, text: String): Result<Unit>
}

/** [DocumentStore] over the Storage Access Framework. Catches only `IOException` and `SecurityException`. */
class ContentResolverDocumentStore(context: Context) : DocumentStore {
  private val resolver = context.applicationContext.contentResolver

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

  override suspend fun writeText(uri: String, text: String): Result<Unit> = io {
    val stream = resolver.openOutputStream(uri.toUri(), "wt")
      ?: throw FileNotFoundException("Could not open the destination file.")
    stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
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
  }
}
