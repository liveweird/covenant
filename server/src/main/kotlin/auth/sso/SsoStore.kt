package ch.nokillswit.auth.sso

import ch.nokillswit.infra.crypto.EncryptedAtRest
import ch.nokillswit.infra.crypto.FieldCipher
import ch.nokillswit.users.Feature
import ch.nokillswit.users.UserService
import ch.nokillswit.users.UserRole
import io.ktor.util.AttributeKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.r2dbc.*
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction

val SsoStoreKey = AttributeKey<SsoStore>("SsoStore")

enum class SsoOutcome(val wire: String) { EXISTING("existing"), LINKED("linked"), CREATED("created") }

private const val HANDOFF_CODE_BYTES = 32
internal const val MAX_SSO_HANDOFF_CODE_LENGTH = (HANDOFF_CODE_BYTES * 4 + 2) / 3
internal const val MAX_RETAINED_ID_TOKEN_CHARS = 8192
private const val HANDOFF_TTL_MILLIS = 60_000L
private const val MAX_PENDING_HANDOFFS = 10_000L
private const val MAX_TRACKED_STATES = 10_000L
private const val MAX_ACTIVE_SESSIONS = 100_000L
private const val STORE_ADVISORY_LOCK = 0x53534f4cL

class SsoStore(
    private val database: R2dbcDatabase,
    private val cipher: FieldCipher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val handoffCap: Long = MAX_PENDING_HANDOFFS,
    private val stateCap: Long = MAX_TRACKED_STATES,
    private val sessionCap: Long = MAX_ACTIVE_SESSIONS,
) : EncryptedAtRest {
    object SeenStates : Table("sso_seen_states") {
        val stateHash = char("state_hash", 64)
        val expiresAt = long("expires_at")
        override val primaryKey = PrimaryKey(stateHash)
    }

    object Handoffs : Table("sso_handoffs") {
        val codeHash = char("code_hash", 64)
        val userId = reference("user_id", UserService.Users)
        val ssoVersion = long("sso_version")
        val bindHash = binary("bind_hash", 32)
        val outcome = varchar("outcome", 16)
        val idToken = text("id_token").nullable()
        val expiresAt = long("expires_at")
        override val primaryKey = PrimaryKey(codeHash)
    }

    object Sessions : Table("sso_sessions") {
        val id = varchar("id", 36)
        val userId = reference("user_id", UserService.Users)
        val ssoVersion = long("sso_version")
        val providerHash = char("provider_hash", 64)
        val idToken = text("id_token").nullable()
        val expiresAt = long("expires_at")
        override val primaryKey = PrimaryKey(id)
    }

    class CapacityExceededException : RuntimeException("SSO transient state capacity is exhausted")

    class Handoff(
        val userId: UInt,
        val ssoVersion: Long,
        val bindHash: ByteArray,
        val outcome: SsoOutcome,
        val idToken: String?,
    ) {
        override fun toString(): String = "Handoff(userId=$userId)"
    }

    override val encryptedRowLabel = "SSO session"

    suspend fun firstUseState(state: String, expiresAt: Long): Boolean = suspendTransaction(database) {
        lockStore()
        val now = clock()
        SeenStates.deleteWhere { SeenStates.expiresAt lessEq now }
        val hash = sha256(state)
        if (SeenStates.selectAll().where { SeenStates.stateHash eq hash }.count() != 0L) return@suspendTransaction false
        if (SeenStates.selectAll().count() >= stateCap) {
            throw CapacityExceededException()
        }
        SeenStates.insert {
            it[stateHash] = hash
            it[SeenStates.expiresAt] = expiresAt
        }
        true
    }

    suspend fun issueHandoff(
        userId: UInt,
        ssoVersion: Long,
        bindHash: ByteArray,
        outcome: SsoOutcome,
        rawIdToken: String,
    ): String = suspendTransaction(database) {
        lockStore()
        Handoffs.deleteWhere { expiresAt lessEq clock() }
        if (Handoffs.selectAll().count() >= handoffCap) throw CapacityExceededException()
        val code = randomCode()
        Handoffs.insert {
            it[codeHash] = sha256(code)
            it[Handoffs.userId] = userId
            it[Handoffs.ssoVersion] = ssoVersion
            it[Handoffs.bindHash] = bindHash
            it[Handoffs.outcome] = outcome.wire
            it[idToken] = rawIdToken.takeIf { token -> token.length <= MAX_RETAINED_ID_TOKEN_CHARS }?.let(cipher::encrypt)
            it[expiresAt] = clock() + HANDOFF_TTL_MILLIS
        }
        code
    }

    suspend fun consumeHandoff(code: String, expectedBindHash: ByteArray): Handoff? = suspendTransaction(database) {
        val hash = sha256(code)
        val row = Handoffs.selectAll().where { Handoffs.codeHash eq hash }.forUpdate().toList().singleOrNull()
            ?: return@suspendTransaction null
        if (row[Handoffs.expiresAt] <= clock()) {
            Handoffs.deleteWhere { Handoffs.codeHash eq hash }
            return@suspendTransaction null
        }
        if (!MessageDigest.isEqual(row[Handoffs.bindHash], expectedBindHash)) return@suspendTransaction null
        Handoffs.deleteWhere { Handoffs.codeHash eq hash }
        Handoff(
            row[Handoffs.userId].value,
            row[Handoffs.ssoVersion],
            row[Handoffs.bindHash],
            SsoOutcome.entries.single { it.wire == row[Handoffs.outcome] },
            row[Handoffs.idToken]?.let(cipher::decrypt),
        )
    }

    suspend fun createSession(
        id: String,
        userId: UInt,
        ssoVersion: Long,
        providerHash: String,
        expiresAt: Long,
        rawIdToken: String?,
    ): Boolean = suspendTransaction(database) {
        lockStore()
        Sessions.deleteWhere { Sessions.expiresAt lessEq clock() }
        if (Sessions.selectAll().count() >= sessionCap) throw CapacityExceededException()
        if (!lockEligibleUser(userId, ssoVersion)) return@suspendTransaction false
        Sessions.insert {
            it[Sessions.id] = id
            it[Sessions.userId] = userId
            it[Sessions.ssoVersion] = ssoVersion
            it[Sessions.providerHash] = providerHash
            it[Sessions.expiresAt] = expiresAt
            it[Sessions.idToken] = rawIdToken?.takeIf { token -> token.length <= MAX_RETAINED_ID_TOKEN_CHARS }?.let(cipher::encrypt)
        }
        true
    }

    /** UPDATE-only: concurrent logout can delete a family, but refresh can never resurrect it. */
    suspend fun renewSession(
        id: String,
        userId: UInt,
        ssoVersion: Long,
        providerHash: String,
        expiresAt: Long,
    ): Boolean =
        suspendTransaction(database) {
            if (!lockEligibleUser(userId, ssoVersion)) return@suspendTransaction false
            val existing = Sessions.select(Sessions.expiresAt).where {
                (Sessions.id eq id) and (Sessions.userId eq userId) and
                    (Sessions.ssoVersion eq ssoVersion) and (Sessions.providerHash eq providerHash) and
                    (Sessions.expiresAt greater clock())
            }.forUpdate().toList().singleOrNull()?.get(Sessions.expiresAt) ?: return@suspendTransaction false
            Sessions.update({
                (Sessions.id eq id) and (Sessions.userId eq userId) and
                    (Sessions.ssoVersion eq ssoVersion) and (Sessions.providerHash eq providerHash) and
                    (Sessions.expiresAt greater clock())
            }) { it[Sessions.expiresAt] = maxOf(existing, expiresAt) } == 1
        }

    suspend fun revokeSession(id: String, userId: UInt): String? {
        val encrypted = suspendTransaction(database) {
            val row = Sessions.select(Sessions.idToken).where { (Sessions.id eq id) and (Sessions.userId eq userId) }
                .forUpdate().toList().singleOrNull()
            Sessions.deleteWhere { (Sessions.id eq id) and (Sessions.userId eq userId) }
            row?.get(Sessions.idToken)
        }
        // Revocation has committed. A rotated-away/corrupt provider token degrades to local logout only.
        return encrypted?.let { runCatching { cipher.decrypt(it) }.getOrNull() }
    }

    override suspend fun encryptLegacyRows(reencryptAll: Boolean): Int = suspendTransaction(database) {
        Handoffs.deleteWhere { expiresAt lessEq clock() }
        Sessions.deleteWhere { expiresAt lessEq clock() }
        SeenStates.deleteWhere { expiresAt lessEq clock() }
        if (!reencryptAll) return@suspendTransaction 0
        var touched = 0
        Handoffs.select(Handoffs.codeHash, Handoffs.idToken).where { Handoffs.idToken.isNotNull() }.toList().forEach { row ->
            val value = row[Handoffs.idToken] ?: return@forEach
            if (reencryptAll || !value.startsWith(FieldCipher.PREFIX)) {
                Handoffs.update({ Handoffs.codeHash eq row[Handoffs.codeHash] }) { it[idToken] = cipher.encrypt(cipher.decrypt(value)) }
                touched++
            }
        }
        Sessions.select(Sessions.id, Sessions.idToken).where { Sessions.idToken.isNotNull() }.toList().forEach { row ->
            val value = row[Sessions.idToken] ?: return@forEach
            if (reencryptAll || !value.startsWith(FieldCipher.PREFIX)) {
                Sessions.update({ Sessions.id eq row[Sessions.id] }) { it[idToken] = cipher.encrypt(cipher.decrypt(value)) }
                touched++
            }
        }
        touched
    }

    private suspend fun R2dbcTransaction.lockStore() {
        exec("SELECT pg_advisory_xact_lock(?)", listOf(LongColumnType() to STORE_ADVISORY_LOCK))
    }

    private suspend fun lockEligibleUser(userId: UInt, version: Long): Boolean =
        UserService.Users.select(UserService.Users.id).where { eligibleUser(userId, version) }
            .forUpdate(ForUpdateOption.PostgreSQL.ForNoKeyUpdate).toList().isNotEmpty()

    private fun eligibleUser(userId: UInt, version: Long): Op<Boolean> {
        val mfaDisabled = UserService.UserDisabledFeatures.select(UserService.UserDisabledFeatures.userId).where {
            (UserService.UserDisabledFeatures.userId eq userId) and
                (UserService.UserDisabledFeatures.feature eq Feature.MFA.name)
        }
        return (UserService.Users.id eq userId) and (UserService.Users.ssoVersion eq version) and
            UserService.Users.ssoIssuer.isNotNull() and UserService.Users.ssoSubject.isNotNull() and
            (UserService.Users.markedAsDeleted eq false) and
            (UserService.Users.role eq UserRole.USER.name) and Exists(mfaDisabled)
    }

    private companion object {
        val random = SecureRandom()
        fun randomCode(): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(HANDOFF_CODE_BYTES).also(random::nextBytes))
        fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
