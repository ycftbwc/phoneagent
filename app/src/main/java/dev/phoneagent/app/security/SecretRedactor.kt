package dev.phoneagent.app.security

/**
 * Redacts API keys, bearer tokens, authorization headers, and secret key-value pairs
 * before logging, displaying in UI, or sending text to external/diagnostic sinks.
 */
object SecretRedactor {
    const val REDACTED = "***REDACTED***"

    // Google / Gemini API keys (e.g. AIzaSy...)
    private val GOOGLE_API_KEY_REGEX = Regex("""AIza[0-9A-Za-z_-]{20,}""")

    // Authorization headers (Bearer, Basic, Token, or raw value)
    private val AUTH_HEADER_REGEX = Regex(
        """(?i)(\bAuthorization\s*:\s*)(?:(?:Bearer|Basic|Token|ApiKey)\s+)?[^\s,;'"}\]]+"""
    )

    // Standalone Bearer tokens
    private val BEARER_TOKEN_REGEX = Regex(
        """(?i)\b(Bearer\s+)[A-Za-z0-9\-._~+/]+=*"""
    )

    // URL query parameters such as ?key=..., &api_key=..., &token=...
    private val QUERY_PARAM_REGEX = Regex(
        """(?i)([?&](?:key|api_key|apikey|access_token|refresh_token|token|secret)=)([^&\s"'<>#]+)"""
    )

    // JSON-style quoted key-value pairs: "password": "secret"
    private val JSON_KV_REGEX = Regex(
        """(?i)("(?:password|passwd|pwd|secret|client_secret|token|access_token|refresh_token|auth_token|api_key|apikey|private_key)"\s*:\s*)"([^"]*)""""
    )

    // Generic key=value or key: value pairs (single-quoted or unquoted)
    private val GENERIC_KV_REGEX = Regex(
        """(?i)\b((?:password|passwd|pwd|secret|client_secret|token|access_token|refresh_token|auth_token|api_key|apikey|private_key)\s*[=:]\s*)(?:'([^']*)'|([^\s,;'"}\]]+))"""
    )

    fun redact(text: String): String {
        if (text.isEmpty()) return text

        var result = text

        result = GOOGLE_API_KEY_REGEX.replace(result, REDACTED)

        result = AUTH_HEADER_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }

        result = BEARER_TOKEN_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }

        result = QUERY_PARAM_REGEX.replace(result) { match ->
            val value = match.groupValues[2]
            if (value == REDACTED) match.value else "${match.groupValues[1]}$REDACTED"
        }

        result = JSON_KV_REGEX.replace(result) { match ->
            val value = match.groupValues[2]
            if (value == REDACTED) match.value else """${match.groupValues[1]}"$REDACTED""""
        }

        result = GENERIC_KV_REGEX.replace(result) { match ->
            val prefix = match.groupValues[1]
            val singleQuoted = match.groupValues[2]
            val unquoted = match.groupValues[3]
            when {
                singleQuoted.isNotEmpty() || match.value.endsWith("''") -> {
                    if (singleQuoted == REDACTED) match.value else "$prefix'$REDACTED'"
                }
                unquoted == REDACTED -> match.value
                else -> "$prefix$REDACTED"
            }
        }

        return result
    }
}
