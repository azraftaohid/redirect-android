package me.azraftaohid.redirect.ui.screens.share

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.util.SharedPayload
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import me.azraftaohid.redirect.testing.sampleLinkJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class ShareViewModelTest {
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)

  private val createdLink =
    """{"id":"id-1","slug":"abc","targetUrl":"https://example.com/page",""" +
      """"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}"""

  private fun viewModel(handler: (Recorded) -> Reply): ShareViewModel {
    http.handler = { FakeHttp.principal() }
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    http.handler = handler
    return ShareViewModel(repo)
  }

  private fun awaitUntil(condition: () -> Boolean) = awaitCondition {
    main.dispatcher.scheduler.advanceUntilIdle()
    condition()
  }

  @Test
  fun createdAndCopied_isBufferedUntilTheScreenCollects() {
    val vm = viewModel { rec ->
      if (rec.request.method == "POST") Reply(201, createdLink) else FakeHttp.emptyLinks
    }
    vm.applyIncomingShare(SharedPayload(url = "https://example.com/page", title = "Page"))
    awaitUntil { !vm.uiState.value.isCheckingDuplicate }

    vm.shorten()
    awaitUntil { vm.uiState.value.createdLink != null }

    val event = runBlocking { withTimeout(5_000) { vm.events.first() } }
    assertEquals(ShareEvent.CreatedAndCopied("https://go.example.com/abc"), event)
  }

  @Test
  fun failedDuplicateCheck_onlyHidesTheHint() {
    val vm = viewModel { throw IOException("offline") }

    vm.applyIncomingShare(SharedPayload(url = "https://example.com/page", title = ""))
    awaitUntil { http.calls(FakeHttp.LINKS).isNotEmpty() && !vm.uiState.value.isCheckingDuplicate }

    assertNull(vm.uiState.value.existingMatch)
    assertNull(vm.uiState.value.error)
    assertFalse(vm.uiState.value.isSubmitting)
  }

  private val matchPage =
    Reply(200, """{"data":[${sampleLinkJson("dup")}],"pagination":{"total":1,"limit":1,"offset":0,"hasMore":false}}""")

  private fun lookups() = http.calls(FakeHttp.LINKS).filter { it.request.method == "GET" }

  /** Runs every launched coroutine, then gives an HTTP call that might have started time to be recorded. */
  private fun settle() {
    main.dispatcher.scheduler.advanceUntilIdle()
    Thread.sleep(50)
    main.dispatcher.scheduler.advanceUntilIdle()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun typing_neverSendsADuplicateLookup() {
    val vm = viewModel { matchPage }
    listOf("e", "exam", "example.", "example.c", "example.com", "example.com/page").forEach {
      vm.onUrlChange(it)
      main.dispatcher.scheduler.advanceTimeBy(1_500)
    }
    settle()

    assertEquals(0, lookups().size)
    assertNull(vm.uiState.value.existingMatch)
  }

  @Test
  fun checkDuplicateIfNeeded_looksUpOncePerNormalizedUrl() {
    val vm = viewModel { matchPage }
    vm.onUrlChange("example.com/page")
    vm.checkDuplicateIfNeeded()
    awaitUntil { vm.uiState.value.existingMatch != null }

    assertEquals(1, lookups().size)
    assertEquals("https://example.com/page", lookups().single().request.url.queryParameter("targetUrl"))
    assertEquals("dup", vm.uiState.value.existingMatch?.slug)

    vm.onUrlChange("  example.com/page  ")
    vm.checkDuplicateIfNeeded()
    settle()

    assertEquals(1, lookups().size)
    assertEquals("dup", vm.uiState.value.existingMatch?.slug)
  }

  @Test
  fun checkDuplicateIfNeeded_skipsPartialHosts() {
    val vm = viewModel { matchPage }
    listOf("exam", "example.", "example.c").forEach {
      vm.onUrlChange(it)
      vm.checkDuplicateIfNeeded()
      settle()
    }

    assertEquals(0, lookups().size)
    assertFalse(vm.uiState.value.isCheckingDuplicate)
  }

  @Test
  fun editingToAnotherUrl_clearsTheMatchAndAllowsANewLookup() {
    val vm = viewModel { matchPage }
    vm.onUrlChange("https://example.com/a")
    vm.checkDuplicateIfNeeded()
    awaitUntil { vm.uiState.value.existingMatch != null }

    vm.onUrlChange("https://example.com/b")
    assertNull(vm.uiState.value.existingMatch)
    settle()
    assertEquals(1, lookups().size)

    vm.checkDuplicateIfNeeded()
    awaitUntil { vm.uiState.value.existingMatch != null }
    assertEquals(2, lookups().size)
    assertEquals("https://example.com/b", lookups().last().request.url.queryParameter("targetUrl"))
  }

  @Test
  fun incomingShare_checksCompleteHostsImmediatelyAndSkipsPartialOnes() {
    val vm = viewModel { matchPage }
    vm.applyIncomingShare(SharedPayload(url = "example.c", title = ""))
    settle()
    assertEquals(0, lookups().size)

    vm.applyIncomingShare(SharedPayload(url = "https://example.com/page", title = ""))
    awaitUntil { vm.uiState.value.existingMatch != null }
    assertEquals(1, lookups().size)
    assertNotNull(vm.uiState.value.existingMatch)
  }

  @Test
  fun failedLookup_canBeRetriedByALaterCheck() {
    val offline = AtomicBoolean(true)
    val vm = viewModel { if (offline.get()) throw IOException("offline") else matchPage }
    vm.onUrlChange("https://example.com/page")
    vm.checkDuplicateIfNeeded()
    awaitUntil { lookups().isNotEmpty() && !vm.uiState.value.isCheckingDuplicate }
    assertNull(vm.uiState.value.existingMatch)

    offline.set(false)
    vm.checkDuplicateIfNeeded()
    awaitUntil { vm.uiState.value.existingMatch != null }
    assertEquals(2, lookups().size)
  }
}
