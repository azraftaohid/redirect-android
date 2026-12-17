package me.azraftaohid.redirect.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationUtilsTest {
  @Test
  fun validation_normalizesServerUrlAndRejectsLoop() {
    assertEquals("https://go.example.com", ValidationUtils.normalizeServerBaseUrl("go.example.com/"))
    assertNull(ValidationUtils.validateServerBaseUrl("https://go.example.com"))
    val loopErr = ValidationUtils.validateTargetUrl(
      "https://go.example.com/test",
      "https://go.example.com",
    )
    assertNotNull(loopErr)
    assertNull(
      ValidationUtils.validateTargetUrl("https://docs.example.org/path", "https://go.example.com"),
    )
  }

  @Test
  fun serverBaseUrl_acceptsHttpAndHttpsForAnyHostAndPort() {
    listOf(
      "http://127.0.0.1:5173",
      "https://go.example.com",
      "go.example.com/",
      "http://[::1]:8787",
      "https://[2001:db8::1]/",
      "https://go.example.com/prefix",
    ).forEach { assertNull(it, ValidationUtils.validateServerBaseUrl(it)) }
  }

  @Test
  fun serverBaseUrl_rejectsQueryFragmentUserinfoAndControlChars() {
    mapOf(
      "http://go.example.com?a=1" to "query string",
      "https://go.example.com/?" to "query string",
      "go.example.com#top" to "fragment",
      "https://go.example.com/#" to "fragment",
      "https://user:pass@go.example.com" to "username or password",
      "user@go.example.com" to "username or password",
      "https://go.example.com/a b" to "spaces or control characters",
      "https://go.example\t.com" to "spaces or control characters",
      "https://go.example.com\u0000.evil" to "spaces or control characters",
      "https://go.example.com/a\u2028b" to "spaces or control characters",
    ).forEach { (url, reason) ->
      val error = ValidationUtils.validateServerBaseUrl(url)
      assertTrue("$url -> $error", error.orEmpty().contains(reason))
    }
  }

  @Test
  fun duplicateCheck_requiresACompleteHost() {
    listOf(
      "https://example.com",
      "https://sub.example.co.uk/path",
      "http://10.0.0.1/a",
      "http://[::1]:8080/x",
      "http://localhost:3000",
    ).forEach { assertTrue(it, ValidationUtils.isEligibleForDuplicateCheck(it, "https://go.example.com")) }
    listOf(
      "https://exam",
      "https://example.",
      "https://example.c",
      "https://go.example.com/loop",
    ).forEach { assertFalse(it, ValidationUtils.isEligibleForDuplicateCheck(it, "https://go.example.com")) }
    // Submitting still accepts single-label LAN hosts.
    assertNull(ValidationUtils.validateTargetUrl("https://exam"))
  }

  @Test
  fun validation_rejectsUnsafeControlCharsAndSpacesInTargetUrl() {
    assertNotNull(ValidationUtils.validateTargetUrl("https://example.com/has space"))
    assertNotNull(ValidationUtils.validateTargetUrl("https://example.com/\tbad"))
    assertNotNull(ValidationUtils.validateTargetUrl("https://example.com/\u2028sep"))
    assertNull(ValidationUtils.validateTargetUrl("https://example.com/has%20space"))
  }

  @Test
  fun validation_enforcesReservedSlugsAndTags() {
    assertNotNull(ValidationUtils.validateSlug("api"))
    assertNotNull(ValidationUtils.validateSlug("APP"))
    assertNull(ValidationUtils.validateSlug("My_Slug-1"))
    val generated = ValidationUtils.generateValidRandomSlug()
    assertEquals(6, generated.length)
    assertNull(ValidationUtils.validateSlug(generated))

    val tags = ValidationUtils.normalizeTags(
      listOf("#Launch", "launch", "  Promo ", "", "a".repeat(33), "ok"),
    )
    assertEquals(listOf("launch", "promo", "ok"), tags)
  }
}
