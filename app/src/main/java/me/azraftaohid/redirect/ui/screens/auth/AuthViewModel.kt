package me.azraftaohid.redirect.ui.screens.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.SessionState

sealed interface PingStatus {
  data object Sent : PingStatus

  data class Failed(val message: String) : PingStatus
}

/**
 * The non-secret part of the sign-in form. The API token and the Zero Trust client secret stay in the composable
 * and are passed in on submit, so they never sit in ViewModel state.
 */
data class AuthUiState(
  val baseUrl: String = "",
  val cfClientId: String = "",
  val zeroTrustExpanded: Boolean = false,
  /** The latest connect attempt was intercepted by Cloudflare Access (or answered with HTML). */
  val connectNeedsZeroTrust: Boolean = false,
  val kvHelpExpanded: Boolean = false,
  val isPinging: Boolean = false,
  val pingStatus: PingStatus? = null,
)

/** Signed-out period only: the session store holding it is cleared when sign-in succeeds. */
class AuthViewModel(private val repository: RedirectRepository) : ViewModel() {
  val session: StateFlow<SessionState> = repository.session

  private val _uiState = MutableStateFlow(
    repository.session.value.config.let { config ->
      AuthUiState(
        baseUrl = config.baseUrl,
        cfClientId = config.cfAccessClientId,
        zeroTrustExpanded = config.hasZeroTrust,
      )
    },
  )
  val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

  private var connectJob: Job? = null
  private var pingJob: Job? = null

  fun onBaseUrlChange(value: String) {
    _uiState.update { it.copy(baseUrl = value) }
  }

  fun onCfClientIdChange(value: String) {
    _uiState.update { it.copy(cfClientId = value) }
  }

  fun toggleZeroTrust() {
    _uiState.update { it.copy(zeroTrustExpanded = !it.zeroTrustExpanded) }
  }

  fun expandZeroTrust() {
    _uiState.update { it.copy(zeroTrustExpanded = true) }
  }

  fun toggleKvHelp() {
    _uiState.update { it.copy(kvHelpExpanded = !it.kvHelpExpanded) }
  }

  /** A successful sign-in changes the session epoch, which clears this ViewModel. */
  fun connect(apiToken: String, cfClientSecret: String) {
    if (connectJob?.isActive == true) return
    val state = _uiState.value
    _uiState.update { it.copy(connectNeedsZeroTrust = false) }
    connectJob = viewModelScope.launch {
      val result = repository.connect(state.baseUrl, apiToken, state.cfClientId, cfClientSecret)
      if (result.exceptionOrNull() is AccessSessionExpiredException) {
        _uiState.update { it.copy(connectNeedsZeroTrust = true) }
      }
    }
  }

  fun pingForInitialToken(cfClientSecret: String) {
    if (pingJob?.isActive == true) return
    val state = _uiState.value
    pingJob = viewModelScope.launch {
      _uiState.update { it.copy(isPinging = true, pingStatus = null) }
      val result = repository.pingForInitialToken(state.baseUrl, state.cfClientId, cfClientSecret)
      _uiState.update {
        it.copy(
          isPinging = false,
          pingStatus = result.fold(
            onSuccess = { PingStatus.Sent },
            onFailure = { e -> PingStatus.Failed(e.message ?: "Ping failed.") },
          ),
        )
      }
    }
  }
}
