package br.com.fieldcompanion.ui.screens

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class SignInFeedbackColorTest {
    @Test fun errorsUseTheThemeErrorColor() {
        val scheme = darkColorScheme(error = Color.Red, onBackground = Color.White)

        assertEquals(scheme.error, signInFeedbackColor(isError = true, error = scheme.error, normal = scheme.onBackground))
    }

    @Test fun statusUsesTheNormalContentColor() {
        val scheme = darkColorScheme(error = Color.Red, onBackground = Color.White)

        assertEquals(scheme.onBackground, signInFeedbackColor(isError = false, error = scheme.error, normal = scheme.onBackground))
    }
}
