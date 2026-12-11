package me.azraftaohid.redirect.testing

import me.azraftaohid.redirect.platform.DocumentStore
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** In-memory [DocumentStore] with the same size cap and failure contract as `ContentResolverDocumentStore`. */
class FakeDocumentStore : DocumentStore {
  private data class Doc(val name: String?, val text: String)

  private val docs = ConcurrentHashMap<String, Doc>()

  /** Every document written, by URI. */
  val written: MutableMap<String, String> = ConcurrentHashMap()

  /** The `maxBytes` of every [readText] call. */
  val readLimits: MutableList<Long> = Collections.synchronizedList(mutableListOf())

  /** When set, [writeText] fails with it. */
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

  override suspend fun writeText(uri: String, text: String): Result<Unit> {
    writeFailure?.let { return Result.failure(it) }
    written[uri] = text
    return Result.success(Unit)
  }
}
