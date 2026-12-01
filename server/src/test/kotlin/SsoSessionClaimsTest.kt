package ch.nokillswit

import ch.nokillswit.auth.SSO_SESSION_ID_CLAIM
import ch.nokillswit.auth.SSO_VERSION_CLAIM
import ch.nokillswit.auth.SsoSessionClaims
import ch.nokillswit.auth.ssoSessionClaims
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTCreator
import com.auth0.jwt.algorithms.Algorithm
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class SsoSessionClaimsTest {
    private val sessionId = UUID.randomUUID().toString()

    @Test
    fun `password tokens have no SSO claims and SSO tokens carry a complete session identity`() {
        assertEquals(SsoSessionClaims.Absent, claims { })
        assertEquals(SsoSessionClaims.Valid(sessionId, 2), claims {
            withClaim(SSO_SESSION_ID_CLAIM, sessionId)
            withClaim(SSO_VERSION_CLAIM, 2L)
        })
    }

    @Test
    fun `partial or malformed SSO metadata is not a password session`() {
        val invalidClaims: List<JWTCreator.Builder.() -> Unit> = listOf(
            { withNullClaim(SSO_SESSION_ID_CLAIM) },
            { withClaim(SSO_SESSION_ID_CLAIM, sessionId) },
            { withClaim(SSO_VERSION_CLAIM, 2L) },
            {
                withClaim(SSO_SESSION_ID_CLAIM, 42L)
                withClaim(SSO_VERSION_CLAIM, 2L)
            },
            {
                withClaim(SSO_SESSION_ID_CLAIM, "short")
                withClaim(SSO_VERSION_CLAIM, 2L)
            },
            {
                withClaim(SSO_SESSION_ID_CLAIM, sessionId)
                withClaim(SSO_VERSION_CLAIM, "old")
            },
            {
                withClaim(SSO_SESSION_ID_CLAIM, sessionId)
                withClaim(SSO_VERSION_CLAIM, -1L)
            },
        )
        invalidClaims.forEach { assertEquals(SsoSessionClaims.Malformed, claims(it)) }
    }

    private fun claims(fill: JWTCreator.Builder.() -> Unit): SsoSessionClaims {
        val token = JWT.create().apply(fill).sign(Algorithm.HMAC256("test-only-key"))
        return JWT.decode(token).ssoSessionClaims()
    }
}
