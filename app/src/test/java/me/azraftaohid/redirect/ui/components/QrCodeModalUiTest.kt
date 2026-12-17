package me.azraftaohid.redirect.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.sampleLink
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QrCodeModalUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun everyActionableNodeIsLabeled() {
    composeRule.setContent {
      RedirectTheme {
        QrCodeModal(link = sampleLink(slug = "abc"), serverBaseUrl = "https://go.example.com", onDismiss = {})
      }
    }
    // The preview is generated on Dispatchers.Default; a progress indicator shows until it is ready.
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("qr_preview_image").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithContentDescription("QR code for https://go.example.com/abc").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
  }
}
