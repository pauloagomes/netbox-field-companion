package br.com.fieldcompanion.ui.photos

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.PhotoStampField

internal class PhotoStampPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("photo_stamp", Context.MODE_PRIVATE)

    data class Options(val enabled: Boolean, val fields: Set<PhotoStampField>)

    fun read() = Options(
        prefs.getBoolean("enabled", true),
        PhotoStampField.entries.filter { prefs.getBoolean(it.name, it.enabledByDefault) }.toSet(),
    )

    fun setEnabled(enabled: Boolean) = prefs.edit().putBoolean("enabled", enabled).apply()

    fun setField(field: PhotoStampField, enabled: Boolean) = prefs.edit().putBoolean(field.name, enabled).apply()
}

@Composable
internal fun PhotoStampSettings(onClose: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { PhotoStampPreferences(context) }
    var options by remember(preferences) { mutableStateOf(preferences.read()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.photos_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PhotoStampSwitch(stringResource(R.string.photo_stamp), options.enabled) {
                    preferences.setEnabled(it)
                    options = preferences.read()
                }
                for (field in PhotoStampField.entries) {
                    val checked = field in options.fields
                    Row(
                        Modifier.fillMaxWidth().toggleable(checked, enabled = options.enabled, role = Role.Checkbox) {
                            preferences.setField(field, it)
                            options = preferences.read()
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = options.enabled)
                        Text(stringResource(field.label()))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.photo_settings_close)) } },
    )
}

@Composable
internal fun PhotoStampSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

private fun PhotoStampField.label(): Int = when (this) {
    PhotoStampField.TIME -> R.string.photo_stamp_time
    PhotoStampField.OBJECT -> R.string.photo_stamp_object
    PhotoStampField.SITE -> R.string.photo_stamp_site
    PhotoStampField.LOCATION -> R.string.photo_stamp_location
    PhotoStampField.RACK -> R.string.photo_stamp_rack
    PhotoStampField.ASSET -> R.string.photo_stamp_asset
    PhotoStampField.TENANT -> R.string.photo_stamp_tenant
    PhotoStampField.TECHNICIAN -> R.string.photo_stamp_technician
    PhotoStampField.GPS -> R.string.photo_stamp_gps
}
