package ch.nokillswit.auth.sso

import ch.nokillswit.audit.audit
import ch.nokillswit.auth.ProviderSignOutResult
import ch.nokillswit.infra.catchingFailures
import io.ktor.http.URLBuilder
import java.net.URI
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val SSO_ERROR_CANCELLED = "cancelled"
internal const val SSO_ERROR_EXPIRED = "expired"
internal const val SSO_ERROR_FAILED = "failed"
internal const val SSO_ERROR_NOT_ALLOWED = "not_allowed"
internal fun ssoErrorLocation(error: String) = "/login#sso_error=$error"

class SsoFlowException(
    val reason: String,
    val error: String,
    val email: String? = null,
    val subject: String? = null,
    val host: String? = null,
    val clearCookie: Boolean = true,
    val userId: UInt? = null,
    cause: Throwable? = null,
) : RuntimeException("SSO sign-in failed: $reason", cause)

internal val SIGN_OUT_DEADLINE: Duration = 3.seconds
class SsoCallbackResult(val code: String)

internal class SsoFlow(
    private val config: SsoConfig,
    private val http: () -> SsoHttp,
    private val discovery: SsoDiscovery,
    private val verifier: IdTokenVerifier,
    private val cookies: SsoStateCookie,
    private val store: SsoStore,
    private val accounts: SsoAccounts,
    private val onUnexpected: (Throwable) -> Unit = {},
    private val signOutDeadline: Duration = SIGN_OUT_DEADLINE,
) {
    fun newAttempt() = cookies.newAttempt()
    fun seal(attempt: SsoAttempt) = cookies.seal(attempt)
    fun open(cookie: String?) = cookies.open(cookie)

    suspend fun authorizationUrl(attempt: SsoAttempt): String = failuresAsSso {
        URLBuilder(discovery.endpoints().authorizationEndpoint).apply {
            parameters.append("response_type", "code")
            parameters.append("response_mode", "query")
            parameters.append("client_id", config.clientId)
            parameters.append("redirect_uri", config.redirectUri)
            parameters.append("scope", config.scopes)
            parameters.append("state", attempt.state)
            parameters.append("nonce", attempt.nonce)
            parameters.append("code_challenge", pkceChallenge(attempt.verifier))
            parameters.append("code_challenge_method", "S256")
        }.buildString()
    }

    suspend fun callback(cookie: String?, code: String?, state: String?, error: String?): SsoCallbackResult = failuresAsSso {
        val attempt = cookies.open(cookie) ?: throw SsoFlowException("state_invalid", SSO_ERROR_EXPIRED)
        if (state == null || !MessageDigest.isEqual(state.toByteArray(), attempt.state.toByteArray())) {
            throw SsoFlowException("state_invalid", SSO_ERROR_FAILED, clearCookie = false)
        }
        if (error != null) {
            throw SsoFlowException("idp_error", if (error == "access_denied") SSO_ERROR_CANCELLED else SSO_ERROR_FAILED)
        }
        if (code.isNullOrEmpty()) throw SsoFlowException("state_invalid", SSO_ERROR_FAILED, clearCookie = false)
        if (!store.firstUseState(attempt.state, attempt.exp)) {
            throw SsoFlowException("state_invalid", SSO_ERROR_FAILED, clearCookie = false)
        }
        val rawIdToken = exchangeCode(code, attempt)
        val token = verifier.verify(rawIdToken, attempt.nonce)
        val resolved = try {
            accounts.resolve(config.issuer, token)
        } catch (refusal: SsoAccountRefusedException) {
            throw SsoFlowException(
                refusal.reason, SSO_ERROR_NOT_ALLOWED, token.email, token.subject,
                userId = refusal.userId, cause = refusal,
            )
        }
        if (resolved.outcome == SsoOutcome.CREATED) {
            audit("user.created", "newUserId" to resolved.userId.toLong(), "email" to token.email, "via" to "sso")
        } else if (resolved.outcome == SsoOutcome.LINKED) {
            audit("user.sso_linked", "userId" to resolved.userId.toLong(), "issuerHost" to URI(config.issuer).host)
        }
        SsoCallbackResult(
            store.issueHandoff(resolved.userId, resolved.authVersion, bindHash(attempt.bind), resolved.outcome, rawIdToken),
        )
    }

    suspend fun endSessionUrl(idToken: String): ProviderSignOutResult = withContext(NonCancellable) {
        withTimeoutOrNull(signOutDeadline) {
            catchingFailures(
                { providerSignOut(discovery.endpoints(), idToken) },
                { ProviderSignOutResult.Unavailable },
            )
        } ?: discovery.cachedEndpoints()?.let { providerSignOut(it, idToken) } ?: ProviderSignOutResult.Unavailable
    }

    private fun providerSignOut(endpoints: SsoEndpoints, idToken: String): ProviderSignOutResult {
        val endpoint = endpoints.endSessionEndpoint ?: return ProviderSignOutResult.Unsupported
        return ProviderSignOutResult.Redirect(
            URLBuilder(endpoint).apply {
                parameters.append("id_token_hint", idToken)
                parameters.append("post_logout_redirect_uri", config.postLogoutRedirectUri)
            }.buildString(),
        )
    }

    private suspend fun exchangeCode(code: String, attempt: SsoAttempt): String {
        val response = http().postForm(
            discovery.endpoints().tokenEndpoint,
            mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to config.redirectUri,
                "code_verifier" to attempt.verifier,
            ),
            config.clientId to config.clientSecret,
        )
        return (if (response.status == 200) parseObject(response.body)?.string("id_token") else null)
            ?: throw SsoFlowException("token_exchange_failed", SSO_ERROR_FAILED)
    }

    private suspend fun <T> failuresAsSso(block: suspend () -> T): T = catchingFailures({ block() }) { cause ->
        throw when (cause) {
            is SsoFlowException -> cause
            is IdTokenRejectedException -> SsoFlowException(
                cause.reason,
                if (cause.reason == "id_token_invalid") SSO_ERROR_FAILED else SSO_ERROR_NOT_ALLOWED,
                cause.email,
                cause.subject,
            )
            is SsoHttpException -> SsoFlowException("idp_unavailable", SSO_ERROR_FAILED, host = cause.host)
            is SsoUpstreamException -> SsoFlowException("idp_unavailable", SSO_ERROR_FAILED)
            is SsoStore.CapacityExceededException -> SsoFlowException("handoff_capacity", SSO_ERROR_FAILED)
            else -> {
                onUnexpected(cause)
                SsoFlowException("internal_error", SSO_ERROR_FAILED)
            }
        }
    }
}
