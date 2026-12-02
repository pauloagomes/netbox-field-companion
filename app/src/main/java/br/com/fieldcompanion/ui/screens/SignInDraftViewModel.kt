package br.com.fieldcompanion.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.scan.SignInQrCode

/** Activity-scoped draft. Nothing here is written to saved instance state. */
internal class SignInDraftViewModel : ViewModel() {
    val url = mutableStateOf("")
    val username = mutableStateOf("")
    val tokenMode = mutableStateOf(false)
    val password = mutableStateOf("")
    val token = mutableStateOf("")

    private var scannedKind: ScannedKind? = null

    private enum class ScannedKind { PASSWORD, TOKEN }

    val hasScannedPassword: Boolean get() = scannedKind == ScannedKind.PASSWORD
    val hasScannedCredential: Boolean get() = scannedKind != null
    val canRevealCredential: Boolean get() = scannedKind == null
    fun scannedHostOrNull(): String? = if (hasScannedCredential) runCatching { java.net.URI(url.value).host }.getOrNull() else null

    /** Applies parsed credentials to the masked form; secrets remain only in this ViewModel. */
    fun applyScanned(code: SignInQrCode) {
        when (code) {
            is SignInQrCode.Password -> {
                url.value = code.url
                username.value = code.username
                password.value = code.password
                token.value = ""
                tokenMode.value = false
                scannedKind = ScannedKind.PASSWORD
            }
            is SignInQrCode.Token -> {
                url.value = code.url
                username.value = ""
                password.value = ""
                token.value = code.token
                tokenMode.value = true
                scannedKind = ScannedKind.TOKEN
            }
            is SignInQrCode.Invalid -> Unit
        }
    }

    /** Drops QR provenance only after the scanned secret itself has been cleared. */
    fun markScannedCredentialCleared() { scannedKind = null }

    /** A cancelled/failed QR attempt must not leave its secret in the form. */
    fun discardScannedCredential() {
        if (scannedKind == null) return
        password.value = ""
        token.value = ""
        scannedKind = null
    }

    private data class Account(
        val generation: SessionGeneration?,
        val url: String,
        val pin: String?,
        val tokenMode: Boolean,
    )

    private var account: Account? = null

    fun forAccount(credentials: NetBoxCredentials?, generation: SessionGeneration?) {
        val next = Account(
            generation, credentials?.url.orEmpty(), credentials?.certificateSha256,
            tokenMode = credentials != null && credentials.ownedTokenId == null,
        )
        if (next == account) return
        discard()
        account = next
        url.value = next.url
        tokenMode.value = next.tokenMode
    }

    fun deliverVerifiedSave(onSave: () -> Unit) {
        token.value = ""
        password.value = ""
        scannedKind = null
        onSave()
    }

    fun discard() {
        account = null
        url.value = ""
        username.value = ""
        tokenMode.value = false
        password.value = ""
        token.value = ""
        scannedKind = null
    }
}
