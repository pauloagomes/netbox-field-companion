package br.com.fieldcompanion

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Bundle
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.LocaleManagerCompat
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.work.BatchPosition
import br.com.fieldcompanion.work.DownloadNotifications
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppLanguageChoiceTest {
    private val resources get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Test fun systemDefaultClearsTheAppLocale() {
        assertEquals("", AppLanguageChoice.SYSTEM_DEFAULT.toLocaleListCompat().toLanguageTags())
        assertEquals(AppLanguageChoice.SYSTEM_DEFAULT, AppLanguageChoice.fromLanguageTags(""))
    }

    @Test fun explicitChoicesMapToSupportedLocaleTags() {
        assertEquals("en", AppLanguageChoice.ENGLISH.toLocaleListCompat().toLanguageTags())
        assertEquals("pt-BR", AppLanguageChoice.PORTUGUESE_BRAZIL.toLocaleListCompat().toLanguageTags())
        assertEquals(AppLanguageChoice.ENGLISH, AppLanguageChoice.fromLanguageTags("en"))
        assertEquals(AppLanguageChoice.PORTUGUESE_BRAZIL, AppLanguageChoice.fromLanguageTags("pt-BR"))
    }

    @Test fun unsupportedSystemLocaleFallsBackToEnglishResources() {
        Locale.setDefault(Locale.forLanguageTag("de-DE"))
        RuntimeEnvironment.setQualifiers("de-rDE")
        assertEquals("Sign in", resources.getString(R.string.sign_in_title))
        assertEquals("More options", resources.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))
    }

    @Test fun brazilianPortugueseResourcesAreSelectedForPtBr() {
        Locale.setDefault(Locale.forLanguageTag("pt-BR"))
        RuntimeEnvironment.setQualifiers("pt-rBR")
        assertEquals("Entrar", resources.getString(R.string.sign_in_title))
    }

    @Test
    @Config(sdk = [32], qualifiers = "en-rUS")
    fun downloadNotificationAndChannelUseTheAppLanguageOnAndroid12() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val activity = Robolectric.buildActivity(AppCompatThemeSmokeActivity::class.java).setup()
        val notifications = DownloadNotifications(app)
        val manager = app.getSystemService(NotificationManager::class.java)
        try {
            notifications.foregroundInfo(7, null, "test")
            assertEquals("Site downloads", manager.getNotificationChannel(DownloadNotifications.CHANNEL_ID).name)
            setAppLanguage(activity.get(), AppLanguageChoice.PORTUGUESE_BRAZIL)
            awaitStoredLocales(app, "pt-BR")

            // The worker still receives the English application context.
            assertEquals("en", app.resources.configuration.locales[0].language)
            val progress = DownloadProgress(7, DownloadStage.DEVICES, 37, 100)
            val notification = notifications.foregroundInfo(7, progress, "test", batch = BatchPosition(2, 5)).notification
            assertEquals("Salvando site para uso offline", notification.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("Atualizando o site 2 de 5 · ${progress.percent}%", notification.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals("Cancelar", notification.actions.single().title)
            val channel = manager.getNotificationChannel(DownloadNotifications.CHANNEL_ID)
            assertEquals("Downloads de sites", channel.name)
            assertEquals("Progresso do salvamento de sites para uso offline.", channel.description)
        } finally {
            setAppLanguage(activity.get(), AppLanguageChoice.SYSTEM_DEFAULT)
            awaitStoredLocales(app, "")
            activity.pause().stop().destroy()
        }
    }

    private fun awaitStoredLocales(app: Application, tags: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (LocaleManagerCompat.getApplicationLocales(app).toLanguageTags() != tags) {
            check(System.nanoTime() < deadline) { "AppCompat did not store the app locale." }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun appCompatActivityCanUseTheComposeAppTheme() {
        Robolectric.buildActivity(AppCompatThemeSmokeActivity::class.java).create().get()
    }
}

private class AppCompatThemeSmokeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this))
    }
}
