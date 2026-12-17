package me.azraftaohid.redirect.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.importer.CsvAndTimestampParser
import me.azraftaohid.redirect.domain.importer.CsvDelimiterOption
import me.azraftaohid.redirect.domain.importer.CsvParseResult
import me.azraftaohid.redirect.domain.importer.DynamicImporter
import me.azraftaohid.redirect.domain.importer.FieldMappingEntry
import me.azraftaohid.redirect.domain.importer.FieldMappingMode
import me.azraftaohid.redirect.domain.importer.ImportTargetField
import me.azraftaohid.redirect.domain.importer.JsonArrayCandidate
import me.azraftaohid.redirect.domain.importer.SlashDateOrder
import me.azraftaohid.redirect.domain.importer.TransformMappedRowsResult
import me.azraftaohid.redirect.domain.importer.ValidTransformedImportItem
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.ImportRowError
import me.azraftaohid.redirect.domain.model.ImportRowResult
import me.azraftaohid.redirect.domain.model.ImportSummary
import me.azraftaohid.redirect.domain.model.PendingImport
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.platform.DocumentStore
import java.util.Locale

enum class ImportSourceFormat {
  NONE,
  JSON_V1,
  JSON_DYNAMIC,
  CSV,
}

/** What the `nn/nn/YYYY` values of the mapped date columns say about their order (§6.1). */
enum class SlashDateDetection {
  /** No ambiguous slash dates: the toggle is hidden. */
  NONE,

  /** A part over 12 settles the order. */
  DETECTED,

  /** No part over 12: month first is preselected, shown as "not detected". */
  NOT_DETECTED,

  /** Both orders appear: rows that fit neither are reported as invalid dates. */
  CONFLICTING,
}

data class ImportDialogState(
  val isOpen: Boolean = false,
  val isParsingFile: Boolean = false,
  /** A transform runs on `Dispatchers.Default`; the import cannot start until it finishes. */
  val isTransforming: Boolean = false,
  val fileName: String = "",
  val rawContent: String = "",
  val sourceFormat: ImportSourceFormat = ImportSourceFormat.NONE,
  val jsonArrayCandidates: List<JsonArrayCandidate> = emptyList(),
  val selectedArrayPath: String = "",
  val isJsonObjectRoot: Boolean = false,
  val csvDelimiterOption: CsvDelimiterOption = CsvDelimiterOption.AUTO,
  val detectedCsvDelimiter: Char? = null,
  val csvHasHeader: Boolean = true,
  val v1FastPathResult: TransformMappedRowsResult? = null,
  val isCustomizingV1Mapping: Boolean = false,
  val rawRows: List<JsonElement> = emptyList(),
  val sourceFields: List<String> = emptyList(),
  val fieldMapping: Map<ImportTargetField, FieldMappingEntry> = emptyMap(),
  val transformedResult: TransformMappedRowsResult? = null,
  val slashDateOrder: SlashDateOrder = SlashDateOrder.MONTH_FIRST,
  val slashDateDetection: SlashDateDetection = SlashDateDetection.NONE,
  val parseError: String? = null,
  val conflictMode: ImportConflictMode = ImportConflictMode.SKIP,
  val isImporting: Boolean = false,
  /** Continuing a [PendingImport] after a session end (D23): there is no file in this session. */
  val isResume: Boolean = false,
  val processedCount: Int = 0,
  val totalCount: Int = 0,
  val importError: String? = null,
  val result: ImportLinksResponse? = null,
  val remainingRetryItems: List<ValidTransformedImportItem> = emptyList(),
  /**
   * The valid rows as uploaded, each with its final slug (client-assigned when the file had none). The only
   * source for the first run and every retry, so a retry never sends fresh slugs (§6.2).
   */
  val uploadItems: List<ValidTransformedImportItem> = emptyList(),
  /**
   * Client validation failures for rows after the last confirmed chunk of an interrupted run: not yet in [result],
   * merged by the retry that sends [remainingRetryItems], so `summary` still adds up to every source row.
   */
  val remainingClientErrors: List<ImportRowError> = emptyList(),
  val remainingClientFailedResults: List<ImportRowResult> = emptyList(),
) {
  val isUsingMappingUi: Boolean
    get() = sourceFormat == ImportSourceFormat.CSV ||
      sourceFormat == ImportSourceFormat.JSON_DYNAMIC ||
      (sourceFormat == ImportSourceFormat.JSON_V1 && isCustomizingV1Mapping)

  val activeTransformResult: TransformMappedRowsResult?
    get() = if (sourceFormat == ImportSourceFormat.JSON_V1 && !isCustomizingV1Mapping) {
      v1FastPathResult
    } else {
      transformedResult
    }

  val readyLinkCount: Int
    get() = activeTransformResult?.validItems?.size ?: 0

  val totalSourceRowCount: Int
    get() = if (sourceFormat == ImportSourceFormat.JSON_V1 && !isCustomizingV1Mapping) {
      v1FastPathResult?.totalRows ?: 0
    } else {
      rawRows.size
    }

  val canRetryFailedImport: Boolean
    get() = !isImporting && remainingRetryItems.isNotEmpty()

  val canStartImport: Boolean
    get() = readyLinkCount > 0 && !isImporting && !isParsingFile && !isTransforming && parseError.isNullOrBlank()
}

/** "Resume import (N of M rows done)" for a [PendingImport] on the current session's server (D23). */
data class ResumePrompt(val processedCount: Int, val totalCount: Int)

/**
 * The import dialog (§6): file read through [DocumentStore], every parse and transform on [transformDispatcher]
 * (`Dispatchers.Default`; the previous transform is cancelled on each edit), client slug assignment, retries, and
 * resuming a [PendingImport]. Session scoped: an import never outlives its session; only the repository's
 * [PendingImport] does. Files over [maxImportRows] rows are rejected before any transform (D26); tests lower it.
 */
class ImportViewModel(
  private val repository: RedirectRepository,
  private val documents: DocumentStore,
  private val transformDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val maxImportRows: Int = MAX_IMPORT_ROWS,
) : ViewModel() {
  private val _uiState = MutableStateFlow(ImportDialogState())
  val uiState: StateFlow<ImportDialogState> = _uiState.asStateFlow()

  /** Non-null only for a [PendingImport] whose server is this session's. Nothing resumes without the user. */
  val resumePrompt: StateFlow<ResumePrompt?> = combine(repository.pendingImport, repository.session, ::toResumePrompt)
    .stateIn(
      viewModelScope,
      SharingStarted.Eagerly,
      toResumePrompt(repository.pendingImport.value, repository.session.value),
    )

  private var transformJob: Job? = null
  private var activeImportJob: Job? = null

  /** The transform [ImportDialogState.uploadItems] was assigned from. */
  private var uploadItemsSource: TransformMappedRowsResult? = null

  /** The slash-date order the user picked for this file; `null` keeps the detected one. */
  private var chosenSlashDateOrder: SlashDateOrder? = null

  /** Original row indices that were in flight when the last attempt was interrupted (§6.2 step 4). */
  private var uncertainRows: Set<Int> = emptySet()

  /**
   * Every uncertain chunk of the [PendingImport] whose items are [resumeItems], across interrupted resumes, so rows
   * an earlier attempt created keep reading as "already imported" once a later resume has confirmed them.
   */
  private var resumeItems: List<ImportLinkInput>? = null
  private var resumeUncertainRows: Set<Int> = emptySet()

  private val serverBaseUrl: String get() = repository.session.value.config.baseUrl

  fun openImportDialog() {
    if (_uiState.value.isImporting) return
    resetTo(ImportDialogState(isOpen = true))
  }

  fun closeImportDialog() {
    if (_uiState.value.isImporting) return
    resetTo(ImportDialogState(isOpen = false))
  }

  fun setImportConflictMode(mode: ImportConflictMode) {
    if (_uiState.value.isImporting) return
    _uiState.update { it.copy(conflictMode = mode) }
  }

  /** Reads the picked document (capped at [MAX_IMPORT_BYTES]) and parses it off the main thread (§6.1). */
  fun onFilePicked(uri: String) {
    if (_uiState.value.isImporting) return
    val conflictMode = _uiState.value.conflictMode
    val serverBase = serverBaseUrl
    resetTo(ImportDialogState(isOpen = true, isParsingFile = true, conflictMode = conflictMode))
    transformJob = viewModelScope.launch {
      val fileName = documents.displayName(uri).getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_FILE_NAME
      _uiState.update { it.copy(fileName = fileName) }
      val text = documents.readText(uri, MAX_IMPORT_BYTES).getOrElse { e ->
        _uiState.update {
          ImportDialogState(
            isOpen = true,
            fileName = fileName,
            conflictMode = it.conflictMode,
            parseError = e.message ?: "Could not read the selected file.",
          )
        }
        return@launch
      }
      val next = withContext(transformDispatcher) {
        parseImportFile(fileName, text, conflictMode, serverBase, maxImportRows)
          .retransformed(serverBase, chosenOrder = null)
      }
      _uiState.update { next.copy(conflictMode = it.conflictMode) }
    }
  }

  fun toggleCustomizeV1Mapping() {
    val imp = _uiState.value
    if (imp.sourceFormat != ImportSourceFormat.JSON_V1 || imp.isImporting) return
    if (imp.isCustomizingV1Mapping) {
      transformJob?.cancel()
      _uiState.update { it.copy(isCustomizingV1Mapping = false, isTransforming = false, parseError = null).cleared() }
      return
    }
    val serverBase = serverBaseUrl
    val chosenOrder = chosenSlashDateOrder
    val maxRows = maxImportRows
    transformInBackground { snap ->
      val target = snap.jsonArrayCandidates.firstOrNull { it.path == snap.selectedArrayPath }
        ?: snap.jsonArrayCandidates.firstOrNull { it.path == "links" }
        ?: snap.jsonArrayCandidates.firstOrNull()
      val rows = target?.items.orEmpty()
      rowCapError(rows.size, maxRows)?.let { error ->
        val selected = snap.copy(isCustomizingV1Mapping = true, selectedArrayPath = target?.path.orEmpty())
        return@transformInBackground selected.rejectedRows(error)
      }
      val bundle = buildMappingForRows(rows)
      snap.copy(
        isCustomizingV1Mapping = true,
        selectedArrayPath = target?.path.orEmpty(),
        rawRows = rows,
        sourceFields = bundle.sourceFields,
        fieldMapping = bundle.mapping,
        parseError = if (rows.isEmpty()) "Selected array is empty." else null,
      ).cleared().retransformed(serverBase, chosenOrder)
    }
  }

  fun selectJsonArrayPath(path: String) {
    val candidate = _uiState.value.jsonArrayCandidates.firstOrNull { it.path == path } ?: return
    if (_uiState.value.isImporting) return
    val serverBase = serverBaseUrl
    val chosenOrder = chosenSlashDateOrder
    val maxRows = maxImportRows
    transformInBackground(immediate = { it.copy(selectedArrayPath = path) }) { snap ->
      rowCapError(candidate.items.size, maxRows)?.let { return@transformInBackground snap.rejectedRows(it) }
      val bundle = buildMappingForRows(candidate.items)
      snap.copy(
        rawRows = candidate.items,
        sourceFields = bundle.sourceFields,
        fieldMapping = bundle.mapping,
        parseError = if (candidate.items.isEmpty()) "Selected array \"${candidate.label}\" is empty." else null,
      ).cleared().retransformed(serverBase, chosenOrder)
    }
  }

  fun updateCsvOptions(delimiterOption: CsvDelimiterOption, hasHeader: Boolean) {
    val imp = _uiState.value
    if (imp.sourceFormat != ImportSourceFormat.CSV || imp.isImporting) return
    val serverBase = serverBaseUrl
    val chosenOrder = chosenSlashDateOrder
    val maxRows = maxImportRows
    transformInBackground(
      immediate = { it.copy(csvDelimiterOption = delimiterOption, csvHasHeader = hasHeader) },
    ) { snap ->
      parseCsv(snap.fileName, snap.rawContent, delimiterOption, hasHeader, snap.conflictMode, maxRows)
        .retransformed(serverBase, chosenOrder)
    }
  }

  fun updateFieldMode(field: ImportTargetField, mode: FieldMappingMode) {
    val imp = _uiState.value
    val prev = imp.fieldMapping[field] ?: FieldMappingEntry(FieldMappingMode.OMIT)
    val nextEntry = when (mode) {
      FieldMappingMode.OMIT -> prev.copy(mode = FieldMappingMode.OMIT)

      FieldMappingMode.FIELD -> prev.copy(
        mode = FieldMappingMode.FIELD,
        sourceField = prev.sourceField.ifEmpty { imp.sourceFields.firstOrNull().orEmpty() },
      )

      FieldMappingMode.CONSTANT -> prev.copy(
        mode = FieldMappingMode.CONSTANT,
        constantValue = prev.constantValue.ifEmpty { DynamicImporter.defaultConstantValue(field) },
      )
    }
    applyUpdatedMapping(imp.fieldMapping + (field to nextEntry), debounceMs = 0L)
  }

  fun updateSourceField(field: ImportTargetField, sourceField: String) {
    val imp = _uiState.value
    val prev = imp.fieldMapping[field] ?: FieldMappingEntry(FieldMappingMode.FIELD)
    applyUpdatedMapping(
      imp.fieldMapping + (field to prev.copy(mode = FieldMappingMode.FIELD, sourceField = sourceField)),
      debounceMs = 0L,
    )
  }

  /** Typing a constant updates the field at once; the transform waits briefly for typing to pause. */
  fun updateConstantValue(field: ImportTargetField, value: String) {
    val imp = _uiState.value
    val prev = imp.fieldMapping[field] ?: FieldMappingEntry(FieldMappingMode.CONSTANT)
    applyUpdatedMapping(
      imp.fieldMapping + (field to prev.copy(mode = FieldMappingMode.CONSTANT, constantValue = value)),
      debounceMs = CONSTANT_DEBOUNCE_MS,
    )
  }

  private fun applyUpdatedMapping(newMapping: Map<ImportTargetField, FieldMappingEntry>, debounceMs: Long) {
    if (_uiState.value.isImporting) return
    val serverBase = serverBaseUrl
    val chosenOrder = chosenSlashDateOrder
    transformInBackground(
      debounceMs = debounceMs,
      immediate = { it.copy(fieldMapping = newMapping).cleared() },
    ) { snap -> snap.retransformed(serverBase, chosenOrder) }
  }

  /** The Month/Day/Year vs Day/Month/Year toggle (§6.1): re-runs the transform off the main thread. */
  fun setSlashDateOrder(order: SlashDateOrder) {
    val imp = _uiState.value
    if (imp.isImporting) return
    if (imp.slashDateOrder == order && !imp.isTransforming) {
      // Already applied: pin it so later edits keep it, without a redundant transform.
      chosenSlashDateOrder = order
      return
    }
    chosenSlashDateOrder = order
    val serverBase = serverBaseUrl
    transformInBackground(immediate = { it.copy(slashDateOrder = order).cleared() }) { snap ->
      snap.retransformed(serverBase, order)
    }
  }

  fun startImport() {
    val imp = _uiState.value
    if (!imp.canStartImport) return
    val activeTransform = imp.activeTransformResult ?: return

    // Assign slugs once per transform: starting again after an interruption re-sends the same slugs.
    val reuseSlugs = uploadItemsSource === activeTransform && imp.uploadItems.isNotEmpty()
    if (!reuseSlugs) uncertainRows = emptySet()
    // Blocks a second tap at once; slug assignment then runs on the transform dispatcher.
    markImportStarted(totalCount = activeTransform.validItems.size)

    launchImport {
      val uploadItems = if (reuseSlugs) {
        imp.uploadItems
      } else {
        withContext(transformDispatcher) { assignClientSlugs(activeTransform.validItems) }
      }
      uploadItemsSource = activeTransform
      _uiState.update { it.copy(uploadItems = uploadItems) }

      runImportItems(
        itemsToSubmit = uploadItems,
        clientErrors = activeTransform.clientErrors,
        clientFailedResults = activeTransform.clientFailedResults,
        totalRows = imp.totalSourceRowCount,
        priorResult = null,
      )
    }
  }

  fun retryFailedImport() {
    val imp = _uiState.value
    if (imp.isImporting || imp.remainingRetryItems.isEmpty()) return
    markImportStarted(totalCount = imp.remainingRetryItems.size)

    launchImport {
      runImportItems(
        itemsToSubmit = imp.remainingRetryItems,
        clientErrors = imp.remainingClientErrors,
        clientFailedResults = imp.remainingClientFailedResults,
        totalRows = imp.totalSourceRowCount,
        priorResult = imp.result,
      )
    }
  }

  fun cancelImport() {
    activeImportJob?.cancel()
  }

  /**
   * Continues the [PendingImport] from its uncertain chunk with the same slugs, showing progress and the merged
   * report in the dialog. Only on the user's request (D23).
   */
  fun resumePendingImport() {
    if (_uiState.value.isImporting || resumePrompt.value == null) return
    val pending = repository.pendingImport.value ?: return
    // An earlier, interrupted resume of the same record left its uncertain chunks marked too.
    val carried = if (resumeItems === pending.items) resumeUncertainRows else emptySet()
    val pendingUncertain = carried + pending.uncertainChunk
    resetTo(
      ImportDialogState(
        isOpen = true,
        isResume = true,
        isImporting = true,
        fileName = "Interrupted import",
        conflictMode = pending.onConflict,
        processedCount = pending.processedCount,
        totalCount = pending.items.size,
      ),
    )
    resumeItems = pending.items
    resumeUncertainRows = pendingUncertain
    launchImport {
      val report = try {
        repository.resumePendingImport(onProgress = ::onImportProgress)
      } catch (e: ImportInterruptedException) {
        // The record stays, with any newly confirmed chunks (unless a new session end replaced it), so Resume
        // can be tried again.
        val partial = mergeOffMain {
          e.partial.takeIf { p -> p.results.isNotEmpty() }?.markInterruptedAttemptRows(pendingUncertain)
        }
        _uiState.update { it.copy(isImporting = false, importError = e.message, result = partial) }
        return@launchImport
      }
      resumeItems = null
      resumeUncertainRows = emptySet()
      val marked = mergeOffMain { report.markInterruptedAttemptRows(pendingUncertain) }
      _uiState.update { it.copy(isImporting = false, importError = null, result = marked) }
    }
  }

  fun discardPendingImport() {
    if (_uiState.value.isImporting && _uiState.value.isResume) return
    repository.discardPendingImport()
  }

  private fun onImportProgress(processed: Int, total: Int) {
    _uiState.update { it.copy(processedCount = processed, totalCount = total) }
  }

  /** Set before the job is launched, so a second tap is blocked at once. The run's outcome replaces the rest. */
  private fun markImportStarted(totalCount: Int) {
    _uiState.update { it.copy(isImporting = true, processedCount = 0, totalCount = totalCount, importError = null) }
  }

  /**
   * Runs [block] as the [activeImportJob]. The repository reports a cancelled upload as an interruption; a job
   * cancelled before it reached the repository (even before it started) still releases the dialog here.
   */
  private fun launchImport(block: suspend () -> Unit) {
    activeImportJob?.cancel()
    val job = viewModelScope.launch { block() }
    activeImportJob = job
    job.invokeOnCompletion { cause ->
      if (cause is CancellationException && activeImportJob === job) {
        _uiState.update { if (it.isImporting) it.copy(isImporting = false, importError = IMPORT_CANCELLED) else it }
      }
    }
  }

  /**
   * Uploads [itemsToSubmit] and merges the [clientErrors] for the same rows into the report. On an interruption,
   * the report covers only the rows up to the last confirmed chunk; the rest of [clientErrors] waits in
   * [ImportDialogState.remainingClientErrors] for the retry.
   */
  private suspend fun runImportItems(
    itemsToSubmit: List<ValidTransformedImportItem>,
    clientErrors: List<ImportRowError>,
    clientFailedResults: List<ImportRowResult>,
    totalRows: Int,
    priorResult: ImportLinksResponse?,
  ) {
    val conflictMode = _uiState.value.conflictMode
    val links = itemsToSubmit.map { it.link }
    val validIndexMap = itemsToSubmit.map { it.originalIndex }
    val previouslyUncertain = uncertainRows

    try {
      val serverResult = repository.importLinks(
        items = links,
        onConflict = conflictMode,
        onProgress = ::onImportProgress,
      )
      val finalReport = mergeOffMain {
        val mergedCurrent = DynamicImporter.mergeClientAndServerImportReport(
          serverReport = serverResult,
          validIndexMap = validIndexMap,
          clientErrors = clientErrors,
          clientFailedResults = clientFailedResults,
          totalRows = if (priorResult == null) totalRows else serverResult.summary.total + clientErrors.size,
        ).markInterruptedAttemptRows(previouslyUncertain)
        if (priorResult != null) combineImportReports(priorResult, mergedCurrent, totalRows) else mergedCurrent
      }
      uncertainRows = emptySet()
      _uiState.update {
        it.copy(
          isImporting = false,
          result = finalReport,
          importError = null,
          remainingRetryItems = emptyList(),
          remainingClientErrors = emptyList(),
          remainingClientFailedResults = emptyList(),
        )
      }
    } catch (e: ImportInterruptedException) {
      // Re-send from the uncertain chunk with the same slugs (idempotent, §6.2).
      val processedValid = e.uncertainChunk.first
      val remaining = itemsToSubmit.drop(processedValid)
      uncertainRows = e.uncertainChunk.mapNotNullTo(HashSet()) { validIndexMap.getOrNull(it) }
      // The original index of the last confirmed row: client errors up to it belong in this report.
      val lastOriginalIdx = if (processedValid > 0) {
        validIndexMap.getOrNull(processedValid - 1) ?: Int.MAX_VALUE
      } else {
        -1
      }
      val partialReport = if (processedValid > 0 || clientErrors.isNotEmpty() || priorResult != null) {
        mergeOffMain {
          val scopedErrors = clientErrors.filter { it.index <= lastOriginalIdx }
          val scopedFailed = clientFailedResults.filter { it.index <= lastOriginalIdx }
          val mergedPartial = DynamicImporter.mergeClientAndServerImportReport(
            serverReport = e.partial,
            validIndexMap = validIndexMap,
            clientErrors = scopedErrors,
            clientFailedResults = scopedFailed,
            totalRows = processedValid + scopedErrors.size,
          ).markInterruptedAttemptRows(previouslyUncertain)
          if (priorResult != null) {
            combineImportReports(
              a = priorResult,
              b = mergedPartial,
              totalRows = priorResult.summary.total + mergedPartial.summary.total,
            )
          } else {
            mergedPartial
          }
        }
      } else {
        null
      }
      _uiState.update {
        it.copy(
          isImporting = false,
          importError = e.message,
          result = partialReport,
          remainingRetryItems = remaining,
          remainingClientErrors = clientErrors.filter { err -> err.index > lastOriginalIdx },
          remainingClientFailedResults = clientFailedResults.filter { row -> row.index > lastOriginalIdx },
        )
      }
    }
  }

  /**
   * Builds an import report on [transformDispatcher]: merging thousands of rows must not block the main thread.
   * Non-cancellable because the server has already done the work: a cancelled import (which arrives here as an
   * [ImportInterruptedException] inside a cancelled job) must still record its partial report and retry list.
   */
  private suspend fun <T> mergeOffMain(block: () -> T): T = withContext(NonCancellable + transformDispatcher) {
    block()
  }

  /**
   * Applies [immediate] at once, then runs [compute] on `Dispatchers.Default` against that state, cancelling the
   * previous transform first (§5.5). The conflict mode chosen meanwhile is kept.
   */
  private fun transformInBackground(
    debounceMs: Long = 0L,
    immediate: (ImportDialogState) -> ImportDialogState = { it },
    compute: (ImportDialogState) -> ImportDialogState,
  ) {
    transformJob?.cancel()
    _uiState.update { immediate(it).copy(isTransforming = true) }
    val snapshot = _uiState.value
    transformJob = viewModelScope.launch {
      if (debounceMs > 0) delay(debounceMs)
      val next = withContext(transformDispatcher) { compute(snapshot) }
      _uiState.update { next.copy(isTransforming = false, conflictMode = it.conflictMode) }
    }
  }

  private fun resetTo(state: ImportDialogState) {
    transformJob?.cancel()
    uploadItemsSource = null
    uncertainRows = emptySet()
    chosenSlashDateOrder = null
    _uiState.value = state
  }

  /**
   * A selection over the row cap: keeps the file and its array choices, but drops the rows and mapping, so no
   * transform runs on them and nothing can be imported until the user picks a smaller array or another file.
   */
  private fun ImportDialogState.rejectedRows(error: String) = copy(
    rawRows = emptyList(),
    sourceFields = emptyList(),
    fieldMapping = emptyMap(),
    transformedResult = null,
    slashDateDetection = SlashDateDetection.NONE,
    parseError = error,
  ).cleared()

  /** An edited mapping invalidates the previous report and retry list. */
  private fun ImportDialogState.cleared() = copy(
    result = null,
    importError = null,
    remainingRetryItems = emptyList(),
    remainingClientErrors = emptyList(),
    remainingClientFailedResults = emptyList(),
  )

  private data class MappingBundle(
    val sourceFields: List<String>,
    val mapping: Map<ImportTargetField, FieldMappingEntry>,
  )

  companion object {
    const val CLIENT_SLUG_LENGTH = 8

    /** D9: files up to 10 MB (about 5,000 rows) are read whole. */
    const val MAX_IMPORT_BYTES = 10L * 1024 * 1024

    /** D26: at most 10,000 source rows (50 chunks of 200), checked once rows are parsed or an array is selected. */
    const val MAX_IMPORT_ROWS = 10_000

    /** Reason for a `skipped` row that an interrupted attempt of this import had already created (§6.2 step 4). */
    const val INTERRUPTED_ATTEMPT_REASON = "interrupted_attempt"

    private const val DEFAULT_FILE_NAME = "import.json"
    private const val IMPORT_CANCELLED = "Import cancelled."
    private const val CONSTANT_DEBOUNCE_MS = 220L

    private val jsonParser = Json {
      ignoreUnknownKeys = true
      explicitNulls = false
    }

    /**
     * Gives every row without a slug an 8-character random one, unique within [items] (case-insensitively, against
     * the file's own slugs too), so a retried chunk creates nothing twice (D10, §6.2).
     */
    fun assignClientSlugs(items: List<ValidTransformedImportItem>): List<ValidTransformedImportItem> {
      val taken = items.mapNotNullTo(HashSet()) { it.link.slug?.takeIf(String::isNotBlank)?.lowercase() }
      return items.map { item ->
        if (!item.link.slug.isNullOrBlank()) return@map item
        var slug: String
        do {
          slug = ValidationUtils.generateValidRandomSlug(length = CLIENT_SLUG_LENGTH)
        } while (!taken.add(slug.lowercase()))
        item.copy(link = item.link.copy(slug = slug))
      }
    }

    private fun toResumePrompt(pending: PendingImport?, session: SessionState): ResumePrompt? = pending
      ?.takeIf { session.isAuthenticated && it.baseUrl == session.config.baseUrl }
      ?.let { ResumePrompt(processedCount = it.processedCount, totalCount = it.items.size) }

    private fun ImportLinksResponse.markInterruptedAttemptRows(rows: Set<Int>): ImportLinksResponse {
      if (rows.isEmpty()) return this
      return copy(
        results = results.map {
          val wasExistingSlug = it.reason == "slug_exists" || it.reason == null
          if (it.index in rows && it.status == "skipped" && wasExistingSlug) {
            it.copy(reason = INTERRUPTED_ATTEMPT_REASON)
          } else {
            it
          }
        },
      )
    }

    private fun combineImportReports(
      a: ImportLinksResponse,
      b: ImportLinksResponse,
      totalRows: Int,
    ): ImportLinksResponse = a.copy(
      summary = ImportSummary(
        total = totalRows,
        created = a.summary.created + b.summary.created,
        updated = a.summary.updated + b.summary.updated,
        skipped = a.summary.skipped + b.summary.skipped,
        failed = a.summary.failed + b.summary.failed,
      ),
      skippedSlugs = (a.skippedSlugs + b.skippedSlugs).distinct(),
      createdSlugs = (a.createdSlugs + b.createdSlugs).distinct(),
      updatedSlugs = (a.updatedSlugs + b.updatedSlugs).distinct(),
      errors = (a.errors + b.errors).sortedBy { it.index },
      results = (a.results + b.results).sortedBy { it.index },
    )

    /** The D26 error for a file of [rows] source rows, or `null` when it is within [maxRows]. */
    private fun rowCapError(rows: Int, maxRows: Int): String? {
      if (rows <= maxRows) return null
      return "Import exceeds the maximum of ${formatCount(maxRows)} rows (found ${formatCount(rows)}). " +
        "Split the file into smaller batches."
    }

    private fun formatCount(n: Int): String = String.format(Locale.US, "%,d", n)

    private fun buildMappingForRows(rows: List<JsonElement>, explicitFields: List<String>? = null): MappingBundle {
      val fields = explicitFields ?: DynamicImporter.discoverSourceFields(rows)
      return MappingBundle(fields, DynamicImporter.autoDetectFieldMapping(fields))
    }

    /**
     * Re-runs the mapped transform. The slash-date order is [chosenOrder] when the user picked one, otherwise the
     * one detected from the mapped date values (§6.1). States without a mapping (errors, the v1 fast path) are
     * returned unchanged.
     */
    private fun ImportDialogState.retransformed(serverBase: String, chosenOrder: SlashDateOrder?): ImportDialogState {
      if (fieldMapping.isEmpty()) return this
      // One pass over the date values; the order follows the rule of CsvAndTimestampParser.detectSlashDateOrder.
      var anyAmbiguous = false
      var firstOver12 = false
      var secondOver12 = false
      for (value in DynamicImporter.mappedTimestampValues(rawRows, fieldMapping)) {
        val (first, second) = CsvAndTimestampParser.ambiguousSlashDateParts(value) ?: continue
        anyAmbiguous = true
        if (first > 12) firstOver12 = true
        if (second > 12) secondOver12 = true
      }
      val detected = when {
        firstOver12 && secondOver12 -> null
        firstOver12 -> SlashDateOrder.DAY_FIRST
        else -> SlashDateOrder.MONTH_FIRST
      }
      val detection = when {
        !anyAmbiguous -> SlashDateDetection.NONE
        detected == null -> SlashDateDetection.CONFLICTING
        firstOver12 || secondOver12 -> SlashDateDetection.DETECTED
        else -> SlashDateDetection.NOT_DETECTED
      }
      val order = chosenOrder ?: detected ?: SlashDateOrder.MONTH_FIRST
      return copy(
        slashDateOrder = order,
        slashDateDetection = detection,
        transformedResult = DynamicImporter.transformMappedRows(
          rawRows,
          fieldMapping,
          serverBase,
          slashDateOrder = order,
        ),
      )
    }

    private fun parseImportFile(
      fileName: String,
      rawText: String,
      conflictMode: ImportConflictMode,
      serverBase: String,
      maxRows: Int,
    ): ImportDialogState {
      val clean = CsvAndTimestampParser.stripBom(rawText)
      val trimmed = clean.trim()
      val lower = fileName.lowercase()
      val treatAsCsv = when {
        lower.endsWith(".csv") || lower.endsWith(".tsv") -> true
        lower.endsWith(".json") -> false
        trimmed.startsWith("{") || trimmed.startsWith("[") -> false
        else -> true
      }

      if (trimmed.isEmpty()) {
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          rawContent = if (treatAsCsv) rawText else "",
          sourceFormat = if (treatAsCsv) ImportSourceFormat.CSV else ImportSourceFormat.JSON_DYNAMIC,
          conflictMode = conflictMode,
          parseError = "Selected file is empty.",
        )
      }

      if (treatAsCsv) {
        return parseCsv(fileName, rawText, CsvDelimiterOption.AUTO, hasHeader = true, conflictMode, maxRows)
      }

      val root = try {
        jsonParser.parseToJsonElement(clean)
      } catch (e: SerializationException) {
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          sourceFormat = ImportSourceFormat.JSON_DYNAMIC,
          conflictMode = conflictMode,
          parseError = "Invalid JSON: ${e.message ?: "Parse error"}",
        )
      }

      val candidates = DynamicImporter.discoverJsonArrayPaths(root)
      val isObjRoot = root is JsonObject

      // D26: count a Redirect v1 file's links before the fast path validates every one of them. It is shown as
      // plain JSON, so the dialog does not announce "0 links ready", and its arrays stay selectable.
      val v1Links = (root as? JsonObject)?.takeIf { (it["version"] as? JsonPrimitive)?.intOrNull == 1 }
        ?.get("links") as? JsonArray
      rowCapError(v1Links?.size ?: 0, maxRows)?.let { error ->
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          sourceFormat = ImportSourceFormat.JSON_DYNAMIC,
          jsonArrayCandidates = candidates,
          selectedArrayPath = "links",
          isJsonObjectRoot = isObjRoot,
          conflictMode = conflictMode,
          parseError = error,
        )
      }
      val v1Result = DynamicImporter.parseNativeV1FastPath(root, serverBase)

      if (v1Result != null) {
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          sourceFormat = ImportSourceFormat.JSON_V1,
          jsonArrayCandidates = candidates,
          selectedArrayPath = "links",
          isJsonObjectRoot = isObjRoot,
          v1FastPathResult = v1Result,
          isCustomizingV1Mapping = false,
          conflictMode = conflictMode,
        )
      }

      if (candidates.isEmpty()) {
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          sourceFormat = ImportSourceFormat.JSON_DYNAMIC,
          isJsonObjectRoot = isObjRoot,
          conflictMode = conflictMode,
          parseError = "No JSON arrays found to import.",
        )
      }

      val first = candidates.first()
      rowCapError(first.items.size, maxRows)?.let { error ->
        return ImportDialogState(
          isOpen = true,
          fileName = fileName,
          sourceFormat = ImportSourceFormat.JSON_DYNAMIC,
          jsonArrayCandidates = candidates,
          selectedArrayPath = first.path,
          isJsonObjectRoot = isObjRoot,
          conflictMode = conflictMode,
          parseError = error,
        )
      }
      val bundle = buildMappingForRows(first.items)
      return ImportDialogState(
        isOpen = true,
        fileName = fileName,
        sourceFormat = ImportSourceFormat.JSON_DYNAMIC,
        jsonArrayCandidates = candidates,
        selectedArrayPath = first.path,
        isJsonObjectRoot = isObjRoot,
        rawRows = first.items,
        sourceFields = bundle.sourceFields,
        fieldMapping = bundle.mapping,
        parseError = if (first.items.isEmpty()) "Selected array \"${first.label}\" is empty." else null,
        conflictMode = conflictMode,
      )
    }

    private fun parseCsv(
      fileName: String,
      rawText: String,
      delimiterOption: CsvDelimiterOption,
      hasHeader: Boolean,
      conflictMode: ImportConflictMode,
      maxRows: Int,
    ): ImportDialogState =
      when (val res = CsvAndTimestampParser.parseCsvContent(rawText, delimiterOption.charValue, hasHeader)) {
        is CsvParseResult.Error -> ImportDialogState(
          isOpen = true,
          fileName = fileName,
          rawContent = rawText,
          sourceFormat = ImportSourceFormat.CSV,
          csvDelimiterOption = delimiterOption,
          csvHasHeader = hasHeader,
          conflictMode = conflictMode,
          parseError = res.message,
        )

        is CsvParseResult.Success -> rowCapError(res.rows.size, maxRows)?.let { error ->
          // Keeps the raw text and options, so a header or delimiter change can re-parse it.
          ImportDialogState(
            isOpen = true,
            fileName = fileName,
            rawContent = rawText,
            sourceFormat = ImportSourceFormat.CSV,
            csvDelimiterOption = delimiterOption,
            detectedCsvDelimiter = res.delimiter,
            csvHasHeader = hasHeader,
            conflictMode = conflictMode,
            parseError = error,
          )
        } ?: run {
          val rows = DynamicImporter.csvRowsToJsonElements(res.rows)
          val bundle = buildMappingForRows(rows, explicitFields = res.headers)
          ImportDialogState(
            isOpen = true,
            fileName = fileName,
            rawContent = rawText,
            sourceFormat = ImportSourceFormat.CSV,
            csvDelimiterOption = delimiterOption,
            detectedCsvDelimiter = res.delimiter,
            csvHasHeader = hasHeader,
            rawRows = rows,
            sourceFields = bundle.sourceFields,
            fieldMapping = bundle.mapping,
            parseError = null,
            conflictMode = conflictMode,
          )
        }
      }
  }
}
