package br.com.fieldcompanion.ui.photos

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.model.PhotoAttachment
import java.lang.ref.WeakReference

internal const val THUMBNAIL_SIDE = 320
internal const val FULL_SCREEN_SIDE = 2048

/**
 * Decoded, already reduced attachment images, so scrolling the list or reopening the viewer does
 * not download the original again. Only bitmaps are kept, never the downloaded bytes. The cache
 * belongs to one session: a different repository (sign-out, another account) empties it.
 */
internal object PhotoBitmaps {
    private data class Key(val id: Long, val url: String, val maxSide: Int)

    private val cache = object : LruCache<Key, ImageBitmap>(maxBytes()) {
        override fun sizeOf(key: Key, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
    }
    private var owner = WeakReference<FieldRepository>(null)

    @Synchronized
    fun get(repository: FieldRepository, photo: PhotoAttachment, maxSide: Int): ImageBitmap? {
        use(repository)
        return cache.get(Key(photo.id, photo.imageUrl, maxSide))
    }

    @Synchronized
    fun put(repository: FieldRepository, photo: PhotoAttachment, maxSide: Int, bitmap: ImageBitmap) {
        use(repository)
        cache.put(Key(photo.id, photo.imageUrl, maxSide), bitmap)
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
        owner = WeakReference(null)
    }

    private fun use(repository: FieldRepository) {
        if (owner.get() !== repository) {
            cache.evictAll()
            owner = WeakReference(repository)
        }
    }

    /** One eighth of the app's heap, as Android suggests for bitmap caches. */
    private fun maxBytes(): Int = (Runtime.getRuntime().maxMemory() / 8).coerceIn(4L shl 20, Int.MAX_VALUE.toLong()).toInt()
}

/** NetBox sends the original's size: skip what the decoder would refuse anyway, without downloading it. */
internal fun PhotoAttachment.tooManyPixels(): Boolean {
    val w = width ?: return false
    val h = height ?: return false
    return w.toLong() * h > MAX_INPUT_PIXELS
}
