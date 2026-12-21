package me.azraftaohid.redirect.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.FakeHttp.Companion.LINKS
import me.azraftaohid.redirect.testing.FakeHttp.Companion.VERIFY
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** §5.1: an unknown principal is re-verified after the next successful request, never on a banner dismissal. */
class AppViewModelTest {
  @get:Rule
  val main = MainDispatcherRule()

  private val http = FakeHttp()
  private val owner = ViewModelStore()

  /** The fake monotonic clock behind the re-check backoff; it only moves when a test advances it. */
  private val clock = AtomicLong(1_000_000L)

  private val stale = ServerConfig(
    baseUrl = "https://go.example.com",
    apiToken = "tok-1",
    tokenSetAtMillis = 1L,
    cfAccessClientId = "cf-id",
    cfAccessClientSecret = "cf-secret",
  )

  @After
  fun tearDown() {
    owner.clear()
  }

  /** Launches with [config] stored and [bootstrapReply] answering the bootstrap `verifyAuth`. */
  private fun launch(
    config: ServerConfig = stale,
    bootstrapReply: () -> Reply,
  ): Pair<AppViewModel, RedirectRepository> {
    http.handler = { bootstrapReply() }
    val repo = RedirectRepository(FakeCredentialStore(config), http.apiClient())
    val vm = ViewModelProvider(
      owner,
      viewModelFactory {
        initializer { AppViewModel(repo, clock::get) }
      },
    )[AppViewModel::class.java]
    awaitCondition("bootstrap") {
      !vm.uiState.value.session.isBootstrapping && vm.uiState.value.session.isAuthenticated
    }
    assertNull(repo.session.value.principal)
    assertEquals(1, http.calls(VERIFY).size)
    return vm to repo
  }

  /** Every later request succeeds: VERIFY returns a principal, LINKS an empty page. */
  private fun serverRecovers() {
    http.handler =
      { rec -> if (rec.path == VERIFY) FakeHttp.principal(kind = "env", id = "env") else FakeHttp.emptyLinks }
  }

  /** `/auth/verify` keeps failing (connectivity) while every other request succeeds. */
  private fun verifyKeepsFailing() {
    http.handler = { rec -> if (rec.path == VERIFY) throw IOException("verify down") else FakeHttp.emptyLinks }
  }

  /** Makes one successful request and waits for any re-check it starts to finish. */
  private fun succeedOnce(vm: AppViewModel, repo: RedirectRepository) {
    runBlocking { repo.listLinks() }
    awaitCondition("re-check finished") { vm.refreshPrincipalJob?.isActive != true }
    settle()
  }

  /** Gives any wrongly launched refresh time to reach the server. */
  private fun settle() = Thread.sleep(SETTLE_MS)

  @Test
  fun dismissAccessBanner_withUnknownPrincipal_doesNotReverify() {
    val (vm, repo) = launch {
      Reply(302, "", "text/html", mapOf("Location" to "https://team.cloudflareaccess.com/login"))
    }
    assertTrue(repo.session.value.accessExpired)
    serverRecovers()

    vm.dismissAccessBanner()
    settle()

    assertEquals("dismissing a banner is not a successful request", 1, http.calls(VERIFY).size)
    assertNull(repo.session.value.principal)
    assertNull(vm.refreshPrincipalJob)
  }

  @Test
  fun dismissKvWarning_withUnknownPrincipal_doesNotReverify() {
    val (vm, repo) = launch(stale.copy(tokenSetAtMillis = System.currentTimeMillis())) { FakeHttp.error(401) }
    assertNotNull(repo.session.value.kvPropagationWarning)
    serverRecovers()

    vm.dismissKvWarning()
    settle()

    assertEquals("dismissing a banner is not a successful request", 1, http.calls(VERIFY).size)
    assertNull(repo.session.value.principal)
    assertNull(vm.refreshPrincipalJob)
  }

  @Test
  fun successfulAuthenticatedRequest_withUnknownPrincipal_reverifies() {
    val (vm, repo) = launch { throw IOException("offline") }
    assertNotNull(repo.session.value.connectivityError)
    serverRecovers()

    runBlocking { repo.listLinks() }

    awaitCondition("principal re-verified") { vm.uiState.value.session.principal != null }
    assertEquals(2, http.calls(VERIFY).size)
    assertEquals("env", vm.uiState.value.session.principal?.kind)

    // A known principal is not re-verified again.
    runBlocking { repo.listLinks() }
    settle()
    assertEquals(2, http.calls(VERIFY).size)
  }

  @Test
  fun epochChange_cancelsRefreshAndClearsTheOldSessionScope() {
    val (vm, repo) = launch { throw IOException("offline") }
    val verifying = CountDownLatch(1)
    val release = CountDownLatch(1)
    http.handler = { rec ->
      if (rec.path == LINKS) {
        FakeHttp.emptyLinks
      } else {
        verifying.countDown()
        release.await(5, TimeUnit.SECONDS)
        FakeHttp.principal()
      }
    }
    val oldScope = vm.uiState.value.sessionScope
    val probe = ViewModelProvider(oldScope)[Probe::class.java]

    try {
      runBlocking { repo.listLinks() }
      assertTrue("refresh started", verifying.await(5, TimeUnit.SECONDS))
      val job = vm.refreshPrincipalJob
      assertNotNull(job)
      assertTrue(job!!.isActive)

      runBlocking { repo.signOut() }

      awaitCondition("new session scope") { vm.uiState.value.sessionScope !== oldScope }
      assertTrue("the epoch change cancels the refresh", job.isCancelled)
      assertNull(vm.refreshPrincipalJob)
      assertTrue("the old session's ViewModels are cleared", probe.cleared)
      assertNotSame(oldScope, vm.uiState.value.sessionScope)
      assertEquals(repo.session.value.epoch, vm.uiState.value.sessionScope.epoch)
    } finally {
      release.countDown()
    }
    settle()
    assertNull("the old session's principal never reaches the new one", repo.session.value.principal)
  }

  @Test
  fun failingVerify_firstRecheckIsImmediate_thenBacksOffWhileOtherRequestsSucceed() {
    val (vm, repo) = launch { throw IOException("offline") }
    verifyKeepsFailing()

    succeedOnce(vm, repo)
    assertEquals("the first re-check runs at once (§5.1)", 2, http.calls(VERIFY).size)
    assertEquals(1, vm.consecutiveRefreshFailures)
    assertEquals(clock.get() + 15_000L, vm.nextRefreshAllowedAtMs)

    repeat(3) { succeedOnce(vm, repo) }
    assertEquals("no re-check inside the backoff window", 2, http.calls(VERIFY).size)
    assertEquals("the other requests still succeed", 4, http.calls(LINKS).size)

    clock.addAndGet(14_999L)
    succeedOnce(vm, repo)
    assertEquals(2, http.calls(VERIFY).size)

    clock.addAndGet(1L)
    succeedOnce(vm, repo)
    assertEquals("the re-check resumes once the backoff elapses", 3, http.calls(VERIFY).size)
    assertNull(repo.session.value.principal)
  }

  @Test
  fun failingVerify_backoffDoublesUpToFiveMinutes() {
    val (vm, repo) = launch { throw IOException("offline") }
    verifyKeepsFailing()
    succeedOnce(vm, repo)
    var verifies = 2
    assertEquals(verifies, http.calls(VERIFY).size)

    for (expected in listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L)) {
      assertEquals(clock.get() + expected, vm.nextRefreshAllowedAtMs)
      clock.addAndGet(expected - 1)
      succeedOnce(vm, repo)
      assertEquals("still backing off ${expected}ms", verifies, http.calls(VERIFY).size)
      clock.addAndGet(1L)
      succeedOnce(vm, repo)
      assertEquals("re-checked after ${expected}ms", ++verifies, http.calls(VERIFY).size)
    }
  }

  @Test
  fun backoff_resetsWhenThePrincipalIsVerified() {
    val (vm, repo) = launch { throw IOException("offline") }
    verifyKeepsFailing()
    succeedOnce(vm, repo)
    assertEquals(1, vm.consecutiveRefreshFailures)

    // Settings' manual Re-verify is not throttled by the backoff.
    serverRecovers()
    runBlocking { repo.refreshPrincipal() }

    awaitCondition("backoff reset") { vm.nextRefreshAllowedAtMs == 0L }
    assertEquals(0, vm.consecutiveRefreshFailures)
    assertEquals(3, http.calls(VERIFY).size)
  }

  @Test
  fun backoff_resetsOnSessionEpochChange() {
    val (vm, repo) = launch { throw IOException("offline") }
    verifyKeepsFailing()
    succeedOnce(vm, repo)
    clock.addAndGet(15_000L)
    succeedOnce(vm, repo)
    assertEquals(2, vm.consecutiveRefreshFailures)
    val epoch = vm.uiState.value.sessionScope.epoch

    runBlocking { repo.signOut() }

    awaitCondition("new session scope") { vm.uiState.value.sessionScope.epoch != epoch }
    assertEquals(0, vm.consecutiveRefreshFailures)
    assertEquals(0L, vm.nextRefreshAllowedAtMs)
  }

  class Probe : ViewModel() {
    @Volatile var cleared = false

    override fun onCleared() {
      cleared = true
    }
  }

  private companion object {
    const val SETTLE_MS = 200L
  }
}
