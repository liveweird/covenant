package ch.nokillswit.auth.sso

import io.ktor.util.AttributeKey
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

val SsoHttpKey = AttributeKey<SsoHttp>("SsoHttp")

internal const val MAX_SSO_HTTP_BODY_BYTES = 1024 * 1024
private const val TIMEOUT_MILLIS = 10_000

enum class SsoHttpFailure { INVALID_URL, TIMEOUT, UNAVAILABLE, TOO_LARGE, BUSY }

/** Safe fields only: never a URL path, query, credential, token or response body. */
class SsoHttpException(val kind: SsoHttpFailure, val scheme: String?, val host: String?) :
    RuntimeException("SSO provider request failed: ${kind.name}")

class SsoHttpResponse(val status: Int, val body: String) {
    override fun toString(): String = "SsoHttpResponse(status=$status)"
}

interface SsoHttp {
    suspend fun getJson(url: String): SsoHttpResponse
    suspend fun postForm(url: String, fields: Map<String, String>, basicAuth: Pair<String, String>): SsoHttpResponse
}

class BoundedSsoHttp(private val allowHttp: Boolean, timeout: Duration = Duration.ofMillis(TIMEOUT_MILLIS.toLong())) : SsoHttp {
    private val timeoutMillis = timeout.toMillis().coerceIn(1, Int.MAX_VALUE.toLong()).toInt()

    override suspend fun getJson(url: String): SsoHttpResponse = execute(url, "GET", null, null)

    override suspend fun postForm(
        url: String,
        fields: Map<String, String>,
        basicAuth: Pair<String, String>,
    ): SsoHttpResponse {
        val body = fields.entries.joinToString("&") { "${formEncode(it.key)}=${formEncode(it.value)}" }.toByteArray()
        val credentials = "${formEncode(basicAuth.first)}:${formEncode(basicAuth.second)}".toByteArray()
        return execute(url, "POST", body, "Basic ${Base64.getEncoder().encodeToString(credentials)}")
    }

    private suspend fun execute(raw: String, method: String, body: ByteArray?, authorization: String?): SsoHttpResponse {
        val target = parse(raw)
        return suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<HttpURLConnection?>()
            val future = try {
                executor.submit {
                    try {
                        val connection = target.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                        active.set(connection)
                        val response = try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = timeoutMillis
                    connection.readTimeout = timeoutMillis
                    connection.requestMethod = method
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    if (authorization != null) connection.setRequestProperty("Authorization", authorization)
                    if (body != null) {
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        connection.setFixedLengthStreamingMode(body.size)
                        connection.outputStream.use { it.write(body) }
                    }
                    val status = connection.responseCode
                    val declared = connection.contentLengthLong
                    if (declared > MAX_SSO_HTTP_BODY_BYTES) throw failure(target, SsoHttpFailure.TOO_LARGE)
                    val input = if (status >= 400) connection.errorStream else connection.inputStream
                    val bytes = input?.use { stream ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = stream.read(buffer)
                            if (read < 0) break
                            if (output.size() + read > MAX_SSO_HTTP_BODY_BYTES) throw failure(target, SsoHttpFailure.TOO_LARGE)
                            output.write(buffer, 0, read)
                        }
                        output.toByteArray()
                    } ?: ByteArray(0)
                            SsoHttpResponse(status, bytes.toString(Charsets.UTF_8))
                        } finally {
                            active.set(null)
                            connection.disconnect()
                        }
                        if (continuation.isActive) continuation.resume(response)
                    } catch (problem: Exception) {
                        val mapped = when (problem) {
                            is SsoHttpException -> problem
                            is java.net.SocketTimeoutException -> failure(target, SsoHttpFailure.TIMEOUT)
                            is IOException -> failure(target, SsoHttpFailure.UNAVAILABLE)
                            else -> problem
                        }
                        if (continuation.isActive) continuation.resumeWithException(mapped)
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                continuation.resumeWithException(failure(target, SsoHttpFailure.BUSY))
                null
            }
            continuation.invokeOnCancellation {
                active.getAndSet(null)?.disconnect()
                future?.cancel(true)
            }
        }
    }

    private fun parse(raw: String): URI {
        val uri = runCatching { URI(raw.trim()) }.getOrNull()
        val valid = uri != null && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null &&
            (uri.scheme == "https" || (allowHttp && uri.scheme == "http"))
        if (!valid) throw SsoHttpException(SsoHttpFailure.INVALID_URL, uri?.scheme, uri?.host)
        return checkNotNull(uri)
    }

    private fun failure(uri: URI, kind: SsoHttpFailure) = SsoHttpException(kind, uri.scheme, uri.host)
    private fun formEncode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    private companion object {
        val executor = ThreadPoolExecutor(
            2, 2, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
            { runnable -> Thread(runnable, "sso-http").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
    }
}
