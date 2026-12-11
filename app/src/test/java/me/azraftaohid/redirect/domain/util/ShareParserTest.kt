package me.azraftaohid.redirect.domain.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareParserTest {
  @Test
  fun shareParser_extractsUrlAndTitleAndStripsTrailingPunctuation() {
    val payload = ShareParser.extractSharedPayload(
      text = "Check out this post: https://example.com/article?id=42).",
      subject = "Great Read",
    )
    assertEquals("https://example.com/article?id=42", payload.url)
    assertEquals("Check out this post", payload.title)
  }
}
