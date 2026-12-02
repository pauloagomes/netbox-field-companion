package br.com.fieldcompanion.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.ui.components.ActivityOverlaySurface

/** Offline instructions only. The app never creates a QR code or displays scanned credentials. */
@Composable
internal fun SignInQrHelpScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    ActivityOverlaySurface(stringResource(R.string.sign_in_qr_help_title), MaterialTheme.colorScheme.surface, onClose) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.sign_in_qr_help_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.sign_in_qr_help_body))
            Text(stringResource(R.string.sign_in_qr_help_token_format), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            Text(stringResource(R.string.sign_in_qr_help_password_format), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            Text(stringResource(R.string.sign_in_qr_help_warning))
            TextButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(context.getString(R.string.sign_in_qr_readme_url))))
                }
            }) { Text(stringResource(R.string.sign_in_qr_readme_link)) }
            TextButton(onClick = onClose) { Text(stringResource(R.string.a11y_back)) }
        }
    }
}
