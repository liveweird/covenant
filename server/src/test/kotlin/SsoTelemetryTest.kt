package ch.nokillswit

import ch.nokillswit.plugins.isSsoCallbackPath
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SsoTelemetryTest {
    @Test
    fun `callback query data is classified for redaction across routing variants`() {
        listOf(
            "/api/v1/login/sso/callback",
            "/api/v1/login/sso/callback/",
            "/api//v1/login/sso/callback",
            "/api/v1/login/sso/%63allback",
        ).forEach { path -> assertTrue(isSsoCallbackPath(path), path) }
    }

    @Test
    fun `redaction leaves the other sign-in paths alone`() {
        listOf(
            "/api/v1/login/sso/start",
            "/api/v1/login/sso/exchange",
            "/api/v1/login/sso/callback/extra",
            "/api/v1/login/sso/callback%",
        ).forEach { path -> assertFalse(isSsoCallbackPath(path), path) }
    }
}
