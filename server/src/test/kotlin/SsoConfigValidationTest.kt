package ch.nokillswit

import ch.nokillswit.auth.sso.SsoConfig
import ch.nokillswit.auth.sso.SsoConfigException
import io.ktor.server.config.MapApplicationConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SsoConfigValidationTest {
    @Test
    fun `incomplete enabled credentials fail without exposing the secret`() {
        for (field in listOf("issuer", "clientId", "clientSecret")) {
            val failure = assertFailsWith<SsoConfigException> { read(field to "") }
            val message = failure.message.orEmpty()
            assertTrue(message.contains("sso.$field"), message)
            assertFalse(message.contains(SECRET), "configuration error exposes a secret")
        }
    }

    @Test
    fun `operator endpoints have an absolute safe URL and the registered callback path`() {
        val badIssuers = listOf(
            "https://provider.test/contains space",
            "https:/no-host",
            "https://user@provider.test",
            "https://provider.test:70000",
            "https://provider.test?profile=dev",
            "https://provider.test#fragment",
            "https://provider.test/" + "x".repeat(513),
            "https://provider.test/" + "x".repeat(2048),
        )
        for (issuer in badIssuers) assertFailsWith<SsoConfigException> { read("issuer" to issuer) }
        assertFailsWith<SsoConfigException> { read("redirectUri" to "https://covenant.test/wrong-path") }
        assertFailsWith<SsoConfigException> { read("postLogoutRedirectUri" to "http://covenant.test/login") }
        assertFailsWith<SsoConfigException> { read("redirectUri" to "", appUrl = null) }
        assertFailsWith<SsoConfigException> { read("redirectUri" to "", appUrl = "http://covenant.test") }
    }

    @Test
    fun `provider label scopes and allowed domains are validated`() {
        val badValues = listOf(
            "label" to "x".repeat(51),
            "label" to "Okta\u0000",
            "scopes" to "email profile",
            "scopes" to "openid in\"valid",
            "allowedEmailDomains" to "example.test,not/a/domain",
        )
        for (value in badValues) assertFailsWith<SsoConfigException> { read(value) }
        val config = read(
            "label" to " Company account ",
            "scopes" to " openid  email ",
            "allowedEmailDomains" to " @EXAMPLE.TEST , other.test, ",
            "postLogoutRedirectUri" to "https://covenant.test/signed-out",
        )
        assertEquals("Company account", config.label)
        assertEquals("openid email", config.scopes)
        assertEquals(setOf("example.test", "other.test"), config.allowedEmailDomains)
        assertEquals("https://covenant.test/signed-out", config.postLogoutRedirectUri)
        assertFalse(config.toString().contains(SECRET))
    }

    @Test
    fun `provisioning with no domain filter reports the assignment policy`() {
        assertTrue(read().bootWarnings().isEmpty())
        val unrestricted = read("autoProvision" to "true")
        assertTrue(unrestricted.isEmailAllowed("user@example.test"))
        assertTrue(unrestricted.bootWarnings().single().contains("SSO_ALLOWED_EMAIL_DOMAINS"))
        assertTrue(read("autoProvision" to "true", "allowedEmailDomains" to "example.test").bootWarnings().isEmpty())
    }

    private fun read(vararg values: Pair<String, String>, appUrl: String? = "https://covenant.test"): SsoConfig {
        val properties = mapOf(
            "enabled" to "true",
            "issuer" to "https://provider.test",
            "clientId" to "covenant",
            "clientSecret" to SECRET,
            "redirectUri" to "https://covenant.test/api/v1/login/sso/callback",
        ) + values
        val config = MapApplicationConfig(*properties.map { (key, value) -> "sso.$key" to value }.toTypedArray())
        return assertNotNull(SsoConfig.fromConfig(config, development = false, appUrl = appUrl))
    }

    private companion object {
        const val SECRET = "test-provider-secret"
    }
}
