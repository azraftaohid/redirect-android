package me.azraftaohid.redirect.ui.screens.dashboard

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.LinkPatch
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

  /** A list request at this offset waits for the latch before it is answered. */
  @Volatile private var gate: Pair<String, CountDownLatch>? = null

  /** A list request at this offset fails with a 500. */
  @Volatile private var failOffset: String? = null

  private fun handle(rec: Recorded): Reply = when {
    rec.path == FakeHttp.LINKS && rec.request.method == "GET" -> {
      val offset = rec.request.url.queryParameter("offset")
      gate?.let { (at, latch) -> if (offset == at) latch.await(5, TimeUnit.SECONDS) }
      if (offset == failOffset) FakeHttp.error(500, message = "Server error") else listReply(rec)
    }

    rec.path.startsWith("${FakeHttp.LINKS}/") && rec.request.method == "PATCH" -> {
      gate?.let { (at, latch) -> if (at == "patch") latch.await(5, TimeUnit.SECONDS) }
      patchReply(rec)
    }

    rec.path == FakeHttp.IMPORT -> Reply(
      200,
      """{"version":1,"onConflict":"skip","summary":{"total":1,"created":1,"updated":0,"skipped":0,"failed":0}}""",
    )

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

  /** The patched link: the base link with the sent fields applied. */
  private fun patchReply(rec: Recorded): Reply {
    val slug = rec.path.substringAfterLast('/').removePrefix("id-")
    val base = Json.parseToJsonElement(linkJson(slug)).jsonObject
    val patch = Json.parseToJsonElement(rec.body).jsonObject
    return Reply(200, JsonObject(base + patch).toString())
  }

  private fun listRequests(): List<Recorded> = http.calls(FakeHttp.LINKS).filter { it.request.method == "GET" }

  private lateinit var repo: RedirectRepository

  private fun viewModel(): DashboardViewModel {
    http.handler = ::handle
    repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    return DashboardViewModel(repo)
  }

  private fun DashboardViewModel.settle() = awaitUntil {
    val s = uiState.value
    !s.isLoading && !s.isFetching && !s.isRefreshing && !s.isFormSubmitting && !s.isDeleting && !s.isQuickShortening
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
    vm.setVisible(true)
    vm.setVisible(true)
    vm.settle()
    drain()

    assertEquals(1, listRequests().size)
    assertEquals(5, vm.uiState.value.links.size)
  }

  @Test
  fun filterChanges_areSingleFlight_andTheLastOneWins() {
    val vm = viewModel()
    vm.setVisible(true)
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
    vm.setVisible(true)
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
    vm.setVisible(true)
    vm.settle()
    vm.nextPage()
    awaitUntil { vm.uiState.value.links.map { it.slug } == listOf("s20") }

    vm.requestDelete(vm.uiState.value.links.single())
    vm.confirmDelete()
    awaitUntil { vm.uiState.value.links.size == 20 }

    assertEquals(0, vm.uiState.value.offset)
    assertEquals(20, vm.uiState.value.links.size)
  }

  /** Pages forward to [offset], waiting for each page. */
  private fun DashboardViewModel.pageTo(offset: Int) {
    while (uiState.value.offset < offset) {
      val next = uiState.value.offset + ValidationUtils.PAGE_SIZE
      nextPage()
      awaitUntil { uiState.value.offset == next && !uiState.value.isFetching }
    }
  }

  @Test
  fun rapidNextTaps_whileAPageLoads_sendOneRequest_andDoNotOvershoot() {
    serverLinks = (0 until 99).map { "s$it" }
    val vm = viewModel()
    vm.setVisible(true)
    vm.settle()
    val latch = CountDownLatch(1)
    gate = "20" to latch

    vm.nextPage()
    assertTrue("the load is visible before the coroutine runs", vm.uiState.value.isFetching)
    vm.nextPage()
    awaitUntil { listRequests().size == 2 }
    repeat(4) { vm.nextPage() }
    vm.previousPage()
    assertEquals("the offset moves only when the page arrives", 0, vm.uiState.value.offset)
    latch.countDown()
    vm.settle()
    drain()

    assertEquals(listOf("0", "20"), listRequests().map { it.request.url.queryParameter("offset") })
    assertEquals(ValidationUtils.PAGE_SIZE, vm.uiState.value.offset)
    assertEquals("s20", vm.uiState.value.links.first().slug)
  }

  @Test
  fun failedNextPage_keepsTheOffsetOfTheShownLinks_andReenablesPaging() {
    serverLinks = (0 until 25).map { "s$it" }
    val vm = viewModel()
    vm.setVisible(true)
    vm.settle()
    failOffset = "20"

    vm.nextPage()
    vm.settle()

    val failed = vm.uiState.value
    assertNotNull(failed.error)
    assertEquals(0, failed.offset)
    assertEquals("s0", failed.links.first().slug)
    assertFalse(failed.isFetching)

    failOffset = null
    vm.nextPage()
    vm.settle()
    assertEquals(ValidationUtils.PAGE_SIZE, vm.uiState.value.offset)
    assertEquals("s20", vm.uiState.value.links.first().slug)
    assertNull(vm.uiState.value.error)
  }

  @Test
  fun refreshDeepInTheList_afterRemoteDeletes_jumpsToTheNewLastPage() {
    serverLinks = (0 until 200).map { "s$it" }
    val vm = viewModel()
    vm.setVisible(true)
    vm.settle()
    vm.pageTo(180)
    val before = listRequests().size
    serverLinks = (0 until 45).map { "s$it" }

    vm.refresh()
    vm.settle()
    drain()

    val after = listRequests().drop(before).map { it.request.url.queryParameter("offset") }
    assertEquals("one jump, not one request per page", listOf("180", "40"), after)
    assertEquals(40, vm.uiState.value.offset)
    assertEquals(listOf("s40", "s41", "s42", "s43", "s44"), vm.uiState.value.links.map { it.slug })
    assertFalse(vm.uiState.value.hasMore)
  }

  @Test
  fun refreshDeepInTheList_whenEverythingWasDeleted_showsTheEmptyStateInOneRequest() {
    serverLinks = (0 until 200).map { "s$it" }
    val vm = viewModel()
    vm.setVisible(true)
    vm.settle()
    vm.pageTo(180)
    val before = listRequests().size
    serverLinks = emptyList()

    vm.refresh()
    vm.settle()
    drain()

    assertEquals(1, listRequests().size - before)
    val state = vm.uiState.value
    assertEquals(0, state.offset)
    assertEquals(0, state.total)
    assertTrue(state.links.isEmpty())
    assertFalse(state.hasMore)
    assertNull(state.error)
  }

  @Test
  fun toggleLinkActive_twiceBeforeThePatchFinishes_sendsOnePatch() {
    val vm = viewModel()
    vm.setVisible(true)
    vm.settle()
    val link = vm.uiState.value.links.first()
    val latch = CountDownLatch(1)
    gate = "patch" to latch

    vm.toggleLinkActive(link, nextActive = false)
    assertTrue(link.id in vm.uiState.value.togglingIds)
    vm.toggleLinkActive(link, nextActive = false)
    latch.countDown()
    awaitUntil { vm.uiState.value.togglingIds.isEmpty() }
    vm.settle()
    drain()

    assertEquals(1, http.recorded.count { it.request.method == "PATCH" })
  }

  @Test
  fun events_areBufferedUntilTheScreenCollects() {
    val vm = viewModel()
    vm.setVisible(true)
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
    vm.setVisible(true)
    vm.settle()

    vm.onSearchQueryChange("x".repeat(300))
    assertEquals(ValidationUtils.MAX_SEARCH_LENGTH, vm.uiState.value.searchQuery.length)
    awaitUntil { listRequests().size == 2 }

    assertEquals(200, ValidationUtils.MAX_SEARCH_LENGTH)
    assertEquals("x".repeat(200), listRequests().last().request.url.queryParameter("search"))
  }

  // --- L1: reloads that change nothing ---

  private fun loadedViewModel(): DashboardViewModel = viewModel().also {
    it.setVisible(true)
    it.settle()
  }

  /** Runs [block], lets it settle, and returns how many list requests it sent. */
  private fun DashboardViewModel.listRequestsDuring(block: DashboardViewModel.() -> Unit): Int {
    val before = listRequests().size
    block()
    settle()
    drain()
    settle()
    return listRequests().size - before
  }

  private fun DashboardViewModel.patchAndSettle(patch: LinkPatch, slug: String = "s1") {
    runBlocking { repo.patchLink("id-$slug", patch) }
    drain()
  }

  @Test
  fun reselectingUnchangedState_sendsNoRequests() {
    val vm = loadedViewModel()

    val sent = vm.listRequestsDuring {
      onStatusFilterChange(StatusFilter.ALL)
      onSortOptionChange(LinkSortOption.NEWEST)
      onTagFilterSelected(null)
      onSearchQueryChange("   ")
      Thread.sleep(50)
      main.dispatcher.scheduler.advanceTimeBy(1_000)
      submitSearchNow()
      clearSearch()
      resetAllFilters()
    }

    assertEquals(0, sent)
  }

  @Test
  fun searchEditedBackToTheLoadedQuery_andSubmittedAgain_sendsNoRequests() {
    val vm = loadedViewModel()
    vm.onSearchQueryChange("s1")
    vm.submitSearchNow()
    vm.settle()

    val sent = vm.listRequestsDuring {
      onSearchQueryChange("s1 ")
      onSearchQueryChange("s12")
      onSearchQueryChange("s1")
      main.dispatcher.scheduler.advanceTimeBy(1_000)
      submitSearchNow()
    }

    assertEquals(0, sent)
    assertEquals("s1", listRequests().last().request.url.queryParameter("search"))
  }

  @Test
  fun submitSearchNow_afterAFailedLoad_retries() {
    val vm = loadedViewModel()
    failOffset = "0"
    vm.refresh()
    vm.settle()
    assertNotNull(vm.uiState.value.error)
    failOffset = null

    assertEquals(1, vm.listRequestsDuring { submitSearchNow() })
    assertNull(vm.uiState.value.error)
  }

  @Test
  fun patchesThatCannotMoveTheLink_updateTheRowInPlace_withoutAReload() {
    val vm = loadedViewModel()

    fun row() = vm.uiState.value.links.single { it.slug == "s1" }

    assertEquals(0, vm.listRequestsDuring { patchAndSettle(LinkPatch(isActive = false, hasIsActive = true)) })
    assertFalse(row().isActive)
    assertEquals(0, vm.listRequestsDuring { patchAndSettle(LinkPatch(title = "Renamed", hasTitle = true)) })
    assertEquals("Renamed", row().title)
  }

  @Test
  fun patchesThatCanMoveTheLink_reloadOnce() {
    val cases: List<Pair<String, DashboardViewModel.() -> Unit>> = listOf(
      "isActive under ACTIVE_ONLY" to { onStatusFilterChange(StatusFilter.ACTIVE_ONLY) },
      "tags under a tag filter" to { onTagFilterSelected("docs") },
      "title under a search" to {
        onSearchQueryChange("s")
        submitSearchNow()
      },
      "slug under SLUG_ASC" to { onSortOptionChange(LinkSortOption.SLUG_ASC) },
      "any patch under RECENTLY_UPDATED" to { onSortOptionChange(LinkSortOption.RECENTLY_UPDATED) },
    )
    val patches = listOf(
      LinkPatch(isActive = false, hasIsActive = true),
      LinkPatch(tags = listOf("other"), hasTags = true),
      LinkPatch(title = "Renamed", hasTitle = true),
      LinkPatch(slug = "s1", hasSlug = true),
      LinkPatch(forwardQuery = false, hasForwardQuery = true),
    )
    cases.zip(patches).forEach { (case, patch) ->
      val vm = loadedViewModel()
      case.second(vm)
      vm.settle()

      assertEquals(case.first, 1, vm.listRequestsDuring { patchAndSettle(patch) })
    }
  }

  @Test
  fun mutationsWhileHidden_reloadOnceWhenShown() {
    val vm = loadedViewModel()
    vm.onStatusFilterChange(StatusFilter.ACTIVE_ONLY)
    vm.settle()
    vm.setVisible(false)

    val whileHidden = vm.listRequestsDuring {
      runBlocking {
        repo.createLink(CreateLinkRequest(targetUrl = "https://example.com/new"))
        repo.deleteLink("id-s2")
        repo.importLinks(
          listOf(ImportLinkInput(slug = "imp1", targetUrl = "https://example.com/i")),
          ImportConflictMode.SKIP,
        )
        repo.patchLink("id-s1", LinkPatch(isActive = false, hasIsActive = true))
      }
      drain()
    }
    assertEquals(0, whileHidden)

    assertEquals(1, vm.listRequestsDuring { setVisible(true) })
  }

  @Test
  fun eachHiddenMutationKind_marksStale() {
    val mutations: List<suspend RedirectRepository.() -> Unit> = listOf(
      { createLink(CreateLinkRequest(targetUrl = "https://example.com/new")) },
      { deleteLink("id-s2") },
      {
        importLinks(
          listOf(ImportLinkInput(slug = "imp1", targetUrl = "https://example.com/i")),
          ImportConflictMode.SKIP,
        )
      },
    )
    mutations.forEach { mutate ->
      val vm = loadedViewModel()
      vm.setVisible(false)
      assertEquals(0, vm.listRequestsDuring { runBlocking { repo.mutate() } })
      assertEquals(1, vm.listRequestsDuring { setVisible(true) })
    }
  }

  @Test
  fun showingAgainWithoutMutations_sendsNoRequests() {
    val vm = loadedViewModel()

    val sent = vm.listRequestsDuring {
      setVisible(false)
      setVisible(true)
      setVisible(true)
    }

    assertEquals(0, sent)
  }
}
