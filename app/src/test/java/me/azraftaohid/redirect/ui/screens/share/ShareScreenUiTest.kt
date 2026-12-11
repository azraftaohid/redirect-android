package me.azraftaohid.redirect.ui.screens.share

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.sampleLinkJson
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShareScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private val http = FakeHttp { rec ->
    when {
      rec.path == FakeHttp.LINKS && rec.request.method == "POST" -> Reply(201, sampleLinkJson("abc"))
      rec.path == FakeHttp.LINKS -> FakeHttp.emptyLinks
      else -> FakeHttp.principal()
    }
  }

  private fun signedInRepository(): RedirectRepository {
    val config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return repo
  }

  private fun setShareScreen(vm: ShareViewModel) {
    composeRule.setContent {
      RedirectTheme {
        ShareScreen(
          viewModel = vm,
          serverBaseUrl = "https://go.example.com",
          snackbarHostState = SnackbarHostState(),
          onNavigateToStats = {},
        )
      }
    }
    composeRule.waitForIdle()
  }

  @Test
  fun everyActionableNodeIsLabeled_inTheFormAndTheReadyCard() {
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm)
    composeRule.assertActionableNodesLabeled()

    vm.onUrlChange("https://example.com/article")
    vm.shorten()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("share_ready_card").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun copyReadyLink_putsAPlainShortLinkOnTheClipboard() {
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm)
    vm.onUrlChange("https://example.com/article")
    vm.shorten()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("share_ready_card").fetchSemanticsNodes().isNotEmpty()
    }

    val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
    clipboard.clearPrimaryClip()
    composeRule.onNodeWithTag("share_copy_ready_button").performClick()
    composeRule.waitForIdle()

    val clip = clipboard.primaryClip!!
    assertEquals("https://go.example.com/abc", clip.getItemAt(0).text.toString())
    assertNull("short links are not sensitive", clip.description.extras)
  }

  @Test
  @Config(qualifiers = "w411dp-h891dp")
  fun focusingCustomSlugInCompactViewport_keepsFieldAndSubmitButtonVisible() {
    val vm = ShareViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))
    var viewportHeight by mutableStateOf(800.dp)

    composeRule.setContent {
      RedirectTheme {
        Box(modifier = Modifier.fillMaxWidth().height(viewportHeight)) {
          ShareScreen(
            viewModel = vm,
            serverBaseUrl = "https://go.example.com",
            snackbarHostState = SnackbarHostState(),
            onNavigateToStats = {},
          )
        }
      }
    }

    composeRule.waitForIdle()
    composeRule.onNodeWithTag("share_slug_input").performClick()
    composeRule.waitForIdle()

    // Simulate the on-screen keyboard opening and shrinking the available viewport.
    viewportHeight = 380.dp
    composeRule.mainClock.advanceTimeBy(300)
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("share_slug_input").assertIsDisplayed()
    composeRule.onNodeWithTag("share_submit_button").assertIsDisplayed()
  }
}
