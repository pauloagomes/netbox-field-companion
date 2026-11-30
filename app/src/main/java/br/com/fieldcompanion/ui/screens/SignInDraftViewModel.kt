package br.com.fieldcompanion.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionGeneration

/** Activity-scoped draft. Nothing here is written to saved instance state. */
internal class SignInDraftViewModel : ViewModel() {
    val url = mutableStateOf("")
    val username = mutableStateOf("")
    val tokenMode = mutableStateOf(false)
    val password = mutableStateOf("")
    val token = mutableStateOf("")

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
        onSave()
    }

    fun discard() {
        account = null
        url.value = ""
        username.value = ""
        tokenMode.value = false
        password.value = ""
        token.value = ""
    }
}
