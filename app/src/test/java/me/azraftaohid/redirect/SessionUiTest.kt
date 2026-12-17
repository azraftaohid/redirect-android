package me.azraftaohid.redirect

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.ui.AppViewModel
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardViewModel
import me.azraftaohid.redirect.ui.screens.settings.ImportViewModel
import me.azraftaohid.redirect.ui.screens.settings.SettingsViewModel
import me.azraftaohid.redirect.ui.screens.share.ShareViewModel
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Answers the endpoints a signed-in session touches on launch. */
class FakeRedirectServer : Interceptor {
  val verifyCalls = AtomicInteger()

  /** Every `GET /api/v1/links` URL, in order. */
  val linkListUrls: MutableList<HttpUrl> = CopyOnWriteArrayList()

  /** While set, every endpoint answers `401`, as after the token was revoked elsewhere. */
  @Volatile var unauthorized = false

  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    if (request.method == "GET" && request.url.encodedPath == "/api/v1/links") linkListUrls += request.url
    val (code, body) = when (if (unauthorized) "401" else request.url.encodedPath) {
      "401" -> 401 to """{"error":{"code":"unauthorized","message":"Unauthorized"}}"""

      "/api/v1/auth/verify" -> {
        verifyCalls.incrementAndGet()
        200 to """{"principal":{"kind":"initial","id":"initial","name":"Initial token"}}"""
      }

      "/api/v1/links" -> 200 to """{"data":[],"pagination":{"total":0,"limit":20,"offset":0,"hasMore":false}}"""

      "/api/v1/tokens" -> 200 to """{"data":[]}"""

      else -> 404 to """{"error":{"code":"not_found","message":"Not found"}}"""
    }
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message("fake")
      .header("Content-Type", "application/json")
      .body(body.toResponseBody("application/json".toMediaType()))
      .build()
  }
}

class SessionTestApplication : RedirectApplication() {
  val server = FakeRedirectServer()
  val credentials = FakeCredentialStore()

  override fun createContainer(): AppContainer =
    AppContainer(this, credentialStore = credentials, httpInterceptor = server)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = SessionTestApplication::class)
class SessionUiTest {
  @get:Rule
  val composeRule = createEmptyComposeRule()

  private companion object {
    const val BOOTSTRAP_TIMEOUT_MS = 5_000L
  }

  private val app: SessionTestApplication get() = ApplicationProvider.getApplicationContext()
  private val container: AppContainer get() = app.container

  private var scenario: ActivityScenario<MainActivity>? = null

  @After
  fun tearDown() {
    scenario?.close()
  }

  private fun launch(intent: Intent? = null): ActivityScenario<MainActivity> {
    val launched = if (intent == null) {
      ActivityScenario.launch(MainActivity::class.java)
    } else {
      ActivityScenario.launch(intent)
    }
    scenario = launched
    composeRule.waitForIdle()
    return launched
  }

  private fun signIn() {
    val result = runBlocking { container.repository.connect("https://go.example.com", "tok-1", "", "") }
    assertTrue("sign-in failed: ${result.exceptionOrNull()}", result.isSuccess)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("nav_tab_links").assertIsDisplayed()
  }

  private fun appViewModel(scenario: ActivityScenario<MainActivity>): AppViewModel {
    lateinit var vm: AppViewModel
    scenario.onActivity { activity ->
      vm =
        ViewModelProvider(activity, container.viewModelFactory)[AppViewModel::class.java]
    }
    return vm
  }

  private fun sessionViewModels(appVm: AppViewModel): Map<String, ViewModel> {
    val provider = ViewModelProvider(appVm.uiState.value.sessionScope, container.viewModelFactory)
    return mapOf(
      "dashboard" to provider[DashboardViewModel::class.java],
      "share" to provider[ShareViewModel::class.java],
      "settings" to provider[SettingsViewModel::class.java],
      "import" to provider[ImportViewModel::class.java],
    )
  }

  private fun shareIntent(): Intent = Intent(app, MainActivity::class.java)
    .setAction(Intent.ACTION_SEND)
    .setType("text/plain")
    .putExtra(Intent.EXTRA_TEXT, "Read this https://example.com/article")

  @Test
  fun recreate_keepsOneRepositoryAndSessionViewModels_andDoesNotRerunBootstrap() {
    val scenario = launch()
    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()
    signIn()
    assertEquals(1, app.server.verifyCalls.get())

    val repository = container.repository
    val appVm = appViewModel(scenario)
    val dashboardVm = sessionViewModels(appVm).getValue("dashboard")

    scenario.recreate()
    composeRule.waitForIdle()

    assertSame(repository, container.repository)
    assertSame(appVm, appViewModel(scenario))
    assertSame(dashboardVm, sessionViewModels(appVm).getValue("dashboard"))
    assertEquals("bootstrap must not re-verify after recreate()", 1, app.server.verifyCalls.get())
    composeRule.onNodeWithTag("nav_tab_links").assertIsDisplayed()
  }

  @Test
  fun shareIntent_survivesRecreateOnAuthScreen_andIsNotReplayedAfterConsumption() {
    val scenario = launch(shareIntent())
    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()

    // Pending until signed in, including across a configuration change.
    scenario.recreate()
    composeRule.waitForIdle()
    signIn()
    composeRule.onNodeWithTag("nav_tab_share").assertIsSelected()

    composeRule.onNodeWithTag("nav_tab_links").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("nav_tab_links").assertIsSelected()

    // The recreated activity still carries ACTION_SEND; it must not navigate to Share again.
    scenario.recreate()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("nav_tab_links").assertIsSelected()
  }

  /** Requests for the Links page itself, not the Share screen's filtered duplicate checks. */
  private fun unfilteredLinkLists(): List<HttpUrl> = app.server.linkListUrls.filter { url ->
    url.queryParameter("targetUrl") == null && url.queryParameter("slug") == null &&
      url.queryParameter("search") == null
  }

  @Test
  fun coldStartWithAShare_doesNotLoadLinks_untilTheLinksTabIsShown() {
    launch(shareIntent())
    signIn()
    composeRule.onNodeWithTag("nav_tab_share").assertIsSelected()
    // A load would be sent from an OkHttp thread: give it time to show up.
    Thread.sleep(200)
    composeRule.waitForIdle()
    assertEquals("Links was never shown", emptyList<HttpUrl>(), unfilteredLinkLists())

    composeRule.onNodeWithTag("nav_tab_links").performClick()
    composeRule.waitUntil(BOOTSTRAP_TIMEOUT_MS) { unfilteredLinkLists().isNotEmpty() }
    composeRule.waitForIdle()
    Thread.sleep(200)
    assertEquals(1, unfilteredLinkLists().size)
  }

  @Test
  fun signOut_clearsEverySessionViewModelBeforeAuthScreenShows() {
    val scenario = launch()
    signIn()
    val appVm = appViewModel(scenario)
    val sessionVms = sessionViewModels(appVm)
    // For each ViewModel: was the UI state still authenticated when it was cleared?
    val clearedWhileUiAuthenticated = mutableMapOf<String, Boolean>()
    sessionVms.forEach { (name, vm) ->
      vm.addCloseable { clearedWhileUiAuthenticated[name] = appVm.uiState.value.session.isAuthenticated }
    }

    composeRule.onNodeWithTag("nav_tab_settings").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_sign_out_button"))
    composeRule.onNodeWithTag("settings_sign_out_button").performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()
    assertEquals(sessionVms.keys, clearedWhileUiAuthenticated.keys)
    clearedWhileUiAuthenticated.forEach { (name, uiWasAuthenticated) ->
      assertTrue("$name was cleared after the UI left the session", uiWasAuthenticated)
    }
    sessionVms.forEach { (name, vm) -> assertFalse("$name scope still active", vm.viewModelScope.isActive) }
  }

  @Test
  fun endSession_clearsEverySessionViewModelBeforeAuthScreenShows() {
    // Stored outside the KV grace window, so a 401 ends the session.
    app.credentials.save(ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-old", tokenSetAtMillis = 1L))
    val scenario = launch()
    // Bootstrap verifies on an IO thread, which waitForIdle() does not track.
    composeRule.waitUntil(BOOTSTRAP_TIMEOUT_MS) {
      composeRule.onAllNodesWithTag("nav_tab_links").fetchSemanticsNodes().isNotEmpty()
    }
    val appVm = appViewModel(scenario)
    val sessionVms = sessionViewModels(appVm)
    val clearedWhileUiAuthenticated = mutableMapOf<String, Boolean>()
    sessionVms.forEach { (name, vm) ->
      vm.addCloseable { clearedWhileUiAuthenticated[name] = appVm.uiState.value.session.isAuthenticated }
    }

    app.server.unauthorized = true
    val failure = runBlocking {
      try {
        container.repository.listLinks()
        null
      } catch (e: RedirectApiException) {
        e
      }
    }
    assertEquals(401, failure?.status)
    composeRule.waitForIdle()

    // The expired-session banner and the kept Zero Trust fields can push the button below the fold.
    composeRule.onNodeWithTag("auth_connect_button").assertExists()
    composeRule.onNodeWithTag("nav_tab_links").assertDoesNotExist()
    assertEquals(sessionVms.keys, clearedWhileUiAuthenticated.keys)
    clearedWhileUiAuthenticated.forEach { (name, uiWasAuthenticated) ->
      assertTrue("$name was cleared after the UI left the session", uiWasAuthenticated)
    }
    sessionVms.forEach { (name, vm) -> assertFalse("$name scope still active", vm.viewModelScope.isActive) }
  }

  @Test
  fun signOutThenSignIn_yieldsFreshSessionViewModels() {
    val scenario = launch()
    signIn()
    val appVm = appViewModel(scenario)
    val firstEpoch = appVm.uiState.value.session.epoch
    val first = sessionViewModels(appVm)

    runBlocking { container.repository.signOut() }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_connect_button").assertIsDisplayed()
    assertEquals(firstEpoch + 1, appVm.uiState.value.session.epoch)

    signIn()
    assertEquals(firstEpoch + 2, appVm.uiState.value.session.epoch)
    val second = sessionViewModels(appVm)
    first.forEach { (name, oldVm) ->
      val newVm = second.getValue(name)
      assertNotSame("$name was reused across sessions", oldVm, newVm)
      assertTrue("$name new scope inactive", newVm.viewModelScope.isActive)
    }
  }
}
