package me.azraftaohid.redirect.ui.screens.auth

import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class AuthViewModelTest {
  @get:Rule
  val main = MainDispatcherRule()

  private val http = FakeHttp()

  private fun bootstrappedRepository(stored: ServerConfig = ServerConfig()): RedirectRepository {
    val repo = RedirectRepository(FakeCredentialStore(stored), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return repo
  }

  @Test
  fun prefillsOnlyNonSecretFieldsFromTheStoredConfig() {
    val repo = bootstrappedRepository(
      ServerConfig(baseUrl = "https://go.example.com", cfAccessClientId = "cf-id", cfAccessClientSecret = "cf-secret"),
    )
    val state = AuthViewModel(repo).uiState.value

    assertEquals("https://go.example.com", state.baseUrl)
    assertEquals("cf-id", state.cfClientId)
    assertTrue(state.zeroTrustExpanded)
    assertNull(state.pingStatus)
  }

  @Test
  fun connect_sendsTheSecretsPassedOnSubmit_andAuthenticates() {
    http.handler = { FakeHttp.principal() }
    val repo = bootstrappedRepository()
    val vm = AuthViewModel(repo)
    vm.onBaseUrlChange("go.example.com")
    vm.onCfClientIdChange("cf-id")

    vm.connect(apiToken = "tok-1", cfClientSecret = "cf-secret")
    awaitCondition("sign-in did not finish") { repo.session.value.isAuthenticated }

    val verify = http.calls(FakeHttp.VERIFY).single().request
    assertEquals("Bearer tok-1", verify.header("Authorization"))
    assertEquals("cf-id", verify.header("CF-Access-Client-Id"))
    assertEquals("cf-secret", verify.header("CF-Access-Client-Secret"))
    assertEquals("https://go.example.com", repo.session.value.config.baseUrl)
  }

  @Test
  fun connect_failure_keepsTheFormAndShowsTheError() {
    http.handler = { FakeHttp.error(401, "unauthorized", "Bad token") }
    val repo = bootstrappedRepository()
    val vm = AuthViewModel(repo)
    vm.onBaseUrlChange("https://go.example.com")

    vm.connect(apiToken = "wrong", cfClientSecret = "")
    awaitCondition("sign-in did not fail") { repo.session.value.authError != null }

    assertFalse(repo.session.value.isAuthenticated)
    assertEquals("Bad token", repo.session.value.authError)
    assertEquals("https://go.example.com", vm.uiState.value.baseUrl)
  }

  @Test
  fun ping_reportsSentOrTheFailureMessage() {
    val repo = bootstrappedRepository()
    val vm = AuthViewModel(repo)
    vm.onBaseUrlChange("https://go.example.com")

    http.handler = { FakeHttp.error(401) }
    vm.pingForInitialToken(cfClientSecret = "")
    awaitCondition("ping did not finish") { vm.uiState.value.pingStatus != null }
    assertEquals(PingStatus.Sent, vm.uiState.value.pingStatus)
    assertFalse(vm.uiState.value.isPinging)

    http.handler = { throw IOException("offline") }
    vm.pingForInitialToken(cfClientSecret = "")
    awaitCondition("second ping did not finish") { vm.uiState.value.pingStatus is PingStatus.Failed }
    assertEquals(PingStatus.Failed("offline"), vm.uiState.value.pingStatus)
  }
}
