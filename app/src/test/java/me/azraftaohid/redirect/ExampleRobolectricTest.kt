package me.azraftaohid.redirect

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.domain.model.Principal
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.platform.QrCodes
import me.azraftaohid.redirect.testing.FakeDocumentStore
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.ui.components.LinkRowCard
import me.azraftaohid.redirect.ui.screens.auth.AuthScreen
import me.azraftaohid.redirect.ui.screens.auth.AuthViewModel
import me.azraftaohid.redirect.ui.screens.settings.ImportLinksDialog
import me.azraftaohid.redirect.ui.screens.settings.ImportViewModel
import me.azraftaohid.redirect.ui.screens.settings.SettingsScreen
import me.azraftaohid.redirect.ui.screens.settings.SettingsViewModel
import me.azraftaohid.redirect.ui.screens.share.ShareScreen
import me.azraftaohid.redirect.ui.screens.share.ShareViewModel
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun readStringFromContext_returnsRedirect() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Redirect", appName)
  }

  @Test
  fun qrCodes_generatesBitmapAtRequestedResolution() {
    val bmp = QrCodes.generateQrBitmap("https://go.example.com/abc", sizePx = 256)
    assertEquals(256, bmp.width)
    assertEquals(256, bmp.height)
    assertTrue(bmp.byteCount > 0)
  }

  @Test
  fun authScreen_rendersAndExpandsZeroTrustAndKvHelp() {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))

    composeTestRule.setContent {
      RedirectTheme {
        AuthScreen(viewModel = vm)
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_server_url_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_token_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("auth_zero_trust_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_cf_client_id_input").performScrollTo().assertIsDisplayed()

    composeTestRule.onNodeWithTag("auth_kv_help_toggle").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_copy_wrangler_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_kv_help_dashboard_path").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun authScreen_httpServerUrl_showsPersistentInsecureWarning() {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))

    composeTestRule.setContent {
      RedirectTheme {
        AuthScreen(viewModel = vm)
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("insecure_connection_warning").assertDoesNotExist()
    vm.onBaseUrlChange("http://192.168.1.10:8787")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("insecure_connection_warning").assertIsDisplayed()
    vm.onBaseUrlChange("go.example.com")
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("insecure_connection_warning").assertDoesNotExist()
  }

  @Test
  fun settingsScreen_httpServer_showsPersistentInsecureWarning() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val vm = SettingsViewModel(repo, FakeDocumentStore())
    val importVm = ImportViewModel(repo, FakeDocumentStore())
    val httpSession = SessionState(
      isBootstrapping = false,
      isAuthenticated = true,
      config = ServerConfig(baseUrl = "http://10.0.2.2:8787", apiToken = "tok"),
      principal = Principal(kind = "token", id = "tok_1", name = "Mobile Client"),
    )

    composeTestRule.setContent {
      RedirectTheme {
        SettingsScreen(
          viewModel = vm,
          importViewModel = importVm,
          session = httpSession,
          snackbarHostState = SnackbarHostState(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("insecure_connection_warning").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w411dp-h891dp")
  fun authScreen_focusingCfClientIdInCompactViewport_keepsFieldAndConnectButtonVisible() {
    val vm = AuthViewModel(RedirectRepository(FakeCredentialStore(), RedirectApiClient()))
    var viewportHeight by mutableStateOf(800.dp)

    composeTestRule.setContent {
      RedirectTheme {
        Box(modifier = Modifier.fillMaxWidth().height(viewportHeight)) {
          AuthScreen(viewModel = vm)
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_zero_trust_toggle").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_cf_client_id_input").performClick()
    composeTestRule.waitForIdle()

    // Simulate the on-screen keyboard opening and shrinking the available viewport.
    viewportHeight = 420.dp
    composeTestRule.mainClock.advanceTimeBy(300)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("auth_cf_client_id_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w411dp-h891dp")
  fun shareScreen_focusingCustomSlugInCompactViewport_keepsFieldAndSubmitButtonVisible() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val vm = ShareViewModel(repo)
    var viewportHeight by mutableStateOf(800.dp)

    composeTestRule.setContent {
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

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("share_slug_input").performClick()
    composeTestRule.waitForIdle()

    // Simulate the on-screen keyboard opening and shrinking the available viewport.
    viewportHeight = 380.dp
    composeTestRule.mainClock.advanceTimeBy(300)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("share_slug_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("share_submit_button").assertIsDisplayed()
  }

  @Test
  fun linkRowCard_clickingSlugOrCardOpensStats_whileCopyDoesNot() {
    var statsClicks = 0
    var copyClicks = 0
    val sampleLink = LinkRecord(
      id = "id-1",
      slug = "imported-xxal",
      targetUrl = "https://example.com/some/very/long/destination/path",
      title = "Imported Link",
      statusCode = 307,
      tags = listOf("docs"),
      isActive = true,
      forwardQuery = true,
      clickCount = 12,
      createdAt = "2026-01-01T00:00:00.000Z",
      updatedAt = "2026-01-01T00:00:00.000Z",
    )

    composeTestRule.setContent {
      RedirectTheme {
        LinkRowCard(
          link = sampleLink,
          isToggling = false,
          onCopyShortUrl = { copyClicks++ },
          onToggleActive = {},
          onTagClick = {},
          onViewStats = { statsClicks++ },
          onShowQr = {},
          onEdit = {},
          onDelete = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("link_slug_imported-xxal", useUnmergedTree = true).assertIsDisplayed()

    composeTestRule.onNodeWithTag("copy_slug_imported-xxal").performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, copyClicks)
    assertEquals(0, statsClicks)

    composeTestRule.onNodeWithTag("link_card_imported-xxal").performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, statsClicks)
  }

  @Test
  fun settingsScreen_customToken_showsRestrictedNoticeAndHidesManagementButtons() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val vm = SettingsViewModel(repo, FakeDocumentStore())
    val importVm = ImportViewModel(repo, FakeDocumentStore())
    val customSession = SessionState(
      isBootstrapping = false,
      isAuthenticated = true,
      config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-custom"),
      principal = Principal(kind = "token", id = "tok_1", name = "Mobile Client"),
    )

    composeTestRule.setContent {
      RedirectTheme {
        SettingsScreen(
          viewModel = vm,
          importViewModel = importVm,
          session = customSession,
          snackbarHostState = SnackbarHostState(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_tokens_restricted_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_create_token_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("settings_rotate_initial_button").assertDoesNotExist()
  }

  @Test
  fun settingsScreen_envKeySession_showsLockdownBannerAndHidesCreationButtons() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val vm = SettingsViewModel(repo, FakeDocumentStore())
    val importVm = ImportViewModel(repo, FakeDocumentStore())
    val envSession = SessionState(
      isBootstrapping = false,
      isAuthenticated = true,
      config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "master-secret"),
      principal = Principal(kind = "env", id = "env", name = "API_KEY"),
    )

    composeTestRule.setContent {
      RedirectTheme {
        SettingsScreen(
          viewModel = vm,
          importViewModel = importVm,
          session = envSession,
          snackbarHostState = SnackbarHostState(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_list").performScrollToIndex(1)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_lockdown_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_create_token_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("settings_rotate_initial_button").assertDoesNotExist()
  }

  @Test
  fun importViewModel_loadsCsvIntoDynamicImporterAndRendersMapping() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val docs = FakeDocumentStore()
    docs.put(
      "content://doc/links.csv",
      "links.csv",
      "url,slug\nhttps://example.com/a,alpha\nhttps://example.com/b,beta",
    )
    val vm = ImportViewModel(repo, docs)
    vm.openImportDialog()
    vm.onFilePicked("content://doc/links.csv")
    awaitImportIdle(vm)

    val state = vm.uiState.value
    composeTestRule.setContent {
      RedirectTheme {
        ImportLinksDialog(
          state = state,
          onDismiss = {},
          onConflictModeChange = {},
          onFilePick = {},
          onToggleCustomizeV1 = {},
          onSelectJsonArrayPath = {},
          onCsvOptionsChange = { _, _ -> },
          onFieldModeChange = { _, _ -> },
          onSourceFieldChange = { _, _ -> },
          onConstantChange = { _, _ -> },
          onStartImport = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("import_csv_has_header_checkbox").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("import_ready_count").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Ready to import 2 of 2 row(s)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("mapping_core_summary").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("import_converted_preview").performScrollTo().assertIsDisplayed()

    composeTestRule.onNodeWithTag("mapping_core_edit_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("mapping_source_targetUrl").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun settingsScreen_pendingImportOnThisServer_showsResumePrompt() {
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
    val vm = SettingsViewModel(repo, FakeDocumentStore())
    val importVm = ImportViewModel(repo, FakeDocumentStore())
    val session = repo.session.value

    composeTestRule.setContent {
      RedirectTheme {
        SettingsScreen(
          viewModel = vm,
          importViewModel = importVm,
          session = session,
          snackbarHostState = SnackbarHostState(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("import_resume_prompt"))
    composeTestRule.onNodeWithText("Resume import (200 of 250 rows done)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("import_discard_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("import_resume_prompt").assertDoesNotExist()
    assertEquals("nothing resumes by itself", 2, importCalls)
  }

  @Test
  @Config(qualifiers = "w900dp-h900dp")
  fun importLinksDialog_tabletWidth_rendersTwoPaneMappingAndPreviewSimultaneously() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val docs = FakeDocumentStore()
    docs.put(
      "content://doc/links.csv",
      "links.csv",
      "url,slug\nhttps://example.com/a,alpha\nhttps://example.com/b,beta",
    )
    val vm = ImportViewModel(repo, docs)
    vm.openImportDialog()
    vm.onFilePicked("content://doc/links.csv")
    awaitImportIdle(vm)

    val state = vm.uiState.value
    composeTestRule.setContent {
      RedirectTheme {
        ImportLinksDialog(
          state = state,
          onDismiss = {},
          onConflictModeChange = {},
          onFilePick = {},
          onToggleCustomizeV1 = {},
          onSelectJsonArrayPath = {},
          onCsvOptionsChange = { _, _ -> },
          onFieldModeChange = { _, _ -> },
          onSourceFieldChange = { _, _ -> },
          onConstantChange = { _, _ -> },
          onStartImport = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("import_csv_has_header_checkbox").assertIsDisplayed()
    composeTestRule.onNodeWithTag("mapping_optional_toggle").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("import_converted_preview").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("import_start_button").assertIsDisplayed()
  }

  private fun awaitImportIdle(vm: ImportViewModel) {
    val deadline = System.currentTimeMillis() + 5_000
    while (vm.uiState.value.let { it.isParsingFile || it.isTransforming || it.isImporting }) {
      check(System.currentTimeMillis() < deadline) { "import did not finish" }
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(10)
    }
  }
}
