package me.azraftaohid.redirect.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class DateUtilsTest {
  @Test
  fun dateUtils_parsesAndChecksExpiry() {
    val past = "2020-01-01T00:00:00.000Z"
    assertTrue(DateUtils.isLinkExpired(past, nowMillis = 1_700_000_000_000L))
    val future = "2099-01-01T00:00:00.000Z"
    assertFalse(DateUtils.isLinkExpired(future, nowMillis = 1_700_000_000_000L))
  }

  @Test
  fun formatLocalTime_usesDefaultZoneAndReturnsEmptyWhenUnparseable() {
    withDefaults(TimeZone.getTimeZone("America/New_York")) {
      assertEquals("10:19 AM", DateUtils.formatLocalTime("2026-01-03T15:19:00.000Z").normalizeSpaces())
      assertEquals("", DateUtils.formatLocalTime(null))
      assertEquals("", DateUtils.formatLocalTime(""))
      assertEquals("", DateUtils.formatLocalTime("not-a-date"))
    }
  }

  @Test
  fun formatUtcDayDisplay_neverShiftsTheDayInNegativeOffsetZones() {
    withDefaults(TimeZone.getTimeZone("America/Los_Angeles")) {
      assertEquals("Dec 16, 2026", DateUtils.formatUtcDayDisplay("2026-12-16"))
      assertEquals("Jan 1, 2026", DateUtils.formatUtcDayDisplay("2026-01-01"))
      assertEquals("", DateUtils.formatUtcDayDisplay("2026-13-45"))
      assertEquals("", DateUtils.formatUtcDayDisplay("garbage"))
    }
  }

  private fun withDefaults(zone: TimeZone, block: () -> Unit) {
    val originalZone = TimeZone.getDefault()
    val originalLocale = Locale.getDefault()
    TimeZone.setDefault(zone)
    Locale.setDefault(Locale.US)
    try {
      block()
    } finally {
      TimeZone.setDefault(originalZone)
      Locale.setDefault(originalLocale)
    }
  }

  // JDK 20+ CLDR data puts a narrow no-break space before AM/PM.
  private fun String.normalizeSpaces(): String = replace('\u202F', ' ').replace('\u00A0', ' ')
}
