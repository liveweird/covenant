package ch.nokillswit.users

internal sealed interface SsoLookup {
    data class Existing(val userId: UInt, val authVersion: Long) : SsoLookup
    data class Linked(val userId: UInt, val authVersion: Long) : SsoLookup
    data class Deleted(val userId: UInt) : SsoLookup
    data object Unknown : SsoLookup
    data object LinkRefused : SsoLookup
    data object EmailApprovalRequired : SsoLookup
    data object SubjectConflict : SsoLookup
}

internal data class UnlinkedSsoIdentity(val issuer: String, val deleted: Boolean)

internal class SsoUnlinkNeedsPasswordException : RuntimeException("A local password is required before unlinking")
