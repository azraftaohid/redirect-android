package me.azraftaohid.redirect.ui.screens.dashboard

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class DashboardScreenUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private val slugs = listOf("alpha", "beta")

  private val http = FakeHttp { rec ->
    if (rec.path == FakeHttp.LINKS) {
      Reply(
        200,
        """{"data":[${slugs.joinToString(",") { sampleLinkJson(it, tags = listOf("docs", "launch")) }}],""" +
          """"pagination":{"total":${slugs.size},"limit":20,"offset":0,"hasMore":false}}""",
      )
    } else {
      FakeHttp.principal()
    }
  }

  private fun setDashboard(): DashboardViewModel {
    val config = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    val vm = DashboardViewModel(repo)
    composeRule.setContent {
      RedirectTheme {
        DashboardScreen(
          viewModel = vm,
          serverBaseUrl = "https://go.example.com",
          snackbarHostState = SnackbarHostState(),
          onNavigateToStats = {},
        )
      }
    }
    composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag("link_card_alpha").fetchSemanticsNodes().isNotEmpty() }
    return vm
  }

  @Test
  fun everyActionableNodeIsLabeled() {
    setDashboard()
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithTag("dashboard_links_list").performScrollToNode(hasTestTag("link_card_beta"))
    composeRule.waitForIdle()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun tagChip_filtersByTag_andTheActiveFilterIsLabeled() {
    setDashboard()
    composeRule.onNodeWithTag("tag_chip_alpha_launch").performScrollTo().performClick()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("active_tag_filter_chip").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("active_tag_filter_chip").assertIsDisplayed()
    composeRule.assertActionableNodesLabeled()
  }
}
