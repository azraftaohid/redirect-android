package me.azraftaohid.redirect.data.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.LinkPatch
import me.azraftaohid.redirect.domain.model.RedirectApiException
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RedirectApiClientTest {
  private val http = FakeHttp()
  private val api = http.apiClient()
  private val config = ServerConfig(
    baseUrl = "http://go.example.com",
    apiToken = " tok-1 ",
    cfAccessClientId = "cf-id",
    cfAccessClientSecret = "cf-secret",
  )

  private inline fun <reified T : Throwable> failureOf(crossinline call: suspend () -> Unit): T {
    try {
      runBlocking { call() }
    } catch (e: Throwable) {
      if (e is T) return e
      throw AssertionError("expected ${T::class.simpleName}, got $e", e)
    }
    fail("expected ${T::class.simpleName}")
    throw AssertionError()
  }

  @Test
  fun requests_carryBearerAndZeroTrustHeaders() {
    http.handler = { FakeHttp.principal() }
    runBlocking { api.verifyAuth(config) }
    val headers = http.recorded.single().request.headers
    assertEquals("Bearer tok-1", headers["Authorization"])
    assertEquals("cf-id", headers["CF-Access-Client-Id"])
    assertEquals("cf-secret", headers["CF-Access-Client-Secret"])
    assertEquals("application/json", headers["Accept"])
  }

  @Test
  fun defaultClient_neverFollowsRedirects() {
    val client = RedirectApiClient.defaultOkHttpClient()
    assertFalse(client.followRedirects)
    assertFalse(client.followSslRedirects)
  }

  @Test
  fun redirectToSameHostOnHttps_isHttpsRedirect() {
    listOf("https://go.example.com/api/v1/auth/verify", "https://go.example.com/").forEach { location ->
      http.handler = { Reply(301, "", "text/html", mapOf("Location" to location)) }
      val e = failureOf<RedirectApiException> { api.verifyAuth(config) }
      assertEquals(RedirectApiClient.HTTPS_REDIRECT, e.code)
      assertEquals(301, e.status)
      assertEquals("Server redirects to HTTPS. Use https:// in the server URL.", e.message)
    }
  }

  @Test
  fun httpsRedirectDuringInitialTokenPing_isDiagnosedToo() {
    http.handler = { Reply(308, "", "text/html", mapOf("Location" to "https://go.example.com/api/v1/auth/verify")) }
    val e = failureOf<RedirectApiException> { api.bootstrapInitialTokenPing("http://go.example.com") }
    assertEquals(RedirectApiClient.HTTPS_REDIRECT, e.code)
  }

  @Test
  fun initialTokenPing_acceptsOnly200And401() {
    listOf(200, 401).forEach { code ->
      http.handler = { FakeHttp.error(code) }
      runBlocking { api.bootstrapInitialTokenPing("http://go.example.com") }
    }
    listOf(404, 500).forEach { code ->
      http.handler = { FakeHttp.error(code) }
      val e = failureOf<RedirectApiException> { api.bootstrapInitialTokenPing("http://go.example.com") }
      assertEquals(code, e.status)
    }
  }

  @Test
  fun otherRedirects_areAccessExpired() {
    listOf(
      "https://team.cloudflareaccess.com/cdn-cgi/access/login", // another host
      "http://go.example.com/elsewhere", // same host, still http
      null, // no Location
    ).forEach { location ->
      http.handler = { Reply(302, "", "text/html", location?.let { mapOf("Location" to it) }.orEmpty()) }
      val e = failureOf<AccessSessionExpiredException> { api.verifyAuth(config) }
      assertEquals(302, e.status)
    }
  }

  @Test
  fun redirectWithinHttps_isAccessExpired() {
    http.handler = { Reply(302, "", "text/html", mapOf("Location" to "https://go.example.com/login")) }
    failureOf<AccessSessionExpiredException> { api.verifyAuth(config.copy(baseUrl = "https://go.example.com")) }
  }

  @Test
  fun htmlBelow500_isHtmlDiagnosis() {
    listOf(200, 403, 404).forEach { code ->
      http.handler = { Reply(code, "<html>login</html>", "text/html; charset=utf-8") }
      val e = failureOf<AccessSessionExpiredException> { api.verifyAuth(config) }
      assertEquals(RedirectApiClient.HTML_RESPONSE_MESSAGE, e.message)
    }
  }

  @Test
  fun htmlAt500_isAnHttpError() {
    http.handler = { Reply(502, "<html>bad gateway</html>", "text/html") }
    val e = failureOf<RedirectApiException> { api.verifyAuth(config) }
    assertEquals(502, e.status)
    assertEquals("Request failed with HTTP 502", e.message)
  }

  @Test
  fun tooManyRequests_includesRetryAfter() {
    http.handler = {
      Reply(429, """{"error":{"code":"rate_limited","message":"Slow down."}}""", headers = mapOf("Retry-After" to "30"))
    }
    val e = failureOf<RedirectApiException> { api.verifyAuth(config) }
    assertEquals(429, e.status)
    assertEquals("rate_limited", e.code)
    assertEquals("Slow down. Try again in 30s.", e.message)
  }

  @Test
  fun errorEnvelope_messageNeverIncludesDetails() {
    http.handler = {
      Reply(
        400,
        """{"error":{"code":"validation_error","message":"Invalid link.","details":{"fieldErrors":{"slug":["bad"]}}}}""",
      )
    }
    val e = failureOf<RedirectApiException> { api.verifyAuth(config) }
    assertEquals("validation_error", e.code)
    assertEquals("Invalid link.", e.message)
  }

  @Test
  fun patch_sendsExplicitNullsOnlyForChangedFields() {
    http.handler = {
      Reply(
        200,
        """{"id":"l1","slug":"docs","targetUrl":"https://example.com","createdAt":"t","updatedAt":"t"}""",
      )
    }
    runBlocking { api.patchLink(config, "l1", LinkPatch(title = null, hasTitle = true)) }

    val rec = http.recorded.single()
    assertEquals("PATCH", rec.request.method)
    assertEquals("/api/v1/links/l1", rec.path)
    val body = Json.parseToJsonElement(rec.body).jsonObject
    assertEquals(setOf("title"), body.keys)
    assertTrue(body["title"] is JsonNull)
  }

  @Test
  fun exportPage_passesCursorAndLimit() {
    http.handler = { Reply(200, """{"version":1,"exportedAt":"t","count":0,"links":[]}""") }
    runBlocking { api.exportLinksPage(config, cursor = "c2") }
    val url = http.recorded.single().request.url
    assertEquals("c2", url.queryParameter("cursor"))
    assertEquals("500", url.queryParameter("limit"))

    runBlocking { api.exportLinksPage(config, cursor = null) }
    assertNull(http.recorded.last().request.url.queryParameter("cursor"))
  }
}
