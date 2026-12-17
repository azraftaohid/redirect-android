package me.azraftaohid.redirect.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.ApiErrorEnvelope
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.CreateTokenRequest
import me.azraftaohid.redirect.domain.model.CreateTokenResponse
import me.azraftaohid.redirect.domain.model.DeleteResult
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.ImportLinksRequest
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.domain.model.LinkSortOption
import me.azraftaohid.redirect.domain.model.LinkStatsResponse
import me.azraftaohid.redirect.domain.model.LinksExportEnvelope
import me.azraftaohid.redirect.domain.model.PaginatedLinks
import me.azraftaohid.redirect.domain.model.Principal
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.RevokeAllTokensResponse
import me.azraftaohid.redirect.domain.model.RotateInitialTokenResponse
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.model.StatusFilter
import me.azraftaohid.redirect.domain.model.TokenInfo
import me.azraftaohid.redirect.domain.model.TokensListResponse
import me.azraftaohid.redirect.domain.model.VerifyAuthResponse
import me.azraftaohid.redirect.domain.util.ValidationUtils
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class RedirectApiClient(private val client: OkHttpClient = defaultOkHttpClient()) {
  /**
   * Shares [client]'s pool, dispatcher, timeouts, redirect policy, and interceptors, but never silently resends a
   * request after a connection failure. Used for every non-GET call: a resent POST/PATCH/DELETE can duplicate a link,
   * mint a second token, or replay a rotated token and end the session.
   */
  private val noRetryClient: OkHttpClient = client.newBuilder().retryOnConnectionFailure(false).build()

  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
  }
  private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

  suspend fun bootstrapInitialTokenPing(
    baseUrl: String,
    cfAccessClientId: String = "",
    cfAccessClientSecret: String = "",
  ): Unit = withContext(Dispatchers.IO) {
    val config = ServerConfig(
      baseUrl = ValidationUtils.normalizeServerBaseUrl(baseUrl),
      cfAccessClientId = cfAccessClientId.trim(),
      cfAccessClientSecret = cfAccessClientSecret.trim(),
    )
    val url = buildUrl(config.baseUrl, apiPath("auth", "verify"))
    val req = Request.Builder()
      .url(url)
      .get()
      .header("Accept", "application/json")
      .applyZeroTrust(config)
      .build()

    client.newCall(req).execute().use { response ->
      // 401 is expected when bootstrapping unauthenticated initial_token
      diagnoseNonJson(response)
      if (response.code != 401 && response.code != 200) {
        throw RedirectApiException(
          status = response.code,
          code = "http_${response.code}",
          message = "Request failed with HTTP ${response.code}",
        )
      }
    }
  }

  suspend fun verifyAuth(config: ServerConfig): Principal {
    val res = executeJson(
      config = config,
      method = "GET",
      path = apiPath("auth", "verify"),
      deserializer = VerifyAuthResponse.serializer(),
    )
    return res.principal
  }

  suspend fun listLinks(
    config: ServerConfig,
    search: String = "",
    tag: String? = null,
    slug: String? = null,
    targetUrl: String? = null,
    statusFilter: StatusFilter = StatusFilter.ALL,
    sortOption: LinkSortOption = LinkSortOption.NEWEST,
    limit: Int = ValidationUtils.PAGE_SIZE,
    offset: Int = 0,
  ): PaginatedLinks {
    val params = linkedMapOf<String, String>()
    if (search.isNotBlank()) params["search"] = search.trim()
    if (!tag.isNullOrBlank()) params["tag"] = tag.trim()
    if (!slug.isNullOrBlank()) params["slug"] = slug.trim()
    if (!targetUrl.isNullOrBlank()) params["targetUrl"] = targetUrl.trim()
    statusFilter.queryValue?.let { params["isActive"] = it.toString() }
    params["sortBy"] = sortOption.sortBy
    params["sortOrder"] = sortOption.sortOrder
    params["limit"] = limit.toString()
    params["offset"] = offset.toString()

    return executeJson(
      config = config,
      method = "GET",
      path = apiPath("links"),
      queryParams = params,
      deserializer = PaginatedLinks.serializer(),
    )
  }

  suspend fun createLink(config: ServerConfig, request: CreateLinkRequest): LinkRecord {
    val bodyStr = json.encodeToString(CreateLinkRequest.serializer(), request)
    return executeJson(
      config = config,
      method = "POST",
      path = apiPath("links"),
      body = bodyStr.toRequestBody(jsonMediaType),
      deserializer = LinkRecord.serializer(),
    )
  }

  suspend fun patchLink(config: ServerConfig, id: String, patch: LinkPatch): LinkRecord {
    val bodyStr = patch.toJsonObject().toString()
    return executeJson(
      config = config,
      method = "PATCH",
      path = apiPath("links", id),
      body = bodyStr.toRequestBody(jsonMediaType),
      deserializer = LinkRecord.serializer(),
    )
  }

  suspend fun deleteLink(config: ServerConfig, id: String): DeleteResult = executeJson(
    config = config,
    method = "DELETE",
    path = apiPath("links", id),
    deserializer = DeleteResult.serializer(),
  )

  suspend fun getLinkStats(config: ServerConfig, id: String, days: Int): LinkStatsResponse = executeJson(
    config = config,
    method = "GET",
    path = apiPath("links", id, "stats"),
    queryParams = mapOf("days" to days.toString()),
    deserializer = LinkStatsResponse.serializer(),
  )

  suspend fun listTokens(config: ServerConfig): List<TokenInfo> = executeJson(
    config = config,
    method = "GET",
    path = apiPath("tokens"),
    deserializer = TokensListResponse.serializer(),
  ).data

  suspend fun createToken(config: ServerConfig, request: CreateTokenRequest): CreateTokenResponse {
    val bodyStr = json.encodeToString(CreateTokenRequest.serializer(), request)
    return executeJson(
      config = config,
      method = "POST",
      path = apiPath("tokens"),
      body = bodyStr.toRequestBody(jsonMediaType),
      deserializer = CreateTokenResponse.serializer(),
    )
  }

  suspend fun revokeToken(config: ServerConfig, id: String): DeleteResult = executeJson(
    config = config,
    method = "DELETE",
    path = apiPath("tokens", id),
    deserializer = DeleteResult.serializer(),
  )

  suspend fun revokeAllTokens(config: ServerConfig): RevokeAllTokensResponse = executeJson(
    config = config,
    method = "DELETE",
    path = apiPath("tokens"),
    deserializer = RevokeAllTokensResponse.serializer(),
  )

  suspend fun rotateInitialToken(config: ServerConfig): RotateInitialTokenResponse = executeJson(
    config = config,
    method = "POST",
    path = apiPath("tokens", "initial", "rotate"),
    body = ByteArray(0).toRequestBody(null),
    deserializer = RotateInitialTokenResponse.serializer(),
  )

  /** One page of `GET /api/v1/links/export`. The repository follows the cursor. */
  suspend fun exportLinksPage(
    config: ServerConfig,
    cursor: String?,
    limit: Int = ValidationUtils.EXPORT_DEFAULT_LIMIT,
  ): LinksExportEnvelope {
    val params = linkedMapOf("limit" to limit.toString())
    if (cursor != null) params["cursor"] = cursor
    return executeJson(
      config = config,
      method = "GET",
      path = apiPath("links", "export"),
      queryParams = params,
      deserializer = LinksExportEnvelope.serializer(),
    )
  }

  /** One `POST /api/v1/links/import` request. The repository splits the import into chunks. */
  suspend fun importChunk(
    config: ServerConfig,
    links: List<ImportLinkInput>,
    onConflict: ImportConflictMode,
  ): ImportLinksResponse {
    val reqBody = json.encodeToString(
      ImportLinksRequest.serializer(),
      ImportLinksRequest(version = 1, onConflict = onConflict.apiValue, links = links),
    )
    return executeJson(
      config = config,
      method = "POST",
      path = apiPath("links", "import"),
      body = reqBody.toRequestBody(jsonMediaType),
      deserializer = ImportLinksResponse.serializer(),
    )
  }

  private suspend fun <T> executeJson(
    config: ServerConfig,
    method: String,
    path: List<String>,
    queryParams: Map<String, String> = emptyMap(),
    body: RequestBody? = null,
    deserializer: DeserializationStrategy<T>,
  ): T = withContext(Dispatchers.IO) {
    val url = buildUrl(config.baseUrl, path, queryParams)
    val builder = Request.Builder()
      .url(url)
      .header("Accept", "application/json")
      .applyZeroTrust(config)

    if (config.apiToken.isNotBlank()) {
      builder.header("Authorization", "Bearer ${config.apiToken.trim()}")
    }

    when (method) {
      "GET" -> builder.get()
      "POST" -> builder.post(body ?: ByteArray(0).toRequestBody(null))
      "PATCH" -> builder.patch(body ?: ByteArray(0).toRequestBody(null))
      "DELETE" -> builder.delete(body)
      else -> builder.method(method, body)
    }

    val caller = if (method == "GET") client else noRetryClient
    caller.newCall(builder.build()).execute().use { response ->
      diagnoseNonJson(response)
      val rawBody = response.body.string()
      if (!response.isSuccessful) {
        val parsedError = try {
          json.decodeFromString(ApiErrorEnvelope.serializer(), rawBody).error
        } catch (_: Exception) {
          null
        }
        val retryAfter = response.header("Retry-After")?.trim()
        // Only the message: Zod `details` never reach the UI (§4.2).
        val message = when {
          response.code == 429 && !retryAfter.isNullOrEmpty() -> {
            val base = parsedError?.message ?: "Too many requests."
            "$base Try again in ${retryAfter}s."
          }

          parsedError != null -> parsedError.message

          else -> "Request failed with HTTP ${response.code}"
        }
        throw RedirectApiException(
          status = response.code,
          code = parsedError?.code ?: "http_${response.code}",
          message = message,
        )
      }
      try {
        json.decodeFromString(deserializer, rawBody)
      } catch (e: Exception) {
        throw IOException("Unexpected response format from server.", e)
      }
    }
  }

  /**
   * Redirects are never followed (§4.2). A 3xx to the same host on `https://` means the server URL should use
   * https; any other 3xx is Cloudflare Access. A `<500` HTML answer means the URL does not reach the Worker API.
   */
  private fun diagnoseNonJson(response: Response) {
    if (response.code in 300..399) {
      val from = response.request.url
      val target = response.header("Location")?.let(from::resolve)
      if (from.scheme == "http" && target?.scheme == "https" && target.host == from.host) {
        throw RedirectApiException(status = response.code, code = HTTPS_REDIRECT, message = HTTPS_REDIRECT_MESSAGE)
      }
      throw AccessSessionExpiredException(response.code)
    }
    val contentType = response.header("Content-Type").orEmpty()
    if (response.code < 500 && contentType.contains("text/html", ignoreCase = true)) {
      throw AccessSessionExpiredException(response.code, HTML_RESPONSE_MESSAGE)
    }
  }

  /** `/api/v1/` followed by [segments]. Each segment is percent-encoded as exactly one path segment by [buildUrl]. */
  private fun apiPath(vararg segments: String): List<String> = listOf("api", "v1", *segments)

  private fun buildUrl(baseUrl: String, path: List<String>, queryParams: Map<String, String> = emptyMap()): String {
    val normalized = ValidationUtils.normalizeServerBaseUrl(baseUrl)
    val parsed = normalized.toHttpUrlOrNull()
      ?: throw IllegalArgumentException("Invalid server URL: $baseUrl")
    val builder = parsed.newBuilder()
    path.forEach { segment ->
      // OkHttp resolves "." and ".." instead of encoding them, so they could never stay one segment.
      require(segment.isNotEmpty() && segment != "." && segment != "..") { "Invalid path segment: \"$segment\"" }
      builder.addPathSegment(segment)
    }
    queryParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
    return builder.build().toString()
  }

  private fun Request.Builder.applyZeroTrust(config: ServerConfig): Request.Builder {
    if (config.cfAccessClientId.isNotBlank()) {
      header("CF-Access-Client-Id", config.cfAccessClientId.trim())
    }
    if (config.cfAccessClientSecret.isNotBlank()) {
      header("CF-Access-Client-Secret", config.cfAccessClientSecret.trim())
    }
    return this
  }

  companion object {
    const val HTTPS_REDIRECT = "https_redirect"
    const val HTTPS_REDIRECT_MESSAGE = "Server redirects to HTTPS. Use https:// in the server URL."
    const val HTML_RESPONSE_MESSAGE =
      "Server returned HTML instead of JSON. Check the server URL or Cloudflare Access headers."

    fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
      .followRedirects(false)
      .followSslRedirects(false)
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .build()
  }
}
