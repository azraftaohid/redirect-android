package me.azraftaohid.redirect.domain.importer

import kotlinx.serialization.json.Json
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.ImportRowError
import me.azraftaohid.redirect.domain.model.ImportRowResult
import me.azraftaohid.redirect.domain.model.ImportSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DynamicImporterTest {
  @Test
  fun fastPath_parsesExportEnvelopeWithOptionalSlug() {
    val raw = """
      {
        "version": 1,
        "exportedAt": "2026-01-01T00:00:00.000Z",
        "count": 2,
        "links": [
          { "slug": "docs", "targetUrl": "https://example.com/docs", "statusCode": 307 },
          { "targetUrl": "https://example.com/auto", "createdAt": "2026-01-02T00:00:00.000Z" }
        ]
      }
    """.trimIndent()
    val parsed = DynamicImporter.parseNativeV1FastPath(Json.parseToJsonElement(raw))
    assertNotNull(parsed)
    assertEquals(2, parsed!!.validItems.size)
    assertEquals(0, parsed.clientErrors.size)
    assertEquals("docs", parsed.validItems[0].link.slug)
    assertNull(parsed.validItems[1].link.slug)
    assertEquals("2026-01-02T00:00:00.000Z", parsed.validItems[1].link.createdAt)
  }

  @Test
  fun fastPath_normalizesEmptyOptionalFieldsAndIsolatesInvalidAndDuplicateRows() {
    val raw = """
      {
        "version": 1,
        "links": [
          {
            "slug": "ok",
            "targetUrl": "https://example.com/1",
            "title": "   ",
            "expiresAt": "",
            "createdAt": "2026-01-01T02:00:00+02:00"
          },
          {
            "slug": "loop",
            "targetUrl": "https://go.example.com/other"
          },
          {
            "slug": "ok",
            "targetUrl": "https://example.com/duplicate-slug"
          }
        ]
      }
    """.trimIndent()
    val root = Json.parseToJsonElement(raw)
    val parsed = DynamicImporter.parseNativeV1FastPath(root, "https://go.example.com")
    assertNotNull(parsed)
    assertEquals(1, parsed!!.validItems.size)
    assertEquals(2, parsed.clientErrors.size)
    assertNull(parsed.validItems[0].link.title)
    assertNull(parsed.validItems[0].link.expiresAt)
    assertEquals("2026-01-01T00:00:00.000Z", parsed.validItems[0].link.createdAt)
    assertEquals("invalid_target_url", parsed.clientErrors[0].code)
    assertEquals(1, parsed.clientErrors[0].index)
    assertEquals("duplicate_in_batch", parsed.clientErrors[1].code)
    assertEquals(2, parsed.clientErrors[1].index)
  }

  @Test
  fun dynamicImporter_discoversArraysMapsFieldsTransformsAndMergesReport() {
    val rawJson = """
      {
        "meta": { "source": "bitly" },
        "data": {
          "records": [
            { "long_url": "https://example.com/1", "alias": "one", "tags": "docs,api", "enabled": "yes" },
            { "long_url": "not-a-url", "alias": "bad", "tags": "", "enabled": "no" },
            { "long_url": "https://example.com/2", "alias": "", "tags": ["launch"], "enabled": "false" }
          ]
        }
      }
    """.trimIndent()
    val root = Json.parseToJsonElement(rawJson)
    assertNull(DynamicImporter.parseNativeV1FastPath(root))
    val candidates = DynamicImporter.discoverJsonArrayPaths(root)
    assertEquals(1, candidates.size)
    assertEquals("data.records", candidates[0].path)

    val fields = DynamicImporter.discoverSourceFields(candidates[0].items)
    val baseMapping = DynamicImporter.autoDetectFieldMapping(fields) + mapOf(
      ImportTargetField.TARGET_URL to FieldMappingEntry(FieldMappingMode.FIELD, sourceField = "long_url"),
      ImportTargetField.SLUG to FieldMappingEntry(FieldMappingMode.FIELD, sourceField = "alias"),
      ImportTargetField.STATUS_CODE to FieldMappingEntry(FieldMappingMode.CONSTANT, constantValue = "301"),
      ImportTargetField.IS_ACTIVE to FieldMappingEntry(FieldMappingMode.FIELD, sourceField = "enabled"),
    )

    val transformed = DynamicImporter.transformMappedRows(
      rows = candidates[0].items,
      mapping = baseMapping,
      serverBaseUrl = "https://go.example.com",
    )
    assertEquals(2, transformed.validItems.size)
    assertEquals(0, transformed.validItems[0].originalIndex)
    assertEquals(2, transformed.validItems[1].originalIndex)
    assertNull(transformed.validItems[1].link.slug)
    assertEquals(301, transformed.validItems[0].link.statusCode)
    assertEquals(1, transformed.clientErrors.size)
    assertEquals(1, transformed.clientErrors[0].index)

    val serverReport = ImportLinksResponse(
      version = 1,
      onConflict = ImportConflictMode.SKIP.apiValue,
      summary = ImportSummary(total = 2, created = 1, updated = 0, skipped = 0, failed = 1),
      errors = listOf(ImportRowError(index = 1, slug = null, code = "conflict", message = "Server error")),
      results = listOf(
        ImportRowResult(index = 0, slug = "one", status = "created", id = "id-1"),
        ImportRowResult(index = 1, slug = null, status = "failed", reason = "conflict"),
      ),
    )

    val merged = DynamicImporter.mergeClientAndServerImportReport(
      serverReport = serverReport,
      validIndexMap = transformed.validItems.map { it.originalIndex },
      clientErrors = transformed.clientErrors,
      clientFailedResults = transformed.clientFailedResults,
      totalRows = 3,
    )
    assertEquals(3, merged.summary.total)
    assertEquals(1, merged.summary.created)
    assertEquals(2, merged.summary.failed)
    assertEquals(listOf(1, 2), merged.errors.map { it.index })
    assertEquals(listOf(0, 1, 2), merged.results.map { it.index })
  }
}
