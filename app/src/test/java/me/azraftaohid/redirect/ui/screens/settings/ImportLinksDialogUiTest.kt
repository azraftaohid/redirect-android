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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.importer.CsvDelimiterOption
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.ImportRowResult
import me.azraftaohid.redirect.domain.model.ImportSummary
import me.azraftaohid.redirect.testing.FakeDocumentStore
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertNoToast
import me.azraftaohid.redirect.testing.primaryClip
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

  private fun setResumeDialog(state: ImportDialogState, onRetryResume: () -> Unit) {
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
          onRetryResume = onRetryResume,
        )
      }
    }
    composeRule.waitForIdle()
  }

  private val failedResume = ImportDialogState(
    isOpen = true,
    isResume = true,
    fileName = "Interrupted import",
    processedCount = 200,
    totalCount = 250,
    importError = "connection reset",
  )

  private fun skippedRow(index: Int, reason: String) =
    ImportRowResult(index = index, slug = "s$index", status = "skipped", reason = reason)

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
  fun conflictSegments_useShortLabels_andMatchHeights() {
    setDialog(loadedCsvState())

    composeRule.onNodeWithTag("import_mode_skip").performScrollTo().assertTextEquals("Skip")
    composeRule.onNodeWithTag("import_mode_overwrite").assertTextEquals("Overwrite")
    assertEqualHeights("import_mode_skip", "import_mode_overwrite")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun segmentedRows_keepEqualSegmentHeights_atLargeFontScale() {
    RuntimeEnvironment.setFontScale(2f)
    setDialog(loadedCsvState())

    composeRule.onNodeWithTag("import_mode_skip").performScrollTo()
    assertEqualHeights("import_mode_skip", "import_mode_overwrite")
    composeRule.onNodeWithTag("import_csv_delimiter_auto").performScrollTo()
    assertEqualHeights(*CsvDelimiterOption.entries.map { "import_csv_delimiter_${it.name.lowercase()}" }.toTypedArray())
    composeRule.assertActionableNodesLabeled()
  }

  private fun assertEqualHeights(vararg tags: String) {
    val heights = tags.map { composeRule.onNodeWithTag(it).getUnclippedBoundsInRoot().height }
    assertTrue("segment heights differ: ${tags.zip(heights)}", heights.all { it == heights.first() })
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

    composeRule.onNodeWithTag("mapping_core_toggle").performScrollTo().performClick()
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

  @Test
  fun failedResumeWithoutAReport_offersRetryResumeAndClose_notStartImport() {
    var retries = 0
    setResumeDialog(failedResume) { retries++ }

    composeRule.onNodeWithText("Resuming the interrupted import with the same slugs.").assertDoesNotExist()
    composeRule.onNodeWithText("The import stopped again after 200 of 250 links", substring = true).assertIsDisplayed()
    composeRule.onNodeWithTag("import_start_button").assertDoesNotExist()
    composeRule.onNodeWithText("0 links ready").assertDoesNotExist()
    composeRule.onNodeWithTag("import_resume_close_button").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithTag("import_retry_resume_button").assertIsDisplayed().performClick()
    assertEquals(1, retries)
  }

  @Test
  fun failedResumeWithAPartialReport_offersRetryResume() {
    var retries = 0
    val partial = ImportLinksResponse(
      summary = ImportSummary(total = 200, created = 200),
      results = (0 until 200).map { ImportRowResult(index = it, slug = "s$it", status = "created") },
    )
    setResumeDialog(failedResume.copy(result = partial)) { retries++ }

    composeRule.onNodeWithText("Import Interrupted").assertIsDisplayed()
    composeRule.onNodeWithText("Import Another").assertDoesNotExist()
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithTag("import_retry_resume_button").assertIsDisplayed().performClick()
    assertEquals(1, retries)
  }

  @Test
  fun interruptedAttemptRows_areNotCountedAsSkipped_andTheirListIsCapped() {
    val interrupted = (0 until 30).map { skippedRow(it, ImportViewModel.INTERRUPTED_ATTEMPT_REASON) }
    val existing = listOf(skippedRow(30, "slug_exists"), skippedRow(31, "slug_exists"))
    val report = ImportLinksResponse(
      summary = ImportSummary(total = 32, skipped = 32),
      results = interrupted + existing,
    )
    setDialog(ImportDialogState(isOpen = true, fileName = "links.csv", result = report))

    composeRule.onNodeWithText("2").assertIsDisplayed()
    composeRule.onNodeWithText("32").assertDoesNotExist()
    composeRule.onNodeWithTag("import_interrupted_attempt_slugs").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText("Already Imported (30)").assertIsDisplayed()
    composeRule.onNodeWithText("…and 5 more", substring = true).assertIsDisplayed()
  }

  @Test
  fun skippedSlugsCopy_confirmsOnTheButton() {
    val report = ImportLinksResponse(
      summary = ImportSummary(total = 2, skipped = 2),
      results = listOf(skippedRow(0, "slug_exists"), skippedRow(1, "duplicate_in_batch")),
    )
    setDialog(ImportDialogState(isOpen = true, fileName = "links.csv", result = report))

    val copy = composeRule.onNodeWithTag("import_copy_skipped_slugs")
    copy.performScrollTo().assertTextEquals("Copy Slugs").performClick()
    composeRule.waitForIdle()
    assertEquals("s0, s1", primaryClip().getItemAt(0).text.toString())
    copy.assertTextEquals("Copied")
    composeRule.assertActionableNodesLabeled()
    assertNoToast()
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
