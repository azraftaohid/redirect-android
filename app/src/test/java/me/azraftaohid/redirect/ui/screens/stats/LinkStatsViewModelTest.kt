package me.azraftaohid.redirect.ui.screens.stats

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LinkStatsViewModelTest {
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)
  private val statsPath = "/api/v1/links/id-1/stats"
  private val linkPath = "/api/v1/links/id-1"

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
    http.handler = { rec ->
      when (rec.path) {
        statsPath -> statsReply(rec)

        linkPath -> Reply(
          200,
          """{"id":"id-1","slug":"abc","targetUrl":"https://example.com/new",""" +
            """"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-02T00:00:00.000Z"}""",
        )

        else -> FakeHttp.principal()
      }
    }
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

  @Test
  fun refresh_whileLoading_isIgnored() {
    val vm = viewModel()
    assertTrue(vm.uiState.value.isLoading)
    vm.refresh()
    vm.refresh()
    vm.settle()
    assertEquals("only the initial load", 1, http.calls(statsPath).size)

    vm.refresh()
    vm.refresh()
    vm.settle()
    assertEquals("one more load once idle", 2, http.calls(statsPath).size)
  }

  @Test
  fun selectPeriod_samePeriodWhileLoading_isIgnored() {
    val vm = viewModel()
    vm.selectPeriod(30)
    vm.settle()
    assertEquals(listOf("30"), http.calls(statsPath).map { it.request.url.queryParameter("days") })

    vm.selectPeriod(7)
    vm.selectPeriod(7)
    vm.settle()
    assertEquals(listOf("30", "7"), http.calls(statsPath).map { it.request.url.queryParameter("days") })
    assertEquals(7, vm.uiState.value.stats?.range?.days)
  }

  @Test
  fun saveEdit_doubleSubmit_sendsOnePatch() {
    val vm = viewModel()
    vm.settle()
    vm.openEdit()
    val patch = LinkPatch(targetUrl = "https://example.com/new", hasTargetUrl = true)

    vm.saveEdit("id-1", patch)
    assertTrue("submitting is set before the request starts", vm.uiState.value.isEditSubmitting)
    vm.saveEdit("id-1", patch)
    awaitCondition("edit did not finish") {
      main.dispatcher.scheduler.advanceUntilIdle()
      !vm.uiState.value.isEditSubmitting
    }

    assertEquals(1, http.calls(linkPath).count { it.request.method == "PATCH" })
    assertFalse(vm.uiState.value.isEditOpen)
    assertEquals("https://example.com/new", vm.uiState.value.stats?.link?.targetUrl)
  }
}
