package me.azraftaohid.redirect.testing

import me.azraftaohid.redirect.platform.DocumentStore
import java.io.FileNotFoundException
import java.io.IOException
import java.io.StringWriter
import java.io.Writer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** In-memory [DocumentStore] with the same size cap and failure contract as `ContentResolverDocumentStore`. */
class FakeDocumentStore : DocumentStore {
  private data class Doc(val name: String?, val text: String)

  private val docs = ConcurrentHashMap<String, Doc>()

  /** Every document committed through a staged writer, by URI. */
  val written: MutableMap<String, String> = ConcurrentHashMap()

  /** Every URI passed to [delete], including the deletes a failed commit or an abort makes. */
  val deleted: MutableList<String> = Collections.synchronizedList(mutableListOf())

  /** The `maxBytes` of every [readText] call. */
  val readLimits: MutableList<Long> = Collections.synchronizedList(mutableListOf())

  /** When set, [openStagedWriter] fails with it. */
  @Volatile var openFailure: IOException? = null

  /** When set, [DocumentStore.StagedWriter.commit] fails with it, and deletes the document as the real store does. */
  @Volatile var writeFailure: IOException? = null

  fun put(uri: String, name: String?, text: String) {
    docs[uri] = Doc(name, text)
  }

  override suspend fun displayName(uri: String): Result<String?> = Result.success(docs[uri]?.name)

  override suspend fun readText(uri: String, maxBytes: Long): Result<String> {
    readLimits += maxBytes
    val doc = docs[uri] ?: return Result.failure(FileNotFoundException("Could not open the file."))
    if (doc.text.toByteArray(Charsets.UTF_8).size > maxBytes) {
      return Result.failure(IOException("The file is larger than ${maxBytes / (1024 * 1024)} MB."))
    }
    return Result.success(doc.text)
  }

  override suspend fun delete(uri: String): Result<Boolean> {
    deleted += uri
    docs.remove(uri)
    written.remove(uri)
    return Result.success(true)
  }

  override suspend fun openStagedWriter(uri: String): Result<DocumentStore.StagedWriter> {
    openFailure?.let { return Result.failure(it) }
    return Result.success(Staged(uri))
  }

  private inner class Staged(private val uri: String) : DocumentStore.StagedWriter {
    private val ended = AtomicBoolean(false)
    override val writer: Writer = StringWriter()

    override suspend fun commit(): Result<Unit> {
      if (!ended.compareAndSet(false, true)) {
        return Result.failure(IllegalStateException("The staged document has already been committed or aborted."))
      }
      writeFailure?.let {
        delete(uri)
        return Result.failure(it)
      }
      written[uri] = writer.toString()
      return Result.success(Unit)
    }

    override suspend fun abort(): Result<Unit> {
      if (!ended.compareAndSet(false, true)) return Result.success(Unit)
      return delete(uri).map { }
    }
  }
}
