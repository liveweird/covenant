package ch.nokillswit.auth.sso

import io.ktor.server.config.ApplicationConfig
import java.net.URI
import java.net.URISyntaxException

internal const val SSO_PATH_PREFIX = "/api/v1/login/sso"
internal const val SSO_START_PATH = "$SSO_PATH_PREFIX/start"
internal const val SSO_CALLBACK_PATH = "$SSO_PATH_PREFIX/callback"
internal const val SSO_EXCHANGE_PATH = "$SSO_PATH_PREFIX/exchange"
internal const val LOGIN_OPTIONS_PATH = "/api/v1/login/options"

private const val DEFAULT_LABEL = "Okta"
private const val DEFAULT_SCOPES = "openid email profile"
private const val MAX_LABEL_LENGTH = 50
private const val MAX_CONFIG_URL_LENGTH = 2048
private const val MAX_ISSUER_LENGTH = 512
private val SCOPE_TOKEN = Regex("""[\x21\x23-\x5B\x5D-\x7E]+""")
private val EMAIL_DOMAIN = Regex("""[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?""")

class SsoConfigException(message: String) : IllegalStateException(message)

class SsoConfig internal constructor(
    val label: String,
    val issuer: String,
    val clientId: String,
    val clientSecret: String,
    val redirectUri: String,
    val postLogoutRedirectUri: String,
    val scopes: String,
    val allowedEmailDomains: Set<String>,
    val allowHttp: Boolean,
    val autoProvision: Boolean,
) {
    fun isEmailAllowed(email: String): Boolean =
        allowedEmailDomains.isEmpty() || email.substringAfterLast('@', "") in allowedEmailDomains

    fun bootWarnings(): List<String> = if (autoProvision && allowedEmailDomains.isEmpty()) {
        listOf(
            "sso.allowedEmailDomains is blank: any provider-assigned identity may create an account; " +
                "restrict provider assignment or configure SSO_ALLOWED_EMAIL_DOMAINS",
        )
    } else {
        emptyList()
    }

    override fun toString(): String = "SsoConfig(label=$label, issuerHost=${URI(issuer).host})"

    companion object {
        fun fromConfig(config: ApplicationConfig, development: Boolean, appUrl: String?): SsoConfig? {
            fun read(key: String) = config.propertyOrNull("sso.$key")?.getString().orEmpty()
            if (!read("enabled").trim().toBoolean()) return null

            val label = read("label").trim().ifEmpty { DEFAULT_LABEL }
            if (label.length > MAX_LABEL_LENGTH || label.any(Char::isISOControl)) {
                throw SsoConfigException("sso.label must be at most $MAX_LABEL_LENGTH characters without control characters")
            }
            val issuer = read("issuer").trim()
            val clientId = read("clientId").trim()
            val clientSecret = read("clientSecret").trim()
            if (issuer.isEmpty()) throw SsoConfigException("sso.issuer is required when SSO is enabled (SSO_ISSUER)")
            if (clientId.isEmpty()) throw SsoConfigException("sso.clientId is required when SSO is enabled (SSO_CLIENT_ID)")
            if (clientSecret.isEmpty()) {
                throw SsoConfigException("sso.clientSecret is required when SSO is enabled (SSO_CLIENT_SECRET)")
            }
            requireUrl("sso.issuer", issuer, development)
            if (issuer.length > MAX_ISSUER_LENGTH) {
                throw SsoConfigException("sso.issuer must be at most $MAX_ISSUER_LENGTH characters")
            }

            val redirectUri = read("redirectUri").trim().ifEmpty {
                val origin = appUrl?.trim()?.removeSuffix("/")
                    ?.takeIf { runCatching { requireUrl("mail.appUrl", it, development); true }.getOrDefault(false) }
                    ?: throw SsoConfigException(
                        "sso.redirectUri (SSO_REDIRECT_URI) is required when SSO is enabled and MAIL_APP_URL is not usable",
                    )
                origin + SSO_CALLBACK_PATH
            }
            requireUrl("sso.redirectUri", redirectUri, development)
            if (URI(redirectUri).rawPath.orEmpty() != SSO_CALLBACK_PATH) {
                throw SsoConfigException("sso.redirectUri must have exactly the path $SSO_CALLBACK_PATH")
            }

            val postLogoutRedirectUri = read("postLogoutRedirectUri").trim().ifEmpty {
                URI(redirectUri).let { "${it.scheme}://${it.rawAuthority}/login" }
            }
            requireUrl("sso.postLogoutRedirectUri", postLogoutRedirectUri, development)

            val scopes = read("scopes").trim().ifEmpty { DEFAULT_SCOPES }.split(Regex("\\s+"))
            if ("openid" !in scopes || scopes.any { !SCOPE_TOKEN.matches(it) }) {
                throw SsoConfigException("sso.scopes must be space-separated scope tokens including openid")
            }
            val domains = read("allowedEmailDomains").split(',')
                .map { it.trim().removePrefix("@").lowercase() }
                .filter(String::isNotEmpty)
                .onEach {
                    if (!EMAIL_DOMAIN.matches(it)) {
                        throw SsoConfigException("sso.allowedEmailDomains has an invalid domain entry")
                    }
                }.toSet()
            return SsoConfig(
                label, issuer, clientId, clientSecret, redirectUri, postLogoutRedirectUri,
                scopes.joinToString(" "), domains, development,
                read("autoProvision").trim().toBoolean(),
            )
        }

        private fun requireUrl(property: String, value: String, development: Boolean) {
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                throw SsoConfigException("$property is not a valid URL")
            }
            val schemeOk = uri.scheme == "https" || (development && uri.scheme == "http")
            if (!schemeOk) {
                throw SsoConfigException("$property must be an https URL" + if (development) " (http is allowed in development)" else "")
            }
            val validPort = uri.port == -1 || uri.port in 1..65535
            val absoluteAndCredentialFree = !uri.host.isNullOrBlank() && uri.rawUserInfo == null
            val bareLocation = uri.rawQuery == null && uri.rawFragment == null
            if (!absoluteAndCredentialFree || !bareLocation || !validPort || value.length > MAX_CONFIG_URL_LENGTH) {
                throw SsoConfigException("$property must be an absolute URL without credentials, query or fragment")
            }
        }
    }
}
