package me.azraftaohid.redirect.domain.util

import me.azraftaohid.redirect.domain.model.DailyClickPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StatsUtilsTest {
  @Test
  fun statsUtils_zeroFillsUtcRangeAndFormatsDimensions() {
    val filled = StatsUtils.zeroFillDailySeries(
      fromDay = "2026-01-01",
      toDay = "2026-01-03",
      daily = listOf(DailyClickPoint("2026-01-02", 7)),
    )
    assertEquals(3, filled.size)
    assertEquals(0, filled[0].clicks)
    assertEquals(7, filled[1].clicks)
    assertEquals(0, filled[2].clicks)

    assertEquals("Unknown", StatsUtils.formatCountryDisplay("XX"))
    assertFalse(StatsUtils.formatCountryDisplay("XX").contains("\uD83C"))
    assertEquals("Direct / none", StatsUtils.formatReferrerDisplay("(direct)"))
    assertEquals("Direct / none", StatsUtils.formatReferrerDisplay(""))
  }
}
