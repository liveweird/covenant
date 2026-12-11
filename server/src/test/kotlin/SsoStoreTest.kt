package ch.nokillswit

import ch.nokillswit.auth.sso.MAX_RETAINED_ID_TOKEN_CHARS
import ch.nokillswit.auth.sso.SsoOutcome
import ch.nokillswit.auth.sso.SsoStore
import ch.nokillswit.auth.sso.bindHash
import ch.nokillswit.infra.crypto.FieldCipherKey
import ch.nokillswit.infra.db.R2dbcDatabaseKey
import ch.nokillswit.users.Feature
import ch.nokillswit.users.User
import ch.nokillswit.users.UserServiceKey
import io.ktor.server.testing.testApplication
import org.jetbrains.exposed.v1.r2dbc.deleteAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SsoStoreTest {
    @Test
    fun `transient state handoffs and sessions are bounded single-use and revocable`() = testApplication {
        usePostgresTestcontainer()
        val database = application.attributes[R2dbcDatabaseKey]
        suspendTransaction(database) {
            SsoStore.Handoffs.deleteAll()
            SsoStore.Sessions.deleteAll()
            SsoStore.SeenStates.deleteAll()
        }
        var now = 1_000L
        val store = SsoStore(
            database = database,
            cipher = application.attributes[FieldCipherKey],
            clock = { now },
            handoffCap = 1,
            stateCap = 1,
            sessionCap = 1,
        )
        val userId = application.attributes[UserServiceKey].create(
            User(
                name = "SSO store",
                email = uniqueEmail("sso-store"),
                passwordHash = null,
                disabledFeatures = setOf(Feature.MFA),
                ssoIssuer = "https://issuer.example.test",
                ssoSubject = UUID.randomUUID().toString(),
            ),
        )

        assertTrue(store.firstUseState("state-1", now + 100))
        assertFalse(store.firstUseState("state-1", now + 100))
        assertFailsWith<SsoStore.CapacityExceededException> {
            store.firstUseState("state-2", now + 100)
        }
        now += 101
        assertTrue(store.firstUseState("state-2", now + 100))

        val expectedBind = bindHash("browser-binding")
        val code = store.issueHandoff(userId, 0, expectedBind, SsoOutcome.LINKED, "provider-token")
        assertFailsWith<SsoStore.CapacityExceededException> {
            store.issueHandoff(userId, 0, expectedBind, SsoOutcome.EXISTING, "another-token")
        }
        assertNull(store.consumeHandoff(code, bindHash("different-browser")))
        val handoff = store.consumeHandoff(code, expectedBind)
        assertEquals(userId, handoff?.userId)
        assertEquals(SsoOutcome.LINKED, handoff?.outcome)
        assertEquals("provider-token", handoff?.idToken)
        assertTrue(handoff.toString().startsWith("Handoff(userId="))
        assertNull(store.consumeHandoff(code, expectedBind), "handoffs are single-use")

        val expiredCode = store.issueHandoff(userId, 0, expectedBind, SsoOutcome.EXISTING, "expired-token")
        now += 60_001
        assertNull(store.consumeHandoff(expiredCode, expectedBind))
        val oversizedCode = store.issueHandoff(
            userId,
            0,
            expectedBind,
            SsoOutcome.EXISTING,
            "x".repeat(MAX_RETAINED_ID_TOKEN_CHARS + 1),
        )
        assertNull(store.consumeHandoff(oversizedCode, expectedBind)?.idToken)

        assertTrue(store.createSession("session-1", userId, 0, "provider", now + 1_000, "id-token"))
        assertTrue(store.renewSession("session-1", userId, 0, "provider", now + 2_000))
        assertFailsWith<SsoStore.CapacityExceededException> {
            store.createSession("session-2", userId, 0, "provider", now + 1_000, null)
        }
        assertEquals("id-token", store.revokeSession("session-1", userId))
        assertFalse(store.renewSession("session-1", userId, 0, "provider", now + 3_000))
        assertNull(store.revokeSession("session-1", userId))
        assertFalse(store.createSession("wrong-version", userId, 1, "provider", now + 1_000, null))

        assertTrue(store.createSession("session-3", userId, 0, "provider", now + 1_000, "rotate-me"))
        store.issueHandoff(userId, 0, expectedBind, SsoOutcome.EXISTING, "rotate-me-too")
        assertEquals(2, store.encryptLegacyRows(reencryptAll = true))
        assertEquals(0, store.encryptLegacyRows(reencryptAll = false))
    }
}
