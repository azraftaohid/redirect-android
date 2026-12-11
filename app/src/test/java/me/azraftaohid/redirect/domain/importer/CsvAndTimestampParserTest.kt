package me.azraftaohid.redirect.domain.importer

import me.azraftaohid.redirect.domain.importer.CsvAndTimestampParser.detectSlashDateOrder
import me.azraftaohid.redirect.domain.importer.CsvAndTimestampParser.parseImportTimestamp
import me.azraftaohid.redirect.domain.importer.SlashDateOrder.DAY_FIRST
import me.azraftaohid.redirect.domain.importer.SlashDateOrder.MONTH_FIRST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Slash dates (§6.1, D16). */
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
}
