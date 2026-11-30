package br.com.fieldcompanion.ui.photos

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers

/**
 * Where photo previews and thumbnails are decoded. The app decodes off the main thread
 * ([Dispatchers.Default]); screenshot tests provide an empty context, so the decode runs on the
 * composition's own thread and the Compose test clock waits for it (no time-based waits).
 */
internal val LocalPhotoDecodeContext = staticCompositionLocalOf<CoroutineContext> { Dispatchers.Default }
