package ch.nokillswit

import ch.nokillswit.auth.LoginResponse
import ch.nokillswit.auth.LogoutRequest
import ch.nokillswit.auth.LogoutResponse
import ch.nokillswit.auth.RefreshRequest
import ch.nokillswit.auth.SsoSessionClaims
import ch.nokillswit.auth.ssoSessionClaims
import ch.nokillswit.auth.sso.SsoExchangeRequest
import ch.nokillswit.auth.sso.SsoHttp
import ch.nokillswit.auth.sso.SsoHttpKey
import ch.nokillswit.auth.sso.SsoHttpResponse
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.net.URI
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class SsoFlowTest {
    @Test
    fun `SSO creates an opted-in account refreshes revokes and signs out at provider`() = testApplication {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val issuer = "https://issuer.example.test"
        val publicKey = keyPair.public as RSAPublicKey
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val modulus = publicKey.modulus.toByteArray().let { if (it.first() == 0.toByte()) it.copyOfRange(1, it.size) else it }
        val jwks = """{"keys":[{"kty":"RSA","use":"sig","kid":"key-1","n":"${encoder.encodeToString(modulus)}","e":"${
            encoder.encodeToString(publicKey.publicExponent.toByteArray())
        }"}]}"""
        var idToken = ""
        var tokenStatus = 200
        val provider = object : SsoHttp {
            override suspend fun getJson(url: String): SsoHttpResponse = if (url.endsWith("openid-configuration")) {
                SsoHttpResponse(
                    200,
                    """{"issuer":"$issuer","authorization_endpoint":"$issuer/auth",""" +
                        """"token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys",""" +
                        """"end_session_endpoint":"$issuer/logout"}""",
                )
            } else SsoHttpResponse(200, jwks)

            override suspend fun postForm(
                url: String, fields: Map<String, String>, basicAuth: Pair<String, String>,
            ) = SsoHttpResponse(tokenStatus, """{"id_token":"$idToken"}""")
        }
        configureApp(
            "sso.enabled" to "true",
            "sso.issuer" to issuer,
            "sso.clientId" to "client-1",
            "sso.clientSecret" to "provider-secret",
            "sso.redirectUri" to "http://localhost:8082/api/v1/login/sso/callback",
            "sso.allowedEmailDomains" to "example.test",
            "sso.autoProvision" to "true",
        )
        application { attributes.put(SsoHttpKey, provider) }
        startApplication()
        val browser = createClient {
            covenantTestClientDefaults()
            followRedirects = false
        }
        val start = browser.get("/api/v1/login/sso/start")
        assertEquals(HttpStatusCode.Found, start.status)
        val query = query(assertNotNull(start.headers[HttpHeaders.Location]))
        val now = System.currentTimeMillis()
        idToken = JWT.create().withKeyId("key-1").withIssuer(issuer).withAudience("client-1")
            .withSubject("subject-${UUID.randomUUID()}")
            .withClaim("email", "person-${UUID.randomUUID()}@example.test")
            .withClaim("email_verified", true).withClaim("nonce", query.getValue("nonce"))
            .withIssuedAt(Date(now)).withExpiresAt(Date(now + 60_000))
            .sign(Algorithm.RSA256(null, keyPair.private as RSAPrivateKey))
        val cookie = assertNotNull(start.headers[HttpHeaders.SetCookie]).substringBefore(';').substringAfter('=')
        val callback = browser.get(
            "/api/v1/login/sso/callback?code=provider-code&state=${query.getValue("state")}",
        ) { header(HttpHeaders.Cookie, "covenant_sso=$cookie") }
        assertEquals(HttpStatusCode.Found, callback.status)
        val handoff = assertNotNull(callback.headers[HttpHeaders.Location]).substringAfter("#code=")
        val exchange = browser.post("/api/v1/login/sso/exchange") {
            header(HttpHeaders.Cookie, "covenant_sso=$cookie")
            contentType(ContentType.Application.Json)
            setBody(SsoExchangeRequest(handoff))
        }
        assertEquals(HttpStatusCode.OK, exchange.status)
        val login = exchange.body<LoginResponse>()
        assertFalse(login.hasPassword)
        assertIs<SsoSessionClaims.Valid>(JWT.decode(login.token).ssoSessionClaims())
        val successfulIdToken = idToken

        suspend fun beginAttempt(): Pair<Map<String, String>, String> {
            val response = browser.get("/api/v1/login/sso/start")
            assertEquals(HttpStatusCode.Found, response.status)
            return query(assertNotNull(response.headers[HttpHeaders.Location])) to
                assertNotNull(response.headers[HttpHeaders.SetCookie]).substringBefore(';').substringAfter('=')
        }
        suspend fun callbackLocation(query: Map<String, String>, attemptCookie: String, suffix: String): String {
            val response = browser.get(
                "/api/v1/login/sso/callback?state=${query.getValue("state")}$suffix",
            ) { header(HttpHeaders.Cookie, "covenant_sso=$attemptCookie") }
            assertEquals(HttpStatusCode.Found, response.status)
            return assertNotNull(response.headers[HttpHeaders.Location])
        }

        assertEquals(
            "/login#sso_error=expired",
            browser.get("/api/v1/login/sso/callback?state=missing&code=x").headers[HttpHeaders.Location],
        )
        val (wrongStateQuery, wrongStateCookie) = beginAttempt()
        assertEquals(
            "/login#sso_error=failed",
            callbackLocation(wrongStateQuery, wrongStateCookie, "-changed&code=x"),
        )
        val (cancelQuery, cancelCookie) = beginAttempt()
        assertEquals(
            "/login#sso_error=cancelled",
            callbackLocation(cancelQuery, cancelCookie, "&error=access_denied"),
        )
        val (missingCodeQuery, missingCodeCookie) = beginAttempt()
        assertEquals(
            "/login#sso_error=failed",
            callbackLocation(missingCodeQuery, missingCodeCookie, ""),
        )
        val (exchangeFailureQuery, exchangeFailureCookie) = beginAttempt()
        tokenStatus = 503
        assertEquals(
            "/login#sso_error=failed",
            callbackLocation(exchangeFailureQuery, exchangeFailureCookie, "&code=x"),
        )
        tokenStatus = 200
        val (invalidTokenQuery, invalidTokenCookie) = beginAttempt()
        idToken = "not-a-jwt"
        assertEquals(
            "/login#sso_error=failed",
            callbackLocation(invalidTokenQuery, invalidTokenCookie, "&code=x"),
        )

        suspend fun refresh(token: String) = browser.post("/api/v1/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshRequest(token))
        }
        val renewed = refresh(login.refreshToken)
        assertEquals(HttpStatusCode.OK, renewed.status)
        val renewedPair = renewed.body<LoginResponse>()
        val logout = browser.post("/api/v1/logout") {
            header(HttpHeaders.Authorization, "Bearer ${renewedPair.token}")
            contentType(ContentType.Application.Json)
            setBody(LogoutRequest(renewedPair.refreshToken))
        }
        assertEquals(HttpStatusCode.OK, logout.status)
        assertEquals("no-store", logout.headers[HttpHeaders.CacheControl])
        val logoutQuery = query(logout.body<LogoutResponse>().endSessionUrl)
        assertEquals(successfulIdToken, logoutQuery["id_token_hint"])
        assertEquals("http://localhost:8082/login", logoutQuery["post_logout_redirect_uri"])
        assertEquals(HttpStatusCode.Unauthorized, refresh(login.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, refresh(renewedPair.refreshToken).status)
    }

    @Test
    fun `SSO exchange reports service unavailable when session capacity is exhausted`() = testApplication {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val issuer = "https://capacity-issuer.example.test"
        val publicKey = keyPair.public as RSAPublicKey
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val modulus = publicKey.modulus.toByteArray().let {
            if (it.first() == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        val jwks = """{"keys":[{"kty":"RSA","use":"sig","kid":"key-1","n":"${
            encoder.encodeToString(modulus)
        }","e":"${encoder.encodeToString(publicKey.publicExponent.toByteArray())}"}]}"""
        var idToken = ""
        val provider = object : SsoHttp {
            override suspend fun getJson(url: String): SsoHttpResponse = if (url.endsWith("openid-configuration")) {
                SsoHttpResponse(
                    200,
                    """{"issuer":"$issuer","authorization_endpoint":"$issuer/auth",""" +
                        """"token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}""",
                )
            } else SsoHttpResponse(200, jwks)

            override suspend fun postForm(
                url: String, fields: Map<String, String>, basicAuth: Pair<String, String>,
            ) = SsoHttpResponse(200, """{"id_token":"$idToken"}""")
        }
        configureApp(
            "sso.enabled" to "true",
            "sso.issuer" to issuer,
            "sso.clientId" to "capacity-client",
            "sso.clientSecret" to "provider-secret",
            "sso.redirectUri" to "http://localhost:8082/api/v1/login/sso/callback",
            "sso.allowedEmailDomains" to "example.test",
            "sso.autoProvision" to "true",
            "sso.sessionCapacity" to "0",
        )
        application { attributes.put(SsoHttpKey, provider) }
        startApplication()
        val browser = createClient {
            covenantTestClientDefaults()
            followRedirects = false
        }
        val start = browser.get("/api/v1/login/sso/start")
        assertEquals(HttpStatusCode.Found, start.status)
        val query = query(assertNotNull(start.headers[HttpHeaders.Location]))
        val now = System.currentTimeMillis()
        idToken = JWT.create().withKeyId("key-1").withIssuer(issuer).withAudience("capacity-client")
            .withSubject("subject-${UUID.randomUUID()}")
            .withClaim("email", "capacity-${UUID.randomUUID()}@example.test")
            .withClaim("email_verified", true).withClaim("nonce", query.getValue("nonce"))
            .withIssuedAt(Date(now)).withExpiresAt(Date(now + 60_000))
            .sign(Algorithm.RSA256(null, keyPair.private as RSAPrivateKey))
        val cookie = assertNotNull(start.headers[HttpHeaders.SetCookie]).substringBefore(';').substringAfter('=')
        val callback = browser.get(
            "/api/v1/login/sso/callback?code=provider-code&state=${query.getValue("state")}",
        ) { header(HttpHeaders.Cookie, "covenant_sso=$cookie") }
        assertEquals(HttpStatusCode.Found, callback.status)
        val handoff = assertNotNull(callback.headers[HttpHeaders.Location]).substringAfter("#code=")

        val exchange = browser.post("/api/v1/login/sso/exchange") {
            header(HttpHeaders.Cookie, "covenant_sso=$cookie")
            contentType(ContentType.Application.Json)
            setBody(SsoExchangeRequest(handoff))
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, exchange.status)
    }

    private fun query(url: String): Map<String, String> = URI(url).rawQuery.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to
            URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }
}
