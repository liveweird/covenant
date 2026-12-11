package ch.nokillswit

import ch.nokillswit.auth.ProviderSignOutResult
import ch.nokillswit.auth.sso.IdTokenVerifier
import ch.nokillswit.auth.sso.SsoAccounts
import ch.nokillswit.auth.sso.SsoConfig
import ch.nokillswit.auth.sso.SsoDiscovery
import ch.nokillswit.auth.sso.SsoFlow
import ch.nokillswit.auth.sso.SsoHttp
import ch.nokillswit.auth.sso.SsoHttpResponse
import ch.nokillswit.auth.sso.SsoStateCookie
import ch.nokillswit.auth.sso.SsoStoreKey
import ch.nokillswit.users.UserServiceKey
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.awaitCancellation
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SsoFlowSignOutTest {
    @Test
    fun `provider sign-out distinguishes unsupported unavailable and cached fallback`() = testApplication {
        usePostgresTestcontainer()
        val issuer = "https://signout-issuer.example.test"
        val config = SsoConfig(
            label = "Provider",
            issuer = issuer,
            clientId = "client",
            clientSecret = "secret",
            redirectUri = "http://localhost:8082/api/v1/login/sso/callback",
            postLogoutRedirectUri = "http://localhost:8082/login",
            scopes = "openid email",
            allowedEmailDomains = emptySet(),
            allowHttp = true,
            autoProvision = false,
        )

        fun discoveryBody(endSessionEndpoint: String? = null): String = if (endSessionEndpoint == null) {
            """{"issuer":"$issuer","authorization_endpoint":"$issuer/auth",""" +
                """"token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}"""
        } else {
            """{"issuer":"$issuer","authorization_endpoint":"$issuer/auth",""" +
                """"token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys",""" +
                """"end_session_endpoint":"$endSessionEndpoint"}"""
        }

        fun flow(http: SsoHttp, discovery: SsoDiscovery, deadline: Duration = 5.seconds) = SsoFlow(
            config = config,
            http = { http },
            discovery = discovery,
            verifier = IdTokenVerifier(config, discovery, { http }),
            cookies = SsoStateCookie("test-secret", "provider-hash", Clock.systemUTC()),
            store = application.attributes[SsoStoreKey],
            accounts = SsoAccounts(application.attributes[UserServiceKey], autoProvision = false),
            signOutDeadline = deadline,
        )

        val unsupportedHttp = object : SsoHttp {
            override suspend fun getJson(url: String) = SsoHttpResponse(200, discoveryBody())
            override suspend fun postForm(
                url: String,
                fields: Map<String, String>,
                basicAuth: Pair<String, String>,
            ) = error("not used")
        }
        val unsupportedDiscovery = SsoDiscovery(config, { unsupportedHttp })
        assertEquals(
            ProviderSignOutResult.Unsupported,
            flow(unsupportedHttp, unsupportedDiscovery).endSessionUrl("id-token"),
        )

        val unavailableHttp = object : SsoHttp {
            override suspend fun getJson(url: String) = SsoHttpResponse(503, "unavailable")
            override suspend fun postForm(
                url: String,
                fields: Map<String, String>,
                basicAuth: Pair<String, String>,
            ) = error("not used")
        }
        val unavailableDiscovery = SsoDiscovery(config, { unavailableHttp })
        assertEquals(
            ProviderSignOutResult.Unavailable,
            flow(unavailableHttp, unavailableDiscovery).endSessionUrl("id-token"),
        )

        var now = 0L
        var slow = false
        val cachedHttp = object : SsoHttp {
            override suspend fun getJson(url: String): SsoHttpResponse {
                if (slow) awaitCancellation()
                return SsoHttpResponse(200, discoveryBody("$issuer/logout"))
            }

            override suspend fun postForm(
                url: String,
                fields: Map<String, String>,
                basicAuth: Pair<String, String>,
            ) = error("not used")
        }
        val cachedDiscovery = SsoDiscovery(config, { cachedHttp }, clock = { now })
        cachedDiscovery.endpoints()
        now += 60 * 60 * 1000L + 1
        slow = true
        val cachedResult = flow(cachedHttp, cachedDiscovery, 1.milliseconds).endSessionUrl("cached-id-token")
        val redirect = assertIs<ProviderSignOutResult.Redirect>(cachedResult)
        assertTrue("id_token_hint=cached-id-token" in redirect.url)
        assertTrue("post_logout_redirect_uri=" in redirect.url)

        val timeoutHttp = object : SsoHttp {
            override suspend fun getJson(url: String): SsoHttpResponse {
                awaitCancellation()
            }

            override suspend fun postForm(
                url: String,
                fields: Map<String, String>,
                basicAuth: Pair<String, String>,
            ) = error("not used")
        }
        val timeoutDiscovery = SsoDiscovery(config, { timeoutHttp })
        assertEquals(
            ProviderSignOutResult.Unavailable,
            flow(timeoutHttp, timeoutDiscovery, 1.milliseconds).endSessionUrl("id-token"),
        )
    }
}
