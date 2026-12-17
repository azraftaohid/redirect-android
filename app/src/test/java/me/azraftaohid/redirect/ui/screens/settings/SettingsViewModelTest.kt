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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.importer.DynamicImporter
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.TokenInfo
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
import java.util.concurrent.atomic.AtomicInteger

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
      """"pagination":{"limit":1000,"hasMore":false}}""",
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
    http.handler = { rec -> if (rec.path == "/api/v1/tokens") tokensReply else FakeHttp.principal(kind = "initial") }

    // Nothing is fetched until Settings is shown (E1), even once the principal can manage tokens.
    runBlocking { repo.refreshPrincipal() }
    scheduler.advanceUntilIdle()
    assertEquals("initial", repo.session.value.principal?.kind)
    assertTrue(http.calls("/api/v1/tokens").isEmpty())
    assertFalse(vm.uiState.value.isLoadingTokens)

    vm.onScreenEntered()
    settle { vm.uiState.value.tokens.isNotEmpty() }
    assertEquals(listOf("initial"), vm.uiState.value.tokens.map { it.id })
    assertEquals(1, http.calls("/api/v1/tokens").size)

    // Idempotent: entering again neither restarts the collector nor refetches.
    vm.onScreenEntered()
    scheduler.advanceUntilIdle()
    assertEquals(1, http.calls("/api/v1/tokens").size)
  }

  @Test
  fun tokenList_entersOfflineThenLoadsWhenThePrincipalBecomesKnown() {
    val repo = offlineLaunch()
    val vm = SettingsViewModel(repo, docs)
    vm.onScreenEntered()
    scheduler.advanceUntilIdle()
    assertTrue(http.calls("/api/v1/tokens").isEmpty())

    http.handler = { rec -> if (rec.path == "/api/v1/tokens") tokensReply else FakeHttp.principal(kind = "initial") }
    runBlocking { repo.refreshPrincipal() }
    settle { vm.uiState.value.tokens.isNotEmpty() }

    assertEquals(listOf("initial"), vm.uiState.value.tokens.map { it.id })
    assertEquals(1, http.calls("/api/v1/tokens").size)
  }

  @Test
  fun confirmRevoke_ofTheActiveToken_signsOut() {
    val repo = offlineLaunch()
    http.handler = { rec ->
      when {
        rec.path == "/api/v1/tokens/tok-a" -> Reply(200, """{"deleted":true,"id":"tok-a"}""")
        rec.path == "/api/v1/tokens" -> tokensReply
        else -> FakeHttp.principal(kind = "initial", id = "tok-a")
      }
    }
    runBlocking { repo.refreshPrincipal() }
    val epochBefore = repo.session.value.epoch
    val vm = SettingsViewModel(repo, docs)

    vm.requestRevoke(token(id = "tok-a"))
    vm.confirmRevoke()
    settle { !repo.session.value.isAuthenticated }

    assertEquals("DELETE", http.calls("/api/v1/tokens/tok-a").single().request.method)
    assertTrue(repo.session.value.config.apiToken.isEmpty())
    assertEquals("https://go.example.com", repo.session.value.config.baseUrl)
    assertEquals(epochBefore + 1, repo.session.value.epoch)
  }

  @Test
  fun confirmRevoke_ofAnotherToken_keepsTheSessionAndRefreshes() {
    val repo = offlineLaunch()
    http.handler = { rec ->
      when {
        rec.path == "/api/v1/tokens/tok-b" -> Reply(200, """{"deleted":true,"id":"tok-b"}""")
        rec.path == "/api/v1/tokens" -> tokensReply
        else -> FakeHttp.principal(kind = "initial", id = "tok-a")
      }
    }
    runBlocking { repo.refreshPrincipal() }
    val vm = SettingsViewModel(repo, docs)

    vm.requestRevoke(token(id = "tok-b"))
    vm.confirmRevoke()
    vm.confirmRevoke() // in flight: ignored
    settle { !vm.uiState.value.isRevoking && http.calls("/api/v1/tokens").isNotEmpty() }

    assertEquals(1, http.calls("/api/v1/tokens/tok-b").size)
    assertTrue(repo.session.value.isAuthenticated)
    assertNull(vm.uiState.value.revokeTarget)
  }

  private fun token(id: String) =
    TokenInfo(id = id, name = id, createdAt = "2026-01-01T00:00:00.000Z", preview = "rdir_…$id")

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

  private fun tokenGets() = http.calls("/api/v1/tokens").filter { it.request.method == "GET" }

  /** Known `initial` principal; the first token-list GET blocks until [release], later ones answer at once. */
  private fun blockingTokensServer(entered: CountDownLatch, release: CountDownLatch): RedirectRepository {
    val repo = offlineLaunch()
    val gets = AtomicInteger()
    http.handler = { rec ->
      when {
        rec.path == "/api/v1/tokens" && rec.request.method == "POST" -> Reply(
          200,
          """{"id":"tok-new","name":"CI","createdAt":"2026-01-01T00:00:00.000Z","preview":"rdir_…new",""" +
            """"token":"rdir_secret"}""",
        )

        rec.path == "/api/v1/tokens" -> {
          if (gets.incrementAndGet() == 1) {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
          }
          tokensReply
        }

        rec.path == "/api/v1/tokens/tok-b" -> Reply(200, """{"deleted":true,"id":"tok-b"}""")

        else -> FakeHttp.principal(kind = "initial", id = "tok-a")
      }
    }
    runBlocking { repo.refreshPrincipal() }
    return repo
  }

  @Test
  fun refreshTokens_manualTapsWhileLoading_areIgnored() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val repo = blockingTokensServer(entered, release)
    val vm = SettingsViewModel(repo, docs)

    vm.refreshTokens()
    assertTrue("loading is set before the request starts", vm.uiState.value.isLoadingTokens)
    vm.refreshTokens()
    scheduler.advanceUntilIdle()
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    vm.refreshTokens()
    vm.refreshTokens()
    release.countDown()
    settle { !vm.uiState.value.isLoadingTokens && vm.uiState.value.tokens.isNotEmpty() }
    assertEquals(1, tokenGets().size)

    // Once the load has finished, a tap refreshes again.
    vm.refreshTokens()
    settle { !vm.uiState.value.isLoadingTokens && tokenGets().size == 2 }
    assertEquals(2, tokenGets().size)
  }

  @Test
  fun createToken_refreshesEvenWhileAManualLoadIsRunning() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val repo = blockingTokensServer(entered, release)
    val vm = SettingsViewModel(repo, docs)
    try {
      vm.refreshTokens()
      scheduler.advanceUntilIdle()
      assertTrue(entered.await(5, TimeUnit.SECONDS))

      vm.createToken("CI", null)
      settle { vm.uiState.value.revealedToken != null && tokenGets().size == 2 }
      settle { !vm.uiState.value.isLoadingTokens }
      assertEquals("the post-mutation refresh is not dropped", 2, tokenGets().size)
      assertEquals(listOf("initial"), vm.uiState.value.tokens.map { it.id })
    } finally {
      release.countDown()
    }
  }

  @Test
  fun confirmRevoke_refreshesEvenWhileAManualLoadIsRunning() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val repo = blockingTokensServer(entered, release)
    val vm = SettingsViewModel(repo, docs)
    try {
      vm.refreshTokens()
      scheduler.advanceUntilIdle()
      assertTrue(entered.await(5, TimeUnit.SECONDS))

      vm.requestRevoke(token(id = "tok-b"))
      vm.confirmRevoke()
      settle { !vm.uiState.value.isRevoking && tokenGets().size == 2 }
      settle { !vm.uiState.value.isLoadingTokens }
      assertEquals(1, http.calls("/api/v1/tokens/tok-b").size)
      assertEquals("the post-mutation refresh is not dropped", 2, tokenGets().size)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun signOut_doubleTap_endsTheSessionOnce() {
    val repo = offlineLaunch()
    http.handler = { FakeHttp.principal(kind = "initial") }
    runBlocking { repo.refreshPrincipal() }
    val epochBefore = repo.session.value.epoch
    val vm = SettingsViewModel(repo, docs)

    vm.signOut()
    assertTrue("signing out is set before the work starts", vm.uiState.value.isSigningOut)
    vm.signOut()
    settle { !repo.session.value.isAuthenticated }
    scheduler.advanceUntilIdle()

    assertEquals("one epoch step, not two", epochBefore + 1, repo.session.value.epoch)
  }

  @Test
  fun reverify_doubleTap_verifiesOnce() {
    val repo = offlineLaunch()
    val vm = SettingsViewModel(repo, docs)
    http.handler = { FakeHttp.principal(kind = "env", id = "env") }
    val verifiesBefore = http.calls(FakeHttp.VERIFY).size

    vm.reverify()
    assertTrue("reverifying is set before the work starts", vm.uiState.value.isReverifying)
    vm.reverify()
    settle { repo.session.value.principal != null && !vm.uiState.value.isReverifying }

    assertEquals(verifiesBefore + 1, http.calls(FakeHttp.VERIFY).size)
  }

  /** The pre-check reports [total] links; then export pages come from [pages], by request number. */
  private fun exportServer(total: Int = 2, pages: (Int) -> Reply = { exportReply }) {
    val exportCalls = AtomicInteger()
    http.handler = { rec ->
      when (rec.path) {
        FakeHttp.LINKS -> FakeHttp.linksTotal(total)
        FakeHttp.EXPORT -> pages(exportCalls.getAndIncrement())
        else -> FakeHttp.principal()
      }
    }
  }

  @Test
  fun export_streamsEveryPageThroughAStagedWriter_andCommitsOnce() {
    val repo = offlineLaunch()
    exportServer(total = 3) { page -> if (page == 0) firstOfTwoPages else lastPage }
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { !vm.uiState.value.isExporting && docs.written.isNotEmpty() }

    val written = docs.written.getValue(OUT)
    val root = Json.parseToJsonElement(written).jsonObject
    assertEquals(3, root["count"]!!.jsonPrimitive.int)
    assertEquals("2026-01-01T00:00:00.000Z", root["exportedAt"]!!.jsonPrimitive.content)
    assertEquals(
      listOf("a", "b", "c"),
      root["links"]!!.jsonArray.map { it.jsonObject["slug"]!!.jsonPrimitive.content },
    )
    assertNotNull("the export reads back as a v1 file", DynamicImporter.parseNativeV1FastPath(root))
    assertEquals("Exported 3 links.", vm.uiState.value.exportStatusMessage)
    assertTrue(docs.deleted.isEmpty())
    assertEquals("1", http.calls(FakeHttp.LINKS).single().request.url.queryParameter("limit"))
    assertEquals(listOf("1000", "1000"), http.calls(FakeHttp.EXPORT).map { it.request.url.queryParameter("limit") })
    val event = runBlocking { withTimeout(5_000) { vm.events.first() } }
    assertEquals(SettingsEvent.ShowMessage("Links exported to JSON"), event)
  }

  @Test
  fun export_reportsProgressAgainstThePreCheckedTotal() {
    val repo = offlineLaunch()
    val secondPage = CountDownLatch(1)
    exportServer(total = 3) { page ->
      if (page == 0) {
        firstOfTwoPages
      } else {
        secondPage.await(5, TimeUnit.SECONDS)
        lastPage
      }
    }
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { vm.uiState.value.exportStatusMessage == "Fetched 2 of 3 links…" }
    secondPage.countDown()
    settle { !vm.uiState.value.isExporting }

    assertEquals("Exported 3 links.", vm.uiState.value.exportStatusMessage)
  }

  @Test
  fun export_failureOnALaterPage_abortsAndDeletesTheDocument() {
    val repo = offlineLaunch()
    exportServer(total = 3) { page ->
      if (page == 0) firstOfTwoPages else FakeHttp.error(429, "rate_limited", "Too many requests")
    }
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { !vm.uiState.value.isExporting && docs.deleted.isNotEmpty() }

    assertEquals("Too many requests", vm.uiState.value.exportStatusMessage)
    assertTrue(docs.written.isEmpty())
    assertEquals(listOf(OUT), docs.deleted)
  }

  @Test
  fun export_overTheCap_failsAfterThePreCheck_andDeletesTheDocument() {
    val repo = offlineLaunch()
    exportServer(total = RedirectRepository.MAX_EXPORT_LINKS + 1)
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { !vm.uiState.value.isExporting && docs.deleted.isNotEmpty() }

    assertEquals(RedirectRepository.EXPORT_TOO_LARGE_MESSAGE, vm.uiState.value.exportStatusMessage)
    assertTrue(http.calls(FakeHttp.EXPORT).isEmpty())
    assertTrue(docs.written.isEmpty())
    assertEquals(listOf(OUT), docs.deleted)
  }

  @Test
  fun export_writeFailure_isReportedAndNothingIsWritten() {
    val repo = offlineLaunch()
    exportServer()
    docs.writeFailure = IOException("Disk full")
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { !vm.uiState.value.isExporting && vm.uiState.value.exportStatusMessage == "Disk full" }

    assertTrue(docs.written.isEmpty())
    assertEquals(listOf(OUT), docs.deleted)
  }

  @Test
  fun export_openFailure_deletesTheDocumentWithoutFetching() {
    val repo = offlineLaunch()
    exportServer()
    docs.openFailure = IOException("No space left")
    val vm = SettingsViewModel(repo, docs)

    vm.exportTo(OUT)
    settle { !vm.uiState.value.isExporting && vm.uiState.value.exportStatusMessage == "No space left" }

    assertTrue(http.calls(FakeHttp.LINKS).isEmpty())
    assertTrue(docs.written.isEmpty())
    assertEquals(listOf(OUT), docs.deleted)
  }

  @Test
  fun export_cancelledByClearingTheViewModel_deletesTheDocument_andLeavesNoStatusMessage() {
    val repo = offlineLaunch()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    exportServer { page ->
      if (page == 0) {
        entered.countDown()
        release.await(5, TimeUnit.SECONDS)
      }
      exportReply
    }
    val store = ViewModelStore()
    val vm = ViewModelProvider.create(store, viewModelFactory { initializer { SettingsViewModel(repo, docs) } })
      .get(SettingsViewModel::class)

    vm.exportTo(OUT)
    // The pre-check resumes on the test Main dispatcher, so keep advancing it until the first page is in flight.
    settle { entered.count == 0L }
    assertNotNull(vm.uiState.value.exportStatusMessage)
    store.clear()
    release.countDown()
    settle { !vm.uiState.value.isExporting && docs.deleted.isNotEmpty() }

    assertNull("cancellation is not an export failure", vm.uiState.value.exportStatusMessage)
    assertTrue(docs.written.isEmpty())
    assertEquals(listOf(OUT), docs.deleted)
  }

  private companion object {
    const val OUT = "content://out/links.json"

    val firstOfTwoPages = Reply(
      200,
      """{"version":1,"exportedAt":"2026-01-01T00:00:00.000Z","count":2,"links":[""" +
        """{"slug":"a","targetUrl":"https://example.com/a"},{"slug":"b","targetUrl":"https://example.com/b"}],""" +
        """"pagination":{"limit":1000,"nextCursor":"c1","hasMore":true}}""",
    )

    val lastPage = Reply(
      200,
      """{"version":1,"exportedAt":"2026-01-01T00:00:09.000Z","count":1,"links":[""" +
        """{"slug":"c","targetUrl":"https://example.com/c"}],"pagination":{"limit":1000,"hasMore":false}}""",
    )
  }
}
