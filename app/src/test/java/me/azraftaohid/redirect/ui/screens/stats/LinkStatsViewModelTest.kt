package me.azraftaohid.redirect.ui.screens.stats

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

class LinkStatsViewModelTest {
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
  private val statsPath = "/api/v1/links/id-1/stats"

  /** Periods (days) for which the stats endpoint fails with a 503. */
  @Volatile private var failingDays: Set<Int> = emptySet()

  private fun statsReply(rec: Recorded): Reply {
    val days = rec.request.url.queryParameter("days")!!.toInt()
    if (days in failingDays) return FakeHttp.error(503, message = "Stats unavailable")
    return Reply(
      200,
      """{"link":{"id":"id-1","slug":"abc","targetUrl":"https://example.com",""" +
        """"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"},""" +
        """"range":{"days":$days,"from":"2026-01-01","to":"2026-01-03"},""" +
        """"daily":[{"day":"2026-01-02","clicks":$days}]}""",
    )
  }

  private fun viewModel(): LinkStatsViewModel {
    http.handler = { rec -> if (rec.path == statsPath) statsReply(rec) else FakeHttp.principal() }
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return LinkStatsViewModel("id-1", repo)
  }

  private fun LinkStatsViewModel.settle() = awaitCondition("stats did not settle") {
    main.dispatcher.scheduler.advanceUntilIdle()
    !uiState.value.isLoading
  }

  @Test
  fun periodSwitches_cancelThePreviousLoad_andTheLastOneWins() {
    val vm = viewModel()
    vm.selectPeriod(7)
    vm.selectPeriod(90)
    vm.settle()

    assertEquals(
      "each load cancels the one before it",
      listOf("90"),
      http.calls(statsPath).map {
        it.request.url.queryParameter("days")
      },
    )
    assertEquals(90, vm.uiState.value.selectedDays)
    assertEquals(90, vm.uiState.value.stats?.range?.days)
    assertEquals(90, vm.uiState.value.periodClicks)
  }

  @Test
  fun failedPeriodSwitch_keepsTheStaleData_showsTheError_andRevertsThePeriod() {
    val vm = viewModel()
    vm.settle()
    assertEquals(30, vm.uiState.value.stats?.range?.days)

    failingDays = setOf(7)
    vm.selectPeriod(7)
    assertEquals(7, vm.uiState.value.selectedDays)
    vm.settle()

    val state = vm.uiState.value
    assertEquals("Stats unavailable", state.error)
    assertNotNull("the data on screen stays", state.stats)
    assertEquals(30, state.stats?.range?.days)
    assertEquals("the selector reverts to the period on screen", 30, state.selectedDays)
  }
}
