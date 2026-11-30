package br.com.fieldcompanion.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.res.Resources
import androidx.compose.ui.platform.LocalContext
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.ui.theme.Field

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val error: FieldError) : Load<Nothing> {
        val message: String @Composable get() = error.userMessage()
    }
}

/**
 * Runs [block] and re-runs it whenever any of [keys] change (pass the online flag and the
 * downloads map so screens refresh when the connection or offline data changes).
 * Cancellation (keys changed, screen left) is rethrown, never shown as an error.
 *
 * When the keys change the state goes back to [Load.Loading] at once: the previous keys' result is
 * never shown (or paged from) while the new one loads, e.g. during the search debounce.
 */
@Composable
fun <T> rememberLoad(vararg keys: Any?, block: suspend () -> T): State<Load<T>> {
    val state = remember(*keys) { mutableStateOf<Load<T>>(Load.Loading) }
    LaunchedEffect(*keys) {
        state.value = fieldResult { block() }.fold({ Load.Ready(it) }, { Load.Failed(FieldError.from(it)) })
    }
    return state
}

/** Text shown to the technician for each kind of failure. */
fun FieldError.userMessage(res: Resources): String = when (this) {
    FieldError.Offline -> res.getString(R.string.error_offline)
    FieldError.Unauthorized -> res.getString(R.string.error_unauthorized)
    FieldError.NotFound -> res.getString(R.string.error_not_found)
    is FieldError.Server -> statusCode?.let { res.getString(R.string.error_server_code, it) } ?: res.getString(R.string.error_server)
}

@Composable
fun FieldError.userMessage(): String = userMessage(LocalContext.current.resources)

@Composable
fun LoadingRow() {
    Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Field.colors.accent, strokeWidth = 3.dp)
    }
}

/** Repository for the whole UI tree. Provided once in MainActivity. */
val LocalRepository = compositionLocalOf<FieldRepository> { error("FieldRepository not provided") }

/** Shows a short message, optionally with an Undo action. */
fun interface Messenger {
    fun show(message: String, undo: (() -> Unit)?)
}

val LocalMessenger = compositionLocalOf<Messenger> { Messenger { _, _ -> } }
