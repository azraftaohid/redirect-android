package me.azraftaohid.redirect.testing

import me.azraftaohid.redirect.data.network.RedirectApiClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.Collections

/** One canned HTTP answer. */
data class Reply(
  val code: Int,
  val body: String = "{}",
  val contentType: String = "application/json",
  val headers: Map<String, String> = emptyMap(),
)

/** A request the fake received, with its body already read. */
data class Recorded(val request: Request, val body: String) {
  val path: String get() = request.url.encodedPath
}

/**
 * Fakes the server with an OkHttp application interceptor (blueprint §8, no MockWebServer). [handler] decides each
 * reply and may throw (for example an `IOException`) to simulate a transport failure.
 */
class FakeHttp(@Volatile var handler: (Recorded) -> Reply = { Reply(404) }) : Interceptor {
  val recorded: MutableList<Recorded> = Collections.synchronizedList(mutableListOf())

  fun calls(path: String): List<Recorded> = synchronized(recorded) { recorded.filter { it.path == path } }

  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
    val rec = Recorded(request, body)
    recorded += rec
    val reply = handler(rec)
    val builder = Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(reply.code)
      .message("fake")
      .header("Content-Type", reply.contentType)
      .body(reply.body.toResponseBody(reply.contentType.toMediaType()))
    reply.headers.forEach { (k, v) -> builder.header(k, v) }
    return builder.build()
  }

  fun apiClient(): RedirectApiClient =
    RedirectApiClient(RedirectApiClient.defaultOkHttpClient().newBuilder().addInterceptor(this).build())

  companion object {
    const val VERIFY = "/api/v1/auth/verify"
    const val LINKS = "/api/v1/links"
    const val EXPORT = "/api/v1/links/export"
    const val IMPORT = "/api/v1/links/import"

    fun principal(kind: String = "initial", id: String = "initial"): Reply =
      Reply(200, """{"principal":{"kind":"$kind","id":"$id","name":"Test"}}""")

    fun error(code: Int, apiCode: String = "error", message: String = "Error $code"): Reply =
      Reply(code, """{"error":{"code":"$apiCode","message":"$message"}}""")

    val emptyLinks = Reply(200, """{"data":[],"pagination":{"total":0,"limit":20,"offset":0,"hasMore":false}}""")

    /** A `limit=1` link list reporting [total] links, as the export pre-check reads it. */
    fun linksTotal(total: Int): Reply =
      Reply(200, """{"data":[],"pagination":{"total":$total,"limit":1,"offset":0,"hasMore":${total > 0}}}""")
  }
}
