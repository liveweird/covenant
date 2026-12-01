package ch.nokillswit.auth

import io.ktor.util.AttributeKey

fun interface ProviderSignOut {
    suspend fun endSessionUrl(idToken: String): ProviderSignOutResult
}

sealed interface ProviderSignOutResult {
    val auditWire: String

    class Redirect(val url: String) : ProviderSignOutResult {
        override val auditWire = "redirected"
        override fun toString(): String = "Redirect"
    }

    data object Unsupported : ProviderSignOutResult { override val auditWire = "unsupported" }
    data object Unavailable : ProviderSignOutResult { override val auditWire = "unavailable" }
}

val ProviderSignOutKey = AttributeKey<ProviderSignOut>("ProviderSignOut")
