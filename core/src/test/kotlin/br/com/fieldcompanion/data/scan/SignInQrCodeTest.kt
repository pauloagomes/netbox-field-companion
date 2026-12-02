package br.com.fieldcompanion.data.scan

import org.junit.Assert.assertEquals
import org.junit.Test

class SignInQrCodeTest {
    @Test fun parsesPasswordAndTokenPayloads() {
        assertEquals(
            SignInQrCode.Password("https://netbox.example.com", "field.user", "p@ss word&safe"),
            SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=field.user&password=p%40ss+word%26safe"),
        )
        assertEquals(
            SignInQrCode.Token("https://netbox.example.com", "nbt_example.secret"),
            SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&token=nbt_example.secret"),
        )
    }

    @Test fun credentialPayloadToStringRedactsSecrets() {
        val password = SignInQrCode.parse(
            "nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=field.user&password=private-password",
        )
        val token = SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&token=private-token")
        assertEquals(false, password.toString().contains("private-password"))
        assertEquals(false, token.toString().contains("private-token"))
    }

    @Test fun rejectsUnsupportedVersionsUnknownDuplicateConflictingAndMissingParameters() {
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.UNSUPPORTED_VERSION), SignInQrCode.parse("nfc-login:v2?url=x"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_FORMAT), SignInQrCode.parse("nfc-login:v1?url=x&extra=y"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_FORMAT), SignInQrCode.parse("nfc-login:v1?url=x&url=y&token=t"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_CREDENTIALS), SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&token=t&user=u"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_CREDENTIALS), SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=u"))
    }

    @Test fun acceptsOnlyHttpsWithoutUrlExtrasAndEnforcesPayloadLimit() {
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_URL), SignInQrCode.parse("nfc-login:v1?url=http%3A%2F%2Fnetbox.example.com&token=t"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_URL), SignInQrCode.parse("nfc-login:v1?url=https%3A%2F%2Fu%3Ap%40netbox.example.com&token=t"))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.TOO_LARGE), SignInQrCode.parse("x".repeat(SignInQrCode.MAX_PAYLOAD_LENGTH + 1)))
        assertEquals(SignInQrCode.Invalid(SignInQrCode.Error.INVALID_FORMAT), SignInQrCode.parse("nfc-login:v1?url=%ZZ&token=t"))
    }
}
