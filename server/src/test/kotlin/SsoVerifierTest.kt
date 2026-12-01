package ch.nokillswit

import ch.nokillswit.auth.sso.IdTokenRejectedException
import ch.nokillswit.auth.sso.IdTokenVerifier
import ch.nokillswit.auth.sso.SsoConfig
import ch.nokillswit.auth.sso.SsoDiscovery
import ch.nokillswit.auth.sso.SsoHttp
import ch.nokillswit.auth.sso.SsoHttpResponse
import ch.nokillswit.auth.sso.SsoUpstreamException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Defensive OIDC protocol tests using only an in-memory provider double. */
class SsoVerifierTest {
    private val issuer = "https://idp.example.test/oauth2/default"
    private val clientId = "client-1"

    private class MutableClock(var currentMillis: Long = 1_800_000_000_000L) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(currentMillis)
        fun advanceSeconds(seconds: Long) {
            currentMillis += seconds * 1_000
        }
    }

    private class Provider(
        var discoveryBody: String,
        var jwksBody: String,
    ) : SsoHttp {
        var discoveryStatus = 200
        var jwksStatus = 200
        var discoveryFetches = 0
        var jwksFetches = 0

        override suspend fun getJson(url: String): SsoHttpResponse = when {
            url.endsWith("/.well-known/openid-configuration") -> {
                discoveryFetches++
                SsoHttpResponse(discoveryStatus, discoveryBody)
            }
            else -> {
                jwksFetches++
                SsoHttpResponse(jwksStatus, jwksBody)
            }
        }

        override suspend fun postForm(
            url: String,
            fields: Map<String, String>,
            basicAuth: Pair<String, String>,
        ): SsoHttpResponse = error("not used")
    }

    private data class Rig(
        val provider: Provider,
        val clock: MutableClock,
        val discovery: SsoDiscovery,
        val verifier: IdTokenVerifier,
    )

    private fun config(
        domains: Set<String> = emptySet(),
        allowHttp: Boolean = false,
    ) = SsoConfig(
        label = "Okta",
        issuer = issuer,
        clientId = clientId,
        clientSecret = "provider-secret",
        redirectUri = "https://covenant.example.test/api/v1/login/sso/callback",
        postLogoutRedirectUri = "https://covenant.example.test/login",
        scopes = "openid email profile",
        allowedEmailDomains = domains,
        allowHttp = allowHttp,
        autoProvision = false,
    )

    private fun discoveryDocument(
        documentIssuer: String = issuer,
        authorizationEndpoint: String? = "$issuer/authorize",
        tokenEndpoint: String? = "$issuer/token",
        jwksUri: String? = "$issuer/keys",
        endSessionEndpoint: String? = null,
    ): String {
        val members = mutableListOf("\"issuer\":\"$documentIssuer\"")
        authorizationEndpoint?.let { members += "\"authorization_endpoint\":\"$it\"" }
        tokenEndpoint?.let { members += "\"token_endpoint\":\"$it\"" }
        jwksUri?.let { members += "\"jwks_uri\":\"$it\"" }
        endSessionEndpoint?.let { members += "\"end_session_endpoint\":\"$it\"" }
        return members.joinToString(prefix = "{", postfix = "}")
    }

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun jwks(vararg keys: Pair<String, KeyPair>): String = keys.joinToString(
        prefix = "{\"keys\":[",
        postfix = "]}",
    ) { (kid, pair) ->
        val publicKey = pair.public as RSAPublicKey
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val modulus = publicKey.modulus.toByteArray().let {
            if (it.first() == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        """{"kty":"RSA","use":"sig","kid":"$kid","n":"${encoder.encodeToString(modulus)}","e":"${
            encoder.encodeToString(publicKey.publicExponent.toByteArray())
        }"}"""
    }

    private fun rig(
        key: KeyPair,
        clock: MutableClock = MutableClock(),
        value: SsoConfig = config(),
        warnings: MutableList<String> = mutableListOf(),
    ): Rig {
        val provider = Provider(discoveryDocument(), jwks("key-1" to key))
        val discovery = SsoDiscovery(value, { provider }, { warnings += it }, { clock.currentMillis })
        return Rig(provider, clock, discovery, IdTokenVerifier(value, discovery, { provider }, clock))
    }

    private fun token(
        key: KeyPair,
        clock: MutableClock,
        kid: String? = "key-1",
        tokenIssuer: String = issuer,
        audiences: Array<String> = arrayOf(clientId),
        subject: String? = "subject-1",
        email: String? = "Ada@Example.Test",
        emailVerified: Boolean? = true,
        nonce: String? = "nonce-1",
        azp: String? = null,
        name: String? = null,
        includeIssuedAt: Boolean = true,
        includeExpiry: Boolean = true,
    ): String {
        val builder = JWT.create().withIssuer(tokenIssuer).withAudience(*audiences)
        kid?.let(builder::withKeyId)
        subject?.let(builder::withSubject)
        email?.let { builder.withClaim("email", it) }
        emailVerified?.let { builder.withClaim("email_verified", it) }
        nonce?.let { builder.withClaim("nonce", it) }
        azp?.let { builder.withClaim("azp", it) }
        name?.let { builder.withClaim("name", it) }
        if (includeIssuedAt) builder.withIssuedAt(Date(clock.currentMillis))
        if (includeExpiry) builder.withExpiresAt(Date(clock.currentMillis + 3_600_000))
        return builder.sign(Algorithm.RSA256(null, key.private as RSAPrivateKey))
    }

    private fun rejection(block: suspend () -> Unit): IdTokenRejectedException =
        assertFailsWith { runBlocking { block() } }

    @Test
    fun `a verified token returns bounded normalized identity claims`() = runBlocking {
        val key = keyPair()
        val rig = rig(key)

        val verified = rig.verifier.verify(
            token(key, rig.clock, azp = clientId, name = "N".repeat(500)),
            "nonce-1",
        )

        assertEquals("subject-1", verified.subject)
        assertEquals("ada@example.test", verified.email)
        assertEquals(200, verified.name?.length)
        assertNull(rig.verifier.verify(token(key, rig.clock), "nonce-1").name)
        assertEquals(1, rig.provider.discoveryFetches)
        assertEquals(1, rig.provider.jwksFetches)
    }

    @Test
    fun `verified tokens reject wrong issuer audience nonce and authorized party`() = runBlocking<Unit> {
        val key = keyPair()
        val rig = rig(key)
        val invalidTokens = listOf(
            token(key, rig.clock, tokenIssuer = "$issuer/other"),
            token(key, rig.clock, audiences = arrayOf("other-client")),
            token(key, rig.clock, audiences = arrayOf(clientId, "other-client")),
            token(key, rig.clock, azp = "other-client"),
        )
        invalidTokens.forEach { raw ->
            assertEquals("id_token_invalid", rejection { rig.verifier.verify(raw, "nonce-1") }.reason)
        }
        assertEquals(
            "id_token_invalid",
            rejection { rig.verifier.verify(token(key, rig.clock), "different-nonce") }.reason,
        )
    }

    @Test
    fun `missing malformed or oversized identity claims are rejected without identity details`() = runBlocking<Unit> {
        val key = keyPair()
        val rig = rig(key)
        val invalidTokens = listOf(
            token(key, rig.clock, kid = null),
            token(key, rig.clock, subject = ""),
            token(key, rig.clock, subject = "s".repeat(256)),
            token(key, rig.clock, email = null),
            token(key, rig.clock, email = "not-an-email"),
            token(key, rig.clock, nonce = null),
            token(key, rig.clock, includeIssuedAt = false),
            token(key, rig.clock, includeExpiry = false),
        )
        invalidTokens.forEach { raw ->
            val failure = rejection { rig.verifier.verify(raw, "nonce-1") }
            assertEquals("id_token_invalid", failure.reason)
            assertNull(failure.email)
            assertNull(failure.subject)
        }
        assertEquals("id_token_invalid", rejection { rig.verifier.verify("not-a-jwt", "nonce-1") }.reason)
        assertEquals("id_token_invalid", rejection { rig.verifier.verify("x".repeat(8_193), "nonce-1") }.reason)
    }

    @Test
    fun `verified-email and domain policy rejections expose only audited identity details`() = runBlocking<Unit> {
        val key = keyPair()
        val rig = rig(key, value = config(domains = setOf("example.test")))

        val unverified = rejection {
            rig.verifier.verify(token(key, rig.clock, emailVerified = false), "nonce-1")
        }
        assertEquals("email_unverified", unverified.reason)
        assertEquals("ada@example.test", unverified.email)
        assertEquals("subject-1", unverified.subject)

        val missingVerification = rejection {
            rig.verifier.verify(token(key, rig.clock, emailVerified = null), "nonce-1")
        }
        assertEquals("email_unverified", missingVerification.reason)
        assertEquals("ada@example.test", missingVerification.email)

        val disallowed = rejection {
            rig.verifier.verify(token(key, rig.clock, email = "person@other.test"), "nonce-1")
        }
        assertEquals("domain_not_allowed", disallowed.reason)
        assertEquals("person@other.test", disallowed.email)
        assertEquals("subject-1", disallowed.subject)
    }

    @Test
    fun `JWKS caching accepts a rotated signing key only after the bounded refresh interval`() = runBlocking<Unit> {
        val first = keyPair()
        val second = keyPair()
        val rig = rig(first)

        rig.verifier.verify(token(first, rig.clock), "nonce-1")
        repeat(2) { rig.verifier.verify(token(first, rig.clock), "nonce-1") }
        assertEquals(1, rig.provider.jwksFetches)

        rig.provider.jwksBody = jwks("key-2" to second)
        assertEquals(
            "id_token_invalid",
            rejection { rig.verifier.verify(token(second, rig.clock, kid = "key-2"), "nonce-1") }.reason,
        )
        assertEquals(1, rig.provider.jwksFetches, "an unknown key does not bypass the refresh backoff")

        rig.clock.advanceSeconds(61)
        rig.verifier.verify(token(second, rig.clock, kid = "key-2"), "nonce-1")
        assertEquals(2, rig.provider.jwksFetches)
        rig.verifier.verify(token(second, rig.clock, kid = "key-2"), "nonce-1")
        assertEquals(2, rig.provider.jwksFetches)
    }

    @Test
    fun `unusable JWKS documents fail closed while provider failures remain upstream failures`() = runBlocking<Unit> {
        val key = keyPair()
        val badDocuments = listOf(
            "{}",
            "{\"keys\":{}}",
            "{\"keys\":[null,{}, {\"kid\":\"key-1\",\"kty\":\"EC\"}]}",
            "{\"keys\":[{\"kid\":\"key-1\",\"kty\":\"RSA\",\"use\":\"enc\",\"n\":\"bad\",\"e\":\"bad\"}]}",
            "{\"keys\":[{\"kid\":\"key-1\",\"kty\":\"RSA\",\"use\":\"sig\",\"n\":\"*\",\"e\":\"AQAB\"}]}",
            "{\"keys\":[{\"kid\":\"key-1\",\"kty\":\"RSA\",\"use\":\"sig\",\"n\":\"AQ\",\"e\":\"AQAB\"}]}",
        )
        badDocuments.forEach { document ->
            val rig = rig(key)
            rig.provider.jwksBody = document
            assertEquals(
                "id_token_invalid",
                rejection { rig.verifier.verify(token(key, rig.clock), "nonce-1") }.reason,
                document,
            )
        }

        val invalidJson = rig(key)
        invalidJson.provider.jwksBody = "not-json"
        assertFailsWith<SsoUpstreamException> {
            invalidJson.verifier.verify(token(key, invalidJson.clock), "nonce-1")
        }
        val unavailable = rig(key)
        unavailable.provider.jwksStatus = 503
        assertFailsWith<SsoUpstreamException> {
            unavailable.verifier.verify(token(key, unavailable.clock), "nonce-1")
        }
    }

    @Test
    fun `discovery validates exact issuer and required secure endpoints`() = runBlocking<Unit> {
        val key = keyPair()
        val mismatched = rig(key)
        mismatched.provider.discoveryBody = discoveryDocument(documentIssuer = "$issuer/")
        assertFailsWith<SsoUpstreamException> { mismatched.discovery.endpoints() }

        val invalidDocuments = listOf(
            discoveryDocument(tokenEndpoint = null),
            discoveryDocument(jwksUri = "not-a-url"),
            discoveryDocument(authorizationEndpoint = "http://idp.example.test/authorize"),
            discoveryDocument(tokenEndpoint = "https://user:secret@idp.example.test/token"),
            discoveryDocument(jwksUri = "https://idp.example.test/keys#fragment"),
        )
        invalidDocuments.forEach { document ->
            val invalid = rig(key)
            invalid.provider.discoveryBody = document
            assertFailsWith<SsoUpstreamException>(document) { invalid.discovery.endpoints() }
        }

        val invalidJson = rig(key)
        invalidJson.provider.discoveryBody = "[]"
        assertFailsWith<SsoUpstreamException> { invalidJson.discovery.endpoints() }
        val unavailable = rig(key)
        unavailable.provider.discoveryStatus = 503
        assertFailsWith<SsoUpstreamException> { unavailable.discovery.endpoints() }

        val development = rig(key, value = config(allowHttp = true))
        development.provider.discoveryBody = discoveryDocument(tokenEndpoint = "http://localhost:9000/token")
        assertEquals("http://localhost:9000/token", development.discovery.endpoints().tokenEndpoint)
    }

    @Test
    fun `discovery is cached and an unusable optional logout endpoint degrades with a sanitized warning`() = runBlocking {
        val key = keyPair()
        val warnings = mutableListOf<String>()
        val rig = rig(key, warnings = warnings)
        val badLogout = "http://provider.internal.example/logout/path"
        rig.provider.discoveryBody = discoveryDocument(endSessionEndpoint = badLogout)

        val endpoints = rig.discovery.endpoints()
        assertNull(endpoints.endSessionEndpoint)
        assertEquals(endpoints, rig.discovery.cachedEndpoints())
        rig.discovery.endpoints()
        assertEquals(1, rig.provider.discoveryFetches)
        assertEquals(1, warnings.size)
        assertTrue("end_session_endpoint" in warnings.single())
        assertTrue(badLogout !in warnings.single())

        rig.clock.advanceSeconds(3_601)
        rig.provider.discoveryBody = discoveryDocument(endSessionEndpoint = "$issuer/logout")
        assertEquals("$issuer/logout", rig.discovery.endpoints().endSessionEndpoint)
        assertEquals(2, rig.provider.discoveryFetches)

        val absent = rig(key)
        assertNull(absent.discovery.endpoints().endSessionEndpoint)
    }
}
