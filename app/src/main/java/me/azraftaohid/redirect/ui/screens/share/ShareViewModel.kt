package me.azraftaohid.redirect.ui.screens.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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

  fun applyIncomingShare(payload: SharedPayload) {
    duplicateJob?.cancel()
    _uiState.update {
      ShareUiState(
        url = payload.url,
        title = payload.title,
      )
    }
    if (payload.url.isNotBlank()) {
      scheduleDuplicateCheck(payload.url, immediate = true)
    }
  }

  fun onUrlChange(value: String) {
    _uiState.update { it.copy(url = value, error = null, existingMatch = null) }
    scheduleDuplicateCheck(value, immediate = false)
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
    _uiState.value = ShareUiState()
  }

  fun shorten() {
    val state = _uiState.value
    if (state.isSubmitting) return
    // A late duplicate hint must not land on top of the submission.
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
          _uiState.update { it.copy(isSubmitting = false, createdLink = created, error = null) }
          _events.send(ShareEvent.CreatedAndCopied(shortUrl))
        }
        .onFailure { e ->
          _uiState.update { it.copy(isSubmitting = false, error = e.message ?: "Failed to create short link.") }
        }
    }
  }

  private fun scheduleDuplicateCheck(rawUrl: String, immediate: Boolean) {
    duplicateJob?.cancel()
    val normalized = ValidationUtils.normalizeTargetUrlInput(rawUrl)
    val serverBase = repository.session.value.config.baseUrl
    if (ValidationUtils.validateTargetUrl(normalized, serverBase) != null) {
      _uiState.update { it.copy(isCheckingDuplicate = false, existingMatch = null) }
      return
    }
    duplicateJob = viewModelScope.launch {
      if (!immediate) delay(350)
      _uiState.update { it.copy(isCheckingDuplicate = true) }
      // The duplicate hint is best effort: a failure only hides it.
      val match = runSuspendCatching { repository.listLinks(targetUrl = normalized, limit = 1) }.getOrNull()
      _uiState.update { it.copy(isCheckingDuplicate = false, existingMatch = match?.data?.firstOrNull()) }
    }
  }
}
