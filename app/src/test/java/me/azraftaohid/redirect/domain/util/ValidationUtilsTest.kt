package me.azraftaohid.redirect.domain.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
