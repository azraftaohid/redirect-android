package me.azraftaohid.redirect.domain.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.domain.model.ExportedLink
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferUtilsTest {
  @Test
  fun transferUtils_buildExportJsonAlwaysEncodesVersionOne() {
    val exported = TransferUtils.buildExportJson(
      links = listOf(ExportedLink(slug = "a", targetUrl = "https://example.com/a")),
      exportedAt = "2026-01-01T00:00:00.000Z",
    )
    val root = Json.parseToJsonElement(exported).jsonObject
    assertEquals(1, root["version"]?.jsonPrimitive?.int)
    assertEquals(1, root["count"]?.jsonPrimitive?.int)
  }
}
