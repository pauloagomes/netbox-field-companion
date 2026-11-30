package br.com.fieldcompanion.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private class OverlaySlot {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)

    fun clear(presentation: @Composable () -> Unit) {
        if (content === presentation) content = null
    }
}

private val LocalActivityOverlay = compositionLocalOf<OverlaySlot?> { null }

/** Place overlays outside the scaffold so they receive the Activity's unconsumed insets. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ActivityOverlayLayout(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val slot = remember { OverlaySlot() }
    val overlay = slot.content
    Box(modifier) {
        val background = if (overlay == null) Modifier else Modifier.clearAndSetSemantics { invisibleToUser() }
        Box(Modifier.fillMaxSize().then(background)) {
            CompositionLocalProvider(LocalActivityOverlay provides slot) { content() }
        }
        overlay?.invoke()
    }
}

/** Keeps a presentation owned by the current navigation entry, including during route transitions. */
@Composable
internal fun PresentActivityOverlay(content: @Composable () -> Unit) {
    val slot = LocalActivityOverlay.current ?: return
    val owner = LocalLifecycleOwner.current
    val currentContent by rememberUpdatedState(content)
    DisposableEffect(slot, owner) {
        val presentation: @Composable () -> Unit = {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { currentContent() }
        }
        val lifecycle = owner.lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                slot.content = presentation
            } else {
                slot.clear(presentation)
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            slot.clear(presentation)
        }
    }
}

@Composable
internal fun ActivityOverlaySurface(title: String, color: Color, onBack: () -> Unit, content: @Composable () -> Unit) {
    val focus = remember { FocusRequester() }
    BackHandler(onBack = onBack)
    LaunchedEffect(focus) { focus.requestFocus() }

    // Surface also blocks touches from reaching the screen behind the overlay.
    Surface(
        modifier = Modifier.fillMaxSize()
            .semantics { paneTitle = title }
            .focusRequester(focus)
            .focusable(),
        color = color,
    ) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(
            WindowInsets.safeDrawing.union(WindowInsets.navigationBars).union(WindowInsets.ime),
        )) {
            content()
        }
    }
}
