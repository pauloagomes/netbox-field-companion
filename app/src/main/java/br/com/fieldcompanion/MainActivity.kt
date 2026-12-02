package br.com.fieldcompanion

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import br.com.fieldcompanion.currentAppLanguage
import br.com.fieldcompanion.setAppLanguage
import br.com.fieldcompanion.ui.FieldApp
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.screens.SignInDraftViewModel
import br.com.fieldcompanion.ui.screens.SignInScreen
import br.com.fieldcompanion.ui.theme.FieldTheme
import br.com.fieldcompanion.work.DownloadNotifications

class MainActivity : AppCompatActivity() {
    private val signInDraft by viewModels<SignInDraftViewModel>()
    private val session get() = (application as FieldCompanionApp).session

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DownloadNotifications(this).refreshExistingChannel()
        setSecure(true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            FieldTheme {
                val ready by session.ready.collectAsState()
                val active by session.active.collectAsState()
                val busy by session.busy.collectAsState()
                val cleanup by session.cleanupRequired.collectAsState()
                val message by session.message.collectAsState()
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                var offlineSitesFromSettings by rememberSaveable { mutableStateOf(false) }
                val current = active
                val showSettings = (settingsOpen && !offlineSitesFromSettings) || cleanup || current == null
                LaunchedEffect(current, ready) {
                    if (ready) signInDraft.forAccount(current?.credentials, current?.generation)
                    if (current == null) {
                        settingsOpen = false
                        offlineSitesFromSettings = false
                    }
                }
                if (showSettings) SideEffect { setSecure(true) }

                when {
                    !ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    showSettings -> ActivityOverlayLayout(Modifier.fillMaxSize()) {
                        SignInScreen(
                            draft = signInDraft,
                            sessionGeneration = current?.generation,
                            credentials = current?.credentials,
                            signedIn = current != null,
                            busy = busy,
                            cleanupRequired = cleanup,
                            error = message?.let { stringResource(it) },
                            pendingRevocations = session.pendingRevocations,
                            passwordSignIn = session.passwordSignIn,
                            onSave = session::save,
                            onSampleData = if (BuildConfig.DEBUG && current == null && !cleanup) ({
                                signInDraft.discard()
                                session.useSampleData()
                            }) else null,
                            onSignOut = {
                                signInDraft.discard()
                                session.signOut()
                            },
                            onBack = {
                                signInDraft.discard()
                                settingsOpen = false
                            },
                            selectedLanguage = currentAppLanguage(this@MainActivity),
                            onSelectLanguage = { setAppLanguage(this@MainActivity, it) },
                            onOpenOfflineSites = {
                                signInDraft.discard()
                                offlineSitesFromSettings = true
                            },
                        )
                    }
                    current != null -> key(current.generation.value, current.credentials?.certificateSha256) {
                        SideEffect { setSecure(false) }
                        FieldApp(
                            repository = current.repository,
                            localStore = current.store,
                            planImages = current.planImages,
                            onOpenSettings = {
                                setSecure(true)
                                offlineSitesFromSettings = false
                                settingsOpen = true
                            },
                            onToggleOffline = current.toggleOffline,
                            usingSampleData = current.credentials == null,
                            offlineSitesBack = if (offlineSitesFromSettings) ({ offlineSitesFromSettings = false }) else null,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        session.foreground.value = true
    }

    override fun onStop() {
        session.foreground.value = false
        super.onStop()
    }

    private fun setSecure(enabled: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (enabled) window.addFlags(flag) else window.clearFlags(flag)
    }

}
