package ch.nokillswit.auth

import ch.nokillswit.plugins.JwtConfig
import ch.nokillswit.users.Feature
import ch.nokillswit.users.UserRole
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.interfaces.Payload
import java.util.Date
import java.util.UUID

/** `typ` claim values distinguishing the two token kinds signed with the same HMAC secret. */
const val TOKEN_TYPE_ACCESS = "access"
const val TOKEN_TYPE_REFRESH = "refresh"
const val SSO_SESSION_ID_CLAIM = "sid"
const val SSO_VERSION_CLAIM = "ssoVersion"

sealed interface SsoSessionClaims {
    data object Absent : SsoSessionClaims
    data object Malformed : SsoSessionClaims
    data class Valid(val sessionId: String, val version: Long) : SsoSessionClaims
}

fun Payload.ssoSessionClaims(): SsoSessionClaims {
    val session = getClaim(SSO_SESSION_ID_CLAIM)
    val version = getClaim(SSO_VERSION_CLAIM)
    if (session.isMissing && version.isMissing) return SsoSessionClaims.Absent
    val id = runCatching { session.asString() }.getOrNull()
    val value = runCatching { version.asLong() }.getOrNull()
    return if (id != null && id.length == 36 && value != null && value >= 0) SsoSessionClaims.Valid(id, value)
    else SsoSessionClaims.Malformed
}

/** A freshly minted JWT and its expiry as epoch millis. */
data class IssuedToken(val token: String, val expiresAt: Long)

/** Short-lived token carried as the API bearer. */
fun JwtConfig.issueAccessToken(
    userId: UInt,
    email: String,
    roles: Set<UserRole>,
    disabledFeatures: Set<Feature>,
    ssoSession: SsoSessionClaims.Valid? = null,
): IssuedToken =
    issueToken(userId, email, roles, disabledFeatures, TOKEN_TYPE_ACCESS, accessExpiresInSeconds, null, ssoSession)

/** Longer-lived token exchanged at POST /api/v1/refresh for a fresh pair. */
fun JwtConfig.issueRefreshToken(
    userId: UInt,
    email: String,
    roles: Set<UserRole>,
    disabledFeatures: Set<Feature>,
    credentialRevision: Long,
    ssoSession: SsoSessionClaims.Valid? = null,
): IssuedToken =
    issueToken(
        userId,
        email,
        roles,
        disabledFeatures,
        TOKEN_TYPE_REFRESH,
        refreshExpiresInSeconds,
        credentialRevision,
        ssoSession,
    )

private fun JwtConfig.issueToken(
    userId: UInt,
    email: String,
    roles: Set<UserRole>,
    disabledFeatures: Set<Feature>,
    typ: String,
    ttlSeconds: Long,
    credentialRevision: Long? = null,
    ssoSession: SsoSessionClaims.Valid? = null,
): IssuedToken {
    val now = System.currentTimeMillis()
    val expiresAt = now + ttlSeconds * 1000
    val builder = JWT.create()
        .withAudience(audience)
        .withIssuer(issuer)
        .withIssuedAt(Date(now))
        .withJWTId(UUID.randomUUID().toString())
        .withClaim("email", email)
        .withClaim("userId", userId.toLong())
        .withArrayClaim("roles", roles.map { it.name }.sorted().toTypedArray())
        .withArrayClaim("disabledFeatures", disabledFeatures.map { it.name }.sorted().toTypedArray())
        .withClaim("typ", typ)
        .apply { credentialRevision?.let { withClaim("credentialRevision", it) } }
        .withExpiresAt(Date(expiresAt))
    if (ssoSession != null) builder.withClaim(SSO_SESSION_ID_CLAIM, ssoSession.sessionId)
        .withClaim(SSO_VERSION_CLAIM, ssoSession.version)
    val token = builder.sign(Algorithm.HMAC256(secret))
    return IssuedToken(token, expiresAt)
}
