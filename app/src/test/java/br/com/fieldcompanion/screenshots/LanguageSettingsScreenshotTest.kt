package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import br.com.fieldcompanion.AppLanguageChoice
import br.com.fieldcompanion.ui.screens.LanguageSettingsScreen
import br.com.fieldcompanion.ui.screens.AccountLanguagePicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class LanguageSettingsScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun setUp() = fixEnvironment()

    @Test fun englishLanguageSettings() {
        showScreen(ScreenVariant.PHONE, {
            LanguageSettingsScreen(AppLanguageChoice.ENGLISH, onSelect = {}, onBack = {})
        }, localeQualifier = "en") {
            assertTrue(compose.onAllNodes(hasText("System default")).fetchSemanticsNodes().isNotEmpty())
            assertTrue(compose.onAllNodes(hasText("English")).fetchSemanticsNodes().isNotEmpty())
            captureScreen("language-settings-en", ScreenVariant.PHONE)
        }
    }

    @Test fun portugueseLanguageSettings() {
        showScreen(ScreenVariant.PHONE, {
            LanguageSettingsScreen(AppLanguageChoice.PORTUGUESE_BRAZIL, onSelect = {}, onBack = {})
        }, localeQualifier = "pt-rBR") {
            assertTrue(compose.onAllNodes(hasText("Padrão do sistema")).fetchSemanticsNodes().isNotEmpty())
            assertTrue(compose.onAllNodes(hasText("Português (Brasil)")).fetchSemanticsNodes().isNotEmpty())
            assertTrue(compose.onAllNodes(hasText("System default")).fetchSemanticsNodes().isEmpty())
            captureScreen("language-settings-pt-BR", ScreenVariant.PHONE)
        }
    }

    @Test fun accountLanguagePickerEmitsSelectedChoice() {
        var selected = AppLanguageChoice.SYSTEM_DEFAULT
        showScreen(ScreenVariant.PHONE, {
            AccountLanguagePicker(selected = selected, onSelect = { selected = it })
        }, localeQualifier = "en") {
            compose.onNodeWithText("Português (Brasil)").performClick()
            assertEquals(AppLanguageChoice.PORTUGUESE_BRAZIL, selected)
        }
    }
}
