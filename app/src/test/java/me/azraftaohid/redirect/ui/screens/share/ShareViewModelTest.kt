package me.azraftaohid.redirect.ui.screens.share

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.IOException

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
}
