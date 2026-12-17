package me.azraftaohid.redirect.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.SessionState

/** Owns the ViewModels of one session period, identified by [SessionState.epoch]. */
class SessionScope(val epoch: Int) : ViewModelStoreOwner {
  override val viewModelStore: ViewModelStore = ViewModelStore()
}

/**
 * The UI reads [session] and [sessionScope] together, so it never renders a new session
 * with the previous session's ViewModels.
 */
data class AppUiState(val session: SessionState, val sessionScope: SessionScope)

/**
 * [monotonicMillis] is a monotonic clock for the re-check backoff; tests inject a fake one. It is not
 * `SystemClock` because ViewModels must not depend on `android.*` (rule R7).
 */
class AppViewModel(
  private val repository: RedirectRepository,
  private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : ViewModel() {
  private var currentScope = SessionScope(repository.session.value.epoch)

  private val _uiState = MutableStateFlow(AppUiState(repository.session.value, currentScope))
  val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

  /** The running principal re-verification, if any. Cancelled when the session's epoch changes. */
  internal var refreshPrincipalJob: Job? = null
    private set

  /** Automatic re-checks that ended without a principal since the last success or session change (audit L3). */
  internal var consecutiveRefreshFailures = 0
    private set

  /** No automatic re-check starts before this [monotonicMillis] time. */
  internal var nextRefreshAllowedAtMs = 0L
    private set

  init {
    viewModelScope.launch { repository.session.collect(::onSessionChanged) }
    // drop(1): react to the next successful request, not to the count at subscription time.
    viewModelScope.launch { repository.authenticatedSuccessVersion.drop(1).collect { maybeRefreshPrincipal() } }
    viewModelScope.launch { repository.ensureBootstrapped() }
  }

  private fun onSessionChanged(session: SessionState) {
    if (session.epoch != currentScope.epoch) {
      // Clear first: the previous session's ViewModels and their jobs end before the UI moves on.
      refreshPrincipalJob?.cancel()
      refreshPrincipalJob = null
      currentScope.viewModelStore.clear()
      currentScope = SessionScope(session.epoch)
      resetRefreshBackoff()
    } else if (session.principal != null) {
      resetRefreshBackoff()
    }
    _uiState.value = AppUiState(session, currentScope)
  }

  /**
   * An unknown principal (offline launch, Access or KV problem at bootstrap) is re-verified after the next
   * successful authenticated request (§5.1). Dismissing a banner is not a success and triggers nothing.
   *
   * The first re-check runs at once. Each one that still leaves the principal unknown doubles the wait before the
   * next (15 s up to 5 min), so a failing `/auth/verify` does not follow every successful request (audit L3).
   * Settings' manual Re-verify calls the repository directly and is not throttled.
   */
  private fun maybeRefreshPrincipal() {
    val session = repository.session.value
    val needsPrincipal = session.isAuthenticated && !session.isBootstrapping && session.principal == null
    if (!needsPrincipal || refreshPrincipalJob?.isActive == true) return
    if (monotonicMillis() < nextRefreshAllowedAtMs) return
    val epoch = session.epoch
    refreshPrincipalJob = viewModelScope.launch {
      repository.refreshPrincipal()
      val after = repository.session.value
      // A session change during the call has already reset the backoff; do not count against the new session.
      if (after.epoch != epoch) return@launch
      if (after.principal != null) {
        resetRefreshBackoff()
      } else {
        consecutiveRefreshFailures++
        val shift = (consecutiveRefreshFailures - 1).coerceAtMost(MAX_BACKOFF_SHIFT)
        nextRefreshAllowedAtMs = monotonicMillis() + minOf(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl shift)
      }
    }
  }

  private fun resetRefreshBackoff() {
    consecutiveRefreshFailures = 0
    nextRefreshAllowedAtMs = 0L
  }

  fun dismissAccessBanner() {
    repository.dismissAccessBanner()
  }

  fun dismissKvWarning() {
    repository.dismissKvWarning()
  }

  override fun onCleared() {
    currentScope.viewModelStore.clear()
  }

  private companion object {
    const val INITIAL_BACKOFF_MS = 15_000L
    const val MAX_BACKOFF_MS = 300_000L

    // 15 s shl 5 = 480 s, so the 300 s cap is reached on the sixth failure: 15, 30, 60, 120, 240, 300 s.
    const val MAX_BACKOFF_SHIFT = 5
  }
}
