package me.azraftaohid.redirect.domain.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.domain.importer.DynamicImporter
import me.azraftaohid.redirect.domain.model.ExportedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringWriter

class TransferUtilsTest {
  private fun link(slug: String) = ExportedLink(slug = slug, targetUrl = "https://example.com/$slug")

  private fun streamed(exportedAt: String, vararg pages: List<ExportedLink>): String {
    val out = StringWriter()
    TransferUtils.ExportJsonWriter(out).apply {
      start(exportedAt)
      pages.forEach(::append)
      finish()
    }
    return out.toString()
  }

  private fun parse(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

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

  @Test
  fun exportJsonWriter_noLinks_isAValidEmptyExport() {
    val root = parse(streamed("2026-01-01T00:00:00.000Z"))

    assertEquals(1, root.getValue("version").jsonPrimitive.int)
    assertEquals("2026-01-01T00:00:00.000Z", root.getValue("exportedAt").jsonPrimitive.content)
    assertEquals(0, root.getValue("count").jsonPrimitive.int)
    assertEquals(0, root.getValue("links").jsonArray.size)
    // An empty file has nothing to import; the v1 fast path declines it, as before.
    assertNull(DynamicImporter.parseNativeV1FastPath(root))
  }

  @Test
  fun exportJsonWriter_onePage_isReadByTheV1Importer() {
    val json = streamed("t", listOf(link("a")))

    val parsed = DynamicImporter.parseNativeV1FastPath(parse(json))

    assertNotNull(parsed)
    assertEquals(listOf("a"), parsed!!.validItems.map { it.link.slug })
    assertEquals(0, parsed.clientErrors.size)
    assertEquals(1, parse(json).getValue("count").jsonPrimitive.int)
  }

  @Test
  fun exportJsonWriter_manyPages_keepsOrderAndCountsEveryLink() {
    val json = streamed("t", listOf(link("a"), link("b")), emptyList(), listOf(link("c")))

    val root = parse(json)
    assertEquals(3, root.getValue("count").jsonPrimitive.int)
    assertEquals(
      listOf("a", "b", "c"),
      root.getValue("links").jsonArray.map { it.jsonObject.getValue("slug").jsonPrimitive.content },
    )
    // "count" follows "links" in the streamed file; the importer reads it regardless of key order.
    val parsed = DynamicImporter.parseNativeV1FastPath(root)
    assertEquals(listOf("a", "b", "c"), parsed!!.validItems.map { it.link.slug })
    assertEquals(listOf("version", "exportedAt", "links", "count"), root.keys.toList())
  }

  @Test
  fun exportJsonWriter_escapesExportedAt_andOmitsNullFields() {
    val json = streamed("2026 \"quoted\" \\ time", listOf(link("a")))

    val root = parse(json)
    assertEquals("2026 \"quoted\" \\ time", root.getValue("exportedAt").jsonPrimitive.content)
    val first = root.getValue("links").jsonArray.single().jsonObject
    assertFalse("explicitNulls = false", "title" in first)
    assertEquals(307, first.getValue("statusCode").jsonPrimitive.int)
  }

  @Test
  fun buildExportJson_matchesTheStreamedFile() {
    val links = listOf(link("a"), link("b"))
    assertEquals(streamed("t", links), TransferUtils.buildExportJson(links, "t"))
  }
}
