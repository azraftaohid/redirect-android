package me.azraftaohid.redirect.ui.screens.share

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.SnackbarTestHost
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertNoSnackbarOrToast
import me.azraftaohid.redirect.testing.assertSnackbarWithoutToast
import me.azraftaohid.redirect.testing.clipboardManager
import me.azraftaohid.redirect.testing.primaryClip
import me.azraftaohid.redirect.testing.sampleLinkJson
import me.azraftaohid.redirect.ui.components.shouldShowCopySnackbar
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

  private val snackbars = SnackbarHostState()

  private fun setShareScreen(vm: ShareViewModel, copySnackbars: Boolean = shouldShowCopySnackbar()) {
    composeRule.setContent {
      RedirectTheme {
        SnackbarTestHost(snackbars) {
          ShareScreen(
            viewModel = vm,
            serverBaseUrl = "https://go.example.com",
            snackbarHostState = snackbars,
            showCopySnackbar = copySnackbars,
            onNavigateToStats = {},
          )
        }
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

  private fun assertPlainClip(expected: String) {
    val clip = primaryClip()
    assertEquals(expected, clip.getItemAt(0).text.toString())
    assertNull("short links are not sensitive", clip.description.extras)
  }

  private fun shortenArticle(vm: ShareViewModel) {
    vm.onUrlChange("https://example.com/article")
    vm.shorten()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("share_ready_card").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.waitUntil(5_000) { clipboardManager().hasPrimaryClip() }
    assertPlainClip("https://go.example.com/abc")
  }

  private fun copyReadyLink() {
    clipboardManager().clearPrimaryClip()
    composeRule.onNodeWithTag("share_copy_ready_button").assertTextEquals("Copy Link").performClick()
    composeRule.waitForIdle()
    assertPlainClip("https://go.example.com/abc")
    composeRule.onNodeWithTag("share_copy_ready_button").assertTextEquals("Copied")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun readyLink_onAndroid13Plus_isCopiedWithoutASnackbar() {
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm)
    shortenArticle(vm)
    composeRule.assertNoSnackbarOrToast()

    copyReadyLink()
    composeRule.assertNoSnackbarOrToast()
    composeRule.mainClock.advanceTimeBy(2_000)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("share_copy_ready_button").assertTextEquals("Copy Link")
  }

  @Test
  fun readyLink_beforeAndroid13_showsASnackbarForEachCopy() {
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm, copySnackbars = true)
    shortenArticle(vm)
    composeRule.assertSnackbarWithoutToast("Copied https://go.example.com/abc")

    composeRule.runOnIdle { snackbars.currentSnackbarData?.dismiss() }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("app_snackbar").assertDoesNotExist()
    copyReadyLink()
    composeRule.assertSnackbarWithoutToast("Copied https://go.example.com/abc")
  }

  private fun copyExistingMatch(copySnackbars: Boolean) {
    http.handler = { rec ->
      if (rec.path == FakeHttp.LINKS) {
        Reply(
          200,
          """{"data":[${sampleLinkJson("dup")}],"pagination":{"total":1,"limit":1,"offset":0,"hasMore":false}}""",
        )
      } else {
        FakeHttp.principal()
      }
    }
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm, copySnackbars)
    vm.onUrlChange("https://example.com/article")
    vm.checkDuplicateIfNeeded()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("share_existing_copy_button").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("share_existing_copy_button").assertTextEquals("Copy").performClick()
    composeRule.waitForIdle()
    assertPlainClip("https://go.example.com/dup")
    composeRule.onNodeWithTag("share_existing_copy_button").assertTextEquals("Copied")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun existingMatchCopy_onAndroid13Plus_confirmsOnlyInPlace() {
    copyExistingMatch(copySnackbars = shouldShowCopySnackbar())
    composeRule.assertNoSnackbarOrToast()
  }

  @Test
  fun existingMatchCopy_beforeAndroid13_alsoShowsASnackbar() {
    copyExistingMatch(copySnackbars = true)
    composeRule.assertSnackbarWithoutToast("Copied https://go.example.com/dup")
  }

  @Test
  fun leavingTheUrlField_checksForADuplicateOnce() {
    val vm = ShareViewModel(signedInRepository())
    setShareScreen(vm)
    fun lookups() = http.calls(FakeHttp.LINKS).filter { it.request.method == "GET" }

    composeRule.onNodeWithTag("share_url_input").performClick()
    composeRule.onNodeWithTag("share_url_input").performTextInput("https://example.com/article")
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("share_url_input").assertIsFocused()
    assertEquals("typing must not look anything up", 0, lookups().size)

    composeRule.onNodeWithTag("share_title_input").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("share_title_input").assertIsFocused()
    composeRule.waitUntil(5_000) { lookups().isNotEmpty() && !vm.uiState.value.isCheckingDuplicate }
    composeRule.waitForIdle()

    assertEquals(1, lookups().size)
    assertEquals("https://example.com/article", lookups().single().request.url.queryParameter("targetUrl"))
    composeRule.assertActionableNodesLabeled()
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
