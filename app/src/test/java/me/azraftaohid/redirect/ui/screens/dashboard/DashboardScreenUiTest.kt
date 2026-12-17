package me.azraftaohid.redirect.ui.screens.dashboard

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

  @Test
  fun paginationButtons_areDisabledWhileAPageLoads() {
    val total = 60
    val latch = CountDownLatch(1)
    http.handler = { rec ->
      if (rec.path == FakeHttp.LINKS) {
        val offset = rec.request.url.queryParameter("offset")!!.toInt()
        if (offset == 40) latch.await(5, TimeUnit.SECONDS)
        val page = if (offset == 0) slugs else listOf("p$offset")
        Reply(
          200,
          """{"data":[${page.joinToString(",") { sampleLinkJson(it) }}],""" +
            """"pagination":{"total":$total,"limit":20,"offset":$offset,"hasMore":${offset + 20 < total}}}""",
        )
      } else {
        FakeHttp.principal()
      }
    }
    try {
      setDashboard()
      val list = composeRule.onNodeWithTag("dashboard_links_list")
      list.performScrollToNode(hasTestTag("pagination_next_button"))
      composeRule.onNodeWithTag("pagination_next_button").assertIsEnabled().performClick()
      composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag("link_card_p20").fetchSemanticsNodes().isNotEmpty() }

      list.performScrollToNode(hasTestTag("pagination_next_button"))
      composeRule.onNodeWithTag("pagination_prev_button").assertIsEnabled()
      composeRule.onNodeWithTag("pagination_next_button").performClick()
      composeRule.waitUntil(5_000) {
        http.calls(FakeHttp.LINKS).any { it.request.url.queryParameter("offset") == "40" }
      }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("pagination_prev_button").assertIsNotEnabled()
      composeRule.onNodeWithTag("pagination_next_button").assertIsNotEnabled()
      composeRule.assertActionableNodesLabeled()

      latch.countDown()
      composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag("link_card_p40").fetchSemanticsNodes().isNotEmpty() }
      list.performScrollToNode(hasTestTag("pagination_prev_button"))
      composeRule.onNodeWithTag("pagination_prev_button").assertIsEnabled()
    } finally {
      latch.countDown()
    }
  }
}
