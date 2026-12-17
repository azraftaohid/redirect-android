package me.azraftaohid.redirect.ui.screens.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.domain.util.SharedPayload
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.domain.util.runSuspendCatching

data class ShareUiState(
  val url: String = "",
  val title: String = "",
  val customSlug: String = "",
  val existingMatch: LinkRecord? = null,
  val isCheckingDuplicate: Boolean = false,
  val isSubmitting: Boolean = false,
  val error: String? = null,
  val createdLink: LinkRecord? = null,
)

sealed interface ShareEvent {
  data class CreatedAndCopied(val shortUrl: String) : ShareEvent
}

class ShareViewModel(private val repository: RedirectRepository) : ViewModel() {
  private val _uiState = MutableStateFlow(ShareUiState())
  val uiState: StateFlow<ShareUiState> = _uiState.asStateFlow()

  // Buffered: a "…AndCopied" event survives while the screen is not collecting (§5.3).
  private val _events = Channel<ShareEvent>(Channel.BUFFERED)
  val events: Flow<ShareEvent> = _events.receiveAsFlow()

  private var duplicateJob: Job? = null
  private var lastCheckedUrl: String? = null

  fun applyIncomingShare(payload: SharedPayload) {
    duplicateJob?.cancel()
    lastCheckedUrl = null
    _uiState.update {
      ShareUiState(
        url = payload.url,
        title = payload.title,
      )
    }
    if (payload.url.isNotBlank()) {
      checkDuplicateIfNeeded()
    }
  }

  /** Never sends a request: the duplicate lookup runs only on focus loss, the keyboard action, or a share (M1). */
  fun onUrlChange(value: String) {
    _uiState.update { it.copy(url = value, error = null) }
    if (ValidationUtils.normalizeTargetUrlInput(value) != lastCheckedUrl) {
      duplicateJob?.cancel()
      lastCheckedUrl = null
      _uiState.update { it.copy(existingMatch = null, isCheckingDuplicate = false) }
    }
  }

  /** Looks up an existing link for the current URL once per complete, normalized address. */
  fun checkDuplicateIfNeeded() {
    val normalized = ValidationUtils.normalizeTargetUrlInput(_uiState.value.url)
    val serverBase = repository.session.value.config.baseUrl
    if (!ValidationUtils.isEligibleForDuplicateCheck(normalized, serverBase)) {
      duplicateJob?.cancel()
      _uiState.update { it.copy(isCheckingDuplicate = false, existingMatch = null) }
      return
    }
    if (normalized == lastCheckedUrl) return
    duplicateJob?.cancel()
    lastCheckedUrl = normalized
    _uiState.update { it.copy(isCheckingDuplicate = true, existingMatch = null) }
    duplicateJob = viewModelScope.launch {
      // The duplicate hint is best effort: a failure only hides it, and a later check may retry.
      runSuspendCatching { repository.listLinks(targetUrl = normalized, limit = 1) }
        .onSuccess { page ->
          if (ValidationUtils.normalizeTargetUrlInput(_uiState.value.url) == normalized) {
            _uiState.update { it.copy(isCheckingDuplicate = false, existingMatch = page.data.firstOrNull()) }
          }
        }
        .onFailure {
          if (lastCheckedUrl == normalized) lastCheckedUrl = null
          _uiState.update { it.copy(isCheckingDuplicate = false, existingMatch = null) }
        }
    }
  }

  fun onTitleChange(value: String) {
    if (value.length <= ValidationUtils.MAX_TITLE_LENGTH) {
      _uiState.update { it.copy(title = value) }
    }
  }

  fun onSlugChange(value: String) {
    _uiState.update { it.copy(customSlug = value, error = null) }
  }

  fun generateSlug() {
    _uiState.update {
      it.copy(customSlug = ValidationUtils.generateValidRandomSlug(), error = null)
    }
  }

  fun resetForAnother() {
    duplicateJob?.cancel()
    lastCheckedUrl = null
    _uiState.value = ShareUiState()
  }

  fun shorten() {
    val state = _uiState.value
    if (state.isSubmitting) return
    // A late duplicate hint must not land on top of the submission. An unfinished lookup may run again later.
    if (duplicateJob?.isActive == true) lastCheckedUrl = null
    duplicateJob?.cancel()
    _uiState.update { it.copy(isCheckingDuplicate = false) }
    val serverBase = repository.session.value.config.baseUrl
    val normalized = ValidationUtils.normalizeTargetUrlInput(state.url)
    val urlErr = ValidationUtils.validateTargetUrl(normalized, serverBase)
    if (urlErr != null) {
      _uiState.update { it.copy(error = urlErr) }
      return
    }
    val slugTrimmed = state.customSlug.trim()
    if (slugTrimmed.isNotEmpty()) {
      val slugErr = ValidationUtils.validateSlug(slugTrimmed)
      if (slugErr != null) {
        _uiState.update { it.copy(error = slugErr) }
        return
      }
    }

    _uiState.update { it.copy(isSubmitting = true, error = null) }
    viewModelScope.launch {
      runSuspendCatching {
        repository.createLink(
          CreateLinkRequest(
            targetUrl = normalized,
            slug = slugTrimmed.ifEmpty { null },
            title = state.title.trim().ifEmpty { null },
          ),
        )
      }
        .onSuccess { created ->
          val shortUrl = ValidationUtils.buildShortUrl(serverBase, created.slug)
          lastCheckedUrl = null
          _uiState.update { it.copy(isSubmitting = false, createdLink = created, error = null) }
          _events.send(ShareEvent.CreatedAndCopied(shortUrl))
        }
        .onFailure { e ->
          _uiState.update { it.copy(isSubmitting = false, error = e.message ?: "Failed to create short link.") }
        }
    }
  }
}
