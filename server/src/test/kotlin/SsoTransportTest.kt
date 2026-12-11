package ch.nokillswit

import ch.nokillswit.auth.sso.BoundedSsoHttp
import ch.nokillswit.auth.sso.MAX_SSO_HTTP_BODY_BYTES
import ch.nokillswit.auth.sso.SsoHttpException
import ch.nokillswit.auth.sso.SsoHttpFailure
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** The bounded, non-redirecting HTTP transport used only for operator-configured OIDC endpoints. */
class SsoTransportTest {

    private class Fixture : AutoCloseable {
        private val handlers = Executors.newCachedThreadPool()
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = handlers
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"

        override fun close() {
            server.stop(0)
            handlers.shutdownNow()
        }
    }

    private fun failureOf(block: suspend () -> Unit): SsoHttpException =
        assertFailsWith<SsoHttpException> { runBlocking { block() } }

    @Test
    fun `GET and form POST preserve provider responses and send the constrained wire shape`() {
        Fixture().use { fixture ->
            val getRequest = AtomicReference<Map<String, String?>>()
            val postRequest = AtomicReference<Map<String, String?>>()
            fixture.server.createContext("/discovery") { exchange ->
                getRequest.set(
                    mapOf(
                        "method" to exchange.requestMethod,
                        "accept" to exchange.requestHeaders.getFirst("Accept"),
                        "encoding" to exchange.requestHeaders.getFirst("Accept-Encoding"),
                        "authorization" to exchange.requestHeaders.getFirst("Authorization"),
                    ),
                )
                exchange.reply(200, """{"issuer":"fixture"}""")
            }
            fixture.server.createContext("/token") { exchange ->
                postRequest.set(
                    mapOf(
                        "method" to exchange.requestMethod,
                        "contentType" to exchange.requestHeaders.getFirst("Content-Type"),
                        "authorization" to exchange.requestHeaders.getFirst("Authorization"),
                        "body" to exchange.requestBody.readBytes().toString(Charsets.UTF_8),
                    ),
                )
                exchange.reply(400, """{"error":"invalid_grant"}""")
            }

            val client = BoundedSsoHttp(allowHttp = true)
            val discovery = runBlocking { client.getJson("${fixture.base}/discovery") }
            assertEquals(200, discovery.status)
            assertEquals("""{"issuer":"fixture"}""", discovery.body)
            assertEquals("SsoHttpResponse(status=200)", discovery.toString())
            assertEquals("GET", getRequest.get()["method"])
            assertEquals("application/json", getRequest.get()["accept"])
            assertEquals("identity", getRequest.get()["encoding"])
            assertNull(getRequest.get()["authorization"])

            val token = runBlocking {
                client.postForm(
                    "${fixture.base}/token",
                    linkedMapOf("grant_type" to "authorization_code", "code" to "a b&c=d"),
                    basicAuth = "client:id" to "s:3c+r%t x",
                )
            }
            assertEquals(400, token.status, "provider 4xx responses remain data for the OIDC protocol layer")
            assertEquals("""{"error":"invalid_grant"}""", token.body)
            assertEquals("POST", postRequest.get()["method"])
            assertTrue(postRequest.get()["contentType"].orEmpty().startsWith("application/x-www-form-urlencoded"))
            assertEquals("grant_type=authorization_code&code=a+b%26c%3Dd", postRequest.get()["body"])
            val decoded = Base64.getDecoder()
                .decode(postRequest.get()["authorization"]!!.removePrefix("Basic "))
                .toString(Charsets.UTF_8)
            assertEquals("client%3Aid:s%3A3c%2Br%25t+x", decoded)
        }
    }

    @Test
    fun `redirects are observations rather than followed provider requests`() {
        Fixture().use { fixture ->
            val redirectedRequests = AtomicInteger()
            fixture.server.createContext("/redirect") { exchange ->
                exchange.responseHeaders.add("Location", "${fixture.base}/unexpected")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            fixture.server.createContext("/unexpected") { exchange ->
                redirectedRequests.incrementAndGet()
                exchange.reply(200, "unexpected")
            }

            val response = runBlocking { BoundedSsoHttp(allowHttp = true).getJson("${fixture.base}/redirect") }
            assertEquals(302, response.status)
            assertEquals("", response.body)
            assertEquals(0, redirectedRequests.get())
        }
    }

    @Test
    fun `the body limit accepts its boundary and refuses declared and streamed overflow`() {
        Fixture().use { fixture ->
            fixture.server.createContext("/exact") { it.writeBody(MAX_SSO_HTTP_BODY_BYTES, chunked = false) }
            fixture.server.createContext("/declared") { it.writeBody(MAX_SSO_HTTP_BODY_BYTES + 1, chunked = false) }
            fixture.server.createContext("/streamed") { it.writeBody(MAX_SSO_HTTP_BODY_BYTES + 1, chunked = true) }
            val client = BoundedSsoHttp(allowHttp = true)

            assertEquals(
                MAX_SSO_HTTP_BODY_BYTES,
                runBlocking { client.getJson("${fixture.base}/exact") }.body.length,
            )
            assertEquals(
                SsoHttpFailure.TOO_LARGE,
                failureOf { client.getJson("${fixture.base}/declared") }.kind,
            )
            val streamed = failureOf { client.getJson("${fixture.base}/streamed") }
            assertEquals(SsoHttpFailure.TOO_LARGE, streamed.kind)
            assertEquals("http", streamed.scheme)
            assertEquals("127.0.0.1", streamed.host)
        }
    }

    @Test
    fun `plain HTTP needs the explicit development opt-in and URL credentials and fragments are refused`() {
        Fixture().use { fixture ->
            fixture.server.createContext("/plain") { it.reply(200, "ok") }
            val plain = "${fixture.base}/plain"
            assertEquals(SsoHttpFailure.INVALID_URL, failureOf { BoundedSsoHttp(false).getJson(plain) }.kind)
            assertEquals("ok", runBlocking { BoundedSsoHttp(true).getJson(plain) }.body)

            val credential = failureOf {
                BoundedSsoHttp(true).getJson("http://user:hunter2@127.0.0.1/plain")
            }
            assertEquals(SsoHttpFailure.INVALID_URL, credential.kind)
            assertFalse(credential.message.orEmpty().contains("hunter2"))
            for (bad in listOf("", "not a url", "ftp://127.0.0.1/x", "https:///x", "$plain#fragment")) {
                assertEquals(
                    SsoHttpFailure.INVALID_URL,
                    failureOf { BoundedSsoHttp(true).getJson(bad) }.kind,
                    "expected refusal for '$bad'",
                )
            }
        }
    }

    @Test
    fun `connection failures are classified without exposing the endpoint path or query`() {
        val failure = failureOf {
            BoundedSsoHttp(allowHttp = true).getJson("http://127.0.0.1:1/private-path?code=sensitive")
        }
        assertEquals(SsoHttpFailure.UNAVAILABLE, failure.kind)
        assertEquals("http", failure.scheme)
        assertEquals("127.0.0.1", failure.host)
        assertFalse(failure.message.orEmpty().contains("private-path"))
        assertFalse(failure.message.orEmpty().contains("sensitive"))
        assertNull(failure.cause)
    }

    @Test
    fun `a stalled provider is typed as a timeout and caller cancellation stays cancellation`() {
        val timeoutRelease = CountDownLatch(1)
        val cancellationStarted = CountDownLatch(1)
        val cancellationRelease = CountDownLatch(1)
        Fixture().use { fixture ->
            fixture.server.createContext("/timeout") { exchange ->
                timeoutRelease.await()
                exchange.close()
            }
            fixture.server.createContext("/cancel") { exchange ->
                cancellationStarted.countDown()
                cancellationRelease.await()
                exchange.close()
            }
            try {
                val timedOut = failureOf {
                    BoundedSsoHttp(allowHttp = true, timeout = Duration.ofMillis(100))
                        .getJson("${fixture.base}/timeout")
                }
                assertEquals(SsoHttpFailure.TIMEOUT, timedOut.kind)

                runBlocking {
                    val pending = async { BoundedSsoHttp(true).getJson("${fixture.base}/cancel") }
                    withContext(Dispatchers.IO) {
                        assertTrue(cancellationStarted.await(2, TimeUnit.SECONDS), "provider fixture was reached")
                    }
                    pending.cancelAndJoin()
                    assertFailsWith<CancellationException> { pending.await() }
                }
            } finally {
                timeoutRelease.countDown()
                cancellationRelease.countDown()
            }
        }
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
    }

    private fun HttpExchange.writeBody(size: Int, chunked: Boolean) {
        try {
            sendResponseHeaders(200, if (chunked) 0 else size.toLong())
            responseBody.use { it.write(ByteArray(size) { 'x'.code.toByte() }) }
        } catch (_: IOException) {
            // The client deliberately disconnects as soon as the streaming cap is crossed.
        }
    }
}
