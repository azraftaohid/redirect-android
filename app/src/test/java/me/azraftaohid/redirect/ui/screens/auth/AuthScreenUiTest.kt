package me.azraftaohid.redirect.ui.screens.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.SnackbarTestHost
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertNoSnackbarOrToast
import me.azraftaohid.redirect.testing.assertSecretMasked
import me.azraftaohid.redirect.testing.assertSnackbarWithoutToast
import me.azraftaohid.redirect.testing.primaryClip
import me.azraftaohid.redirect.ui.components.shouldShowCopySnackbar
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private fun setAuthScreen(api: RedirectApiClient = RedirectApiClient()): AuthViewModel {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), api))
    composeRule.setContent {
      RedirectTheme {
        AuthScreen(viewModel = vm)
      }
    }
    composeRule.waitForIdle()
    return vm
  }

  private fun stateIs(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

  @Test
  fun everyActionableNodeIsLabeled_collapsedAndExpanded() {
    setAuthScreen()
    composeRule.assertActionableNodesLabeled()

    composeRule.onNodeWithTag("auth_zero_trust_toggle").performScrollTo().performClick()
    composeRule.onNodeWithTag("auth_kv_help_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun expandableSections_exposeTheirState() {
    setAuthScreen()
    composeRule.onNodeWithTag("auth_zero_trust_toggle").assert(stateIs("Collapsed")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_zero_trust_toggle").assert(stateIs("Expanded"))

    composeRule.onNodeWithTag("auth_kv_help_toggle").performScrollTo().assert(stateIs("Collapsed")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_kv_help_toggle").assert(stateIs("Expanded"))
  }

  @Test
  fun tokenVisibilityToggle_namesTheAction() {
    setAuthScreen()
    composeRule.onNodeWithContentDescription("Show token").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithContentDescription("Hide token").assertIsDisplayed()
  }

  @Test
  fun apiToken_isMaskedForAccessibility_untilShown() {
    setAuthScreen()
    val secret = "probe-secret-123"
    composeRule.onNodeWithTag("auth_token_input").performTextInput(secret)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_token_input").assertSecretMasked(secret)

    composeRule.onNodeWithContentDescription("Show token").performClick()
    composeRule.waitForIdle()
    val shown = composeRule.onNodeWithTag("auth_token_input").fetchSemanticsNode()
      .config[SemanticsProperties.EditableText].text
    assertEquals(secret, shown)

    composeRule.onNodeWithContentDescription("Hide token").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_token_input").assertSecretMasked(secret)
  }

  @Test
  fun cfClientSecret_isMaskedForAccessibility() {
    setAuthScreen()
    composeRule.onNodeWithTag("auth_zero_trust_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    val secret = "probe-secret-123"
    composeRule.onNodeWithTag("auth_cf_client_secret_input").performScrollTo().performTextInput(secret)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_cf_client_secret_input").assertSecretMasked(secret)
  }

  @Test
  fun rendersAndExpandsZeroTrustAndKvHelp() {
    setAuthScreen()
    composeRule.onNodeWithTag("auth_server_url_input").assertIsDisplayed()
    composeRule.onNodeWithTag("auth_token_input").assertIsDisplayed()
    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()

    composeRule.onNodeWithTag("auth_zero_trust_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_cf_client_id_input").performScrollTo().assertIsDisplayed()

    composeRule.onNodeWithTag("auth_kv_help_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_copy_wrangler_button").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("auth_kv_help_dashboard_path").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun httpServerUrl_showsPersistentInsecureWarning() {
    val vm = setAuthScreen()
    composeRule.onNodeWithTag("insecure_connection_warning").assertDoesNotExist()
    vm.onBaseUrlChange("http://192.168.1.10:8787")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("insecure_connection_warning").assertIsDisplayed()
    vm.onBaseUrlChange("go.example.com")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("insecure_connection_warning").assertDoesNotExist()
  }

  private fun assertSingleBannerGuidesToZeroTrust(reply: Reply, expectedMessage: String) {
    val vm = setAuthScreen(FakeHttp { reply }.apiClient())
    vm.onBaseUrlChange("https://go.example.com")
    composeRule.onNodeWithTag("auth_token_input").performTextInput("tok-1")
    composeRule.onNodeWithTag("auth_connect_button").performScrollTo().performClick()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("auth_configure_zero_trust_button").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onAllNodesWithTag("auth_error_banner").assertCountEquals(1)
    composeRule.onNodeWithTag("access_expired_banner").assertDoesNotExist()
    composeRule.onAllNodesWithText("Cloudflare Access", substring = true).assertCountEquals(1)
    composeRule.onNode(hasText(expectedMessage) and hasAnyAncestor(hasTestTag("auth_error_banner")))
      .performScrollTo()
      .assertIsDisplayed()
    composeRule.onNodeWithTag("auth_cf_client_id_input").assertDoesNotExist()
    composeRule.assertActionableNodesLabeled()

    composeRule.onNode(hasText("Configure Zero Trust") and hasAnyAncestor(hasTestTag("auth_error_banner")))
      .performScrollTo()
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("auth_cf_client_id_input").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("auth_cf_client_secret_input").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("auth_configure_zero_trust_button").assertDoesNotExist()
    composeRule.onAllNodesWithTag("auth_error_banner").assertCountEquals(1)
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun connect_accessRedirect_showsOneBannerWithZeroTrustAction() {
    assertSingleBannerGuidesToZeroTrust(
      Reply(302, "", "text/html", mapOf("Location" to "https://team.cloudflareaccess.com/login")),
      AccessSessionExpiredException(302).message,
    )
  }

  @Test
  fun connect_htmlResponse_showsOneBannerWithTheHtmlDiagnosis() {
    assertSingleBannerGuidesToZeroTrust(
      Reply(200, "<html>login</html>", "text/html"),
      RedirectApiClient.HTML_RESPONSE_MESSAGE,
    )
  }

  @Test
  @Config(qualifiers = "w411dp-h891dp")
  fun focusingCfClientIdInCompactViewport_keepsFieldAndConnectButtonVisible() {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))
    var viewportHeight by mutableStateOf(800.dp)

    composeRule.setContent {
      RedirectTheme {
        Box(modifier = Modifier.fillMaxWidth().height(viewportHeight)) {
          AuthScreen(viewModel = vm)
        }
      }
    }

    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_zero_trust_toggle").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_cf_client_id_input").performClick()
    composeRule.waitForIdle()

    // Simulate the on-screen keyboard opening and shrinking the available viewport.
    viewportHeight = 420.dp
    composeRule.mainClock.advanceTimeBy(300)
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("auth_cf_client_id_input").assertIsDisplayed()
    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()
  }

  private fun copyWranglerCommand(copySnackbars: Boolean) {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))
    val snackbars = SnackbarHostState()
    composeRule.setContent {
      RedirectTheme {
        SnackbarTestHost(snackbars) {
          AuthScreen(viewModel = vm, snackbarHostState = snackbars, showCopySnackbar = copySnackbars)
        }
      }
    }
    composeRule.onNodeWithTag("auth_kv_help_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_copy_wrangler_button").performScrollTo().performClick()
    composeRule.waitForIdle()
    assertTrue(primaryClip().getItemAt(0).text.contains("wrangler kv key get initial_token"))
    composeRule.onNodeWithTag("auth_copy_wrangler_button").assertContentDescriptionEquals("Copied")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun wranglerCopy_onAndroid13Plus_confirmsOnlyInPlace() {
    copyWranglerCommand(copySnackbars = shouldShowCopySnackbar())
    composeRule.assertNoSnackbarOrToast()
  }

  @Test
  fun wranglerCopy_beforeAndroid13_alsoShowsASnackbar() {
    copyWranglerCommand(copySnackbars = true)
    composeRule.assertSnackbarWithoutToast("Wrangler command copied")
  }
}
