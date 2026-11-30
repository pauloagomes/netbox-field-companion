package br.com.fieldcompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.ConnectionCheck
import br.com.fieldcompanion.data.ConnectionRetry
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.theme.Field

/*
 * "Try to reconnect" on offline notices: one reachability check per tap (no polling), through the
 * session's ConnectionRetry. Online again, the notice goes away and screens reload as when the
 * network comes back; on failure the notice stays and says so for a few seconds.
 */

/** The repository's retry, or null where there is none (sample data without NetBox). */
@Composable
fun connectionRetry(): ConnectionRetry? = LocalRepository.current.connectionRetry

/** 48 dp button; a progress indicator while checking, when taps are ignored. */
@Composable
fun RetryConnectionButton(retry: ConnectionRetry, tint: Color) {
    val state by retry.state.collectAsState()
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        if (state == ConnectionCheck.CHECKING) {
            val checking = stringResource(R.string.offline_retry_checking)
            CircularProgressIndicator(
                Modifier.size(20.dp).semantics { contentDescription = checking },
                color = tint, strokeWidth = 2.dp,
            )
        } else {
            IconButton(onClick = { retry.retry() }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.offline_retry), tint = tint)
            }
        }
    }
}

/** "Still can't reach NetBox" after a failed check, announced by TalkBack. */
@Composable
fun RetryFailedText(retry: ConnectionRetry, color: Color) {
    val state by retry.state.collectAsState()
    if (state == ConnectionCheck.FAILED) {
        Text(
            stringResource(R.string.offline_retry_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = Field.type.caption, color = color,
        )
    }
}

/**
 * An offline message that blocks an action (ping, photos, the site catalog), with the same retry
 * as the top banner, right-aligned. Without a retry (sample data) it is the plain note.
 */
@Composable
fun OfflineNote(text: String, icon: ImageVector? = null, retry: ConnectionRetry? = connectionRetry()) {
    if (retry == null) {
        NoteRow(text, icon)
        return
    }
    val c = Field.colors
    Box(Modifier.fillMaxWidth()) {
        NoteRowFrame {
            if (icon != null) Icon(icon, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text, style = Field.type.small.copy(fontWeight = FontWeight.Normal), color = c.soft)
                RetryFailedText(retry, c.accent)
            }
            RetryConnectionButton(retry, c.soft)
        }
    }
}

/** The offline banner's content: icon, message, failure line and the retry on the right. */
@Composable
internal fun OfflineBannerRow(retry: ConnectionRetry?) {
    val c = Field.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = if (retry != null) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.WifiOff, contentDescription = null, tint = c.offFg, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(vertical = 11.dp)) {
            Text(stringResource(R.string.offline_banner), style = Field.type.small.copy(fontWeight = FontWeight.SemiBold), color = c.offFg)
            if (retry != null) RetryFailedText(retry, c.offFg)
        }
        if (retry != null) RetryConnectionButton(retry, c.offFg)
    }
}
