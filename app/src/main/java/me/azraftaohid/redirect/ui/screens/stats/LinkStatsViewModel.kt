package me.azraftaohid.redirect.ui.screens.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.DailyClickPoint
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.LinkStatsResponse
import me.azraftaohid.redirect.domain.util.StatsUtils
import me.azraftaohid.redirect.domain.util.runSuspendCatching

data class LinkStatsUiState(
  val selectedDays: Int = 30,
  val isLoading: Boolean = true,
  val error: String? = null,
  val stats: LinkStatsResponse? = null,
  val zeroFilledDaily: List<DailyClickPoint> = emptyList(),
  val periodClicks: Int = 0,
  val peakDay: DailyClickPoint? = null,
  val isEditOpen: Boolean = false,
  val isEditSubmitting: Boolean = false,
  val editError: String? = null,
  val showQrModal: Boolean = false,
)

class LinkStatsViewModel(private val linkId: String, private val repository: RedirectRepository) : ViewModel() {
  private val _uiState = MutableStateFlow(LinkStatsUiState())
  val uiState: StateFlow<LinkStatsUiState> = _uiState.asStateFlow()

  /** The one stats request in flight; each new load cancels it (§5.3). */
  private var loadJob: Job? = null

  init {
    loadStats(30)
  }

  fun selectPeriod(days: Int) {
    val state = _uiState.value
    // The same period is already shown or loading; a different period supersedes the running load.
    if (days == state.selectedDays && (state.stats != null || state.isLoading)) return
    _uiState.update { it.copy(selectedDays = days) }
    loadStats(days)
  }

  /** Ignored while a load is running (audit L2). */
  fun refresh() {
    if (_uiState.value.isLoading || loadJob?.isActive == true) return
    loadStats(_uiState.value.selectedDays)
  }

  fun openEdit() {
    _uiState.update { it.copy(isEditOpen = true, editError = null) }
  }

  fun closeEdit() {
    _uiState.update { it.copy(isEditOpen = false, editError = null, isEditSubmitting = false) }
  }

  fun openQr() {
    _uiState.update { it.copy(showQrModal = true) }
  }

  fun closeQr() {
    _uiState.update { it.copy(showQrModal = false) }
  }

  fun saveEdit(id: String, patch: LinkPatch) {
    if (_uiState.value.isEditSubmitting) return
    _uiState.update { it.copy(isEditSubmitting = true, editError = null) }
    viewModelScope.launch {
      runSuspendCatching { repository.patchLink(id, patch) }
        .onSuccess { updated ->
          _uiState.update { state ->
            state.copy(isEditOpen = false, isEditSubmitting = false, stats = state.stats?.copy(link = updated))
          }
        }
        .onFailure { e ->
          _uiState.update { it.copy(isEditSubmitting = false, editError = e.message ?: "Failed to update link.") }
        }
    }
  }

  fun dismissError() {
    _uiState.update { it.copy(error = null) }
  }

  private fun loadStats(days: Int) {
    loadJob?.cancel()
    loadJob = viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true, error = null) }
      runSuspendCatching { repository.getLinkStats(linkId, days) }
        .onSuccess { res ->
          val filled = StatsUtils.zeroFillDailySeries(res.range.from, res.range.to, res.daily)
          val peak = filled.maxByOrNull { it.clicks }?.takeIf { it.clicks > 0 }
          _uiState.update {
            it.copy(
              isLoading = false,
              error = null,
              selectedDays = days,
              stats = res,
              zeroFilledDaily = filled,
              periodClicks = filled.sumOf { point -> point.clicks },
              peakDay = peak,
            )
          }
        }
        .onFailure { e ->
          _uiState.update {
            it.copy(
              isLoading = false,
              error = e.message ?: "Failed to load analytics.",
              // A failed period switch reverts the selector to the period of the data on screen.
              selectedDays = it.stats?.range?.days ?: it.selectedDays,
            )
          }
        }
    }
  }
}
