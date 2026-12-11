package ch.nokillswit

import ch.nokillswit.infra.db.SEED_ADMIN_EMAIL
import ch.nokillswit.auth.hashPassword
import ch.nokillswit.users.User
import ch.nokillswit.users.UserRole
import ch.nokillswit.users.UserServiceKey
import io.ktor.client.request.put
import io.ktor.client.request.delete
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import java.util.UUID

class SsoUserPolicyTest {
    @Test
    fun `passwordless SSO users need a password before admin role or email MFA`() = testApplication {
        usePostgresTestcontainer()
        val email = uniqueEmail("sso-policy")
        val userId = application.attributes[UserServiceKey].create(
            User("SSO policy", email, passwordHash = null, ssoEmailLinkAllowed = true),
        )
        val admin = authedClient(SEED_ADMIN_EMAIL, "changeme")

        val promote = admin.put("/api/v1/users/$userId") {
            contentType(ContentType.Application.Json)
            setBody("""{"name":"SSO policy","email":"$email","roles":["ADMIN"]}""")
        }
        assertEquals(HttpStatusCode.Conflict, promote.status)

        val enableMfa = admin.put("/api/v1/users/$userId/features") {
            contentType(ContentType.Application.Json)
            setBody("""{"disabledFeatures":[]}""")
        }
        assertEquals(HttpStatusCode.Conflict, enableMfa.status)

        assertEquals(UserRole.USER, application.attributes[UserServiceKey].read(userId)?.role)
    }

    @Test
    fun `admin unlink covers permission success missing and password guard`() = testApplication {
        usePostgresTestcontainer()
        val users = application.attributes[UserServiceKey]
        val issuer = "https://id.example.test"
        val linkedId = users.create(
            User(
                "Linked user", uniqueEmail("sso-linked"), hashPassword("password-1234"),
                ssoIssuer = issuer, ssoSubject = UUID.randomUUID().toString(),
            ),
        )
        val guardedId = users.create(
            User(
                "Guarded admin", uniqueEmail("sso-guarded"), null, role = UserRole.ADMIN,
                ssoIssuer = issuer, ssoSubject = UUID.randomUUID().toString(),
            ),
        )
        val regularEmail = uniqueEmail("sso-regular")
        TestUsers.seed(regularEmail, "password-1234", role = UserRole.USER)
        val regular = authedClient(regularEmail, "password-1234")
        val admin = authedClient(SEED_ADMIN_EMAIL, "changeme")

        assertEquals(HttpStatusCode.Forbidden, regular.delete("/api/v1/users/$linkedId/sso").status)
        assertEquals(HttpStatusCode.Conflict, admin.delete("/api/v1/users/$guardedId/sso").status)
        assertEquals(HttpStatusCode.NoContent, admin.delete("/api/v1/users/$linkedId/sso").status)
        assertEquals(HttpStatusCode.NotFound, admin.delete("/api/v1/users/$linkedId/sso").status)
    }
}
