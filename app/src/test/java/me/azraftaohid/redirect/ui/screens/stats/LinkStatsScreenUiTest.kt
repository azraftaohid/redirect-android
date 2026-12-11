package me.azraftaohid.redirect.ui.screens.stats

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.sampleLinkJson
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkStatsScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private val http = FakeHttp { rec ->
    if (rec.path == "/api/v1/links/id-abc/stats") {
      Reply(
        200,
        """{"link":${sampleLinkJson("abc")},"range":{"days":7,"from":"2026-01-01","to":"2026-01-03"},""" +
          """"daily":[{"day":"2026-01-01","clicks":2},{"day":"2026-01-02","clicks":5},""" +
          """{"day":"2026-01-03","clicks":1}],""" +
          """"dimensions":{"country":[{"value":"US","clicks":6}],"referrer":[{"value":"(direct)","clicks":8}]}}""",
      )
    } else {
      FakeHttp.principal()
    }
  }

  private fun setStats() {
    val config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    val vm = LinkStatsViewModel("id-abc", repo)
    composeRule.setContent {
      RedirectTheme {
        LinkStatsScreen(
          viewModel = vm,
          serverBaseUrl = "https://go.example.com",
          snackbarHostState = SnackbarHostState(),
          onBack = {},
        )
      }
    }
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("stats_header_slug").fetchSemanticsNodes().isNotEmpty()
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
}
