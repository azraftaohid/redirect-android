package me.azraftaohid.redirect.ui.screens.settings

import android.content.ClipDescription
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.Principal
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.testing.FakeDocumentStore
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
class SettingsScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private val storedToken = "tok-initial-1234567890"

  /** A signed-in initial-token session with one custom token, so every Settings control is shown. */
  private val http = FakeHttp { rec ->
    when {
      rec.path == "/api/v1/tokens" && rec.request.method == "POST" -> Reply(
        201,
        """{"id":"tok_2","name":"Pixel","createdAt":"2026-01-01T00:00:00.000Z","preview":"tok_…abcd",""" +
          """"token":"tok-revealed-secret"}""",
      )

      rec.path == "/api/v1/tokens" -> Reply(
        200,
        """{"data":[{"id":"initial","name":"Initial token","createdAt":"2026-01-01T00:00:00.000Z",""" +
          """"preview":"tok_…init","isInitial":true},{"id":"tok_1","name":"Laptop",""" +
          """"createdAt":"2026-01-01T00:00:00.000Z","preview":"tok_…lapt"}]}""",
      )

      else -> FakeHttp.principal(kind = "initial", id = "initial")
    }
  }

  private fun signedInRepository(baseUrl: String = "https://go.example.com"): RedirectRepository {
    val config = ServerConfig(baseUrl = baseUrl, apiToken = storedToken, tokenSetAtMillis = 1L)
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return repo
  }

  private fun setSettings(
    repo: RedirectRepository,
    session: SessionState = repo.session.value,
    copySnackbars: Boolean = shouldShowCopySnackbar(),
  ): SettingsViewModel {
    val snackbars = SnackbarHostState()
    val vm = SettingsViewModel(repo, FakeDocumentStore())
    val importVm = ImportViewModel(repo, FakeDocumentStore())
    composeRule.setContent {
      RedirectTheme {
        SnackbarTestHost(snackbars) {
          SettingsScreen(
            viewModel = vm,
            importViewModel = importVm,
            session = session,
            snackbarHostState = snackbars,
            showCopySnackbar = copySnackbars,
          )
        }
      }
    }
    composeRule.waitForIdle()
    return vm
  }

  private fun awaitTag(tag: String) =
    composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

  private fun assertSensitiveClip(expected: String) {
    val clip = primaryClip()
    assertEquals(expected, clip.getItemAt(0).text.toString())
    assertTrue(
      "token copies are marked sensitive",
      clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE),
    )
  }

  @Test
  fun everyActionableNodeIsLabeled() {
    setSettings(signedInRepository())
    composeRule.onNodeWithTag("settings_list").performScrollToIndex(1)
    awaitTag("revoke_token_tok_1")
    for (index in 0..2) {
      composeRule.onNodeWithTag("settings_list").performScrollToIndex(index)
      composeRule.waitForIdle()
      composeRule.assertActionableNodesLabeled()
    }
  }

  @Test
  fun zeroTrustDialogClientSecret_isMaskedForAccessibility() {
    setSettings(signedInRepository())
    composeRule.onNodeWithTag("settings_edit_zero_trust_button").performClick()
    composeRule.waitForIdle()
    val secret = "probe-secret-123"
    composeRule.onNodeWithTag("settings_cf_client_secret_input").performTextInput(secret)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("settings_cf_client_secret_input").assertSecretMasked(secret)
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun storedTokenVisibilityToggle_namesTheAction() {
    setSettings(signedInRepository())
    composeRule.onNodeWithContentDescription("Show token").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText(storedToken).assertIsDisplayed()
    composeRule.onNodeWithContentDescription("Hide token").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText(storedToken).assertDoesNotExist()
  }

  private fun copyStoredToken() {
    composeRule.onNodeWithTag("settings_copy_stored_token").assertContentDescriptionEquals("Copy token").performClick()
    composeRule.waitForIdle()
    assertSensitiveClip(storedToken)
    composeRule.onNodeWithTag("settings_copy_stored_token").assertContentDescriptionEquals("Copied")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun storedTokenCopy_onAndroid13Plus_isSensitiveAndConfirmsOnlyInPlace() {
    setSettings(signedInRepository())
    copyStoredToken()
    composeRule.assertNoSnackbarOrToast()
  }

  @Test
  fun storedTokenCopy_beforeAndroid13_alsoShowsASnackbar() {
    setSettings(signedInRepository(), copySnackbars = true)
    copyStoredToken()
    composeRule.assertSnackbarWithoutToast("Token copied")
  }

  @Test
  fun revealedTokenCopy_isSensitive_andConfirmsInsideTheDialogOnEveryVersion() {
    // Even where copies normally show a snackbar: it would sit behind the dialog.
    val vm = setSettings(signedInRepository(), copySnackbars = true)
    vm.createToken("Pixel", null)
    awaitTag("copy_revealed_token_button")
    composeRule.assertActionableNodesLabeled()

    composeRule.onNodeWithTag("copy_revealed_token_button").assertTextEquals("Copy Token").performClick()
    composeRule.waitForIdle()
    assertSensitiveClip("tok-revealed-secret")
    composeRule.onNodeWithTag("copy_revealed_token_button").assertTextEquals("Copied")
    composeRule.assertActionableNodesLabeled()
    composeRule.assertNoSnackbarOrToast()
  }

  @Test
  fun httpServer_hidesInsecureWarningAfterSignIn() {
    setSettings(signedInRepository(baseUrl = "http://10.0.2.2:8787"))
    composeRule.onNodeWithText("http://10.0.2.2:8787").assertIsDisplayed()
    composeRule.onNodeWithTag("insecure_connection_warning").assertDoesNotExist()
  }

  @Test
  fun customToken_showsRestrictedNoticeAndHidesManagementButtons() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    setSettings(
      repo,
      SessionState(
        isBootstrapping = false,
        isAuthenticated = true,
        config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-custom"),
        principal = Principal(kind = "token", id = "tok_1", name = "Mobile Client"),
      ),
    )

    composeRule.onNodeWithTag("settings_list").performScrollToIndex(1)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("settings_tokens_restricted_banner").assertIsDisplayed()
    composeRule.onNodeWithTag("settings_create_token_button").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_rotate_initial_button").assertDoesNotExist()
  }

  @Test
  fun envKeySession_showsLockdownBannerAndHidesCreationButtons() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    setSettings(
      repo,
      SessionState(
        isBootstrapping = false,
        isAuthenticated = true,
        config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "master-secret"),
        principal = Principal(kind = "env", id = "env", name = "API_KEY"),
      ),
    )

    composeRule.onNodeWithTag("settings_list").performScrollToIndex(1)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("settings_lockdown_banner").assertIsDisplayed()
    composeRule.onNodeWithTag("settings_create_token_button").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_rotate_initial_button").assertDoesNotExist()
  }

  @Test
  fun pendingImportOnThisServer_showsResumePrompt() {
    val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
    var importCalls = 0
    val http = FakeHttp { rec ->
      when (rec.path) {
        FakeHttp.IMPORT -> if (++importCalls == 1) Reply(200, "{}") else FakeHttp.error(401)
        else -> FakeHttp.principal(kind = "token", id = "tok_1")
      }
    }
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    val items = (0 until 250).map { ImportLinkInput(slug = "s$it", targetUrl = "https://example.com/$it") }
    runBlocking {
      repo.ensureBootstrapped()
      try {
        repo.importLinks(items, ImportConflictMode.SKIP)
      } catch (_: ImportInterruptedException) {
        // Expected: the 401 on chunk 2 ends the session and records the pending import.
      }
      repo.connect("https://go.example.com", "tok-2", "", "")
    }
    setSettings(repo)

    composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("import_resume_prompt"))
    composeRule.onNodeWithText("Resume import (200 of 250 rows done)").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithTag("import_discard_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("import_resume_prompt").assertDoesNotExist()
    assertEquals("nothing resumes by itself", 2, importCalls)
  }
}
