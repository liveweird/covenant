package ch.nokillswit

import ch.nokillswit.auth.hashPassword
import ch.nokillswit.auth.sso.SsoAccountRefusedException
import ch.nokillswit.auth.sso.SsoAccounts
import ch.nokillswit.auth.sso.SsoOutcome
import ch.nokillswit.auth.sso.VerifiedIdToken
import ch.nokillswit.users.Feature
import ch.nokillswit.users.User
import ch.nokillswit.users.UserRole
import ch.nokillswit.users.UserServiceKey
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SsoAccountsTest {
    @Test
    fun `account resolution provisions links and refuses unsafe matches`() = testApplication {
        usePostgresTestcontainer()
        val users = application.attributes[UserServiceKey]
        val issuer = "https://accounts-issuer.example.test"

        val notProvisioned = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = false).resolve(
                issuer,
                VerifiedIdToken("unknown", uniqueEmail("sso-unknown"), null),
            )
        }
        assertEquals("account_not_provisioned", notProvisioned.reason)

        val provisionedEmail = uniqueEmail("sso-created")
        val provisionedToken = VerifiedIdToken("created-subject", provisionedEmail, "\u0000unsafe")
        val created = SsoAccounts(users, autoProvision = true).resolve(issuer, provisionedToken)
        assertEquals(SsoOutcome.CREATED, created.outcome)
        assertEquals(provisionedEmail.substringBefore('@'), users.read(created.userId)?.name)
        assertNull(users.read(created.userId)?.passwordHash)
        assertEquals(
            SsoOutcome.EXISTING,
            SsoAccounts(users, autoProvision = false).resolve(issuer, provisionedToken).outcome,
        )

        val approvedEmail = uniqueEmail("sso-approved")
        val approvedId = users.create(
            User(
                "Approved",
                approvedEmail,
                hashPassword("password-1234"),
                disabledFeatures = setOf(Feature.MFA),
                ssoEmailLinkAllowed = true,
            ),
        )
        val linked = SsoAccounts(users, autoProvision = false).resolve(
            issuer,
            VerifiedIdToken("linked-subject", approvedEmail, "Approved"),
        )
        assertEquals(approvedId, linked.userId)
        assertEquals(SsoOutcome.LINKED, linked.outcome)
        val conflict = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = false).resolve(
                issuer,
                VerifiedIdToken("different-subject", approvedEmail, null),
            )
        }
        assertEquals("subject_conflict", conflict.reason)

        val unapprovedEmail = uniqueEmail("sso-unapproved")
        users.create(
            User(
                "Unapproved",
                unapprovedEmail,
                hashPassword("password-1234"),
                disabledFeatures = setOf(Feature.MFA),
            ),
        )
        val unapproved = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = false).resolve(
                issuer,
                VerifiedIdToken("unapproved-subject", unapprovedEmail, null),
            )
        }
        assertEquals("email_approval_required", unapproved.reason)

        val adminEmail = uniqueEmail("sso-admin")
        users.create(
            User(
                "Admin",
                adminEmail,
                hashPassword("password-1234"),
                role = UserRole.ADMIN,
                disabledFeatures = setOf(Feature.MFA),
                ssoEmailLinkAllowed = true,
            ),
        )
        val unsafeRole = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = false).resolve(
                issuer,
                VerifiedIdToken("admin-subject", adminEmail, null),
            )
        }
        assertEquals("link_refused", unsafeRole.reason)

        val deletedId = users.create(
            User(
                "Deleted identity",
                uniqueEmail("sso-deleted"),
                hashPassword("password-1234"),
                disabledFeatures = setOf(Feature.MFA),
                ssoIssuer = issuer,
                ssoSubject = "deleted-${UUID.randomUUID()}",
            ),
        )
        val deletedSubject = users.read(deletedId)?.ssoSubject
        users.deleteGuarded(deletedId)
        val deleted = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = false).resolve(
                issuer,
                VerifiedIdToken(deletedSubject!!, uniqueEmail("unused"), null),
            )
        }
        assertEquals("account_deleted", deleted.reason)

        val invalid = assertFailsWith<SsoAccountRefusedException> {
            SsoAccounts(users, autoProvision = true).resolve(
                issuer,
                VerifiedIdToken("invalid-subject", "not-an-email", "Invalid"),
            )
        }
        assertEquals("account_invalid", invalid.reason)
    }
}
