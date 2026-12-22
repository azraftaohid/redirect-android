package me.azraftaohid.redirect.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import me.azraftaohid.redirect.testing.LONG_SLUG
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertDisplaysSlug
import me.azraftaohid.redirect.testing.assertWrapsWithoutOrphanedSlash
import me.azraftaohid.redirect.testing.sampleLink
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QrCodeModalUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private fun showModal(slug: String = "abc") {
    composeRule.setContent {
      RedirectTheme {
        QrCodeModal(link = sampleLink(slug = slug), serverBaseUrl = "https://go.example.com", onDismiss = {})
      }
    }
    // The preview is generated on Dispatchers.Default; a progress indicator shows until it is ready.
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("qr_preview_image").fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

  @Test
  fun everyActionableNodeIsLabeled() {
    showModal()
    composeRule.onNodeWithContentDescription("QR code for https://go.example.com/abc").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun defaultFontScale_showsShortLabelsSideBySide() {
    showModal()

    composeRule.onNodeWithTag("qr_save_png_button").assertTextEquals("Save")
    composeRule.onNodeWithTag("qr_share_button").assertTextEquals("Share")
    composeRule.onNodeWithTag("qr_actions_row").assertExists()
    assertEquals(bounds("qr_save_png_button").top, bounds("qr_share_button").top)
    assertTrue(bounds("qr_save_png_button").height >= 48.dp)
  }

  @Test
  fun largeFontScale_stacksTheActionButtons() {
    RuntimeEnvironment.setFontScale(QR_STACK_FONT_SCALE)
    showModal()

    composeRule.onNodeWithTag("qr_actions_stacked").assertExists()
    assertTrue(bounds("qr_save_png_button").bottom <= bounds("qr_share_button").top)
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun longSlug_keepsTheSlashOnItsLine_andLeavesTheUrlClean() {
    showModal(slug = LONG_SLUG)

    composeRule.onNodeWithContentDescription("/$LONG_SLUG")
      .assertDisplaysSlug(LONG_SLUG)
      .assertWrapsWithoutOrphanedSlash()
    composeRule.onNodeWithText("https://go.example.com/$LONG_SLUG").assertExists()
    composeRule.onNodeWithContentDescription("QR code for https://go.example.com/$LONG_SLUG").assertExists()
    composeRule.assertActionableNodesLabeled()
  }
}
