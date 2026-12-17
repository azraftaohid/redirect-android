package me.azraftaohid.redirect.data.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import me.azraftaohid.redirect.domain.model.AccessSessionExpiredException
import me.azraftaohid.redirect.domain.model.CreateLinkRequest
import me.azraftaohid.redirect.domain.model.CreateTokenRequest
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportLinkInput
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
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis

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
  fun defaultClient_keepsConnectionRetriesForGet() {
    assertTrue(RedirectApiClient.defaultOkHttpClient().retryOnConnectionFailure)
  }

  @Test
  fun mutatingCalls_areNeverResentAfterADroppedKeepAliveConnection() {
    val calls: List<Pair<String, suspend RedirectApiClient.(ServerConfig) -> Unit>> = listOf(
      "POST /api/v1/links" to { createLink(it, CreateLinkRequest(targetUrl = "https://example.com")) },
      "POST /api/v1/tokens" to { createToken(it, CreateTokenRequest(name = "ci")) },
      "POST /api/v1/tokens/initial/rotate" to { rotateInitialToken(it) },
      "POST /api/v1/links/import" to {
        importChunk(
          it,
          listOf(ImportLinkInput(slug = "abcd1234", targetUrl = "https://example.com")),
          ImportConflictMode.SKIP,
        )
      },
      "PATCH /api/v1/links/l1" to { patchLink(it, "l1", LinkPatch(title = null, hasTitle = true)) },
      "DELETE /api/v1/links/l1" to { deleteLink(it, "l1") },
      "DELETE /api/v1/tokens/t1" to { revokeToken(it, "t1") },
      "DELETE /api/v1/tokens" to { revokeAllTokens(it) },
    )
    calls.forEach { (expected, call) ->
      // Request 0 warms a keep-alive connection; every later request is read in full, then the socket is reset.
      LoopbackServer { n, _, _ -> if (n == 0) LoopbackServer.reply() else null }.use { server ->
        val api = RedirectApiClient()
        runBlocking { api.verifyAuth(server.config) }
        failureOf<IOException> { api.call(server.config) }
        assertEquals(expected, listOf("GET /api/v1/auth/verify", expected), server.requests)
      }
    }
  }

  @Test
  fun get_isRetriedAfterADroppedKeepAliveConnection() {
    LoopbackServer { n, _, _ -> if (n != 1) LoopbackServer.reply() else null }.use { server ->
      val api = RedirectApiClient()
      runBlocking { api.verifyAuth(server.config) }
      assertEquals("initial", runBlocking { api.verifyAuth(server.config) }.id)
      assertEquals(List(3) { "GET /api/v1/auth/verify" }, server.requests)
    }
  }

  /**
   * Starts [call] against [server], cancels the caller [settleMillis] after [held] is counted down (then runs
   * [onCancel]), and returns what the caller saw plus how long the cancellation took to complete.
   */
  private fun cancelWhileHeld(
    server: LoopbackServer,
    held: CountDownLatch,
    settleMillis: Long = 0,
    onCancel: () -> Unit = {},
    call: suspend RedirectApiClient.(ServerConfig) -> Unit,
  ): Pair<Throwable?, Long> = runBlocking {
    val api = RedirectApiClient()
    val outcome = CompletableDeferred<Throwable?>()
    val job = launch(Dispatchers.Default) {
      try {
        api.call(server.config)
        outcome.complete(null)
      } catch (t: Throwable) {
        outcome.complete(t)
      }
    }
    assertTrue("server never received the request", held.await(5, TimeUnit.SECONDS))
    delay(settleMillis)
    val elapsed = measureTimeMillis {
      job.cancel()
      onCancel()
      job.join()
    }
    outcome.await() to elapsed
  }

  @Test
  fun cancellingTheCaller_abortsAHeldCallPromptly() {
    val held = CountDownLatch(1)
    val closedByClient = CountDownLatch(1)
    LoopbackServer { _, input, _ ->
      held.countDown()
      LoopbackServer.awaitClose(input)
      closedByClient.countDown()
      null
    }.use { server ->
      val (outcome, elapsed) = cancelWhileHeld(server, held) { verifyAuth(it) }
      assertTrue("$outcome", outcome is CancellationException)
      assertTrue("took ${elapsed}ms; the read timeout is 30s", elapsed < 5_000)
      assertTrue("socket left open", closedByClient.await(5, TimeUnit.SECONDS))
    }
  }

  @Test
  fun errorArrivingAfterCancellation_isReportedAsCancellation() {
    val held = CountDownLatch(1)
    val release = CountDownLatch(1)
    LoopbackServer { _, _, _ ->
      held.countDown()
      release.await(10, TimeUnit.SECONDS)
      LoopbackServer.reply(500, """{"error":{"code":"internal","message":"Chunk failed."}}""")
    }.use { server ->
      val (outcome, elapsed) = cancelWhileHeld(server, held, onCancel = release::countDown) {
        importChunk(
          it,
          listOf(ImportLinkInput(slug = "abcd1234", targetUrl = "https://example.com")),
          ImportConflictMode.SKIP,
        )
      }
      assertTrue("$outcome", outcome is CancellationException)
      assertTrue("took ${elapsed}ms", elapsed < 5_000)
    }
  }

  @Test
  fun cancellingDuringABlockedBodyRead_abortsPromptly() {
    val held = CountDownLatch(1)
    val closedByClient = CountDownLatch(1)
    LoopbackServer { _, input, output ->
      // Headers and 10 of 100 promised body bytes, then nothing: the client blocks inside the body read.
      output.write(
        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{\"principal".toByteArray(),
      )
      output.flush()
      held.countDown()
      LoopbackServer.awaitClose(input)
      closedByClient.countDown()
      null
    }.use { server ->
      // Long enough for the client to parse the headers and block on the missing body bytes.
      val (outcome, elapsed) = cancelWhileHeld(server, held, settleMillis = 300) { verifyAuth(it) }
      assertTrue("$outcome", outcome is CancellationException)
      assertTrue("took ${elapsed}ms; the read timeout is 30s", elapsed < 5_000)
      assertTrue("socket left open", closedByClient.await(5, TimeUnit.SECONDS))
    }
  }

  @Test
  fun declaredLengthAboveCap_isRejectedWithoutReadingTheBody() {
    // The body never arrives: reading it would block until the 30s read timeout.
    LoopbackServer { _, input, output ->
      output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1025\r\n\r\n".toByteArray())
      output.flush()
      LoopbackServer.awaitClose(input)
      null
    }.use { server ->
      val api = RedirectApiClient(RedirectApiClient.defaultOkHttpClient(), maxResponseBytes = 1024)
      val elapsed = measureTimeMillis {
        val e = failureOf<IOException> { api.verifyAuth(server.config) }
        assertEquals(RedirectApiClient.RESPONSE_TOO_LARGE_MESSAGE, e.message)
      }
      assertTrue("took ${elapsed}ms", elapsed < 5_000)
    }
  }

  @Test
  fun chunkedBodyAboveCap_isRejected_atCapIsRead() {
    val principal = LoopbackServer.PRINCIPAL
    val atCap = principal + " ".repeat(1024 - principal.length) // trailing whitespace is valid JSON
    LoopbackServer { n, _, _ -> LoopbackServer.chunked(if (n == 0) "$atCap " else atCap) }.use { server ->
      val api = RedirectApiClient(RedirectApiClient.defaultOkHttpClient(), maxResponseBytes = 1024)
      val e = failureOf<IOException> { api.verifyAuth(server.config) }
      assertEquals(RedirectApiClient.RESPONSE_TOO_LARGE_MESSAGE, e.message)
      assertEquals("initial", runBlocking { api.verifyAuth(server.config) }.id)
    }
  }

  @Test
  fun defaultResponseCap_is16MiB() {
    assertEquals(16L * 1024 * 1024, RedirectApiClient.MAX_RESPONSE_BYTES)
  }

  @Test
  fun pathIds_arePercentEncodedAsOneSegment() {
    http.handler = { FakeHttp.error(404) }
    val id = "a/b?c#d"
    val encoded = "a%2Fb%3Fc%23d"
    failureOf<RedirectApiException> { api.patchLink(config, id, LinkPatch(title = "t")) }
    failureOf<RedirectApiException> { api.deleteLink(config, id) }
    failureOf<RedirectApiException> { api.getLinkStats(config, id, days = 7) }
    failureOf<RedirectApiException> { api.revokeToken(config, id) }

    assertEquals(
      listOf(
        "PATCH /api/v1/links/$encoded",
        "DELETE /api/v1/links/$encoded",
        "GET /api/v1/links/$encoded/stats",
        "DELETE /api/v1/tokens/$encoded",
      ),
      http.recorded.map { "${it.request.method} ${it.path}" },
    )
    http.recorded.forEach { assertTrue(id in it.request.url.pathSegments) }
    val statsUrl = http.recorded[2].request.url
    assertEquals(setOf("days"), statsUrl.queryParameterNames)
    assertNull(statsUrl.fragment)
  }

  @Test
  fun dotAndEmptyPathIds_areRejectedBeforeSending() {
    listOf("", ".", "..").forEach { id ->
      failureOf<IllegalArgumentException> { api.deleteLink(config, id) }
    }
    assertTrue(http.recorded.isEmpty())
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
    assertEquals("1000", url.queryParameter("limit"))

    runBlocking { api.exportLinksPage(config, cursor = null) }
    assertNull(http.recorded.last().request.url.queryParameter("cursor"))
  }
}

/**
 * A real HTTP/1.1 server on a loopback port (no MockWebServer). It records each request line, then [respond] gets the
 * request number, the connection's streams, and returns the raw reply, or null to reset the socket without one.
 * [respond] may block to hold the reply.
 */
private class LoopbackServer(private val respond: (index: Int, input: InputStream, output: OutputStream) -> String?) :
  Closeable {
  private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
  val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val config = ServerConfig(baseUrl = "http://127.0.0.1:${socket.localPort}", apiToken = "tok")

  init {
    thread(isDaemon = true) {
      while (true) {
        val conn = try {
          socket.accept()
        } catch (_: IOException) {
          break
        }
        try {
          conn.use(::serve)
        } catch (_: IOException) {
          // The client went away mid-reply (for example after a cancellation); serve the next connection.
        }
      }
    }
  }

  private fun serve(conn: Socket) {
    val input = conn.getInputStream().buffered()
    val output = conn.getOutputStream()
    while (true) {
      val head = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
      if (head.isEmpty()) return
      val length = head.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')
      input.readNBytes(length?.trim()?.toInt() ?: 0)
      val index = requests.size
      requests += head.first().substringBeforeLast(" ")
      val reply = respond(index, input, output)
      if (reply == null) {
        conn.setSoLinger(true, 0) // RST: the request reached the server, the reply is lost.
        return
      }
      output.write(reply.toByteArray())
    }
  }

  /** One CRLF-terminated line, or null at end of stream. */
  private fun InputStream.readLine(): String? {
    val line = StringBuilder()
    while (true) {
      when (val b = read()) {
        -1 -> return line.takeIf { it.isNotEmpty() }?.toString()
        '\n'.code -> return line.toString().removeSuffix("\r")
        else -> line.append(b.toChar())
      }
    }
  }

  override fun close() = socket.close()

  companion object {
    const val PRINCIPAL = """{"principal":{"kind":"initial","id":"initial","name":"Test"}}"""

    fun reply(code: Int = 200, body: String = PRINCIPAL, framing: String = "Content-Length: ${body.length}"): String =
      "HTTP/1.1 $code Test\r\nContent-Type: application/json\r\n$framing\r\n\r\n$body"

    fun chunked(body: String): String =
      reply(body = "${body.length.toString(16)}\r\n$body\r\n0\r\n\r\n", framing = "Transfer-Encoding: chunked")

    /** Blocks until the client closes or resets the connection. */
    fun awaitClose(input: InputStream) {
      try {
        do {
          val b = input.read()
        } while (b != -1)
      } catch (_: IOException) {
        // A reset counts as closed.
      }
    }
  }
}
