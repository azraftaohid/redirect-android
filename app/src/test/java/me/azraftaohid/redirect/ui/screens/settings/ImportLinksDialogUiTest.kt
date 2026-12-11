package me.azraftaohid.redirect.ui.screens.settings

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.importer.CsvDelimiterOption
import me.azraftaohid.redirect.testing.FakeDocumentStore
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImportLinksDialogUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private fun loadedCsvState(): ImportDialogState {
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
    return vm.uiState.value
  }

  private fun setDialog(
    state: ImportDialogState,
    onCsvOptionsChange: (CsvDelimiterOption, Boolean) -> Unit = { _, _ ->
    },
  ) {
    composeRule.setContent {
      RedirectTheme {
        ImportLinksDialog(
          state = state,
          onDismiss = {},
          onConflictModeChange = {},
          onFilePick = {},
          onToggleCustomizeV1 = {},
          onSelectJsonArrayPath = {},
          onCsvOptionsChange = onCsvOptionsChange,
          onFieldModeChange = { _, _ -> },
          onSourceFieldChange = { _, _ -> },
          onConstantChange = { _, _ -> },
          onStartImport = {},
        )
      }
    }
    composeRule.waitForIdle()
  }

  private fun stateIs(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

  @Test
  fun everyActionableNodeIsLabeled_beforeAndAfterAFileIsPicked() {
    val repo = RedirectRepository(FakeCredentialStore(), RedirectApiClient())
    val vm = ImportViewModel(repo, FakeDocumentStore())
    vm.openImportDialog()
    var state by mutableStateOf(vm.uiState.value)
    composeRule.setContent {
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
    composeRule.waitForIdle()
    composeRule.assertActionableNodesLabeled()

    state = loadedCsvState()
    composeRule.waitForIdle()
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithTag("mapping_optional_toggle").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun headerSwitch_isOneLabeledToggle() {
    val changes = mutableListOf<Boolean>()
    setDialog(loadedCsvState()) { _, hasHeader -> changes += hasHeader }

    composeRule.onNodeWithTag("import_csv_has_header_row")
      .performScrollTo()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
      .performClick()
    assertEquals(listOf(false), changes)
  }

  @Test
  fun optionalFieldsRow_exposesItsExpandedState() {
    setDialog(loadedCsvState())
    composeRule.onNodeWithTag("mapping_optional_toggle").performScrollTo().assert(stateIs("Collapsed")).performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("mapping_optional_toggle").assert(stateIs("Expanded"))
  }

  @Test
  fun loadsCsvIntoDynamicImporterAndRendersMapping() {
    setDialog(loadedCsvState())

    composeRule.onNodeWithTag("import_csv_has_header_row").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("import_ready_count").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText("Ready to import 2 of 2 row(s)").assertIsDisplayed()
    composeRule.onNodeWithTag("mapping_core_summary").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("import_converted_preview").performScrollTo().assertIsDisplayed()

    composeRule.onNodeWithTag("mapping_core_edit_button").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("mapping_source_targetUrl").performScrollTo().assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w900dp-h900dp")
  fun tabletWidth_rendersTwoPaneMappingAndPreviewSimultaneously() {
    setDialog(loadedCsvState())

    composeRule.onNodeWithTag("import_csv_has_header_row").assertIsDisplayed()
    composeRule.onNodeWithTag("mapping_optional_toggle").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("import_converted_preview").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("import_start_button").assertIsDisplayed()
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
