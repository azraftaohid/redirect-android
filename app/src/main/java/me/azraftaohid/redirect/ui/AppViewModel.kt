package me.azraftaohid.redirect.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

  private var refreshPrincipalJob: Job? = null

  init {
    viewModelScope.launch { repository.session.collect(::onSessionChanged) }
    viewModelScope.launch { repository.ensureBootstrapped() }
  }

  private fun onSessionChanged(session: SessionState) {
    if (session.epoch != currentScope.epoch) {
      // Clear first: the previous session's ViewModels and their jobs end before the UI moves on.
      currentScope.viewModelStore.clear()
      currentScope = SessionScope(session.epoch)
    }
    _uiState.value = AppUiState(session, currentScope)
    maybeRefreshPrincipal(session)
  }

  /**
   * An unknown principal (offline launch, Access or KV problem at bootstrap) is re-verified once the problem flag
   * is gone, which happens on the next successful authenticated request.
   */
  private fun maybeRefreshPrincipal(session: SessionState) {
    val needsPrincipal = session.isAuthenticated && !session.isBootstrapping && session.principal == null
    val blocked = session.connectivityError != null || session.accessExpired || session.kvPropagationWarning != null
    if (!needsPrincipal || blocked || refreshPrincipalJob?.isActive == true) return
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
