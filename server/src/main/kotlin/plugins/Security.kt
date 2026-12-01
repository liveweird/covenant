package ch.nokillswit.plugins

import ch.nokillswit.auth.TOKEN_TYPE_ACCESS
import ch.nokillswit.auth.SsoSessionClaims
import ch.nokillswit.auth.sso.SsoRuntimeKey
import ch.nokillswit.auth.ssoSessionClaims
import ch.nokillswit.auth.TokenBlocklistServiceKey
import ch.nokillswit.infra.catchingFailures
import ch.nokillswit.infra.config.requireConfigLong
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.plugins.csrf.*
import io.ktor.util.AttributeKey

data class JwtConfig(
    val secret: String,
    val issuer: String,
    val audience: String,
    val realm: String,
    val accessExpiresInSeconds: Long,
    val refreshExpiresInSeconds: Long,
)

private val BlocklistFailureKey = AttributeKey<Exception>("BlocklistFailure")

val JwtConfigKey = AttributeKey<JwtConfig>("JwtConfig")

private const val MAX_TOKEN_LIFETIME_SECONDS = 365L * 24 * 3600

fun Application.configureSecurity() {
    // Fail closed like the sibling gates (http.exposeOpenApi, http.behindProxy): a missing or
    // blank property means the documented default — OFF — never an accidental install.
    val csrfEnabled = environment.config.propertyOrNull("security.csrf.enabled")?.getString()
        ?.takeIf { it.isNotBlank() }?.toBoolean() ?: false
    if (csrfEnabled) {
        install(CSRF) {
            allowOrigin("http://localhost:8082")
            originMatchesHost()
            checkHeader("X-CSRF-Token")
            // The plugin's default rejection is a text/plain 400 and runs before StatusPages —
            // emit the RFC 7807 body here so every error response stays problem+json.
            onFailure { message ->
                respondProblem(HttpStatusCode.BadRequest, "Cross-site request validation failed: $message")
            }
        }
    }
    val jwtConfig = JwtConfig(
        secret = environment.config.property("jwt.secret").getString(),
        issuer = environment.config.property("jwt.issuer").getString(),
        audience = environment.config.property("jwt.audience").getString(),
        realm = environment.config.property("jwt.realm").getString(),
        accessExpiresInSeconds = requireConfigLong(
            environment.config,
            "jwt.accessExpiresInSeconds",
            min = 1,
            max = MAX_TOKEN_LIFETIME_SECONDS,
        ),
        refreshExpiresInSeconds = requireConfigLong(
            environment.config,
            "jwt.refreshExpiresInSeconds",
            min = 1,
            max = MAX_TOKEN_LIFETIME_SECONDS,
        ),
    )
    // Production uses a private 32-byte key encoded as 64 hex characters (the documented
    // `openssl rand -hex 32` format). The structural check cannot prove entropy; operators
    // must generate the key randomly. Development keeps its committed demo-key behavior.
    val burnedSecrets = setOf(
        "secret",
        // Committed to docker-compose.yaml for the local clone-&-run demo — public, thus burned.
        "dev-only-6923ce629cb95ce814e8e2464ca2c40124802f6b7738c1fced65ae115817faa8",
        // The k8s/secret.yaml template placeholder — applying the template verbatim must not boot.
        "CHANGE-ME-openssl-rand-hex-32",
    )
    val validKeyShape = jwtConfig.secret.matches(Regex("[0-9a-fA-F]{64}")) &&
        jwtConfig.secret.lowercase().toSet().size > 1
    if (jwtConfig.secret in burnedSecrets || !validKeyShape) {
        val message = "JWT secret must be a private 64-character hex key (openssl rand -hex 32)."
        if (developmentMode) log.warn("$message (permitted in development only)")
        else error(message)
    }
    attributes.put(JwtConfigKey, jwtConfig)
    authentication {
        jwt {
            realm = jwtConfig.realm
            verifier(
                JWT.require(Algorithm.HMAC256(jwtConfig.secret))
                    .withAudience(jwtConfig.audience)
                    .withIssuer(jwtConfig.issuer)
                    .build()
            )
            validate { credential ->
                val audOk = credential.payload.audience.contains(jwtConfig.audience)
                // Only access tokens authenticate API calls; a refresh token used as a bearer is rejected.
                val typOk = credential.payload.getClaim("typ").asString() == TOKEN_TYPE_ACCESS
                // Reject structurally invalid tokens before consulting the database. Besides being
                // cheaper, this keeps malformed credentials as 401s during a blocklist outage.
                if (!audOk || !typOk) return@validate null
                // Every server-minted token carries a jti; one without it could never be
                // blocklisted, so reject it before the database lookup too.
                val jti = credential.payload.id ?: return@validate null
                val ssoClaims = credential.payload.ssoSessionClaims()
                if (ssoClaims == SsoSessionClaims.Malformed) return@validate null
                val revoked = catchingFailures(
                    {
                        when (ssoClaims) {
                            SsoSessionClaims.Absent -> application.attributes[TokenBlocklistServiceKey].isRevoked(jti)
                            SsoSessionClaims.Malformed -> true
                            is SsoSessionClaims.Valid -> {
                                val userId = credential.payload.getClaim("userId").asLong()
                                    ?.takeIf { it in 1..UInt.MAX_VALUE.toLong() }?.toUInt()
                                    ?: return@catchingFailures true
                                val runtime = application.attributes.getOrNull(SsoRuntimeKey)
                                runtime == null || !application.attributes[TokenBlocklistServiceKey].isSsoSessionLive(
                                    jti, userId, ssoClaims.sessionId, ssoClaims.version, runtime.providerHash,
                                )
                            }
                        }
                    },
                    { cause ->
                        attributes.put(BlocklistFailureKey, cause)
                        return@validate null
                    },
                )
                if (!revoked) JWTPrincipal(credential.payload) else null
            }
            // The challenge runs outside StatusPages, so emit the RFC 7807 body here too.
            challenge { _, _ ->
                val failure = call.attributes.getOrNull(BlocklistFailureKey)
                if (failure == null) {
                    call.respondProblem(HttpStatusCode.Unauthorized, "Missing or invalid bearer token")
                } else {
                    call.respondInternalError(failure)
                }
            }
        }
    }
}
