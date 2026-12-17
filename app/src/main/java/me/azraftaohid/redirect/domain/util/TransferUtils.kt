package me.azraftaohid.redirect.domain.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.azraftaohid.redirect.domain.model.ExportedLink
import java.io.StringWriter
import java.io.Writer

object TransferUtils {
  private val json = Json { explicitNulls = false }

  /** The whole Redirect v1 export for [links], as one string. Large exports stream through [ExportJsonWriter]. */
  fun buildExportJson(links: List<ExportedLink>, exportedAt: String): String {
    val out = StringWriter()
    ExportJsonWriter(out).apply {
      start(exportedAt)
      append(links)
      finish()
    }
    return out.toString()
  }

  /**
   * Writes a Redirect v1 export (`version`, `exportedAt`, `links`, then `count`) to [out] one page at a time, so an
   * export never needs every link in memory at once. Call [start] once, [append] per page, then [finish]. Does blocking
   * I/O: call it off the main thread. Writes one link per line.
   */
  class ExportJsonWriter(private val out: Writer) {
    /** Links written so far; [finish] records it as `count`. */
    var count: Int = 0
      private set

    var isStarted: Boolean = false
      private set

    private var isFinished = false

    fun start(exportedAt: String) {
      check(!isStarted) { "The export has already started." }
      isStarted = true
      out.write("""{"version":1,"exportedAt":""")
      out.write(JsonPrimitive(exportedAt).toString())
      out.write(""","links":[""")
    }

    fun append(links: List<ExportedLink>) {
      check(isStarted && !isFinished) { "The export is not open." }
      for (link in links) {
        out.write(if (count == 0) "\n  " else ",\n  ")
        out.write(json.encodeToString(ExportedLink.serializer(), link))
        count++
      }
    }

    /** Closes the JSON document and flushes [out]. Leaves [out] open: its owner closes it. */
    fun finish() {
      check(isStarted && !isFinished) { "The export is not open." }
      isFinished = true
      if (count > 0) out.write("\n")
      out.write("""],"count":$count}""")
      out.write("\n")
      out.flush()
    }
  }
}
