package me.azraftaohid.redirect.testing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertTrue

/** 64 characters without any line-break opportunity, so only the word joiner keeps "/" on the slug's line. */
val LONG_SLUG = "very_long_slug_".repeat(5).take(64)

/** Asserts that the node draws [slug] with the word joiner but announces a clean "/slug". */
fun SemanticsNodeInteraction.assertDisplaysSlug(slug: String): SemanticsNodeInteraction =
  assertTextEquals("/\u2060$slug").assertContentDescriptionEquals("/$slug")

/** Asserts that the text wraps and that its first line holds more than "/". Needs `GraphicsMode.Mode.NATIVE`. */
fun SemanticsNodeInteraction.assertWrapsWithoutOrphanedSlash(): TextLayoutResult {
  val results = mutableListOf<TextLayoutResult>()
  val action = fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
  assertTrue("no text layout available", action?.invoke(results) == true)
  val layout = results.single()
  assertTrue("expected several lines, got ${layout.lineCount}", layout.lineCount > 1)
  assertTrue("first line ends at ${layout.getLineEnd(0)}", layout.getLineEnd(0) > "/\u2060".length)
  return layout
}
