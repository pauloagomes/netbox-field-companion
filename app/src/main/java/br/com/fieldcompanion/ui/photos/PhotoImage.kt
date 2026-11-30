package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.os.Build
import br.com.fieldcompanion.data.model.MAX_PHOTO_UPLOAD_BYTES
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoStamp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

private const val MAX_INPUT_BYTES = 24 * 1024 * 1024
internal const val MAX_INPUT_PIXELS = 64_000_000L
private const val UPLOAD_SIDE = 2048

internal class PhotoTooLarge : IOException()

internal data class PhotoVariant(val jpeg: ByteArray, val text: PhotoAttachmentText = PhotoAttachmentText())

internal data class PreparedPhoto(val clean: PhotoVariant, val stamped: PhotoVariant?)

internal fun preparePhoto(input: InputStream, stamp: ((ExifInterface?) -> PhotoStamp)? = null): PreparedPhoto {
    val original = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = input.read(chunk)
        if (count == -1) break
        if (original.size() + count > MAX_INPUT_BYTES) throw PhotoTooLarge()
        original.write(chunk, 0, count)
    }
    val source = original.toByteArray()
    val bitmap = decodePhoto(source, UPLOAD_SIDE, mutable = stamp != null)
    try {
        val clean = PhotoVariant(encodePhoto(bitmap))
        val data = stamp?.invoke(readSourceExif(source))
        val stamped = data?.let { renderStamp(bitmap, it) }
        return PreparedPhoto(clean, stamped)
    } finally {
        bitmap.recycle()
    }
}

internal fun PhotoVariant.withStamp(stamp: PhotoStamp): PhotoVariant? {
    if (stamp.lines.isEmpty()) return null
    val bitmap = decodePhoto(jpeg, UPLOAD_SIDE, mutable = true)
    return try {
        renderStamp(bitmap, stamp)
    } finally {
        bitmap.recycle()
    }
}

private fun renderStamp(bitmap: Bitmap, stamp: PhotoStamp): PhotoVariant? {
    if (stamp.lines.isEmpty()) return null
    // Transforms can return an immutable bitmap on some Android releases.
    val writable = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true)
    return try {
        if (drawPhotoStamp(writable, stamp.lines)) PhotoVariant(encodePhoto(writable), stamp.attachment) else null
    } catch (_: PhotoTooLarge) {
        null // The clean version still fits and can be sent.
    } finally {
        if (writable !== bitmap) writable.recycle()
    }
}

private fun readSourceExif(bytes: ByteArray): ExifInterface? = try {
    ExifInterface(bytes.inputStream())
} catch (_: IOException) {
    null
}

private fun encodePhoto(bitmap: Bitmap): ByteArray {
    val jpeg = ByteArrayOutputStream()
    // Only the oriented pixels are encoded, without copying source EXIF.
    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, jpeg)) throw IOException()
    if (jpeg.size() > MAX_PHOTO_UPLOAD_BYTES) throw PhotoTooLarge()
    return jpeg.toByteArray()
}

internal fun decodePhoto(bytes: ByteArray, maxSide: Int, mutable: Boolean = false): Bitmap {
    if (Build.VERSION.SDK_INT >= 28) {
        // ImageDecoder applies the EXIF orientation before resizing.
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            if (width.toLong() * height > MAX_INPUT_PIXELS) throw PhotoTooLarge()
            val side = maxOf(width, height)
            if (side > maxSide) {
                decoder.setTargetSize(
                    (width.toLong() * maxSide / side).toInt().coerceAtLeast(1),
                    (height.toLong() * maxSide / side).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = mutable
        }
    }

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val side = maxOf(bounds.outWidth, bounds.outHeight)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException()
    if (bounds.outWidth.toLong() * bounds.outHeight > MAX_INPUT_PIXELS) throw PhotoTooLarge()
    val orientation = if (bounds.outMimeType == "image/jpeg") {
        readSourceExif(bytes)?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL
    } else {
        ExifInterface.ORIENTATION_NORMAL
    }
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
        }
    }
    var sample = 1
    while ((side.toLong() + sample - 1) / sample > maxSide) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inMutable = mutable
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw IOException()
    if (matrix.isIdentity) return bitmap
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    } finally {
        bitmap.recycle()
    }
}
