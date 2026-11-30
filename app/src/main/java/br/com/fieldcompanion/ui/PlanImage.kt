package br.com.fieldcompanion.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import br.com.fieldcompanion.data.local.PlanImageFiles
import br.com.fieldcompanion.data.local.PlanImageLimits
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.PlanBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Encrypted plan image files of the signed-in session (null with sample data). */
val LocalPlanImages = compositionLocalOf<PlanImageFiles?> { null }

/** Longest side, in pixels, a plan background is decoded to. A 4096² ARGB bitmap would be 64 MB. */
private const val MAX_DECODE_PX = 2048

/**
 * The plan's downloaded background: decrypted into memory (nothing plain touches the disk), its
 * declared size checked against [PlanImageLimits] before decoding, then decoded off the main thread
 * with subsampling. Null while loading, or when there is no usable image: the map draws its grid.
 */
@SuppressLint("ProduceStateDoesNotAssignValue") // false positive with Kotlin 2.1: the lambda does assign value
@Composable
fun rememberPlanBackground(plan: FloorPlan): State<ImageBitmap?> {
    val files = LocalPlanImages.current
    val path = (plan.background as? PlanBackground.Image)?.source
    return produceState<ImageBitmap?>(null, files, plan.siteId, path) {
        value = if (files == null || path == null) null else withContext(Dispatchers.IO) {
            files.read(plan.siteId, path)?.let(::decodeSampled)
        }
    }
}

private fun decodeSampled(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    // Again on the decoder's own reading, also for a copy saved before the limits existed.
    if (!PlanImageLimits.ok(bounds.outWidth, bounds.outHeight)) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_DECODE_PX) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (_: OutOfMemoryError) {
        null
    }
}
