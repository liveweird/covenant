package ch.nokillswit.auth.sso

import ch.nokillswit.infra.catchingFailures
import ch.nokillswit.infra.validation.sanitizeSingleLine
import ch.nokillswit.plugins.isUniqueViolation
import ch.nokillswit.users.MAX_NAME_LENGTH
import ch.nokillswit.users.SsoLookup
import ch.nokillswit.users.User
import ch.nokillswit.users.UserService
import ch.nokillswit.users.canonicalEmail
import ch.nokillswit.users.validateNameAndEmail
import io.ktor.server.plugins.BadRequestException

internal class SsoAccountRefusedException(val reason: String, val userId: UInt? = null) : RuntimeException(reason)

internal data class SsoResolved(val userId: UInt, val outcome: SsoOutcome, val authVersion: Long)

internal class SsoAccounts(private val users: UserService, private val autoProvision: Boolean) {
    // An overlapping first login can win either identity or email uniqueness. Retry the
    // complete lookup once, after the losing transaction has rolled back.
    suspend fun resolve(issuer: String, token: VerifiedIdToken): SsoResolved =
        catchingFailures<SsoResolved?>({ resolveOnce(issuer, token) }) { failure ->
            if (!failure.isUniqueViolation()) throw failure
            null
        } ?: resolveOnce(issuer, token)

    private suspend fun resolveOnce(issuer: String, token: VerifiedIdToken): SsoResolved {
        val email = canonicalEmail(token.email)
        return when (val account = users.resolveSsoIdentity(issuer, token.subject, email)) {
            is SsoLookup.Existing -> SsoResolved(account.userId, SsoOutcome.EXISTING, account.authVersion)
            is SsoLookup.Linked -> SsoResolved(account.userId, SsoOutcome.LINKED, account.authVersion)
            is SsoLookup.Deleted -> throw SsoAccountRefusedException("account_deleted", account.userId)
            SsoLookup.LinkRefused -> throw SsoAccountRefusedException("link_refused")
            SsoLookup.EmailApprovalRequired -> throw SsoAccountRefusedException("email_approval_required")
            SsoLookup.SubjectConflict -> throw SsoAccountRefusedException("subject_conflict")
            SsoLookup.Unknown -> if (autoProvision) create(issuer, token, email)
                else throw SsoAccountRefusedException("account_not_provisioned")
        }
    }

    private suspend fun create(issuer: String, token: VerifiedIdToken, email: String): SsoResolved {
        val claim = token.name?.takeUnless { name -> name.any(Char::isISOControl) }?.trim().orEmpty()
        val name = claim.ifBlank { email.substringBefore('@') }.take(MAX_NAME_LENGTH).trim()
        try {
            validateNameAndEmail(sanitizeSingleLine(name, "Name"), email)
        } catch (_: BadRequestException) {
            throw SsoAccountRefusedException("account_invalid")
        }
        val id = users.create(
            User(name, email, passwordHash = null, ssoIssuer = issuer, ssoSubject = token.subject, ssoEmailLinkAllowed = true),
        )
        return SsoResolved(id, SsoOutcome.CREATED, authVersion = 0)
    }
}
