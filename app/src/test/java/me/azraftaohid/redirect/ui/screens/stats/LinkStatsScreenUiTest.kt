package me.azraftaohid.redirect.ui.screens.stats

import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.util.DateUtils
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.LONG_SLUG
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.SnackbarTestHost
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertDisplaysSlug
import me.azraftaohid.redirect.testing.assertNoSnackbarOrToast
import me.azraftaohid.redirect.testing.assertSnackbarWithoutToast
import me.azraftaohid.redirect.testing.assertWrapsWithoutOrphanedSlash
import me.azraftaohid.redirect.testing.primaryClip
import me.azraftaohid.redirect.testing.sampleLinkJson
import me.azraftaohid.redirect.ui.components.shouldShowCopySnackbar
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkStatsScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private var slug = "abc"
  private var statsFail = false
  private var lastClickedAt: String? = null
  private var dailyJson: String =
    """[{"day":"2026-01-01","clicks":2},{"day":"2026-01-02","clicks":5},{"day":"2026-01-03","clicks":1}]"""

  private val http = FakeHttp { rec ->
    if (rec.path == "/api/v1/links/id-abc/stats" && statsFail) {
      FakeHttp.error(500)
    } else if (rec.path == "/api/v1/links/id-abc/stats") {
      Reply(
        200,
        """{"link":${sampleLinkJson(slug, lastClickedAt = lastClickedAt)},""" +
          """"range":{"days":7,"from":"2026-01-01","to":"2026-01-03"},"daily":$dailyJson,""" +
          """"dimensions":{"country":[{"value":"US","clicks":6}],"referrer":[{"value":"(direct)","clicks":8}]}}""",
      )
    } else {
      FakeHttp.principal()
    }
  }

  private fun setStats(
    copySnackbars: Boolean = shouldShowCopySnackbar(),
    width: Dp? = null,
    waitForTag: String = "stats_header_slug",
  ) {
    val snackbars = SnackbarHostState()
    val config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    val vm = LinkStatsViewModel("id-abc", repo)
    composeRule.setContent {
      RedirectTheme {
        SnackbarTestHost(snackbars) {
          LinkStatsScreen(
            viewModel = vm,
            serverBaseUrl = "https://go.example.com",
            snackbarHostState = snackbars,
            showCopySnackbar = copySnackbars,
            onBack = {},
            modifier = if (width == null) Modifier else Modifier.width(width),
          )
        }
      }
    }
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag(waitForTag).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun scrollTo(tag: String) {
    composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    composeRule.waitForIdle()
  }

  @Test
  fun everyActionableNodeIsLabeled() {
    setStats()
    composeRule.assertActionableNodesLabeled()
    scrollTo("daily_clicks_chart")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun dailyChart_summarizesTheSeriesForScreenReaders() {
    setStats()
    scrollTo("daily_clicks_chart")
    composeRule.onNodeWithTag("daily_clicks_chart")
      .assertContentDescriptionEquals("Daily clicks 2026-01-01–2026-01-03: total 8, peak 5 on 2026-01-02")
  }

  @Test
  fun kpiCards_showPeakDayAndLastClickedAsDateWithSubtitle() {
    val originalZone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
    try {
      val iso = "2026-01-03T15:19:00.000Z"
      lastClickedAt = iso
      setStats()
      scrollTo("stats_kpi_grid")
      // Peak day stays on its UTC day even though the default zone is UTC-5.
      composeRule.onNodeWithText("Jan 2, 2026").assertIsDisplayed()
      composeRule.onNodeWithText("5 clicks").assertIsDisplayed()
      composeRule.onNodeWithText("Jan 3, 2026").assertIsDisplayed()
      composeRule.onNodeWithText(DateUtils.formatLocalTime(iso)).assertIsDisplayed()
      composeRule.onNodeWithText("Never").assertDoesNotExist()
      composeRule.assertActionableNodesLabeled()
    } finally {
      TimeZone.setDefault(originalZone)
    }
  }

  @Test
  fun kpiCards_singleClickPeakDayUsesSingularSubtitle() {
    dailyJson = """[{"day":"2026-01-02","clicks":1}]"""
    setStats()
    scrollTo("stats_kpi_grid")
    composeRule.onNodeWithText("Jan 2, 2026").assertIsDisplayed()
    composeRule.onNodeWithText("1 click").assertIsDisplayed()
  }

  @Test
  fun kpiCards_fallBackToDashAndNeverWithoutSubtitles() {
    dailyJson = "[]"
    lastClickedAt = null
    setStats()
    scrollTo("stats_kpi_grid")
    composeRule.onNodeWithText("—").assertIsDisplayed()
    composeRule.onNodeWithText("Never").assertIsDisplayed()
    composeRule.onNodeWithText("0 clicks").assertDoesNotExist()
    composeRule.onNodeWithText("1 click").assertDoesNotExist()
    composeRule.assertActionableNodesLabeled()
  }

  private fun copyShortUrl() {
    composeRule.onNodeWithTag("stats_copy_button").assertTextEquals("Copy").performClick()
    composeRule.waitForIdle()
    assertEquals("https://go.example.com/abc", primaryClip().getItemAt(0).text.toString())
    composeRule.onNodeWithTag("stats_copy_button").assertTextEquals("Copied")
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun copy_onAndroid13Plus_confirmsOnlyInPlace() {
    setStats()
    copyShortUrl()
    composeRule.assertNoSnackbarOrToast()
  }

  @Test
  fun copy_beforeAndroid13_alsoShowsASnackbar() {
    setStats(copySnackbars = true)
    copyShortUrl()
    composeRule.assertSnackbarWithoutToast("Copied https://go.example.com/abc")
  }

  private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

  @Test
  fun topBar_showsStaticTitle_andOpensTheQrModal() {
    setStats()
    composeRule.onNodeWithText("Link Analytics").assertIsDisplayed()
    composeRule.onNodeWithText("/abc").assertDoesNotExist()
    composeRule.onNodeWithTag("stats_qr_button").assertIsDisplayed().assertContentDescriptionEquals("QR Code")
    assertTrue(bounds("stats_qr_button").right <= bounds("stats_refresh_button").left)
    assertTrue(bounds("stats_qr_button").bottom <= bounds("stats_header_slug").top)

    composeRule.onNodeWithTag("qr_close_button").assertDoesNotExist()
    composeRule.onNodeWithTag("stats_qr_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("qr_close_button").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun topBar_hidesTheQrActionUntilStatsAreLoaded() {
    statsFail = true
    setStats(waitForTag = "stats_refresh_button")
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText("Link Analytics").assertIsDisplayed()
    composeRule.onNodeWithTag("stats_qr_button").assertDoesNotExist()
    composeRule.assertActionableNodesLabeled()

    statsFail = false
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("stats_qr_button").fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun longSlug_isShownInFullWithoutOrphaningTheSlash() {
    slug = LONG_SLUG
    setStats()
    val layout = composeRule.onNodeWithTag("stats_header_slug")
      .assertDisplaysSlug(LONG_SLUG)
      .assertWrapsWithoutOrphanedSlash()
    assertFalse(layout.hasVisualOverflow)
    assertFalse((0 until layout.lineCount).any(layout::isLineEllipsized))
    assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1))
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun defaultFontScale_showsHeaderActionsSideBySide() {
    setStats()
    scrollTo("stats_actions_row")
    composeRule.onNodeWithTag("stats_actions_stacked").assertDoesNotExist()
    composeRule.onNodeWithTag("stats_copy_button").assertTextEquals("Copy")
    composeRule.onNodeWithTag("stats_edit_button").assertTextEquals("Edit")
    val copy = bounds("stats_copy_button")
    val edit = bounds("stats_edit_button")
    assertEquals(copy.top, edit.top)
    assertEquals(copy.width.value, edit.width.value, 1f)
    assertTrue(copy.height >= 48.dp && edit.height >= 48.dp)
    composeRule.assertActionableNodesLabeled()
  }

  private fun assertHeaderActionsStacked() {
    scrollTo("stats_actions_stacked")
    composeRule.onNodeWithTag("stats_actions_row").assertDoesNotExist()
    assertTrue(bounds("stats_copy_button").bottom <= bounds("stats_edit_button").top)
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun largeFontScale_stacksTheHeaderActions() {
    RuntimeEnvironment.setFontScale(HEADER_STACK_FONT_SCALE)
    setStats()
    assertHeaderActionsStacked()
  }

  @Test
  fun narrowWidth_stacksTheHeaderActions() {
    setStats(width = 240.dp)
    assertHeaderActionsStacked()
  }
}
