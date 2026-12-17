package me.azraftaohid.redirect.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.storage.CredentialSaveException
import me.azraftaohid.redirect.data.storage.CredentialStore
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.CreateTokenRequest
import me.azraftaohid.redirect.domain.model.CreateTokenResponse
import me.azraftaohid.redirect.domain.model.DeleteResult
import me.azraftaohid.redirect.domain.model.ExportedLink
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.ImportSummary
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.domain.model.LinkSortOption
import me.azraftaohid.redirect.domain.model.LinkStatsResponse
import me.azraftaohid.redirect.domain.model.PaginatedLinks
import me.azraftaohid.redirect.domain.model.PendingImport
import me.azraftaohid.redirect.domain.model.Principal
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.RevokeAllTokensResponse
import me.azraftaohid.redirect.domain.model.RotateInitialTokenResponse
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.domain.model.StatusFilter
import me.azraftaohid.redirect.domain.model.TokenInfo
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.domain.util.runSuspendCatching
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Owns the session and every rule about it (R12). Credentials are read and written only here, on [Dispatchers.IO].
 * [nowMillis] is the wall clock that token timestamps and the KV grace window use; tests replace it.
 */
class RedirectRepository(
  private val credentials: CredentialStore,
  private val api: RedirectApiClient,
  private val nowMillis: () -> Long = System::currentTimeMillis,
) {
  private val _session = MutableStateFlow(SessionState())
  val session: StateFlow<SessionState> = _session.asStateFlow()

  /** Serializes session transitions, so concurrent 401s end a session once. */
  private val sessionMutex = Mutex()
  private val bootstrapMutex = Mutex()
  private var bootstrapped = false

  private val _authenticatedSuccessVersion = MutableStateFlow(0)

  /**
   * Incremented after each successful [runAuthenticated] call that started and finished in the same authenticated
   * session. `AppViewModel` re-verifies an unknown principal on it (§5.1).
   */
  val authenticatedSuccessVersion: StateFlow<Int> = _authenticatedSuccessVersion.asStateFlow()

  private val _pendingImport = MutableStateFlow<PendingImport?>(null)

  /** The import interrupted by the last automatic session end, if any (D23). Memory only. */
  val pendingImport: StateFlow<PendingImport?> = _pendingImport.asStateFlow()

  /** Drops the [pendingImport] record without resuming it. */
  fun discardPendingImport() {
    _pendingImport.value = null
  }

  /**
   * Loads the stored credentials and verifies them, once per process. The flag is set only after verification
   * completes, so a cancelled run starts over on the next call.
   */
  suspend fun ensureBootstrapped() {
    bootstrapMutex.withLock {
      if (bootstrapped) return
      bootstrap()
      bootstrapped = true
    }
  }

  private suspend fun bootstrap() {
    val stored = withContext(Dispatchers.IO) { credentials.load() }
    val saved = stored.config
    if (saved.baseUrl.isBlank() || saved.apiToken.isBlank()) {
      _session.update {
        SessionState(
          isBootstrapping = false,
          isAuthenticated = false,
          config = saved,
          authError = if (stored.wasReset) CREDENTIALS_RESET_MESSAGE else null,
          epoch = it.epochFor(authenticated = false),
        )
      }
      return
    }

    _session.update { it.copy(isBootstrapping = true, config = saved, authError = null) }
    val startEpoch = _session.value.epoch
    runSuspendCatching { api.verifyAuth(saved) }
      .onSuccess { principal ->
        markAuthenticated { it.copy(principal = principal) }
      }
      .onFailure { e ->
        when {
          // Keep the user inside, so the banner guides fixing Zero Trust.
          e is AccessSessionExpiredException -> markAuthenticated { it.copy(accessExpired = true) }

          e is RedirectApiException && e.status == 401 && isWithinKvGraceWindow(saved.tokenSetAtMillis) ->
            markAuthenticated { it.copy(kvPropagationWarning = KV_PROPAGATION_WARNING) }

          e is RedirectApiException && e.status == 401 -> endSession(SESSION_EXPIRED_MESSAGE, startEpoch)

          // 429, 5xx, https_redirect, IOException, …: the credentials may be fine. Never clear them here.
          else -> markAuthenticated { it.copy(connectivityError = e.message ?: CONNECTIVITY_FALLBACK_MESSAGE) }
        }
      }
  }

  private fun markAuthenticated(extra: (SessionState) -> SessionState) {
    _session.update {
      extra(
        it.copy(
          isBootstrapping = false,
          isAuthenticated = true,
          principal = null,
          accessExpired = false,
          kvPropagationWarning = null,
          authError = null,
          connectivityError = null,
          epoch = it.epochFor(authenticated = true),
        ),
      )
    }
  }

  /**
   * Re-runs `verifyAuth` for a session whose [SessionState.principal] is unknown (for example after an offline
   * launch). Failures follow [runAuthenticated]; anything else is reported as [SessionState.connectivityError].
   */
  suspend fun refreshPrincipal() {
    val epoch = _session.value.epoch
    val result = runSuspendCatching { runAuthenticated { cfg -> api.verifyAuth(cfg) } }
    _session.update { state ->
      if (state.epoch != epoch) return@update state
      result.fold(
        onSuccess = { state.copy(principal = it, connectivityError = null) },
        onFailure = { e ->
          if (e is AccessSessionExpiredException || (e is RedirectApiException && e.status == 401)) {
            state
          } else {
            state.copy(connectivityError = e.message ?: CONNECTIVITY_FALLBACK_MESSAGE)
          }
        },
      )
    }
  }

  suspend fun connect(
    rawBaseUrl: String,
    rawToken: String,
    cfClientId: String,
    cfClientSecret: String,
  ): Result<Principal> {
    val normalizedUrl = ValidationUtils.normalizeServerBaseUrl(rawBaseUrl)
    val token = rawToken.trim()
    val urlErr = ValidationUtils.validateServerBaseUrl(normalizedUrl)
    if (urlErr != null) {
      _session.update { it.copy(authError = urlErr) }
      return Result.failure(IllegalArgumentException(urlErr))
    }
    if (token.isEmpty()) {
      val msg = "API Token is required."
      _session.update { it.copy(authError = msg) }
      return Result.failure(IllegalArgumentException(msg))
    }

    val candidate = ServerConfig(
      baseUrl = normalizedUrl,
      apiToken = token,
      tokenSetAtMillis = nowMillis(),
      cfAccessClientId = cfClientId.trim(),
      cfAccessClientSecret = cfClientSecret.trim(),
    )

    _session.update { it.copy(isConnecting = true, authError = null) }
    try {
      val verified = runSuspendCatching { api.verifyAuth(candidate) }
      val principal = verified.getOrElse { e ->
        _session.update {
          it.copy(
            isConnecting = false,
            accessExpired = e is AccessSessionExpiredException,
            authError = e.message ?: "Failed to connect to server.",
          )
        }
        return Result.failure(e)
      }

      // A caller cancelled while verifyAuth returned must not store credentials.
      currentCoroutineContext().ensureActive()
      return withContext(NonCancellable + Dispatchers.IO) {
        sessionMutex.withLock {
          try {
            credentials.save(candidate)
          } catch (e: CredentialSaveException) {
            _session.update { it.copy(isConnecting = false, authError = e.message) }
            return@withLock Result.failure(e)
          }
          if (_pendingImport.value?.baseUrl != candidate.baseUrl) _pendingImport.value = null
          _session.update {
            SessionState(
              isBootstrapping = false,
              isAuthenticated = true,
              config = candidate,
              principal = principal,
              epoch = it.epochFor(authenticated = true),
            )
          }
          Result.success(principal)
        }
      }
    } finally {
      // Cancellation before the commit must not leave AuthScreen stuck in "Verifying…".
      _session.update { if (it.isConnecting && !it.isAuthenticated) it.copy(isConnecting = false) else it }
    }
  }

  suspend fun pingForInitialToken(rawBaseUrl: String, cfClientId: String, cfClientSecret: String): Result<Unit> {
    val normalizedUrl = ValidationUtils.normalizeServerBaseUrl(rawBaseUrl)
    val urlErr = ValidationUtils.validateServerBaseUrl(normalizedUrl)
    if (urlErr != null) return Result.failure(IllegalArgumentException(urlErr))
    return runSuspendCatching { api.bootstrapInitialTokenPing(normalizedUrl, cfClientId, cfClientSecret) }
      .onSuccess { _session.update { it.copy(accessExpired = false) } }
      .onFailure { e -> if (e is AccessSessionExpiredException) _session.update { it.copy(accessExpired = true) } }
  }

  /**
   * Switches the session to a token the server just issued. The in-memory session switches first, because the
   * server has already invalidated the old token. If the new token cannot be stored, the stored one is cleared
   * rather than kept stale.
   */
  private suspend fun updateActiveToken(newToken: String, startEpoch: Int) {
    val updated = withContext(NonCancellable + Dispatchers.IO) {
      sessionMutex.withLock {
        val state = _session.value
        // A sign-out or session end won the race: never write a token back over cleared credentials.
        if (state.epoch != startEpoch || !state.isAuthenticated) return@withLock null
        val updated = state.config.copy(apiToken = newToken.trim(), tokenSetAtMillis = nowMillis())
        _session.update { it.copy(config = updated, kvPropagationWarning = null) }
        try {
          credentials.save(updated)
        } catch (_: CredentialSaveException) {
          credentials.clear(keepBaseUrl = true)
        }
        updated
      }
    } ?: return
    // A failure keeps the new token: edge KV may still be propagating.
    runSuspendCatching { api.verifyAuth(updated) }
      .onSuccess { principal ->
        _session.update { if (it.epoch == startEpoch) it.copy(principal = principal, accessExpired = false) else it }
      }
  }

  /**
   * Fails with [CredentialSaveException] if the headers cannot be stored; the session then keeps the old ones. Fails
   * with [IllegalStateException] if the session ended meanwhile, so cleared headers are never written back.
   */
  suspend fun updateZeroTrustHeaders(clientId: String, clientSecret: String): Result<Unit> {
    val startEpoch = _session.value.epoch
    return withContext(NonCancellable + Dispatchers.IO) {
      sessionMutex.withLock {
        val state = _session.value
        if (state.epoch != startEpoch || !state.isAuthenticated) {
          return@withLock Result.failure(IllegalStateException(SESSION_CHANGED_MESSAGE))
        }
        val updated = state.config.copy(
          cfAccessClientId = clientId.trim(),
          cfAccessClientSecret = clientSecret.trim(),
        )
        try {
          credentials.save(updated)
        } catch (e: CredentialSaveException) {
          return@withLock Result.failure(e)
        }
        _session.update { it.copy(config = updated, accessExpired = false) }
        Result.success(Unit)
      }
    }
  }

  /**
   * Explicit sign-out (the Sign Out button, or revoking the token in use). Clears the token and the Zero Trust
   * headers, keeps the base URL, and drops any [PendingImport] (D5, D23).
   */
  suspend fun signOut() {
    withContext(NonCancellable + Dispatchers.IO) {
      sessionMutex.withLock {
        credentials.clear(keepBaseUrl = true)
        replaceSession(ServerConfig(baseUrl = _session.value.config.baseUrl), authError = null)
        _pendingImport.value = null
      }
    }
  }

  /**
   * Automatic session end after a `401` outside the KV grace window. Clears only the token and keeps the Zero
   * Trust headers (D11) and any [PendingImport] (D23). Does nothing if session [sessionEpoch] has already ended,
   * so a late `401` from an old session never ends a newer one. [beforeSessionEnd] runs only if the session ends,
   * before `epoch` changes.
   */
  private suspend fun endSession(reason: String, sessionEpoch: Int, beforeSessionEnd: () -> Unit = {}) {
    withContext(NonCancellable + Dispatchers.IO) {
      sessionMutex.withLock {
        if (_session.value.epoch != sessionEpoch) return@withLock
        beforeSessionEnd()
        val current = _session.value.config
        val cleared = try {
          current.copy(apiToken = "", tokenSetAtMillis = 0L).also(credentials::save)
        } catch (_: CredentialSaveException) {
          // Fail closed: nothing but the base URL may survive.
          credentials.clear(keepBaseUrl = true)
          ServerConfig(baseUrl = current.baseUrl)
        }
        replaceSession(cleared, authError = reason)
      }
    }
  }

  /** Replaces the session with a fresh one built from the [cleared] config. Never a copy of the old state. */
  private fun replaceSession(cleared: ServerConfig, authError: String?) {
    _session.update {
      SessionState(
        isBootstrapping = false,
        isAuthenticated = false,
        config = cleared,
        authError = authError,
        epoch = it.epoch + 1,
      )
    }
  }

  fun dismissAccessBanner() {
    _session.update { it.copy(accessExpired = false) }
  }

  fun dismissKvWarning() {
    _session.update { it.copy(kvPropagationWarning = null) }
  }

  /**
   * Runs [block] with the current config and applies the session rules to its outcome. A `401` outside the KV grace
   * window ends the session; [beforeSessionEnd] then runs first, before `epoch` changes.
   */
  suspend fun <T> runAuthenticated(beforeSessionEnd: () -> Unit = {}, block: suspend (ServerConfig) -> T): T {
    val start = _session.value
    val config = start.config
    return try {
      val res = block(config)
      _session.update {
        if (it.epoch == start.epoch &&
          (it.accessExpired || it.kvPropagationWarning != null || it.connectivityError != null)
        ) {
          it.copy(accessExpired = false, kvPropagationWarning = null, connectivityError = null)
        } else {
          it
        }
      }
      if (start.isAuthenticated && _session.value.epoch == start.epoch) _authenticatedSuccessVersion.update { it + 1 }
      res
    } catch (e: AccessSessionExpiredException) {
      _session.update { if (it.epoch == start.epoch) it.copy(accessExpired = true) else it }
      throw e
    } catch (e: RedirectApiException) {
      if (e.status == 401) {
        if (isWithinKvGraceWindow(config.tokenSetAtMillis)) {
          _session.update {
            if (it.epoch ==
              start.epoch
            ) {
              it.copy(kvPropagationWarning = KV_PROPAGATION_WARNING)
            } else {
              it
            }
          }
        } else if (start.isAuthenticated) {
          endSession(SESSION_EXPIRED_MESSAGE, start.epoch, beforeSessionEnd)
        }
      }
      throw e
    }
  }

  suspend fun listLinks(
    search: String = "",
    tag: String? = null,
    slug: String? = null,
    targetUrl: String? = null,
    statusFilter: StatusFilter = StatusFilter.ALL,
    sortOption: LinkSortOption = LinkSortOption.NEWEST,
    limit: Int = ValidationUtils.PAGE_SIZE,
    offset: Int = 0,
  ): PaginatedLinks = runAuthenticated { cfg ->
    api.listLinks(cfg, search, tag, slug, targetUrl, statusFilter, sortOption, limit, offset)
  }

  private val _linksRevision = MutableStateFlow(LinksRevision())

  /** Bumped by every successful link mutation, carrying the latest one so lists can skip reloads it cannot affect. */
  val linksRevision: StateFlow<LinksRevision> = _linksRevision.asStateFlow()

  private fun recordMutation(mutation: LinksMutation) {
    _linksRevision.update { LinksRevision(version = it.version + 1, lastMutation = mutation) }
  }

  suspend fun createLink(request: CreateLinkRequest): LinkRecord = runAuthenticated { cfg ->
    api.createLink(cfg, request).also { recordMutation(LinksMutation.Created(it)) }
  }

  suspend fun patchLink(id: String, patch: LinkPatch): LinkRecord = runAuthenticated { cfg ->
    api.patchLink(cfg, id, patch).also { recordMutation(LinksMutation.Updated(it, patch)) }
  }

  suspend fun deleteLink(id: String): DeleteResult = runAuthenticated { cfg ->
    api.deleteLink(cfg, id).also { recordMutation(LinksMutation.Deleted(id)) }
  }

  suspend fun getLinkStats(id: String, days: Int): LinkStatsResponse = runAuthenticated { cfg ->
    api.getLinkStats(cfg, id, days)
  }

  suspend fun listTokens(): List<TokenInfo> = runAuthenticated { cfg ->
    api.listTokens(cfg)
  }

  suspend fun createToken(request: CreateTokenRequest): CreateTokenResponse = runAuthenticated { cfg ->
    api.createToken(cfg, request)
  }

  suspend fun revokeToken(id: String): DeleteResult = runAuthenticated { cfg ->
    api.revokeToken(cfg, id)
  }

  suspend fun revokeAllTokens(): RevokeAllTokensResponse = runAuthenticated { cfg ->
    api.revokeAllTokens(cfg)
  }

  suspend fun rotateInitialToken(): RotateInitialTokenResponse {
    val startEpoch = _session.value.epoch
    return runAuthenticated { cfg ->
      val rotated = api.rotateInitialToken(cfg)
      updateActiveToken(rotated.token, startEpoch)
      rotated
    }
  }

  /**
   * Streams every link to [onPage] as it arrives, one [runAuthenticated] request per page of
   * [ValidationUtils.EXPORT_MAX_LIMIT] links, and returns how many it delivered (§6.3, D25). A `limit=1` list request
   * first rejects a library over [MAX_EXPORT_LINKS] without paging, then reports its size to [onTotalKnown].
   * [onPage] gets the first page's `exportedAt` every time, plus the running link count.
   *
   * Fails rather than deliver a truncated export: with [EXPORT_TOO_LARGE_MESSAGE] past [MAX_EXPORT_LINKS] links or
   * [MAX_EXPORT_PAGES] pages, and with an [IOException] on a missing or repeated cursor.
   */
  suspend fun exportAll(
    onTotalKnown: (total: Int) -> Unit = {},
    onPage: suspend (exportedAt: String, links: List<ExportedLink>, fetched: Int) -> Unit,
  ): Int {
    val total = listLinks(limit = 1).pagination.total
    if (total > MAX_EXPORT_LINKS) throw IllegalStateException(EXPORT_TOO_LARGE_MESSAGE)
    onTotalKnown(total)

    val seenCursors = HashSet<String>()
    var exportedAt: String? = null
    var fetched = 0
    var cursor: String? = null
    repeat(MAX_EXPORT_PAGES) {
      val page = runAuthenticated { cfg -> api.exportLinksPage(cfg, cursor, limit = ValidationUtils.EXPORT_MAX_LIMIT) }
      val startedAt = exportedAt ?: page.exportedAt.also { exportedAt = it }
      fetched += page.links.size
      // Links added since the pre-check, or a server ignoring the limit, must not push the export past the cap.
      if (fetched > MAX_EXPORT_LINKS) throw IllegalStateException(EXPORT_TOO_LARGE_MESSAGE)
      onPage(startedAt, page.links, fetched)
      if (page.pagination?.hasMore != true) return fetched
      val next = page.pagination.nextCursor?.takeIf { it.isNotBlank() }
        ?: throw IOException("The server reported more links but no cursor. Export stopped.")
      if (!seenCursors.add(next)) throw IOException("The server repeated an export cursor. Export stopped.")
      cursor = next
    }
    throw IllegalStateException(EXPORT_TOO_LARGE_MESSAGE)
  }

  /**
   * Imports [items] in chunks of [ValidationUtils.IMPORT_CHUNK_SIZE], each in its own [runAuthenticated] call.
   * [items] must already carry their final slugs: a retry re-sends the same list, never fresh slugs (§6.2).
   * Any interruption, including cancellation, throws [ImportInterruptedException]. Only a `401` that ends the
   * session also records a [PendingImport] (D23).
   */
  suspend fun importLinks(
    items: List<ImportLinkInput>,
    onConflict: ImportConflictMode,
    onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> },
  ): ImportLinksResponse = runImport(
    baseUrl = _session.value.config.baseUrl,
    items = items,
    onConflict = onConflict,
    startIndex = 0,
    initial = ImportLinksResponse(version = 1, onConflict = onConflict.apiValue),
    onProgress = onProgress,
  )

  /**
   * Continues the [pendingImport] from its uncertain chunk, with the same slugs, and returns the full report merged
   * with its partial one. Clears the record on completion. Must run in a session on the record's server.
   */
  suspend fun resumePendingImport(onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }): ImportLinksResponse {
    val pending = checkNotNull(_pendingImport.value) { "No interrupted import to resume." }
    check(pending.baseUrl == _session.value.config.baseUrl) { "The interrupted import belongs to another server." }
    val report = try {
      runImport(
        baseUrl = pending.baseUrl,
        items = pending.items,
        onConflict = pending.onConflict,
        startIndex = pending.uncertainChunk.first,
        initial = pending.partial,
        onProgress = onProgress,
      )
    } catch (e: ImportInterruptedException) {
      // A session end has already replaced the record (beforeSessionEnd). Otherwise keep the chunks this attempt
      // confirmed, so the next Resume starts from the new uncertain chunk instead of re-sending them.
      val unchanged = _pendingImport.value === pending
      if (unchanged && _session.value.isAuthenticated && e.processedCount > pending.processedCount) {
        _pendingImport.value = pending.copy(
          processedCount = e.processedCount,
          uncertainChunk = e.uncertainChunk,
          partial = e.partial,
        )
      }
      throw e
    }
    _pendingImport.value = null
    return report
  }

  private suspend fun runImport(
    baseUrl: String,
    items: List<ImportLinkInput>,
    onConflict: ImportConflictMode,
    startIndex: Int,
    initial: ImportLinksResponse,
    onProgress: (processed: Int, total: Int) -> Unit,
  ): ImportLinksResponse {
    // Snapshots are taken only when a report leaves this loop; the builder holds the confirmed chunks until then.
    val report = ImportReportBuilder(initial)
    var offset = startIndex
    try {
      while (offset < items.size) {
        val chunk = offset until minOf(offset + ValidationUtils.IMPORT_CHUNK_SIZE, items.size)
        val result = try {
          runSuspendCatching {
            runAuthenticated(
              beforeSessionEnd = {
                _pendingImport.value =
                  PendingImport(baseUrl, items, onConflict, chunk.first, chunk, report.snapshot())
              },
            ) { cfg -> api.importChunk(cfg, items.subList(chunk.first, chunk.last + 1), onConflict) }
          }
        } catch (e: CancellationException) {
          throw ImportInterruptedException(
            "Import cancelled after ${chunk.first} of ${items.size} links.",
            report.snapshot(),
            chunk.first,
            chunk,
            e,
          )
        }
        val response = result.getOrElse { e ->
          throw ImportInterruptedException(
            e.message ?: "Import failed at row ${chunk.first + 1}.",
            report.snapshot(),
            chunk.first,
            chunk,
            e,
          )
        }
        report.add(response, offset = chunk.first, processed = chunk.last + 1)
        offset = chunk.last + 1
        onProgress(offset, items.size)
      }
    } finally {
      if (offset > startIndex) recordMutation(LinksMutation.BulkImported)
    }
    return report.snapshot()
  }

  // D22: a sign-in changes epoch only when isAuthenticated actually flips, so bootstrap re-runs and warnings keep
  // it. A session end always yields old + 1 (replaceSession).
  private fun SessionState.epochFor(authenticated: Boolean): Int =
    if (authenticated != isAuthenticated) epoch + 1 else epoch

  /** D27: only `0 until 60_000` ms after the token was set. A clock set back (negative elapsed) is outside. */
  private fun isWithinKvGraceWindow(tokenSetAtMillis: Long): Boolean {
    if (tokenSetAtMillis <= 0L) return false
    val elapsed = nowMillis() - tokenSetAtMillis
    return elapsed in 0 until ValidationUtils.KV_PROPAGATION_GRACE_MS
  }

  companion object {
    const val SESSION_EXPIRED_MESSAGE = "Session expired or token revoked (401 Unauthorized)."
    const val CREDENTIALS_RESET_MESSAGE = "Stored credentials could not be read. Sign in again."
    const val KV_PROPAGATION_WARNING =
      "Token was saved recently and may still be propagating across Cloudflare KV edge nodes (up to 60s)."
    const val EXPORT_TOO_LARGE_MESSAGE = "Export exceeds 100,000 links"
    const val SESSION_CHANGED_MESSAGE = "The session ended before the change was saved."
    private const val CONNECTIVITY_FALLBACK_MESSAGE = "Could not reach the server."

    /** The export ceiling, as [EXPORT_TOO_LARGE_MESSAGE] states it. */
    const val MAX_EXPORT_LINKS = 100_000

    /** 100 pages of [ValidationUtils.EXPORT_MAX_LIMIT] (1,000) links: [MAX_EXPORT_LINKS]. */
    const val MAX_EXPORT_PAGES = MAX_EXPORT_LINKS / ValidationUtils.EXPORT_MAX_LIMIT
  }
}

/**
 * Accumulates chunk reports in place, so an import costs time linear in its rows (audit L4). Starts from [initial]
 * (empty, or a [PendingImport]'s partial report) and hands out immutable copies through [snapshot].
 */
private class ImportReportBuilder(private val initial: ImportLinksResponse) {
  private var processed = initial.summary.total
  private var created = initial.summary.created
  private var updated = initial.summary.updated
  private var skipped = initial.summary.skipped
  private var failed = initial.summary.failed
  private val skippedSlugs = initial.skippedSlugs.toMutableList()
  private val createdSlugs = initial.createdSlugs.toMutableList()
  private val updatedSlugs = initial.updatedSlugs.toMutableList()
  private val errors = initial.errors.toMutableList()
  private val results = initial.results.toMutableList()

  /** Adds the report of the chunk starting at row [offset]; [processed] is the row count confirmed after it. */
  fun add(chunk: ImportLinksResponse, offset: Int, processed: Int) {
    this.processed = processed
    created += chunk.summary.created
    updated += chunk.summary.updated
    skipped += chunk.summary.skipped
    failed += chunk.summary.failed
    skippedSlugs += chunk.skippedSlugs
    createdSlugs += chunk.createdSlugs
    updatedSlugs += chunk.updatedSlugs
    chunk.errors.mapTo(errors) { it.copy(index = it.index + offset) }
    chunk.results.mapTo(results) { it.copy(index = it.index + offset) }
  }

  fun snapshot(): ImportLinksResponse = initial.copy(
    summary = ImportSummary(
      total = processed,
      created = created,
      updated = updated,
      skipped = skipped,
      failed = failed,
    ),
    skippedSlugs = skippedSlugs.toList(),
    createdSlugs = createdSlugs.toList(),
    updatedSlugs = updatedSlugs.toList(),
    errors = errors.toList(),
    results = results.toList(),
  )
}

/** A link mutation that succeeded on the server. */
sealed interface LinksMutation {
  data class Created(val link: LinkRecord) : LinksMutation
  data class Updated(val link: LinkRecord, val patch: LinkPatch) : LinksMutation
  data class Deleted(val id: String) : LinksMutation
  data object BulkImported : LinksMutation
}

/** [version] counts mutations; a collector that skipped versions only knows [lastMutation], so it must reload. */
data class LinksRevision(val version: Int = 0, val lastMutation: LinksMutation? = null)
