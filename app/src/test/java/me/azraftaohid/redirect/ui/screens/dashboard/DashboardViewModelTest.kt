package me.azraftaohid.redirect.ui.screens.dashboard

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.LinkSortOption
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.StatusFilter
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DashboardViewModelTest {
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)

  /** The server's links; list requests page through it. */
  @Volatile private var serverLinks: List<String> = (0 until 5).map { "s$it" }

  private fun linkJson(slug: String) = """{"id":"id-$slug","slug":"$slug","targetUrl":"https://example.com/$slug",""" +
    """"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}"""

  private fun listReply(rec: Recorded): Reply {
    val offset = rec.request.url.queryParameter("offset")!!.toInt()
    val limit = rec.request.url.queryParameter("limit")!!.toInt()
    val page = serverLinks.drop(offset).take(limit)
    val hasMore = offset + page.size < serverLinks.size
    return Reply(
      200,
      """{"data":[${page.joinToString(",") { linkJson(it) }}],""" +
        """"pagination":{"total":${serverLinks.size},"limit":$limit,"offset":$offset,"hasMore":$hasMore}}""",
    )
  }

  private fun handle(rec: Recorded): Reply = when {
    rec.path == FakeHttp.LINKS && rec.request.method == "GET" -> listReply(rec)

    rec.path == FakeHttp.LINKS && rec.request.method == "POST" -> {
      serverLinks = listOf("new") + serverLinks
      Reply(201, linkJson("new"))
    }

    rec.path.startsWith("${FakeHttp.LINKS}/") && rec.request.method == "DELETE" -> {
      val id = rec.path.substringAfterLast('/')
      serverLinks = serverLinks.filterNot { "id-$it" == id }
      Reply(200, """{"deleted":true,"id":"$id"}""")
    }

    else -> FakeHttp.principal()
  }

  private fun listRequests(): List<Recorded> = http.calls(FakeHttp.LINKS).filter { it.request.method == "GET" }

  private fun viewModel(): DashboardViewModel {
    http.handler = ::handle
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return DashboardViewModel(repo)
  }

  private fun DashboardViewModel.settle() = awaitUntil {
    val s = uiState.value
    !s.isLoading && !s.isRefreshing && !s.isFormSubmitting && !s.isDeleting && !s.isQuickShortening
  }

  private fun awaitUntil(condition: () -> Boolean) = awaitCondition("dashboard did not reach the expected state") {
    main.dispatcher.scheduler.advanceUntilIdle()
    condition()
  }

  /** Lets any stray work run, so a test can check that no further request was made. */
  private fun drain() {
    Thread.sleep(50)
    main.dispatcher.scheduler.advanceUntilIdle()
  }

  @Test
  fun initialLoad_isFetchedOnce() {
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.loadInitialIfNeeded()
    vm.settle()
    drain()

    assertEquals(1, listRequests().size)
    assertEquals(5, vm.uiState.value.links.size)
  }

  @Test
  fun filterChanges_areSingleFlight_andTheLastOneWins() {
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.onStatusFilterChange(StatusFilter.ACTIVE_ONLY)
    vm.onSortOptionChange(LinkSortOption.OLDEST)
    vm.settle()
    drain()

    val requests = listRequests()
    assertEquals("each fetch cancels the one before it", 1, requests.size)
    assertEquals("true", requests.single().request.url.queryParameter("isActive"))
    assertEquals("asc", requests.single().request.url.queryParameter("sortOrder"))
  }

  @Test
  fun create_refreshesOnce_onTheFirstPage() {
    serverLinks = (0 until 25).map { "s$it" }
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.settle()
    vm.nextPage()
    awaitUntil { vm.uiState.value.links.firstOrNull()?.slug == "s20" }
    assertEquals(ValidationUtils.PAGE_SIZE, vm.uiState.value.offset)
    val before = listRequests().size

    vm.createFromForm(CreateLinkRequest(targetUrl = "https://example.com/new"))
    awaitUntil { vm.uiState.value.links.firstOrNull()?.slug == "new" }
    drain()

    val after = listRequests().drop(before)
    assertEquals("only the linksVersion refresh, no explicit second fetch", 1, after.size)
    assertEquals("0", after.single().request.url.queryParameter("offset"))
    assertEquals("new", vm.uiState.value.links.first().slug)
  }

  @Test
  fun deletingTheLastLinkOfAPage_stepsBackOnePage() {
    serverLinks = (0 until 21).map { "s$it" }
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.settle()
    vm.nextPage()
    awaitUntil { vm.uiState.value.links.map { it.slug } == listOf("s20") }

    vm.requestDelete(vm.uiState.value.links.single())
    vm.confirmDelete()
    awaitUntil { vm.uiState.value.links.size == 20 }

    assertEquals(0, vm.uiState.value.offset)
    assertEquals(20, vm.uiState.value.links.size)
  }

  @Test
  fun events_areBufferedUntilTheScreenCollects() {
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.settle()

    vm.onQuickUrlChange("https://example.com/new")
    vm.quickShorten()
    awaitUntil { vm.uiState.value.links.firstOrNull()?.slug == "new" }

    val event = runBlocking { withTimeout(5_000) { vm.events.first() } }
    assertTrue(event is DashboardEvent.LinkShortenedAndCopied)
    assertEquals("https://go.example.com/new", (event as DashboardEvent.LinkShortenedAndCopied).shortUrl)
  }

  @Test
  fun search_isClampedTo200Characters() {
    val vm = viewModel()
    vm.loadInitialIfNeeded()
    vm.settle()

    vm.onSearchQueryChange("x".repeat(300))
    assertEquals(ValidationUtils.MAX_SEARCH_LENGTH, vm.uiState.value.searchQuery.length)
    awaitUntil { listRequests().size == 2 }

    assertEquals(200, ValidationUtils.MAX_SEARCH_LENGTH)
    assertEquals("x".repeat(200), listRequests().last().request.url.queryParameter("search"))
  }
}
