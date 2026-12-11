package me.azraftaohid.redirect.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.FakeHttp.Companion.LINKS
import me.azraftaohid.redirect.testing.FakeHttp.Companion.VERIFY
import me.azraftaohid.redirect.testing.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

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
}
