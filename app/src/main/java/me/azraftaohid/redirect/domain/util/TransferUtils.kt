package me.azraftaohid.redirect.domain.util

import kotlinx.serialization.json.Json
import me.azraftaohid.redirect.domain.model.ExportedLink
import me.azraftaohid.redirect.domain.model.LinksExportEnvelope

object TransferUtils {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    prettyPrint = true
  }

  fun buildExportJson(links: List<ExportedLink>, exportedAt: String): String {
    val envelope = LinksExportEnvelope(
      version = 1,
      exportedAt = exportedAt,
      count = links.size,
      links = links,
      pagination = null,
    )
    return json.encodeToString(LinksExportEnvelope.serializer(), envelope)
  }
}
