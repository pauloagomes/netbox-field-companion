package br.com.fieldcompanion.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.AppLanguageChoice
import br.com.fieldcompanion.R

@Composable
internal fun LanguageSettingsScreen(
    selected: AppLanguageChoice,
    onSelect: (AppLanguageChoice) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.language_title), style = MaterialTheme.typography.headlineMedium)
        AppLanguageChoice.entries.forEach { choice ->
            val label = stringResource(choice.label)
            Row(
                Modifier.fillMaxWidth().clickable { onSelect(choice) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == choice, onClick = { onSelect(choice) })
                Text(label, Modifier.padding(start = 8.dp))
            }
        }
        TextButton(onClick = onBack) { Text(stringResource(R.string.a11y_back)) }
    }
}

@Composable
internal fun AccountLanguagePicker(
    selected: AppLanguageChoice,
    onSelect: (AppLanguageChoice) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Text(stringResource(R.string.language_title), style = MaterialTheme.typography.titleMedium)
        AppLanguageChoice.entries.forEach { choice ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = selected == choice, role = Role.RadioButton) { onSelect(choice) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == choice, onClick = null)
                Text(stringResource(choice.label), Modifier.padding(start = 8.dp))
            }
        }
    }
}
