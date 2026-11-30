package br.com.fieldcompanion.ui.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoStamp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoImageTest {
    @Test fun rotatesAndShrinksWhileRemovingGpsAndOtherExif() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("exif-test-", ".jpg", cache)
        try {
            val bitmap = Bitmap.createBitmap(3200, 1200, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.BLUE)
                canvas.drawRect(0f, 0f, 1600f, 1200f, Paint().apply { color = Color.RED })
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(source.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_MAKE, "Field Test")
                saveAttributes()
            }
            assertNotNull(ExifInterface(source.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            val prepared = source.inputStream().use { preparePhoto(it) }.clean.jpeg
            assertNoExifSegments(prepared)
            val exif = ExifInterface(prepared.inputStream())
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
            val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            assertTrue(
                "Unexpected output orientation: $orientation",
                orientation == ExifInterface.ORIENTATION_UNDEFINED || orientation == ExifInterface.ORIENTATION_NORMAL,
            )

            val result = BitmapFactory.decodeByteArray(prepared, 0, prepared.size)
            try {
                assertTrue(result.height in 1500..2048)
                assertTrue(result.width < result.height)
                assertTrue(Color.red(result.getPixel(result.width / 2, result.height / 4)) > 200)
                assertTrue(Color.blue(result.getPixel(result.width / 2, result.height * 3 / 4)) > 200)
            } finally {
                result.recycle()
            }
        } finally {
            source.delete()
        }
    }

    @Test fun stampDrawsABottomBandAndStillRemovesExif() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("stamp-test-", ".jpg", cache)
        try {
            val bitmap = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
            try {
                Canvas(bitmap).drawColor(Color.WHITE)
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(source.path).apply {
                setLatLong(-16.5, -49.25)
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:28 18:45:00")
                saveAttributes()
            }
            var readLatitude: Double? = null
            var readTime: String? = null
            val text = PhotoAttachmentText("SW-TESTE-01 2026-11-28 18:45", "SW-TESTE-01")
            val lines = listOf("28/11/2026 18:45 (UTC-3)", "SW-TESTE-01", "Site Exemplo · Bloco 1", "Location Sala 5")
            val prepared = source.inputStream().use { input ->
                preparePhoto(input) { exif ->
                    readLatitude = exif?.latLong?.get(0)
                    readTime = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    PhotoStamp(lines, text)
                }
            }
            assertEquals(-16.5, readLatitude!!, 0.001)
            assertEquals("2026:11:28 18:45:00", readTime)
            assertNotNull(prepared.stamped)
            val stamped = prepared.stamped!!
            assertEquals(text, stamped.text)
            assertNoExifSegments(stamped.jpeg)
            assertNoExifSegments(prepared.clean.jpeg)
            val exif = ExifInterface(stamped.jpeg.inputStream())
            assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertNull(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))

            val result = BitmapFactory.decodeByteArray(stamped.jpeg, 0, stamped.jpeg.size)
            try {
                val x = result.width - 2
                // Above the 20% band the photo is untouched; the last row is the dark band.
                assertTrue(Color.red(result.getPixel(x, result.height * 3 / 4)) > 240)
                assertTrue(Color.red(result.getPixel(x, result.height - 2)) < 100)
                val bandTop = (0 until result.height).first { Color.red(result.getPixel(x, it)) < 160 }
                assertTrue(result.height - bandTop <= result.height / 5 + 2)
            } finally {
                result.recycle()
            }
            val clean = BitmapFactory.decodeByteArray(prepared.clean.jpeg, 0, prepared.clean.jpeg.size)
            try {
                assertTrue(Color.red(clean.getPixel(clean.width - 2, clean.height - 2)) > 240)
            } finally {
                clean.recycle()
            }
        } finally {
            source.delete()
        }
    }

    @Test fun headerScanFindsExifAndGpsInTheSourceFile() {
        // The checker itself: a camera-like file with APP1/Exif and GPS must be caught.
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("exif-scan-", ".jpg", cache)
        try {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(source.path).apply {
                setLatLong(-16.5, -49.25)
                saveAttributes()
            }
            val segments = jpegHeaderSegments(source.readBytes())
            assertTrue(segments.any { it.first == APP1 && it.second.take(EXIF_ID.size) == EXIF_ID })
        } finally {
            source.delete()
        }
    }

    private companion object {
        const val APP1 = 0xE1
        const val SOS = 0xDA
        const val EOI = 0xD9
        val EXIF_ID = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1).toList()

        /** Markers and payloads from SOI up to the scan data, read from the real bytes. */
        fun jpegHeaderSegments(bytes: ByteArray): List<Pair<Int, List<Byte>>> {
            assertTrue(bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
            val segments = mutableListOf<Pair<Int, List<Byte>>>()
            var i = 2
            while (i + 4 <= bytes.size) {
                assertEquals("marker expected at $i", 0xFF, bytes[i].toInt() and 0xFF)
                val marker = bytes[i + 1].toInt() and 0xFF
                if (marker == 0xFF) { i++; continue } // fill byte
                if (marker == EOI || marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
                val length = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                assertTrue(length >= 2 && i + 2 + length <= bytes.size)
                segments += marker to bytes.copyOfRange(i + 4, i + 2 + length).toList()
                if (marker == SOS) break
                i += 2 + length
            }
            assertTrue("no scan data", segments.any { it.first == SOS })
            return segments
        }

        fun assertNoExifSegments(jpeg: ByteArray) {
            val segments = jpegHeaderSegments(jpeg)
            assertTrue("APP1 segment present", segments.none { it.first == APP1 })
            val header = segments.flatMap { it.second }.toByteArray().toString(Charsets.ISO_8859_1)
            assertFalse("Exif in header", "Exif" in header)
            assertFalse("GPS in header", "GPS" in header)
            // Nowhere in the file either (an APPn hidden after another segment, or trailing data).
            val whole = jpeg.toString(Charsets.ISO_8859_1)
            assertFalse("Exif identifier in file", "Exif\u0000\u0000" in whole)
        }
    }
}
