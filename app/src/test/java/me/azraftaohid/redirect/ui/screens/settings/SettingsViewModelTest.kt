package me.azraftaohid.redirect.ui.screens.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeDocumentStore
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SettingsViewModelTest {
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val docs = FakeDocumentStore()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)

  private val scheduler get() = main.dispatcher.scheduler

  private val tokensReply = Reply(
    200,
    """{"data":[{"id":"initial","name":"Initial","createdAt":"2026-01-01T00:00:00.000Z","preview":"rdir_…abcd"}]}""",
  )

  private val exportReply = Reply(
    200,
    """{"version":1,"exportedAt":"2026-01-01T00:00:00.000Z","count":2,"links":[""" +
      """{"slug":"a","targetUrl":"https://example.com/a"},{"slug":"b","targetUrl":"https://example.com/b"}],""" +
      """"pagination":{"limit":500,"hasMore":false}}""",
  )

  /** Bootstraps while the server is unreachable: authenticated, but with no principal (§5.1). */
  private fun offlineLaunch(): RedirectRepository {
    http.handler = { throw IOException("offline") }
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    assertTrue(repo.session.value.isAuthenticated)
    assertNull(repo.session.value.principal)
    return repo
  }

  private fun settle(condition: () -> Boolean) = awaitCondition {
    scheduler.advanceUntilIdle()
    condition()
  }

  @Test
  fun tokenList_loadsWhenThePrincipalKindChanges() {
    val repo = offlineLaunch()
    val vm = SettingsViewModel(repo, docs)
    scheduler.advanceUntilIdle()
    assertTrue(http.calls("/api/v1/tokens").isEmpty())
    assertFalse(vm.uiState.value.isLoadingTokens)

    http.handler = { rec -> if (rec.path == "/api/v1/tokens") tokensReply else FakeHttp.principal(kind = "initial") }
    runBlocking { repo.refreshPrincipal() }
    settle { vm.uiState.value.tokens.isNotEmpty() }

    assertEquals(listOf("initial"), vm.uiState.value.tokens.map { it.id })
    assertEquals(1, http.calls("/api/v1/tokens").size)
  }

  @Test
  fun reverify_verifiesAnUnknownPrincipal() {
    val repo = offlineLaunch()
    val vm = SettingsViewModel(repo, docs)
    http.handler = { rec -> if (rec.path == "/api/v1/tokens") tokensReply else FakeHttp.principal(kind = "initial") }

    vm.reverify()
    settle { repo.session.value.principal != null && !vm.uiState.value.isReverifying }

    assertEquals("initial", repo.session.value.principal?.kind)
    assertNull(repo.session.value.connectivityError)
  }

  @Test
  fun export_writesTheJsonThroughTheDocumentStore_inTheViewModelScope() {
    val repo = offlineLaunch()
    http.handler = { rec -> if (rec.path == FakeHttp.EXPORT) exportReply else FakeHttp.principal() }
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo("content://out/links.json")
    settle { !vm.uiState.value.isExporting && docs.written.isNotEmpty() }

    val written = Json.parseToJsonElement(docs.written.getValue("content://out/links.json")).jsonObject
    assertEquals(2, written["count"]!!.jsonPrimitive.int)
    assertEquals("Exported 2 links.", vm.uiState.value.exportStatusMessage)
    val event = runBlocking { withTimeout(5_000) { vm.events.first() } }
    assertEquals(SettingsEvent.ShowMessage("Links exported to JSON"), event)
  }

  @Test
  fun export_writeFailure_isReportedAndNothingIsWritten() {
    val repo = offlineLaunch()
    http.handler = { rec -> if (rec.path == FakeHttp.EXPORT) exportReply else FakeHttp.principal() }
    docs.writeFailure = IOException("Disk full")
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo("content://out/links.json")
    settle { !vm.uiState.value.isExporting && vm.uiState.value.exportStatusMessage != "Fetching links…" }

    assertEquals("Disk full", vm.uiState.value.exportStatusMessage)
    assertTrue(docs.written.isEmpty())
  }

  @Test
  fun export_cancelledByClearingTheViewModel_leavesNoStatusMessage() {
    val repo = offlineLaunch()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    http.handler = { rec ->
      if (rec.path == FakeHttp.EXPORT) {
        entered.countDown()
        release.await(5, TimeUnit.SECONDS)
        exportReply
      } else {
        FakeHttp.principal()
      }
    }
    val store = ViewModelStore()
    val vm = ViewModelProvider.create(store, viewModelFactory { initializer { SettingsViewModel(repo, docs) } })
      .get(SettingsViewModel::class)

    vm.exportTo("content://out/links.json")
    scheduler.runCurrent()
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    assertNotNull(vm.uiState.value.exportStatusMessage)
    store.clear()
    release.countDown()
    settle { !vm.uiState.value.isExporting }

    assertNull("cancellation is not an export failure", vm.uiState.value.exportStatusMessage)
    assertTrue(docs.written.isEmpty())
  }
}
