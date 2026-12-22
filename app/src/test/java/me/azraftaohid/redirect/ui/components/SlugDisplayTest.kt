package me.azraftaohid.redirect.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SlugDisplayTest {
  @Test
  fun formatDisplaySlug_insertsWordJoinerRightAfterSlash() {
    assertEquals("/\u2060my-slug", formatDisplaySlug("my-slug"))
  }
}
