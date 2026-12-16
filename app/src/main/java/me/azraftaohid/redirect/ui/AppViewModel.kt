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

class AppViewModel(private val repository: RedirectRepository) : ViewModel() {
  private var currentScope = SessionScope(repository.session.value.epoch)

  private val _uiState = MutableStateFlow(AppUiState(repository.session.value, currentScope))
  val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

  /** The running principal re-verification, if any. Cancelled when the session's epoch changes. */
  internal var refreshPrincipalJob: Job? = null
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
    }
    _uiState.value = AppUiState(session, currentScope)
  }

  /**
   * An unknown principal (offline launch, Access or KV problem at bootstrap) is re-verified after the next
   * successful authenticated request (§5.1). Dismissing a banner is not a success and triggers nothing.
   */
  private fun maybeRefreshPrincipal() {
    val session = repository.session.value
    val needsPrincipal = session.isAuthenticated && !session.isBootstrapping && session.principal == null
    if (!needsPrincipal || refreshPrincipalJob?.isActive == true) return
    refreshPrincipalJob = viewModelScope.launch { repository.refreshPrincipal() }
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
}
