package ch.nokillswit.auth.sso

import ch.nokillswit.audit.audit
import ch.nokillswit.auth.*
import ch.nokillswit.authz.UnauthorizedException
import ch.nokillswit.authz.NotFoundException
import ch.nokillswit.infra.mail.mailAppUrl
import ch.nokillswit.plugins.JwtConfig
import ch.nokillswit.plugins.JwtConfigKey
import ch.nokillswit.plugins.respondProblem
import ch.nokillswit.plugins.RateLimits
import ch.nokillswit.users.User
import ch.nokillswit.users.UserServiceKey
import ch.nokillswit.users.ssoAllowed
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.util.date.GMTDate
import java.security.MessageDigest
import java.time.Clock
import java.util.UUID

val SsoRuntimeKey = AttributeKey<SsoRuntime>("SsoRuntime")
class SsoRuntime(val providerHash: String)

private const val COOKIE_MAX_AGE_SECONDS = 10 * 60
private val NO_STORE_PATHS = setOf(LOGIN_OPTIONS_PATH, SSO_START_PATH, SSO_CALLBACK_PATH, SSO_EXCHANGE_PATH)

private fun providerHash(config: SsoConfig): String = MessageDigest.getInstance("SHA-256")
    .digest("${config.issuer}\u0000${config.clientId}".toByteArray())
    .joinToString("") { "%02x".format(it) }

private suspend fun JwtConfig.issueSsoResponse(
    userId: UInt,
    user: User,
    store: SsoStore,
    runtime: SsoRuntime,
    existingSessionId: String? = null,
    idToken: String? = null,
): LoginResponse {
    val session = SsoSessionClaims.Valid(existingSessionId ?: UUID.randomUUID().toString(), user.ssoVersion)
    val access = issueAccessToken(userId, user.email, user.additionalRoles, user.disabledFeatures, session)
    val refresh = issueRefreshToken(
        userId, user.email, user.additionalRoles, user.disabledFeatures, user.credentialRevision, session,
    )
    val expiry = maxOf(access.expiresAt, refresh.expiresAt)
    val active = if (existingSessionId == null) {
        store.createSession(session.sessionId, userId, session.version, runtime.providerHash, expiry, idToken)
    } else {
        store.renewSession(session.sessionId, userId, session.version, runtime.providerHash, expiry)
    }
    if (!active) throw UnauthorizedException("Session expired or revoked — sign in again")
    return LoginResponse(
        access.token, access.expiresAt, refresh.token, refresh.expiresAt, userId,
        user.additionalRoles.sortedBy { it.name }, user.disabledFeatures.sortedBy { it.name }, user.language,
        hasPassword = user.passwordHash != null,
    )
}

fun Application.configureSso() {
    val config = SsoConfig.fromConfig(environment.config, developmentMode, mailAppUrl())
    intercept(ApplicationCallPipeline.Setup) {
        if (call.request.path() in NO_STORE_PATHS) call.response.header("Cache-Control", "no-store")
    }
    routing {
        get(LOGIN_OPTIONS_PATH) { call.respond(LoginOptionsResponse(config?.let { SsoOption(it.label) })) }
    }
    if (config == null) {
        log.info("SSO login disabled (sso.enabled=false)")
        routing {
            get(SSO_START_PATH) { throw NotFoundException("Single sign-on is disabled") }
            get(SSO_CALLBACK_PATH) { throw NotFoundException("Single sign-on is disabled") }
            post(SSO_EXCHANGE_PATH) { throw NotFoundException("Single sign-on is disabled") }
        }
        return
    }
    config.bootWarnings().forEach(log::warn)
    val runtime = SsoRuntime(providerHash(config))
    attributes.put(SsoRuntimeKey, runtime)
    val store = attributes[SsoStoreKey]
    val users = attributes[UserServiceKey]
    val jwt = attributes[JwtConfigKey]
    val http by lazy { attributes.getOrNull(SsoHttpKey) ?: BoundedSsoHttp(config.allowHttp) }
    val discovery = SsoDiscovery(config, { http }, onWarn = log::warn)
    val stateCookie = SsoStateCookie(jwt.secret, runtime.providerHash, Clock.systemUTC())
    val flow = SsoFlow(
        config, { http }, discovery, IdTokenVerifier(config, discovery, { http }), stateCookie,
        store, SsoAccounts(users, config.autoProvision),
        onUnexpected = { log.warn("SSO flow failed unexpectedly ({})", it.javaClass.name) },
    )
    attributes.put(ProviderSignOutKey, ProviderSignOut(flow::endSessionUrl))

    val secure = !developmentMode
    val cookieName = ssoCookieName(secure)
    fun attemptCookie(value: String, maxAge: Int, expires: GMTDate? = null) = Cookie(
        name = cookieName, value = value, maxAge = maxAge, expires = expires, path = "/",
        secure = secure, httpOnly = true, extensions = mapOf("SameSite" to "Lax"),
    )
    fun ApplicationCall.setAttemptCookie(value: String) = response.cookies.append(attemptCookie(value, COOKIE_MAX_AGE_SECONDS))
    fun ApplicationCall.clearAttemptCookie() = response.cookies.append(attemptCookie("", 0, GMTDate.START))

    routing {
        rateLimit(RateLimitName(RateLimits.SSO)) {
            get(SSO_START_PATH) {
                val attempt = flow.newAttempt()
                try {
                    val location = flow.authorizationUrl(attempt)
                    call.setAttemptCookie(flow.seal(attempt))
                    call.respondRedirect(location)
                } catch (failure: SsoFlowException) {
                    audit("login.sso_failure", "reason" to failure.reason, "host" to failure.host)
                    call.respondRedirect(ssoErrorLocation(failure.error))
                }
            }
            get(SSO_CALLBACK_PATH) {
                val query = call.request.queryParameters
                try {
                    val result = flow.callback(
                        call.request.cookies[cookieName], query["code"], query["state"], query["error"],
                    )
                    call.respondRedirect("/login/sso#code=${result.code}")
                } catch (failure: SsoFlowException) {
                    audit(
                        "login.sso_failure", "reason" to failure.reason, "email" to failure.email,
                        "sub" to failure.subject, "host" to failure.host, "userId" to failure.userId?.toLong(),
                    )
                    if (failure.clearCookie) call.clearAttemptCookie()
                    call.respondRedirect(ssoErrorLocation(failure.error))
                }
            }
            post(SSO_EXCHANGE_PATH) {
                val request = call.receive<SsoExchangeRequest>()
                if (request.code.length > MAX_SSO_HANDOFF_CODE_LENGTH) {
                    throw BadRequestException("code must be at most $MAX_SSO_HANDOFF_CODE_LENGTH characters")
                }
                fun reject(): Nothing {
                    audit("login.sso_failure", "reason" to "handoff_invalid")
                    throw UnauthorizedException("Invalid or expired sign-in code")
                }
                val attempt = flow.open(call.request.cookies[cookieName]) ?: reject()
                val handoff = store.consumeHandoff(request.code, bindHash(attempt.bind)) ?: reject()
                call.clearAttemptCookie()
                val user = users.read(handoff.userId)
                if (user == null || user.ssoVersion != handoff.ssoVersion || !user.ssoAllowed) reject()
                val response = try {
                    jwt.issueSsoResponse(handoff.userId, user, store, runtime, idToken = handoff.idToken)
                } catch (_: SsoStore.CapacityExceededException) {
                    audit("login.sso_failure", "reason" to "session_capacity", "userId" to handoff.userId.toLong())
                    call.respondProblem(HttpStatusCode.ServiceUnavailable, "Single sign-on is temporarily unavailable")
                    return@post
                }
                audit("login.sso_success", "userId" to handoff.userId.toLong(), "outcome" to handoff.outcome.wire)
                call.respond(HttpStatusCode.OK, response)
            }
        }
    }
}

/** Used by `/refresh` to preserve an SSO family without exposing route-private issuance details. */
internal suspend fun JwtConfig.refreshSsoResponse(
    userId: UInt,
    user: User,
    sessionId: String,
    store: SsoStore,
    runtime: SsoRuntime,
): LoginResponse = issueSsoResponse(userId, user, store, runtime, existingSessionId = sessionId)
