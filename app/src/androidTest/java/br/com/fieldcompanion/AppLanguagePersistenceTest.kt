package br.com.fieldcompanion

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.fieldcompanion.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLanguagePersistenceTest {
    @Test fun selectedLocaleSurvivesActivityRelaunch() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var previous = AppLanguageChoice.SYSTEM_DEFAULT
        try {
            scenario.onActivity { activity ->
                previous = currentAppLanguage(activity)
                setAppLanguage(activity, AppLanguageChoice.PORTUGUESE_BRAZIL)
            }
            scenario.close()

            ActivityScenario.launch(MainActivity::class.java).use { relaunched ->
                relaunched.onActivity { activity ->
                    assertEquals(AppLanguageChoice.PORTUGUESE_BRAZIL, currentAppLanguage(activity))
                    assertEquals("Configurações", activity.getString(R.string.settings_title))
                }
            }
        } finally {
            ActivityScenario.launch(MainActivity::class.java).use { relaunched ->
                relaunched.onActivity { setAppLanguage(it, previous) }
            }
        }
    }
}
