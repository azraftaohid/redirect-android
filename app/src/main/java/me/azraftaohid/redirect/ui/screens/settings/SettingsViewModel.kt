package me.azraftaohid.redirect.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.CreateTokenRequest
import me.azraftaohid.redirect.domain.model.TokenInfo
import me.azraftaohid.redirect.domain.util.TransferUtils
import me.azraftaohid.redirect.domain.util.runSuspendCatching
import me.azraftaohid.redirect.platform.DocumentStore
import kotlin.coroutines.cancellation.CancellationException

data class RevealedToken(val title: String, val token: String, val preview: String)

data class SettingsUiState(
  val tokens: List<TokenInfo> = emptyList(),
  val isLoadingTokens: Boolean = false,
  val tokensError: String? = null,
  val tokensBannerMessage: String? = null,
  val isCreateTokenOpen: Boolean = false,
  val isCreatingToken: Boolean = false,
  val createTokenError: String? = null,
  val revealedToken: RevealedToken? = null,
  val showRotateConfirm: Boolean = false,
  val isRotating: Boolean = false,
  val revokeTarget: TokenInfo? = null,
  val isRevoking: Boolean = false,
  val showRevokeAllConfirm: Boolean = false,
  val isRevokingAll: Boolean = false,
  val isReverifying: Boolean = false,
  val isSigningOut: Boolean = false,
  val isExporting: Boolean = false,
  val exportStatusMessage: String? = null,
)

sealed interface SettingsEvent {
  data class ShowMessage(val text: String) : SettingsEvent
}

/** Session actions, token management, and export. Import lives in [ImportViewModel]. */
class SettingsViewModel(private val repository: RedirectRepository, private val documents: DocumentStore) :
  ViewModel() {
  private val _uiState = MutableStateFlow(SettingsUiState())
  val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

  private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
  val events: Flow<SettingsEvent> = _events.receiveAsFlow()

  private var tokensJob: Job? = null
  private var exportJob: Job? = null
  private var signOutJob: Job? = null

  private var principalWatchJob: Job? = null

  /**
   * Starts loading tokens once Settings is shown; idempotent. Tokens follow the principal: an offline launch has none,
   * and the list loads once it is verified (audit §3.1). Nothing is fetched on launch or share (E1).
   */
  fun onScreenEntered() {
    if (principalWatchJob != null) return
    principalWatchJob = viewModelScope.launch {
      repository.session
        .map { it.principal?.kind }
        .distinctUntilChanged()
        .collect { kind ->
          if (canManageTokens(kind)) {
            refreshTokens(force = true)
          } else {
            tokensJob?.cancel()
            _uiState.update { it.copy(tokens = emptyList(), isLoadingTokens = false, tokensError = null) }
          }
        }
    }
  }

  /**
   * Loads the token list. A manual refresh is ignored while a load is running (audit L2); [force] supersedes the
   * running load, so a refresh after a mutation is never dropped.
   */
  fun refreshTokens(force: Boolean = false) {
    if (!canManageTokens(repository.session.value.principal?.kind)) return
    if (!force && (_uiState.value.isLoadingTokens || tokensJob?.isActive == true)) return
    tokensJob?.cancel()
    _uiState.update { it.copy(isLoadingTokens = true, tokensError = null) }
    tokensJob = viewModelScope.launch {
      runSuspendCatching { repository.listTokens() }
        .onSuccess { list -> _uiState.update { it.copy(tokens = list, isLoadingTokens = false) } }
        .onFailure { e ->
          _uiState.update { it.copy(isLoadingTokens = false, tokensError = e.message ?: "Failed to load API tokens.") }
        }
    }
  }

  /** Re-runs verification when the principal is unknown, for example after an offline launch (§5.1). */
  fun reverify() {
    if (_uiState.value.isReverifying) return
    _uiState.update { it.copy(isReverifying = true) }
    viewModelScope.launch {
      try {
        repository.refreshPrincipal()
      } finally {
        _uiState.update { it.copy(isReverifying = false) }
      }
    }
  }

  fun dismissTokensBanner() {
    _uiState.update { it.copy(tokensBannerMessage = null) }
  }

  fun openCreateToken() {
    _uiState.update { it.copy(isCreateTokenOpen = true, createTokenError = null) }
  }

  fun closeCreateToken() {
    _uiState.update { it.copy(isCreateTokenOpen = false, createTokenError = null, isCreatingToken = false) }
  }

  fun createToken(name: String, expiresAtIso: String?) {
    if (_uiState.value.isCreatingToken) return
    val trimmed = name.trim()
    if (trimmed.isEmpty() || trimmed.length > 64) {
      _uiState.update { it.copy(createTokenError = "Token name must be 1–64 characters.") }
      return
    }
    _uiState.update { it.copy(isCreatingToken = true, createTokenError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.createToken(CreateTokenRequest(name = trimmed, expiresAt = expiresAtIso)) }
        .onSuccess { created ->
          _uiState.update {
            it.copy(
              isCreateTokenOpen = false,
              isCreatingToken = false,
              revealedToken = RevealedToken(
                title = "Token Created: ${created.name}",
                token = created.token,
                preview = created.preview,
              ),
            )
          }
          refreshTokens(force = true)
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(isCreatingToken = false, createTokenError = e.message ?: "Failed to create token.")
          }
        }
    }
  }

  fun dismissRevealedToken() {
    _uiState.update { it.copy(revealedToken = null) }
  }

  fun requestRotateInitial() {
    _uiState.update { it.copy(showRotateConfirm = true) }
  }

  fun cancelRotateInitial() {
    _uiState.update { it.copy(showRotateConfirm = false) }
  }

  fun confirmRotateInitial() {
    if (_uiState.value.isRotating) return
    _uiState.update { it.copy(isRotating = true) }
    viewModelScope.launch {
      runSuspendCatching { repository.rotateInitialToken() }
        .onSuccess { rotated ->
          _uiState.update {
            it.copy(
              showRotateConfirm = false,
              isRotating = false,
              revealedToken = RevealedToken(
                title = "Initial Token Rotated",
                token = rotated.token,
                preview = rotated.preview,
              ),
            )
          }
          refreshTokens(force = true)
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              showRotateConfirm = false,
              isRotating = false,
              tokensError = e.message ?: "Failed to rotate initial token.",
            )
          }
        }
    }
  }

  fun requestRevoke(token: TokenInfo) {
    _uiState.update { it.copy(revokeTarget = token) }
  }

  fun cancelRevoke() {
    _uiState.update { it.copy(revokeTarget = null, isRevoking = false) }
  }

  fun confirmRevoke() {
    if (_uiState.value.isRevoking) return
    val target = _uiState.value.revokeTarget ?: return
    _uiState.update { it.copy(isRevoking = true) }
    viewModelScope.launch {
      runSuspendCatching { repository.revokeToken(target.id) }
        .onSuccess {
          _uiState.update { it.copy(revokeTarget = null, isRevoking = false) }
          if (target.id == repository.session.value.principal?.id) {
            // Revoking the token in use is an explicit sign-out (§5.2); the epoch change clears this ViewModel.
            repository.signOut()
          } else {
            refreshTokens(force = true)
          }
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(revokeTarget = null, isRevoking = false, tokensError = e.message ?: "Failed to revoke token.")
          }
        }
    }
  }

  /** Ends the session. The epoch change then clears this ViewModel. */
  fun signOut() {
    if (_uiState.value.isSigningOut || signOutJob?.isActive == true) return
    _uiState.update { it.copy(isSigningOut = true) }
    signOutJob = viewModelScope.launch {
      try {
        repository.signOut()
      } finally {
        _uiState.update { it.copy(isSigningOut = false) }
      }
    }
  }

  fun saveZeroTrustHeaders(clientId: String, clientSecret: String) {
    viewModelScope.launch {
      repository.updateZeroTrustHeaders(clientId, clientSecret).onFailure { e ->
        _events.send(SettingsEvent.ShowMessage(e.message ?: "Failed to save Zero Trust headers."))
      }
    }
  }

  fun requestRevokeAll() {
    _uiState.update { it.copy(showRevokeAllConfirm = true) }
  }

  fun cancelRevokeAll() {
    _uiState.update { it.copy(showRevokeAllConfirm = false, isRevokingAll = false) }
  }

  fun confirmRevokeAll() {
    if (_uiState.value.isRevokingAll) return
    _uiState.update { it.copy(isRevokingAll = true, tokensError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.revokeAllTokens() }
        .onSuccess { res ->
          val msg = if (res.truncated) {
            "Revoked ${res.count} custom tokens. Additional tokens remain; run Revoke All Custom again to clear them."
          } else {
            "Revoked ${res.count} custom token${if (res.count == 1) "" else "s"}."
          }
          _uiState.update { it.copy(showRevokeAllConfirm = false, isRevokingAll = false, tokensBannerMessage = msg) }
          refreshTokens(force = true)
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              showRevokeAllConfirm = false,
              isRevokingAll = false,
              tokensError = e.message ?: "Failed to revoke custom tokens.",
            )
          }
        }
    }
  }

  /**
   * Exports every link to the document at [uri] (§6.3). Runs in [viewModelScope], so it survives tab switches and
   * rotation. Each page is written to a staged file on `Dispatchers.IO` as it arrives, and the document is replaced
   * only once every page has been written.
   */
  fun exportTo(uri: String) {
    if (exportJob?.isActive == true) return
    exportJob = viewModelScope.launch {
      _uiState.update { it.copy(isExporting = true, exportStatusMessage = "Fetching links…") }
      val result = try {
        runSuspendCatching { streamExport(uri) }
      } catch (e: CancellationException) {
        // Cancellation is not an export failure: no status message (§5.3).
        _uiState.update { it.copy(isExporting = false, exportStatusMessage = null) }
        throw e
      }
      val message = result.fold(
        onSuccess = { count -> "Exported $count links." },
        onFailure = { e -> e.message ?: "Export failed." },
      )
      _uiState.update { it.copy(isExporting = false, exportStatusMessage = message) }
      _events.send(SettingsEvent.ShowMessage(if (result.isSuccess) "Links exported to JSON" else message))
    }
  }

  /**
   * Streams the export into a staged copy of [uri] and commits it; returns the number of links written. Any failure
   * or cancellation, including a session end that cancels this scope, aborts the staged copy, which also deletes the
   * document the picker created, so no empty or truncated file is left behind.
   */
  private suspend fun streamExport(uri: String): Int {
    var staged: DocumentStore.StagedWriter? = null
    var committed = false
    try {
      val document = documents.openStagedWriter(uri)
        .getOrElse { e -> throw ExportWriteException(e.message ?: "Failed to open the export file.") }
        .also { staged = it }
      val json = TransferUtils.ExportJsonWriter(document.writer)
      var total: Int? = null
      repository.exportAll(
        onTotalKnown = { known ->
          total = known
          _uiState.update { it.copy(exportStatusMessage = exportProgress(fetched = 0, total = known)) }
        },
        onPage = { exportedAt, links, fetched ->
          withContext(Dispatchers.IO) {
            if (!json.isStarted) json.start(exportedAt)
            json.append(links)
          }
          _uiState.update { it.copy(exportStatusMessage = exportProgress(fetched, total)) }
        },
      )
      withContext(Dispatchers.IO) { json.finish() }
      document.commit().getOrElse { e -> throw ExportWriteException(e.message ?: "Failed to write export file.") }
      committed = true
      return json.count
    } finally {
      if (!committed) {
        withContext(NonCancellable) {
          // Without a staged copy (open failed or was cancelled), only the picker's empty document is left.
          val open = staged
          if (open != null) open.abort() else documents.delete(uri)
        }
      }
    }
  }

  private fun exportProgress(fetched: Int, total: Int?): String =
    if (total != null && fetched <= total) "Fetched $fetched of $total links…" else "Fetched $fetched links…"

  private class ExportWriteException(message: String) : Exception(message)

  companion object {
    fun canManageTokens(principalKind: String?): Boolean = principalKind == "env" || principalKind == "initial"
  }
}
