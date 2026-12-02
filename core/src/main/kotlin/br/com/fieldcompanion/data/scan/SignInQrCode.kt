package br.com.fieldcompanion.data.scan

import java.net.URI
import java.nio.charset.StandardCharsets

/** Credentials encoded for an in-person sign-in. Never log or persist this value. */
sealed interface SignInQrCode {
    data class Password(val url: String, val username: String, val password: String) : SignInQrCode {
        override fun toString() = "Password(url=$url, username=$username, password=[REDACTED])"
    }
    data class Token(val url: String, val token: String) : SignInQrCode {
        override fun toString() = "Token(url=$url, token=[REDACTED])"
    }

    enum class Error { EMPTY, TOO_LARGE, INVALID_FORMAT, UNSUPPORTED_VERSION, INVALID_URL, INVALID_CREDENTIALS }
    data class Invalid(val reason: Error) : SignInQrCode

    companion object {
        const val MAX_PAYLOAD_LENGTH = 4096
        private const val PREFIX = "nfc-login:v1?"
        private const val MAX_URL_LENGTH = 2048
        private const val MAX_USERNAME_LENGTH = 256
        private const val MAX_PASSWORD_LENGTH = 1024
        private const val MAX_TOKEN_LENGTH = 2048

        fun parse(raw: String?): SignInQrCode {
            if (raw.isNullOrBlank()) return Invalid(Error.EMPTY)
            if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_PAYLOAD_LENGTH) return Invalid(Error.TOO_LARGE)
            if (!raw.startsWith("nfc-login:")) return Invalid(Error.INVALID_FORMAT)
            if (!raw.startsWith(PREFIX)) return Invalid(Error.UNSUPPORTED_VERSION)
            val query = raw.removePrefix(PREFIX)
            if (query.isEmpty()) return Invalid(Error.INVALID_FORMAT)

            val values = linkedMapOf<String, String>()
            try {
                for (part in query.split('&')) {
                    val separator = part.indexOf('=')
                    if (separator <= 0) return Invalid(Error.INVALID_FORMAT)
                    val name = decode(part.substring(0, separator))
                    val value = decode(part.substring(separator + 1))
                    if (name !in setOf("url", "user", "password", "token") || values.put(name, value) != null) {
                        return Invalid(Error.INVALID_FORMAT)
                    }
                }
            } catch (_: IllegalArgumentException) {
                return Invalid(Error.INVALID_FORMAT)
            }

            val url = values["url"] ?: return Invalid(Error.INVALID_FORMAT)
            if (url.length > MAX_URL_LENGTH || !validHttpsBase(url)) return Invalid(Error.INVALID_URL)
            val hasPassword = "user" in values && "password" in values && "token" !in values
            val hasToken = "token" in values && "user" !in values && "password" !in values
            if (!hasPassword && !hasToken) return Invalid(Error.INVALID_CREDENTIALS)
            return if (hasPassword) {
                val user = values.getValue("user")
                val password = values.getValue("password")
                if (user.isBlank() || password.isEmpty() || user.length > MAX_USERNAME_LENGTH ||
                    password.length > MAX_PASSWORD_LENGTH || hasControls(user) || hasControls(password)
                ) Invalid(Error.INVALID_CREDENTIALS) else Password(url, user, password)
            } else {
                val token = values.getValue("token")
                if (token.isBlank() || token.length > MAX_TOKEN_LENGTH || hasControls(token)) {
                    Invalid(Error.INVALID_CREDENTIALS)
                } else Token(url, token)
            }
        }

        private fun decode(value: String): String {
            if (Regex("%(?![0-9A-Fa-f]{2})").containsMatchIn(value)) throw IllegalArgumentException("Invalid escape")
            return java.net.URLDecoder.decode(value, "UTF-8").also {
                if ('\uFFFD' in it) throw IllegalArgumentException("Invalid UTF-8")
            }
        }

        private fun validHttpsBase(value: String): Boolean = try {
            val uri = URI(value)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
        } catch (_: Exception) {
            false
        }

        private fun hasControls(value: String) = value.any { it.isISOControl() }
    }
}
