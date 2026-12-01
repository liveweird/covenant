package ch.nokillswit

import ch.nokillswit.auth.sso.SsoConfig
import ch.nokillswit.auth.sso.SsoConfigException
import ch.nokillswit.auth.sso.SsoStateCookie
import io.ktor.server.config.MapApplicationConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication

class SsoConfigTest {
    @Test
    fun `disabled SSO options are stable and flow routes remain API 404s`() = testApplication {
        usePostgresTestcontainer()
        val client = jsonClient()
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/login/options").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/login/sso/start").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/login/sso/callback").status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/v1/login/sso/exchange").status)
    }

    @Test
    fun `SSO is disabled by default`() {
        assertNull(SsoConfig.fromConfig(MapApplicationConfig(), development = true, appUrl = null))
    }

    @Test
    fun `enabled SSO derives callback and keeps provisioning opt in`() {
        val config = MapApplicationConfig(
            "sso.enabled" to "true",
            "sso.issuer" to "https://id.example.test/oauth2/default",
            "sso.clientId" to "covenant",
            "sso.clientSecret" to "private",
            "sso.allowedEmailDomains" to "example.test",
        )
        val parsed = SsoConfig.fromConfig(config, development = false, appUrl = "https://covenant.example.test")!!
        assertEquals("https://covenant.example.test/api/v1/login/sso/callback", parsed.redirectUri)
        assertFalse(parsed.autoProvision)
        assertEquals(setOf("example.test"), parsed.allowedEmailDomains)
    }

    @Test
    fun `production rejects an insecure issuer`() {
        val config = MapApplicationConfig(
            "sso.enabled" to "true",
            "sso.issuer" to "http://id.example.test",
            "sso.clientId" to "covenant",
            "sso.clientSecret" to "private",
            "sso.redirectUri" to "https://covenant.example.test/api/v1/login/sso/callback",
        )
        assertFailsWith<SsoConfigException> {
            SsoConfig.fromConfig(config, development = false, appUrl = null)
        }
    }

    @Test
    fun `attempt cookie is bound to the configured provider`() {
        val first = SsoStateCookie("jwt-secret", "provider-one")
        val sealed = first.seal(first.newAttempt())
        assertNotNull(first.open(sealed))
        assertNull(SsoStateCookie("jwt-secret", "provider-two").open(sealed))
    }
}
