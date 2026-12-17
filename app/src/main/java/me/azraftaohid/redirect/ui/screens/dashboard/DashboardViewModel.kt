package me.azraftaohid.redirect.ui.screens.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.data.repository.LinksMutation
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.domain.model.LinkSortOption
import me.azraftaohid.redirect.domain.model.StatusFilter
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.domain.util.runSuspendCatching

data class DashboardUiState(
  val links: List<LinkRecord> = emptyList(),
  val total: Int = 0,
  val offset: Int = 0,
  val hasMore: Boolean = false,
  /** Only the initial empty-list spinner; page and filter loads keep the current list on screen. */
  val isLoading: Boolean = true,
  /** Any list request in flight; blocks paging until it settles. */
  val isFetching: Boolean = false,
  val isRefreshing: Boolean = false,
  val error: String? = null,
  val quickUrl: String = "",
  val isQuickShortening: Boolean = false,
  val quickError: String? = null,
  val searchQuery: String = "",
  val statusFilter: StatusFilter = StatusFilter.ALL,
  val sortOption: LinkSortOption = LinkSortOption.NEWEST,
  val activeTag: String? = null,
  val togglingIds: Set<String> = emptySet(),
  val isFormOpen: Boolean = false,
  val formTargetLink: LinkRecord? = null,
  val formInitialUrl: String = "",
  val isFormSubmitting: Boolean = false,
  val formError: String? = null,
  val qrTargetLink: LinkRecord? = null,
  val deleteTargetLink: LinkRecord? = null,
  val isDeleting: Boolean = false,
)

sealed interface DashboardEvent {
  data class LinkShortenedAndCopied(val link: LinkRecord, val shortUrl: String) : DashboardEvent
  data class ShowMessage(val text: String) : DashboardEvent
}

class DashboardViewModel(private val repository: RedirectRepository) : ViewModel() {
  private val _uiState = MutableStateFlow(DashboardUiState())
  val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

  // Buffered: a "…AndCopied" event survives while the screen is not collecting (§5.3).
  private val _events = Channel<DashboardEvent>(Channel.BUFFERED)
  val events: Flow<DashboardEvent> = _events.receiveAsFlow()

  private var searchDebounceJob: Job? = null

  /** The one list request in flight; each new fetch cancels it (§5.3). */
  private var fetchJob: Job? = null

  /** Set by a create: the reload it triggers shows the first page, where the new link is. */
  private var showFirstPageOnNextRefresh = false

  /** The trimmed search of the list on screen or in flight; the server trims it the same way. */
  private var lastRequestedSearch = ""

  private var isScreenVisible = false
  private var hasLoadedOnce = false

  /** A mutation arrived while the screen was hidden; the next [setVisible] reloads once. */
  private var isStale = false

  init {
    // Every successful mutation bumps linksRevision, which is the only refresh after create, patch or delete.
    viewModelScope.launch {
      var lastSeenVersion = repository.linksRevision.value.version
      repository.linksRevision.collect { rev ->
        if (rev.version <= lastSeenVersion) return@collect
        val isSingleStep = rev.version == lastSeenVersion + 1
        lastSeenVersion = rev.version
        onLinksMutated(rev.lastMutation, isSingleStep)
      }
    }
  }

  private fun onLinksMutated(mutation: LinksMutation?, isSingleStep: Boolean) {
    if (isSingleStep && mutation is LinksMutation.Updated) {
      val updated = mutation.link
      _uiState.update { state -> state.copy(links = state.links.map { if (it.id == updated.id) updated else it }) }
      if (!canChangeMembershipOrOrder(mutation.patch, _uiState.value)) return
    }
    if (mutation is LinksMutation.Created) showFirstPageOnNextRefresh = true
    // Skipped versions are unknown mutations: reload. Before the first load there is nothing to refresh.
    if (!hasLoadedOnce) return
    if (isScreenVisible) reload() else isStale = true
  }

  /** Whether [patch] can move a link into, out of, or within the current query's results. */
  private fun canChangeMembershipOrOrder(patch: LinkPatch, state: DashboardUiState): Boolean =
    state.sortOption == LinkSortOption.RECENTLY_UPDATED ||
      (state.sortOption == LinkSortOption.SLUG_ASC && patch.hasSlug) ||
      (state.statusFilter != StatusFilter.ALL && patch.hasIsActive) ||
      (state.activeTag != null && patch.hasTags) ||
      (state.searchQuery.isNotBlank() && (patch.hasSlug || patch.hasTargetUrl || patch.hasTitle || patch.hasTags))

  private fun reload() {
    if (showFirstPageOnNextRefresh) {
      showFirstPageOnNextRefresh = false
      _uiState.update { it.copy(offset = 0) }
    }
    fetchLinks(isRefresh = false)
  }

  /** Loads the first time the screen is shown, and reloads once if links changed while it was hidden. */
  fun setVisible(visible: Boolean) {
    isScreenVisible = visible
    if (!visible) return
    if (!hasLoadedOnce) {
      hasLoadedOnce = true
      showFirstPageOnNextRefresh = false
      fetchLinks(isRefresh = false)
    } else if (isStale) {
      reload()
    }
  }

  fun refresh() {
    fetchLinks(isRefresh = true)
  }

  fun onQuickUrlChange(value: String) {
    _uiState.update { it.copy(quickUrl = value, quickError = null) }
  }

  fun quickShorten() {
    if (_uiState.value.isQuickShortening) return
    val raw = _uiState.value.quickUrl
    val normalized = ValidationUtils.normalizeTargetUrlInput(raw)
    val serverBase = repository.session.value.config.baseUrl
    val err = ValidationUtils.validateTargetUrl(normalized, serverBase)
    if (err != null) {
      _uiState.update { it.copy(quickError = err) }
      return
    }
    _uiState.update { it.copy(isQuickShortening = true, quickError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.createLink(CreateLinkRequest(targetUrl = normalized)) }
        .onSuccess { created ->
          val shortUrl = ValidationUtils.buildShortUrl(serverBase, created.slug)
          _uiState.update { it.copy(quickUrl = "", isQuickShortening = false) }
          _events.send(DashboardEvent.LinkShortenedAndCopied(created, shortUrl))
        }
        .onFailure { e ->
          _uiState.update { it.copy(isQuickShortening = false, quickError = e.message ?: "Failed to shorten link.") }
        }
    }
  }

  fun onSearchQueryChange(query: String) {
    val clamped = query.take(ValidationUtils.MAX_SEARCH_LENGTH)
    _uiState.update { it.copy(searchQuery = clamped) }
    searchDebounceJob?.cancel()
    // Whitespace, or editing back to the loaded query, changes nothing the server sees.
    if (clamped.trim() == lastRequestedSearch) return
    searchDebounceJob = viewModelScope.launch {
      delay(400L)
      _uiState.update { it.copy(offset = 0) }
      fetchLinks(isRefresh = false, searchOverride = clamped)
    }
  }

  fun submitSearchNow() {
    searchDebounceJob?.cancel()
    val state = _uiState.value
    val isLoaded = state.searchQuery.trim() == lastRequestedSearch && state.error == null
    if (isLoaded && state.offset == 0 && !state.isFetching) return
    _uiState.update { it.copy(offset = 0) }
    fetchLinks(isRefresh = false, searchOverride = state.searchQuery)
  }

  fun clearSearch() {
    searchDebounceJob?.cancel()
    val state = _uiState.value
    val needsFetch = lastRequestedSearch.isNotEmpty() || state.offset != 0 || state.error != null
    if (state.searchQuery.isEmpty() && !needsFetch) return
    _uiState.update { it.copy(searchQuery = "", offset = if (needsFetch) 0 else it.offset) }
    if (needsFetch) fetchLinks(isRefresh = false, searchOverride = "")
  }

  fun onStatusFilterChange(filter: StatusFilter) {
    if (filter == _uiState.value.statusFilter) return
    _uiState.update { it.copy(statusFilter = filter, offset = 0) }
    fetchLinks(isRefresh = false)
  }

  fun onSortOptionChange(option: LinkSortOption) {
    if (option == _uiState.value.sortOption) return
    _uiState.update { it.copy(sortOption = option, offset = 0) }
    fetchLinks(isRefresh = false)
  }

  fun onTagFilterSelected(tag: String?) {
    val activeTag = _uiState.value.activeTag
    val next = if (activeTag == tag) null else tag
    if (next == activeTag) return
    _uiState.update { it.copy(activeTag = next, offset = 0) }
    fetchLinks(isRefresh = false)
  }

  fun resetAllFilters() {
    searchDebounceJob?.cancel()
    val state = _uiState.value
    val isDefault = state.searchQuery.isEmpty() &&
      state.statusFilter == StatusFilter.ALL &&
      state.sortOption == LinkSortOption.NEWEST &&
      state.activeTag == null &&
      state.offset == 0
    if (isDefault && lastRequestedSearch.isEmpty() && state.error == null) return
    _uiState.update {
      it.copy(
        searchQuery = "",
        statusFilter = StatusFilter.ALL,
        sortOption = LinkSortOption.NEWEST,
        activeTag = null,
        offset = 0,
      )
    }
    fetchLinks(isRefresh = false, searchOverride = "")
  }

  // Paging never supersedes a load: the offset moves only when the new page arrives.
  private fun isPagingBlocked(state: DashboardUiState): Boolean =
    state.isFetching || state.isLoading || state.isRefreshing || fetchJob?.isActive == true

  fun nextPage() {
    val state = _uiState.value
    if (isPagingBlocked(state) || !state.hasMore) return
    fetchLinks(isRefresh = false, offsetOverride = state.offset + ValidationUtils.PAGE_SIZE)
  }

  fun previousPage() {
    val state = _uiState.value
    if (isPagingBlocked(state) || state.offset <= 0) return
    fetchLinks(isRefresh = false, offsetOverride = maxOf(0, state.offset - ValidationUtils.PAGE_SIZE))
  }

  fun toggleLinkActive(link: LinkRecord, nextActive: Boolean) {
    if (link.id in _uiState.value.togglingIds) return
    _uiState.update { it.copy(togglingIds = it.togglingIds + link.id) }
    viewModelScope.launch {
      runSuspendCatching {
        repository.patchLink(id = link.id, patch = LinkPatch(isActive = nextActive, hasIsActive = true))
      }
        .onSuccess { updated ->
          _uiState.update { state ->
            state.copy(
              togglingIds = state.togglingIds - link.id,
              links = state.links.map { if (it.id == updated.id) updated else it },
            )
          }
        }
        .onFailure { e ->
          _uiState.update { it.copy(togglingIds = it.togglingIds - link.id) }
          _events.send(DashboardEvent.ShowMessage(e.message ?: "Failed to update link status."))
        }
    }
  }

  fun openCreateForm() {
    val draftUrl = _uiState.value.quickUrl.trim()
    val prefill = if (draftUrl.isNotEmpty()) ValidationUtils.normalizeTargetUrlInput(draftUrl) else ""
    _uiState.update {
      it.copy(
        isFormOpen = true,
        formTargetLink = null,
        formInitialUrl = prefill,
        formError = null,
      )
    }
  }

  fun openEditForm(link: LinkRecord) {
    _uiState.update {
      it.copy(
        isFormOpen = true,
        formTargetLink = link,
        formInitialUrl = "",
        formError = null,
      )
    }
  }

  fun closeForm() {
    _uiState.update {
      it.copy(isFormOpen = false, formTargetLink = null, formError = null, isFormSubmitting = false)
    }
  }

  fun createFromForm(request: CreateLinkRequest) {
    if (_uiState.value.isFormSubmitting) return
    _uiState.update { it.copy(isFormSubmitting = true, formError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.createLink(request) }
        .onSuccess { created ->
          val shortUrl = ValidationUtils.buildShortUrl(repository.session.value.config.baseUrl, created.slug)
          _uiState.update { it.copy(isFormOpen = false, isFormSubmitting = false, quickUrl = "") }
          _events.send(DashboardEvent.LinkShortenedAndCopied(created, shortUrl))
        }
        .onFailure { e ->
          _uiState.update { it.copy(isFormSubmitting = false, formError = e.message ?: "Failed to create link.") }
        }
    }
  }

  fun patchFromForm(id: String, patch: LinkPatch) {
    if (_uiState.value.isFormSubmitting) return
    _uiState.update { it.copy(isFormSubmitting = true, formError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.patchLink(id, patch) }
        .onSuccess { updated ->
          _uiState.update { state ->
            state.copy(
              isFormOpen = false,
              isFormSubmitting = false,
              formTargetLink = null,
              links = state.links.map { if (it.id == updated.id) updated else it },
            )
          }
          _events.send(DashboardEvent.ShowMessage("Updated /${updated.slug}"))
        }
        .onFailure { e ->
          _uiState.update { it.copy(isFormSubmitting = false, formError = e.message ?: "Failed to update link.") }
        }
    }
  }

  fun openQrModal(link: LinkRecord) {
    _uiState.update { it.copy(qrTargetLink = link) }
  }

  fun closeQrModal() {
    _uiState.update { it.copy(qrTargetLink = null) }
  }

  fun requestDelete(link: LinkRecord) {
    _uiState.update { it.copy(deleteTargetLink = link) }
  }

  fun cancelDelete() {
    _uiState.update { it.copy(deleteTargetLink = null, isDeleting = false) }
  }

  fun confirmDelete() {
    if (_uiState.value.isDeleting) return
    val target = _uiState.value.deleteTargetLink ?: return
    _uiState.update { it.copy(isDeleting = true) }
    viewModelScope.launch {
      runSuspendCatching { repository.deleteLink(target.id) }
        .onSuccess {
          _uiState.update { it.copy(deleteTargetLink = null, isDeleting = false) }
          _events.send(DashboardEvent.ShowMessage("Deleted /${target.slug}"))
        }
        .onFailure { e ->
          _uiState.update { it.copy(deleteTargetLink = null, isDeleting = false) }
          _events.send(DashboardEvent.ShowMessage(e.message ?: "Failed to delete link."))
        }
    }
  }

  private fun fetchLinks(isRefresh: Boolean, searchOverride: String? = null, offsetOverride: Int? = null) {
    fetchJob?.cancel()
    val state = _uiState.value
    val effectiveSearch = searchOverride ?: state.searchQuery
    lastRequestedSearch = effectiveSearch.trim()
    isStale = false
    // Set before launching, so a second tap in the same frame already sees the load.
    _uiState.update {
      it.copy(
        isFetching = true,
        isLoading = !isRefresh && it.links.isEmpty(),
        isRefreshing = isRefresh,
        error = null,
      )
    }
    // Lazy: fetchJob must name this job before its body can run (Main.immediate runs it inline).
    val newJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
      val job = coroutineContext.job

      // A superseded job must not clear the flags of the job that replaced it.
      fun commit(transform: (DashboardUiState) -> DashboardUiState) {
        if (fetchJob === job) _uiState.update(transform)
      }

      var offset = offsetOverride ?: state.offset
      while (true) {
        val result = runSuspendCatching {
          repository.listLinks(
            search = effectiveSearch,
            tag = state.activeTag,
            statusFilter = state.statusFilter,
            sortOption = state.sortOption,
            limit = ValidationUtils.PAGE_SIZE,
            offset = offset,
          )
        }
        val res = result.getOrElse { e ->
          commit {
            it.copy(
              isFetching = false,
              isLoading = false,
              isRefreshing = false,
              error = e.message ?: "Failed to load links.",
            )
          }
          return@launch
        }
        if (res.data.isEmpty() && offset > 0) {
          // For example links were deleted: show the empty state, or jump straight to the new last page.
          val total = res.pagination.total
          if (total <= 0) {
            commit {
              it.copy(
                links = emptyList(),
                total = 0,
                offset = 0,
                hasMore = false,
                isFetching = false,
                isLoading = false,
                isRefreshing = false,
                error = null,
              )
            }
            return@launch
          }
          val lastPageOffset = ((total - 1) / ValidationUtils.PAGE_SIZE) * ValidationUtils.PAGE_SIZE
          // Strictly decreasing, so a server that reports empty data below its total cannot loop forever.
          if (lastPageOffset < offset) {
            offset = lastPageOffset
            continue
          }
        }
        commit {
          it.copy(
            links = res.data,
            total = res.pagination.total,
            offset = res.pagination.offset,
            hasMore = res.pagination.hasMore,
            isFetching = false,
            isLoading = false,
            isRefreshing = false,
            error = null,
          )
        }
        return@launch
      }
    }
    fetchJob = newJob
    newJob.start()
  }
}
