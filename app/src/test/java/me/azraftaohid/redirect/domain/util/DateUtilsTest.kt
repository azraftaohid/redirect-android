package me.azraftaohid.redirect.domain.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DateUtilsTest {
  @Test
  fun dateUtils_parsesAndChecksExpiry() {
    val past = "2020-01-01T00:00:00.000Z"
    assertTrue(DateUtils.isLinkExpired(past, nowMillis = 1_700_000_000_000L))
    val future = "2099-01-01T00:00:00.000Z"
    assertFalse(DateUtils.isLinkExpired(future, nowMillis = 1_700_000_000_000L))
  }
}
