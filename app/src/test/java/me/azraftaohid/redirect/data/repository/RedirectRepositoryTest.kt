package me.azraftaohid.redirect.data.repository

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.storage.CredentialStore
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.ImportSummary
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.FakeHttp.Companion.EXPORT
import me.azraftaohid.redirect.testing.FakeHttp.Companion.IMPORT
import me.azraftaohid.redirect.testing.FakeHttp.Companion.LINKS
import me.azraftaohid.redirect.testing.FakeHttp.Companion.VERIFY
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RedirectRepositoryTest {
  private val stale = ServerConfig(
    baseUrl = "https://go.example.com",
    apiToken = "tok-1",
    tokenSetAtMillis = 1L, // far outside the KV grace window
    cfAccessClientId = "cf-id",
    cfAccessClientSecret = "cf-secret",
  )
  private val fresh = stale.copy(tokenSetAtMillis = System.currentTimeMillis())

  private val http = FakeHttp()

  private fun repository(store: FakeCredentialStore) = RedirectRepository(store, http.apiClient())

  private fun bootstrapWith(
    config: ServerConfig,
    reply: (String) -> Reply,
  ): Pair<RedirectRepository, FakeCredentialStore> {
    val store = FakeCredentialStore(config)
    http.handler = { reply(it.path) }
    val repo = repository(store)
    runBlocking { repo.ensureBootstrapped() }
    return repo to store
  }

  private fun assertNoSessionSecrets(state: SessionState) {
    assertFalse(state.isAuthenticated)
    assertEquals("", state.config.apiToken)
    assertNull(state.principal)
    assertFalse(state.accessExpired)
    assertNull(state.kvPropagationWarning)
    assertNull(state.connectivityError)
  }

  private suspend fun RedirectRepository.listLinksFailure(): RedirectApiException? = try {
    listLinks()
    null
  } catch (e: RedirectApiException) {
    e
  }

  // --- bootstrap (§5.1) ---

  @Test
  fun bootstrap_200_authenticates() {
    val (repo, store) = bootstrapWith(stale) { FakeHttp.principal() }
    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertFalse(s.isBootstrapping)
    assertEquals("initial", s.principal?.kind)
    assertEquals(1, s.epoch)
    assertEquals(stale, store.stored)
  }

  @Test
  fun bootstrap_401InsideGrace_authenticatesWithKvWarning() {
    val (repo, store) = bootstrapWith(fresh) { FakeHttp.error(401) }
    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertNotNull(s.kvPropagationWarning)
    assertEquals(fresh, store.stored)
  }

  // --- KV grace window bounds (D27): elapsed must be in 0 until 60_000 ms ---

  private val clockNow = 1_700_000_000_000L

  /** Bootstraps a token set [elapsed] ms before a fixed clock (negative: the clock was set back), answering 401. */
  private fun bootstrap401(elapsed: Long): SessionState {
    http.handler = { FakeHttp.error(401) }
    val repo = RedirectRepository(
      FakeCredentialStore(stale.copy(tokenSetAtMillis = clockNow - elapsed)),
      http.apiClient(),
      nowMillis = { clockNow },
    )
    runBlocking { repo.ensureBootstrapped() }
    return repo.session.value
  }

  /** Signs in with a token set [elapsed] ms ago (fixed clock), then gets a 401 on an authenticated request. */
  private fun request401(elapsed: Long): SessionState {
    http.handler = { FakeHttp.principal() }
    val repo = RedirectRepository(
      FakeCredentialStore(stale.copy(tokenSetAtMillis = clockNow - elapsed)),
      http.apiClient(),
      nowMillis = { clockNow },
    )
    runBlocking { repo.ensureBootstrapped() }
    assertTrue(repo.session.value.isAuthenticated)
    http.handler = { FakeHttp.error(401) }
    assertEquals(401, runBlocking { repo.listLinksFailure() }?.status)
    return repo.session.value
  }

  private fun assertInsideGrace(state: SessionState, elapsed: Long) {
    assertTrue("elapsed $elapsed keeps the session", state.isAuthenticated)
    assertNotNull("elapsed $elapsed warns about KV propagation", state.kvPropagationWarning)
  }

  private fun assertSessionEnded(state: SessionState, elapsed: Long) {
    assertFalse("elapsed $elapsed ends the session", state.isAuthenticated)
    assertNull(state.kvPropagationWarning)
    assertEquals(RedirectRepository.SESSION_EXPIRED_MESSAGE, state.authError)
  }

  @Test
  fun graceWindow_bootstrap401_isBoundedOnBothSides() {
    listOf(0L, 59_999L).forEach { assertInsideGrace(bootstrap401(it), it) }
    listOf(-1L, 60_000L, -3_600_000L).forEach { assertSessionEnded(bootstrap401(it), it) }
  }

  @Test
  fun graceWindow_authenticated401_isBoundedOnBothSides() {
    listOf(0L, 59_999L).forEach { assertInsideGrace(request401(it), it) }
    listOf(-1L, 60_000L, -3_600_000L).forEach { assertSessionEnded(request401(it), it) }
  }

  @Test
  fun graceWindow_clockSetBackAfterSignIn_doesNotKeepARevokedSessionOpen() {
    var now = clockNow
    http.handler = { FakeHttp.principal() }
    val repo = RedirectRepository(FakeCredentialStore(), http.apiClient(), nowMillis = { now })
    assertTrue(runBlocking { repo.connect(stale.baseUrl, "tok-2", "", "") }.isSuccess)
    assertEquals("the token timestamp comes from the same clock", clockNow, repo.session.value.config.tokenSetAtMillis)

    now -= 3_600_000L // the device clock moves back an hour
    http.handler = { FakeHttp.error(401) }
    runBlocking { repo.listLinksFailure() }

    assertSessionEnded(repo.session.value, elapsed = -3_600_000L)
  }

  @Test
  fun bootstrap_401OutsideGrace_endsSessionKeepingZeroTrust() {
    val (repo, store) = bootstrapWith(stale) { FakeHttp.error(401) }
    val s = repo.session.value
    assertNoSessionSecrets(s)
    assertEquals(RedirectRepository.SESSION_EXPIRED_MESSAGE, s.authError)
    assertEquals(1, s.epoch)
    assertEquals(stale.copy(apiToken = "", tokenSetAtMillis = 0L), store.stored)
  }

  @Test
  fun bootstrap_accessRedirect_authenticatesWithAccessExpired() {
    val (repo, store) = bootstrapWith(stale) {
      Reply(302, "", "text/html", mapOf("Location" to "https://team.cloudflareaccess.com/login"))
    }
    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertTrue(s.accessExpired)
    assertEquals(stale, store.stored)
  }

  @Test
  fun bootstrap_429And503_keepCredentialsAndReportConnectivity() {
    listOf(429, 503).forEach { code ->
      val (repo, store) = bootstrapWith(stale) { FakeHttp.error(code, message = "Server says $code") }
      val s = repo.session.value
      assertTrue("$code", s.isAuthenticated)
      assertNull("$code", s.principal)
      assertEquals("Server says $code", s.connectivityError)
      assertEquals("$code must not clear credentials", stale, store.stored)
      assertEquals(stale, s.config)
    }
  }

  @Test
  fun bootstrap_ioException_keepsCredentialsAndReportsConnectivity() {
    val (repo, store) = bootstrapWith(stale) { throw IOException("offline") }
    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertNull(s.principal)
    assertEquals("offline", s.connectivityError)
    assertEquals(stale, store.stored)
  }

  @Test
  fun bootstrap_noStoredToken_isSignedOutWithoutRequests() {
    val (repo, _) = bootstrapWith(ServerConfig(baseUrl = "https://go.example.com")) { FakeHttp.principal() }
    val s = repo.session.value
    assertFalse(s.isAuthenticated)
    assertFalse(s.isBootstrapping)
    assertEquals("https://go.example.com", s.config.baseUrl)
    assertNull(s.authError)
    assertTrue(http.recorded.isEmpty())
  }

  @Test
  fun bootstrap_unreadableCredentials_reportsReset() {
    val store = FakeCredentialStore(stale).apply { corruptOnNextLoad = true }
    val repo = repository(store)
    runBlocking { repo.ensureBootstrapped() }
    val s = repo.session.value
    assertFalse(s.isAuthenticated)
    assertEquals(RedirectRepository.CREDENTIALS_RESET_MESSAGE, s.authError)
    assertNull(store.stored)
    assertTrue(http.recorded.isEmpty())
  }

  @Test
  fun ensureBootstrapped_runsOncePerProcess() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    runBlocking { repo.ensureBootstrapped() }
    assertEquals(1, http.calls(VERIFY).size)
  }

  @Test
  fun constructor_doesNotTouchCredentials_andStoreRunsOffTheCallingThread() {
    val store = FakeCredentialStore(stale)
    http.handler = { FakeHttp.principal() }
    val repo = repository(store)
    assertTrue("constructor must not load credentials", store.accessThreads.isEmpty())
    runBlocking { repo.ensureBootstrapped() }
    runBlocking { repo.signOut() }
    val caller = Thread.currentThread().name
    assertTrue(store.accessThreads.isNotEmpty())
    assertTrue(store.accessThreads.toString(), store.accessThreads.none { it == caller })
  }

  @Test
  fun refreshPrincipal_afterOfflineLaunch_recoversPrincipal() {
    var offline = true
    val (repo, _) = bootstrapWith(stale) { path ->
      when {
        offline -> throw IOException("offline")
        path == VERIFY -> FakeHttp.principal(kind = "env", id = "env")
        else -> FakeHttp.emptyLinks
      }
    }
    assertNotNull(repo.session.value.connectivityError)

    offline = false
    runBlocking { repo.listLinks() }
    assertNull("a successful request clears the connectivity error", repo.session.value.connectivityError)
    runBlocking { repo.refreshPrincipal() }
    assertEquals("env", repo.session.value.principal?.kind)
  }

  // --- sign-out / end-session (§5.2) ---

  @Test
  fun signOut_clearsTokenAndZeroTrust_keepsBaseUrl_incrementsEpoch() {
    val (repo, store) = bootstrapWith(stale) { FakeHttp.principal() }
    val before = repo.session.value.epoch

    runBlocking { repo.signOut() }

    val s = repo.session.value
    assertNoSessionSecrets(s)
    assertEquals(before + 1, s.epoch)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), s.config)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), store.stored)
  }

  @Test
  fun runAuthenticated401OutsideGrace_endsSessionKeepingZeroTrust() {
    var revoked = false
    val (repo, store) = bootstrapWith(stale) { if (revoked) FakeHttp.error(401) else FakeHttp.principal() }
    val before = repo.session.value.epoch
    revoked = true

    assertEquals(401, runBlocking { repo.listLinksFailure() }?.status)

    val s = repo.session.value
    assertNoSessionSecrets(s)
    assertEquals(before + 1, s.epoch)
    assertEquals(RedirectRepository.SESSION_EXPIRED_MESSAGE, s.authError)
    val keptZeroTrust = stale.copy(apiToken = "", tokenSetAtMillis = 0L)
    assertEquals(keptZeroTrust, s.config)
    assertEquals(keptZeroTrust, store.stored)
  }

  @Test
  fun runAuthenticated401InsideGrace_keepsSessionWithWarning() {
    var revoked = false
    val (repo, store) = bootstrapWith(fresh) { if (revoked) FakeHttp.error(401) else FakeHttp.principal() }
    revoked = true

    runBlocking { repo.listLinksFailure() }

    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertNotNull(s.kvPropagationWarning)
    assertEquals(fresh, store.stored)
  }

  @Test
  fun concurrent401s_endTheSessionOnce() {
    var revoked = false
    val (repo, _) = bootstrapWith(stale) { if (revoked) FakeHttp.error(401) else FakeHttp.principal() }
    val before = repo.session.value.epoch
    revoked = true

    runBlocking(Dispatchers.Default) {
      (1..4).map { async { repo.listLinksFailure() } }.awaitAll()
    }

    assertEquals(before + 1, repo.session.value.epoch)
  }

  @Test
  fun endSession_saveFailure_failsClosed() {
    var revoked = false
    val (repo, store) = bootstrapWith(stale) { if (revoked) FakeHttp.error(401) else FakeHttp.principal() }
    revoked = true
    store.failSaves = true

    runBlocking { repo.listLinksFailure() }

    assertNoSessionSecrets(repo.session.value)
    assertNull("nothing readable may keep the token", store.stored?.apiToken?.ifEmpty { null })
  }

  @Test
  fun connect_storesCredentialsAndIncrementsEpoch() {
    val store = FakeCredentialStore()
    http.handler = { FakeHttp.principal() }
    val repo = repository(store)
    runBlocking { repo.ensureBootstrapped() }
    val before = repo.session.value.epoch

    val result = runBlocking { repo.connect("go.example.com", " tok-2 ", "cf-id", "cf-secret") }

    assertTrue(result.isSuccess)
    val s = repo.session.value
    assertTrue(s.isAuthenticated)
    assertEquals(before + 1, s.epoch)
    assertEquals("tok-2", store.stored?.apiToken)
    assertEquals("https://go.example.com", store.stored?.baseUrl)
  }

  @Test
  fun connect_saveFailure_failsWithoutSigningIn() {
    val store = FakeCredentialStore().apply { failSaves = true }
    http.handler = { FakeHttp.principal() }
    val repo = repository(store)
    runBlocking { repo.ensureBootstrapped() }

    val result = runBlocking { repo.connect("https://go.example.com", "tok-2", "", "") }

    assertTrue(result.isFailure)
    assertFalse(repo.session.value.isAuthenticated)
    assertEquals("This device can't store credentials securely.", repo.session.value.authError)
    assertNull(store.stored)
  }

  private val accessRedirect =
    Reply(302, "", "text/html", mapOf("Location" to "https://team.cloudflareaccess.com/login"))

  private fun assertConnectIntercepted(reply: Reply, expectedMessage: String?) {
    val (repo, store) = bootstrapWith(ServerConfig()) { reply }

    val result = runBlocking { repo.connect("https://go.example.com", "tok-2", "", "") }

    assertTrue(result.exceptionOrNull() is AccessSessionExpiredException)
    val s = repo.session.value
    assertFalse(s.isAuthenticated)
    assertFalse(s.isConnecting)
    assertEquals(expectedMessage, s.authError)
    assertFalse("accessExpired belongs to authenticated sessions", s.accessExpired)
    assertNull(store.stored)
  }

  @Test
  fun connect_accessRedirect_setsOnlyAuthError() {
    assertConnectIntercepted(accessRedirect, AccessSessionExpiredException(302).message)
  }

  @Test
  fun connect_htmlBelow500_setsOnlyAuthError_withTheHtmlDiagnosis() {
    listOf(200, 403, 404).forEach { code ->
      assertConnectIntercepted(
        Reply(code, "<html>login</html>", "text/html"),
        RedirectApiClient.HTML_RESPONSE_MESSAGE,
      )
    }
  }

  @Test
  fun connect_validationError_resetsAStaleAccessExpired() {
    listOf("" to "tok-2", "https://go.example.com" to "").forEach { (url, token) ->
      val (repo, _) = bootstrapWith(ServerConfig(baseUrl = "https://go.example.com")) { accessRedirect }
      try {
        runBlocking { repo.listLinks() }
        fail("expected AccessSessionExpiredException")
      } catch (_: AccessSessionExpiredException) {
      }
      assertTrue(repo.session.value.accessExpired)

      assertTrue(runBlocking { repo.connect(url, token, "", "") }.isFailure)

      assertNotNull(repo.session.value.authError)
      assertFalse(repo.session.value.accessExpired)
    }
  }

  @Test
  fun pingForInitialToken_accessRedirect_leavesTheSessionUntouched() {
    val (repo, _) = bootstrapWith(ServerConfig()) { accessRedirect }
    val before = repo.session.value

    val result = runBlocking { repo.pingForInitialToken("https://go.example.com", "", "") }

    assertTrue(result.exceptionOrNull() is AccessSessionExpiredException)
    assertFalse(repo.session.value.accessExpired)
    assertEquals(before, repo.session.value)
  }

  @Test
  fun updateZeroTrustHeaders_saveFailure_keepsOldHeaders() {
    val (repo, store) = bootstrapWith(stale) { FakeHttp.principal() }
    store.failSaves = true

    val result = runBlocking { repo.updateZeroTrustHeaders("new-id", "new-secret") }

    assertTrue(result.isFailure)
    assertEquals(stale, repo.session.value.config)
    assertEquals(stale, store.stored)
  }

  @Test
  fun listLinks_unauthorizedAfterSignOut_doesNotEndAgain() {
    val (repo, _) = bootstrapWith(stale) { path -> if (path == LINKS) FakeHttp.error(401) else FakeHttp.principal() }
    runBlocking { repo.signOut() }
    val afterSignOut = repo.session.value.epoch

    runBlocking { repo.listLinksFailure() } ?: fail("expected 401")

    assertEquals(afterSignOut, repo.session.value.epoch)
  }

  // --- connect, token rotation, and races with a session end (F2, F5) ---

  /** Delegates to a [FakeCredentialStore]; the next [save] first runs [onNextSave], once. */
  private class HookedStore(val fake: FakeCredentialStore) : CredentialStore by fake {
    val onNextSave = AtomicReference<(() -> Unit)?>(null)

    override fun save(config: ServerConfig) {
      onNextSave.getAndSet(null)?.invoke()
      fake.save(config)
    }
  }

  private fun hookedSession(reply: (String) -> Reply): Pair<RedirectRepository, HookedStore> {
    val store = HookedStore(FakeCredentialStore(stale))
    http.handler = { reply(it.path) }
    val repo = RedirectRepository(store, http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    assertTrue(repo.session.value.isAuthenticated)
    return repo to store
  }

  /**
   * While the next save runs, starts [racer] on another thread and gives it [RACE_WINDOW_MS] to finish. Without
   * serialization the racer completes before the save lands; with it, the racer waits for the save. Returns the
   * racer thread, which the caller joins.
   */
  private fun HookedStore.raceInsideNextSave(racer: suspend () -> Unit): AtomicReference<Thread> {
    val started = AtomicReference<Thread>()
    onNextSave.set {
      val t = thread { runBlocking { racer() } }
      started.set(t)
      t.join(RACE_WINDOW_MS)
    }
    return started
  }

  @Test
  fun connect_cancelledDuringVerify_resetsConnecting_andStoresNothing() {
    val store = FakeCredentialStore()
    val repo = repository(store)
    runBlocking { repo.ensureBootstrapped() }
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    http.handler = {
      entered.countDown()
      release.await(5, TimeUnit.SECONDS)
      FakeHttp.principal()
    }

    runBlocking {
      val job = launch(Dispatchers.Default) { repo.connect("https://go.example.com", "tok-2", "", "") }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      assertTrue(repo.session.value.isConnecting)
      job.cancel()
      // verifyAuth now returns a principal to a cancelled caller.
      release.countDown()
      job.join()
    }

    val s = repo.session.value
    assertFalse("AuthScreen must not stay in Verifying…", s.isConnecting)
    assertFalse(s.isAuthenticated)
    assertNull("a cancelled connect must not store credentials", store.stored)
  }

  @Test
  fun rotateInitialToken_updatesStoredCredentialsAndSessionConfig() {
    val (repo, store) = bootstrapWith(stale) { path ->
      if (path == ROTATE) rotated("tok-rotated") else FakeHttp.principal()
    }
    val epoch = repo.session.value.epoch

    runBlocking { repo.rotateInitialToken() }

    val s = repo.session.value
    assertEquals(epoch, s.epoch)
    assertEquals("tok-rotated", s.config.apiToken)
    assertTrue(s.config.tokenSetAtMillis > stale.tokenSetAtMillis)
    assertEquals(s.config, store.stored)
    assertEquals("cf-id", store.stored?.cfAccessClientId)
    assertEquals("Bearer tok-rotated", http.calls(VERIFY).last().request.header("Authorization"))
  }

  @Test
  fun rotateInitialToken_signedOutMeanwhile_neverWritesTheNewToken() {
    lateinit var repo: RedirectRepository
    val (r, store) = bootstrapWith(stale) { path ->
      if (path == ROTATE) {
        // The sign-out completes while the rotation is on the wire.
        runBlocking { repo.signOut() }
        rotated("tok-rotated")
      } else {
        FakeHttp.principal()
      }
    }
    repo = r
    val signedOutEpoch = repo.session.value.epoch + 1

    runBlocking { repo.rotateInitialToken() }

    val s = repo.session.value
    assertEquals(signedOutEpoch, s.epoch)
    assertNoSessionSecrets(s)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), s.config)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), store.stored)
  }

  @Test
  fun updateZeroTrustHeaders_racingSignOut_cannotResurrectCredentials() {
    val (repo, store) = hookedSession { FakeHttp.principal() }
    val racer = store.raceInsideNextSave { repo.signOut() }

    runBlocking { repo.updateZeroTrustHeaders("new-id", "new-secret") }
    racer.get().join()

    val s = repo.session.value
    assertNoSessionSecrets(s)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), s.config)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), store.fake.stored)
  }

  @Test
  fun updateZeroTrustHeaders_racingEndSession_cannotResurrectTheToken() {
    var revoked = false
    val (repo, store) = hookedSession { path ->
      if (revoked && path == LINKS) FakeHttp.error(401) else FakeHttp.principal()
    }
    revoked = true
    val racer = store.raceInsideNextSave { repo.listLinksFailure() }

    runBlocking { repo.updateZeroTrustHeaders("new-id", "new-secret") }
    racer.get().join()

    val s = repo.session.value
    assertNoSessionSecrets(s)
    assertEquals(RedirectRepository.SESSION_EXPIRED_MESSAGE, s.authError)
    val expected = stale.copy(
      apiToken = "",
      tokenSetAtMillis = 0L,
      cfAccessClientId = "new-id",
      cfAccessClientSecret = "new-secret",
    )
    assertEquals("endSession keeps the Zero Trust headers saved before it (D11)", expected, s.config)
    assertEquals(expected, store.fake.stored)
  }

  @Test
  fun updateZeroTrustHeaders_afterSignOut_failsAndStoresNothing() {
    val (repo, store) = bootstrapWith(stale) { FakeHttp.principal() }
    runBlocking { repo.signOut() }

    val result = runBlocking { repo.updateZeroTrustHeaders("new-id", "new-secret") }

    assertTrue(result.isFailure)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), store.stored)
    assertEquals(ServerConfig(baseUrl = stale.baseUrl), repo.session.value.config)
  }

  // --- transfers (§6.2, §6.3) ---

  private val items = (0 until 501).map { i ->
    ImportLinkInput(slug = "slug$i", targetUrl = "https://example.com/p/$i")
  }

  private fun sentSlugs(rec: Recorded): List<String> =
    Json.parseToJsonElement(rec.body).jsonObject["links"]!!.jsonArray.map {
      it.jsonObject["slug"]!!.jsonPrimitive.content
    }

  /** The server creates every row of a chunk. */
  private fun importCreated(rec: Recorded): Reply {
    val body = Json.parseToJsonElement(rec.body).jsonObject
    assertEquals(1, body["version"]?.jsonPrimitive?.int)
    val slugs = sentSlugs(rec)
    val results = slugs.indices.joinToString(",") { """{"index":$it,"slug":"${slugs[it]}","status":"created"}""" }
    return Reply(
      200,
      """{"version":1,"onConflict":"${body["onConflict"]!!.jsonPrimitive.content}",
        |"summary":{"total":${slugs.size},"created":${slugs.size},"updated":0,"skipped":0,"failed":0},
        |"createdSlugs":${slugs.joinToString(",", "[", "]") { "\"$it\"" }},"results":[$results]}
      """.trimMargin(),
    )
  }

  /** Signs in with [stale] credentials; the import endpoint then answers chunk N (1-based) with [onChunk]. */
  private fun importSession(
    onChunk: (chunk: Int, rec: Recorded) -> Reply,
  ): Pair<RedirectRepository, FakeCredentialStore> {
    var chunk = 0
    return bootstrapWith(stale) { FakeHttp.principal() }.also {
      http.handler = { rec ->
        when (rec.path) {
          IMPORT -> onChunk(++chunk, rec)
          else -> FakeHttp.principal()
        }
      }
    }
  }

  private suspend fun RedirectRepository.importFailure(
    list: List<ImportLinkInput> = items,
    mode: ImportConflictMode = ImportConflictMode.SKIP,
  ): ImportInterruptedException = try {
    importLinks(list, mode)
    throw AssertionError("expected an interruption")
  } catch (e: ImportInterruptedException) {
    e
  }

  @Test
  fun importLinks_501Items_chunksInto200_200_101WithVersion1() {
    val (repo, _) = importSession { _, rec -> importCreated(rec) }
    val progress = mutableListOf<Int>()

    val report = runBlocking { repo.importLinks(items, ImportConflictMode.SKIP) { done, _ -> progress += done } }

    assertEquals(listOf(200, 200, 101), http.calls(IMPORT).map { sentSlugs(it).size })
    assertEquals(listOf(200, 400, 501), progress)
    assertEquals(501, report.summary.total)
    assertEquals(501, report.summary.created)
    assertEquals((0 until 501).toList(), report.results.map { it.index })
    assertEquals(items.map { it.slug }, http.calls(IMPORT).flatMap(::sentSlugs))
  }

  @Test
  fun import401MidImport_endsSession_recordsPendingImport_andReportsUncertainChunk() {
    val (repo, store) = importSession { chunk, rec -> if (chunk == 2) FakeHttp.error(401) else importCreated(rec) }
    val before = repo.session.value.epoch

    val e = runBlocking { repo.importFailure(mode = ImportConflictMode.OVERWRITE) }

    assertEquals(200, e.processedCount)
    assertEquals(200 until 400, e.uncertainChunk)
    assertEquals(200, e.partial.summary.created)
    assertNoSessionSecrets(repo.session.value)
    assertEquals(before + 1, repo.session.value.epoch)
    assertEquals("cf-id", store.stored?.cfAccessClientId)
    val pending = repo.pendingImport.value
    assertNotNull(pending)
    assertEquals(stale.baseUrl, pending!!.baseUrl)
    assertEquals(items, pending.items)
    assertEquals(ImportConflictMode.OVERWRITE, pending.onConflict)
    assertEquals(200, pending.processedCount)
    assertEquals(200 until 400, pending.uncertainChunk)
    assertEquals(e.partial, pending.partial)
  }

  @Test
  fun import401InsideGrace_keepsSessionAndCreatesNoPendingImport() {
    val (repo, _) = bootstrapWith(fresh) { FakeHttp.principal() }
    http.handler = { rec -> if (rec.path == IMPORT) FakeHttp.error(401) else FakeHttp.principal() }

    runBlocking { repo.importFailure() }

    assertTrue(repo.session.value.isAuthenticated)
    assertNull(repo.pendingImport.value)
  }

  @Test
  fun ioExceptionOr5xxMidImport_createsNoPendingImport_andReportsUncertainChunk() {
    listOf<(Recorded) -> Reply>({ throw IOException("reset") }, { FakeHttp.error(503) }).forEach { failure ->
      val (repo, _) = importSession { chunk, rec -> if (chunk == 2) failure(rec) else importCreated(rec) }

      val e = runBlocking { repo.importFailure() }

      assertEquals(200 until 400, e.uncertainChunk)
      assertEquals(200, e.partial.summary.total)
      assertFalse(e.isCancelled)
      assertTrue(repo.session.value.isAuthenticated)
      assertNull(repo.pendingImport.value)
    }
  }

  @Test
  fun cancelMidImport_throwsInterruptedAndCreatesNoPendingImport() {
    lateinit var job: Job
    val (repo, _) = importSession { chunk, rec ->
      if (chunk == 2) job.cancel()
      importCreated(rec)
    }
    var caught: ImportInterruptedException? = null

    runBlocking {
      // Lazy: the handler must never see `job` before it is assigned.
      job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
        try {
          repo.importLinks(items, ImportConflictMode.SKIP)
        } catch (e: ImportInterruptedException) {
          caught = e
        }
      }
      job.start()
      job.join()
    }

    val e = caught ?: throw AssertionError("expected an interruption")
    assertTrue(e.isCancelled)
    assertEquals(200 until 400, e.uncertainChunk)
    assertEquals(2, http.calls(IMPORT).size)
    assertNull(repo.pendingImport.value)
  }

  @Test
  fun retryFromUncertainChunk_resendsTheSameSlugs() {
    var failed = false
    val (repo, _) = importSession { chunk, rec ->
      if (chunk == 2 && !failed) {
        failed = true
        throw IOException("reset")
      }
      importCreated(rec)
    }
    val e = runBlocking { repo.importFailure() }
    val interruptedSlugs = sentSlugs(http.calls(IMPORT)[1])

    runBlocking { repo.importLinks(items.drop(e.uncertainChunk.first), ImportConflictMode.SKIP) }

    assertEquals(interruptedSlugs, sentSlugs(http.calls(IMPORT)[2]))
  }

  @Test
  fun resumePendingImport_resendsFromUncertainChunkWithSameSlugs_andMergesPartial() {
    var revoked = false
    val (repo, _) = importSession { chunk, rec ->
      if (chunk == 2) {
        revoked = true
        FakeHttp.error(401)
      } else {
        importCreated(rec)
      }
    }
    runBlocking { repo.importFailure() }
    assertTrue(revoked)
    val interruptedSlugs = sentSlugs(http.calls(IMPORT)[1])

    assertTrue(runBlocking { repo.connect(stale.baseUrl, "tok-2", "cf-id", "cf-secret") }.isSuccess)
    assertNotNull("same baseUrl keeps the record", repo.pendingImport.value)
    val report = runBlocking { repo.resumePendingImport() }

    val calls = http.calls(IMPORT)
    assertEquals(4, calls.size)
    assertEquals(interruptedSlugs, sentSlugs(calls[2]))
    assertEquals(items.drop(400).map { it.slug }, sentSlugs(calls[3]))
    assertEquals(501, report.summary.total)
    assertEquals(501, report.summary.created)
    assertEquals((0 until 501).toList(), report.results.map { it.index })
    assertNull("completion clears the record", repo.pendingImport.value)
  }

  /** Every chunk's first row fails; the rest are created. Indices in the reply are chunk-local. */
  private fun importFirstRowFails(rec: Recorded): Reply {
    val slugs = sentSlugs(rec)
    val results = slugs.indices.joinToString(",") { i ->
      if (i == 0) {
        """{"index":0,"slug":"${slugs[0]}","status":"failed","reason":"invalid_target_url"}"""
      } else {
        """{"index":$i,"slug":"${slugs[i]}","status":"created"}"""
      }
    }
    return Reply(
      200,
      """{"version":1,"onConflict":"skip",
        |"summary":{"total":${slugs.size},"created":${slugs.size - 1},"updated":0,"skipped":0,"failed":1},
        |"createdSlugs":${slugs.drop(1).joinToString(",", "[", "]") { "\"$it\"" }},
        |"errors":[{"index":0,"slug":"${slugs[0]}","code":"invalid_target_url","message":"bad"}],
        |"results":[$results]}
      """.trimMargin(),
    )
  }

  @Test
  fun importLinks_mergesChunkCountsSlugsAndRowIndicesExactly() {
    val (repo, _) = importSession { _, rec -> importFirstRowFails(rec) }

    val report = runBlocking { repo.importLinks(items, ImportConflictMode.SKIP) }

    assertEquals(ImportSummary(total = 501, created = 498, updated = 0, skipped = 0, failed = 3), report.summary)
    assertEquals(listOf(0, 200, 400), report.errors.map { it.index })
    assertEquals(listOf("slug0", "slug200", "slug400"), report.errors.map { it.slug })
    assertEquals((0 until 501).toList(), report.results.map { it.index })
    assertEquals(listOf(0, 200, 400), report.results.filter { it.status == "failed" }.map { it.index })
    assertEquals(items.map { it.slug } - setOf("slug0", "slug200", "slug400"), report.createdSlugs)
  }

  @Test
  fun interruptedResumes_mergeExactly_andKeepEarlierPartialsUnchanged() {
    // Chunk 2 ends the session; the first resume confirms chunk 2 and fails on chunk 3; the second completes.
    val (repo, _) = importSession { chunk, rec ->
      when (chunk) {
        2 -> FakeHttp.error(401)
        4 -> throw IOException("reset")
        else -> importFirstRowFails(rec)
      }
    }
    val first = runBlocking { repo.importFailure() }
    val firstPending = repo.pendingImport.value!!
    assertEquals(ImportSummary(total = 200, created = 199, failed = 1), first.partial.summary)
    assertEquals(first.partial, firstPending.partial)
    assertTrue(runBlocking { repo.connect(stale.baseUrl, "tok-2", "", "") }.isSuccess)

    val second = try {
      runBlocking { repo.resumePendingImport() }
      throw AssertionError("expected an interruption")
    } catch (e: ImportInterruptedException) {
      e
    }
    assertEquals(400 until 501, second.uncertainChunk)
    assertEquals(ImportSummary(total = 400, created = 398, failed = 2), second.partial.summary)
    assertEquals((0 until 400).toList(), second.partial.results.map { it.index })
    assertEquals(listOf(0, 200), second.partial.errors.map { it.index })
    assertEquals(400, repo.pendingImport.value!!.processedCount)
    assertEquals(second.partial, repo.pendingImport.value!!.partial)

    val report = runBlocking { repo.resumePendingImport() }

    assertEquals(ImportSummary(total = 501, created = 498, failed = 3), report.summary)
    assertEquals((0 until 501).toList(), report.results.map { it.index })
    assertEquals(listOf(0, 200, 400), report.errors.map { it.index })
    assertNull(repo.pendingImport.value)
    // Snapshots handed out earlier are copies: later chunks never grew them.
    assertEquals(200, first.partial.results.size)
    assertEquals(200, firstPending.partial.results.size)
    assertEquals(400, second.partial.results.size)
  }

  private fun repoWithPendingImport(): RedirectRepository {
    val (repo, _) = importSession { chunk, rec -> if (chunk == 2) FakeHttp.error(401) else importCreated(rec) }
    runBlocking { repo.importFailure() }
    assertNotNull(repo.pendingImport.value)
    return repo
  }

  @Test
  fun pendingImport_droppedBySignOut() {
    val repo = repoWithPendingImport()
    runBlocking { repo.signOut() }
    assertNull(repo.pendingImport.value)
  }

  @Test
  fun pendingImport_droppedBySignInToAnotherServer() {
    val repo = repoWithPendingImport()
    assertTrue(runBlocking { repo.connect("https://other.example.com", "tok-2", "", "") }.isSuccess)
    assertNull(repo.pendingImport.value)
  }

  @Test
  fun pendingImport_droppedByDiscard() {
    val repo = repoWithPendingImport()
    repo.discardPendingImport()
    assertNull(repo.pendingImport.value)
  }

  private data class DeliveredPage(val exportedAt: String, val slugs: List<String>, val fetched: Int)

  private fun exportPage(exportedAt: String = "t", slugs: List<String> = emptyList(), nextCursor: String? = null) =
    Reply(
      200,
      buildString {
        append("""{"version":1,"exportedAt":"$exportedAt","count":${slugs.size},"links":[""")
        slugs.joinTo(this, ",") { """{"slug":"$it","targetUrl":"https://example.com/$it"}""" }
        append("""],"pagination":{"limit":1000,"nextCursor":""")
        append(if (nextCursor == null) "null" else "\"$nextCursor\"")
        append(""","hasMore":${nextCursor != null}}}""")
      },
    )

  /** The page number a `c<n>` cursor asks for; the first page has none. */
  private fun Recorded.exportPageNumber(): Int = request.url.queryParameter("cursor")?.removePrefix("c")?.toInt() ?: 0

  private fun RedirectRepository.exportFailure(onPage: (DeliveredPage) -> Unit = {}): Exception? = try {
    runBlocking { exportAll { at, links, fetched -> onPage(DeliveredPage(at, links.map { it.slug }, fetched)) } }
    null
  } catch (e: IllegalStateException) {
    e
  } catch (e: IOException) {
    e
  }

  @Test
  fun exportAll_preChecksTheTotal_thenStreamsEachPageAtTheMaxPageSize() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    http.handler = { rec ->
      if (rec.path == LINKS) {
        FakeHttp.linksTotal(3)
      } else {
        val page = rec.exportPageNumber()
        exportPage("t$page", listOf("s$page"), nextCursor = if (page < 2) "c${page + 1}" else null)
      }
    }
    var total: Int? = null
    val delivered = mutableListOf<DeliveredPage>()

    val count = runBlocking {
      repo.exportAll(onTotalKnown = { total = it }) { at, links, fetched ->
        delivered += DeliveredPage(at, links.map { it.slug }, fetched)
      }
    }

    assertEquals(3, count)
    assertEquals(3, total)
    // Every page carries the first page's exportedAt and the running count.
    assertEquals(
      listOf(
        DeliveredPage("t0", listOf("s0"), 1),
        DeliveredPage("t0", listOf("s1"), 2),
        DeliveredPage("t0", listOf("s2"), 3),
      ),
      delivered,
    )
    assertEquals(listOf(LINKS, EXPORT, EXPORT, EXPORT), http.recorded.map { it.path }.filter { it != VERIFY })
    assertEquals("1", http.calls(LINKS).single().request.url.queryParameter("limit"))
    val exports = http.calls(EXPORT).map { it.request.url }
    assertEquals(listOf(null, "c1", "c2"), exports.map { it.queryParameter("cursor") })
    assertEquals(listOf("1000", "1000", "1000"), exports.map { it.queryParameter("limit") })
  }

  @Test
  fun exportAll_preCheckOver100k_failsImmediatelyWithoutPaging() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    http.handler = { rec ->
      if (rec.path == LINKS) FakeHttp.linksTotal(RedirectRepository.MAX_EXPORT_LINKS + 1) else exportPage()
    }

    val e = repo.exportFailure()

    assertTrue(e is IllegalStateException)
    assertEquals("Export exceeds 100,000 links", e?.message)
    assertEquals(1, http.calls(LINKS).size)
    assertEquals(0, http.calls(EXPORT).size)
  }

  @Test
  fun exportAll_preCheckAtExactly100k_exports() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    http.handler = { rec ->
      if (rec.path == LINKS) FakeHttp.linksTotal(RedirectRepository.MAX_EXPORT_LINKS) else exportPage()
    }

    assertNull(repo.exportFailure())
    assertEquals(1, http.calls(EXPORT).size)
  }

  @Test
  fun exportAll_pastThePageCap_failsInsteadOfTruncating() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    http.handler = { rec ->
      if (rec.path == LINKS) FakeHttp.linksTotal(0) else exportPage(nextCursor = "c${rec.exportPageNumber() + 1}")
    }

    val e = repo.exportFailure()

    assertTrue(e is IllegalStateException)
    assertEquals("Export exceeds 100,000 links", e?.message)
    assertEquals(100, RedirectRepository.MAX_EXPORT_PAGES)
    assertEquals(RedirectRepository.MAX_EXPORT_PAGES, http.calls(EXPORT).size)
  }

  @Test
  fun exportAll_repeatedCursor_failsImmediately() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    http.handler = { rec ->
      if (rec.path == LINKS) FakeHttp.linksTotal(2) else exportPage(slugs = listOf("s"), nextCursor = "same")
    }

    val e = repo.exportFailure()

    assertTrue(e is IOException)
    assertEquals("The server repeated an export cursor. Export stopped.", e?.message)
    assertEquals(listOf(null, "same"), http.calls(EXPORT).map { it.request.url.queryParameter("cursor") })
  }

  @Test
  fun exportAll_pagesPastTheLinkCap_failBeforeThatPageIsDelivered() {
    val (repo, _) = bootstrapWith(stale) { FakeHttp.principal() }
    // The pre-check passed, but the server returns more links than it reported (or than the page limit allows).
    val oversized = List(RedirectRepository.MAX_EXPORT_LINKS) { "s$it" }
    http.handler = { rec ->
      when {
        rec.path == LINKS -> FakeHttp.linksTotal(1)
        rec.exportPageNumber() == 0 -> exportPage(slugs = listOf("first"), nextCursor = "c1")
        else -> exportPage(slugs = oversized)
      }
    }
    val delivered = mutableListOf<DeliveredPage>()

    val e = repo.exportFailure { delivered += it }

    assertTrue(e is IllegalStateException)
    assertEquals("Export exceeds 100,000 links", e?.message)
    assertEquals(listOf(1), delivered.map { it.fetched })
  }

  private fun rotated(token: String) = Reply(
    200,
    """{"token":"$token","id":"initial","name":"Initial","isInitial":true,"preview":"rdir_…abcd"}""",
  )

  private companion object {
    const val ROTATE = "/api/v1/tokens/initial/rotate"
    const val RACE_WINDOW_MS = 300L
  }
}
