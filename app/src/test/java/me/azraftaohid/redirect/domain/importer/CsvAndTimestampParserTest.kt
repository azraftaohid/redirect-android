package me.azraftaohid.redirect.domain.importer

import me.azraftaohid.redirect.domain.importer.CsvAndTimestampParser.detectSlashDateOrder
import me.azraftaohid.redirect.domain.importer.CsvAndTimestampParser.parseImportTimestamp
import me.azraftaohid.redirect.domain.importer.SlashDateOrder.DAY_FIRST
import me.azraftaohid.redirect.domain.importer.SlashDateOrder.MONTH_FIRST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CSV parsing and import timestamps, including slash dates (§6.1, D16). */
class CsvAndTimestampParserTest {
  private fun parsed(raw: String, order: SlashDateOrder = MONTH_FIRST) = parseImportTimestamp(raw, order).getOrNull()

  @Test
  fun yearFirstSlashDates_areAlwaysYearMonthDay() {
    for (order in SlashDateOrder.entries) {
      assertEquals("2026-03-04T00:00:00.000Z", parsed("2026/03/04", order))
      assertEquals("2026-12-25T08:15:00.000Z", parsed("2026/12/25 08:15", order))
    }
    assertTrue(parseImportTimestamp("2026/25/12", DAY_FIRST).isFailure)
  }

  @Test
  fun ambiguousSlashDates_followTheChosenOrder() {
    assertEquals("2026-03-04T00:00:00.000Z", parsed("03/04/2026", MONTH_FIRST))
    assertEquals("2026-04-03T00:00:00.000Z", parsed("03/04/2026", DAY_FIRST))
    assertEquals("2026-12-25T00:00:00.000Z", parsed("25/12/2026", DAY_FIRST))
    assertTrue("month 25 does not exist", parseImportTimestamp("25/12/2026", MONTH_FIRST).isFailure)
    assertEquals("2026-12-25T00:00:00.000Z", parsed("12/25/2026", MONTH_FIRST))
    assertTrue(parseImportTimestamp("12/25/2026", DAY_FIRST).isFailure)
  }

  @Test
  fun slashDateOffset_isApplied() {
    assertEquals("2026-02-28T06:30:00.000Z", parsed("2026/02/28 12:00 +05:30"))
    assertEquals("2026-02-28T14:00:00.000Z", parsed("02/28/2026 12:00 -0200"))
    assertEquals("2026-02-28T06:30:00.000Z", parsed("28/02/2026 12:00:00 +05:30", DAY_FIRST))
    assertEquals("2026-02-28T12:00:00.000Z", parsed("2026/02/28 12:00 UTC"))
    assertEquals("2026-02-28T12:00:00.000Z", parsed("2026/02/28 12:00 GMT"))
    assertEquals("2026-02-28T12:00:00.000Z", parsed("2026/02/28 12:00"))
  }

  @Test
  fun outOfRangeOffset_fails() {
    assertTrue(parseImportTimestamp("2026-02-28T12:00:00+99:99").isFailure)
    assertTrue(parseImportTimestamp("2026-02-28T12:00:00+24:00").isFailure)
    assertTrue(parseImportTimestamp("2026-02-28T12:00:00-05:60").isFailure)
    assertTrue(parseImportTimestamp("2026/02/28 12:00 +9999").isFailure)
    assertEquals("2026-02-28T12:00:00.000Z", parsed("2026-02-28T23:59:00+11:59"))
  }

  @Test
  fun detectSlashDateOrder_coversEveryCase() {
    assertEquals("first part > 12", DAY_FIRST, detectSlashDateOrder(listOf("01/02/2026", "25/12/2026")))
    assertEquals("second part > 12", MONTH_FIRST, detectSlashDateOrder(listOf("12/25/2026", "01/02/2026")))
    assertNull("both", detectSlashDateOrder(listOf("25/12/2026", "12/25/2026")))
    assertEquals("neither", MONTH_FIRST, detectSlashDateOrder(listOf("01/02/2026", "03/04/2026 10:00")))
    assertEquals(
      "only nn/nn/YYYY values count",
      MONTH_FIRST,
      detectSlashDateOrder(listOf("2026/25/12", "2026-12-25", "", "not a date")),
    )
  }

  @Test
  fun ambiguousSlashDateParts_onlyMatchDayMonthYearShapes() {
    assertEquals(25 to 12, CsvAndTimestampParser.ambiguousSlashDateParts(" 25/12/2026 08:00 +01:00"))
    assertNull(CsvAndTimestampParser.ambiguousSlashDateParts("2026/12/25"))
    assertNull(CsvAndTimestampParser.ambiguousSlashDateParts("2026-12-25"))
  }

  @Test
  fun csvParser_parsesBomDelimitedQuotedMultilineAndHeaderlessRows() {
    val csv = "\uFEFFurl;short;note;tags\n" +
      "\"https://example.com/a\";\"alpha\";\"line1\nline2\";\"one,two\"\n" +
      "\"https://example.com/b\";\"beta\";\"said \"\"hi\"\"\";\"three\""
    val res = CsvAndTimestampParser.parseCsvContent(csv)
    assertTrue(res is CsvParseResult.Success)
    val success = res as CsvParseResult.Success
    assertEquals(';', success.delimiter)
    assertEquals(listOf("url", "short", "note", "tags"), success.headers)
    assertEquals(2, success.rows.size)
    assertEquals("line1\nline2", success.rows[0]["note"])
    assertEquals("said \"hi\"", success.rows[1]["note"])

    val singleRow = "https://example.com/only,onlyslug"
    assertTrue(CsvAndTimestampParser.parseCsvContent(singleRow, hasHeader = true) is CsvParseResult.Error)
    val headerless = CsvAndTimestampParser.parseCsvContent(singleRow, hasHeader = false) as CsvParseResult.Success
    assertEquals(listOf("Column 1", "Column 2"), headerless.headers)
    assertEquals("https://example.com/only", headerless.rows[0]["Column 1"])
  }

  @Test
  fun timestampParser_handlesMultiFormatAndRejectsInvalidCalendarDates() {
    assertEquals(
      "2026-02-28T00:00:00.000Z",
      CsvAndTimestampParser.parseImportTimestamp("2026-02-28").getOrNull(),
    )
    assertEquals(
      "2026-02-28T00:00:00.000Z",
      CsvAndTimestampParser.parseImportTimestamp("20260228").getOrNull(),
    )
    assertEquals(
      "2026-02-28T12:30:45.123Z",
      CsvAndTimestampParser.parseImportTimestamp("2026-02-28 12:30:45.123").getOrNull(),
    )
    assertEquals(
      "2026-02-28T06:30:00.000Z",
      CsvAndTimestampParser.parseImportTimestamp("2026-02-28T12:00:00+05:30").getOrNull(),
    )
    // Epoch seconds -> 1700000000 -> 2023-11-14T22:13:20.000Z
    assertEquals(
      "2023-11-14T22:13:20.000Z",
      CsvAndTimestampParser.parseImportTimestamp(1_700_000_000L).getOrNull(),
    )
    // Non-leap Feb 29 must fail
    assertTrue(CsvAndTimestampParser.parseImportTimestamp("2025-02-29").isFailure)
    assertTrue(CsvAndTimestampParser.parseImportTimestamp("20260230").isFailure)
  }
}
