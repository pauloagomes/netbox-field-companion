package br.com.fieldcompanion.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PingResult
import br.com.fieldcompanion.ui.photos.LocalPhotoDecodeContext
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.theme.FieldTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.EmptyCoroutineContext
import org.robolectric.RuntimeEnvironment

/**
 * One screen size and font scale. [readme] marks the variant whose PNGs keep the stable names
 * used in the open-source README (phone, 411x891 dp, font 1.0).
 */
internal enum class ScreenVariant(val qualifiers: String, val fontScale: Float, val suffix: String) {
    PHONE("w411dp-h891dp-port-night-xhdpi", 1.0f, ""),
    SMALL_LARGE_FONT("w360dp-h640dp-port-night-xhdpi", 1.3f, "-small-font130"),
}

/** References live next to the tests and are versioned; see the README section "Screenshot tests". */
internal fun screenshotPath(name: String, variant: ScreenVariant) = "src/test/screenshots/$name${variant.suffix}.png"

/** Keep the process locale different from the English screen resources to catch default-locale formatting. */
internal fun fixEnvironment() {
    Locale.setDefault(Locale.forLanguageTag("pt-BR"))
    TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
}

/**
 * Starts a fresh activity with [variant]'s screen and font scale, shows [content] in the app theme
 * on the app background, runs [check] and closes the activity. The font scale is set on the
 * configuration (not by overriding LocalDensity), so dialogs, which get their own window, use it too.
 */
internal fun showScreen(
    variant: ScreenVariant,
    content: @Composable () -> Unit,
    localeQualifier: String? = "en",
    edgeToEdge: Boolean = false,
    check: (ActivityScenario<ComponentActivity>) -> Unit = {},
) {
    RuntimeEnvironment.setQualifiers(listOfNotNull(localeQualifier, variant.qualifiers).joinToString("-"))
    RuntimeEnvironment.setFontScale(variant.fontScale)
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            if (edgeToEdge) activity.enableEdgeToEdge()
            activity.setContent {
                // Photos decode on the composition's thread here, so waitForIdle covers the decode.
                CompositionLocalProvider(LocalPhotoDecodeContext provides EmptyCoroutineContext) {
                    FieldTheme {
                        Box(Modifier.fillMaxSize().background(Field.colors.bg)) { content() }
                    }
                }
            }
        }
        check(scenario)
    }
}

/** The whole screen, dialogs included (Robolectric does not draw the status or navigation bar). */
@OptIn(ExperimentalRoborazziApi::class)
internal fun captureScreen(name: String, variant: ScreenVariant) {
    captureScreenRoboImage(screenshotPath(name, variant))
}

/**
 * The sample inventory (generic names such as SW-CORE-01 and HQ, private 10.x addresses), plus two
 * IPs for ping (one in TEST-NET-1, 192.0.2.0/24) and three generated photos. Nothing real.
 */
internal class ScreenshotRepository(
    private val sample: FakeFieldRepository = FakeFieldRepository(),
) : FieldRepository by sample {
    override val photosAvailable: Boolean get() = true

    override suspend fun deviceIps(deviceId: Long): List<DeviceIp> = listOf(
        DeviceIp(PRIMARY_IP_ID, "10.20.1.2", isPrimary = true),
        DeviceIp(MGMT_IP_ID, "192.0.2.12", isPrimary = false, vrf = DeviceIp.Vrf(3, "MGMT")),
    )

    override suspend fun ping(ipAddressId: Long): PingOutcome = pingOutcome(ipAddressId)

    override suspend fun photos(target: PhotoTarget): List<PhotoAttachment> = PHOTOS

    override suspend fun photoImage(photo: PhotoAttachment): ByteArray = samplePhotoJpeg(photo.id)

    companion object {
        const val PRIMARY_IP_ID = 2L
        const val MGMT_IP_ID = 3L

        /** In the future on purpose: the screen then shows "today" with this fixed time, on any day. */
        val CHECKED_AT = java.time.ZonedDateTime.of(2099, 1, 15, 9, 30, 0, 0, java.time.ZoneId.of("America/Sao_Paulo"))
            .toInstant().toEpochMilli()

        fun pingOutcome(ipAddressId: Long): PingOutcome = PingOutcome.Done(
            if (ipAddressId == PRIMARY_IP_ID) PingResult(true, 1.4, CHECKED_AT) else PingResult(false, null, CHECKED_AT),
        )

        val PHOTOS = listOf(
            PhotoAttachment(11, "Front view", "https://netbox.example.com/media/image-attachments/11.jpg", 1600, 1200),
            PhotoAttachment(12, "Rear cabling", "https://netbox.example.com/media/image-attachments/12.jpg", 1600, 1200),
            PhotoAttachment(13, "Asset tag", "https://netbox.example.com/media/image-attachments/13.jpg", 1600, 1200),
        )
    }
}

/** A drawn stand-in for a rack photo: dark gradient, a device front with ports and LEDs. */
internal fun samplePhotoBitmap(seed: Long, width: Int = 1600, height: Int = 1200): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val hue = (seed % 3).toInt()
    val top = intArrayOf(0xFF27313D.toInt(), 0xFF2D2A3A.toInt(), 0xFF263A35.toInt())[hue]
    paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, 0xFF0E1216.toInt(), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    paint.shader = null
    for (unit in 0 until 4) {
        val y = height * 0.18f + unit * height * 0.17f
        paint.color = 0xFF1A1F26.toInt()
        canvas.drawRect(width * 0.12f, y, width * 0.88f, y + height * 0.13f, paint)
        for (port in 0 until 12) {
            val x = width * 0.18f + port * width * 0.052f
            paint.color = 0xFF0A0C0F.toInt()
            canvas.drawRect(x, y + height * 0.04f, x + width * 0.036f, y + height * 0.09f, paint)
            paint.color = if ((port + unit + seed) % 4 == 0L) 0xFFFFB020.toInt() else 0xFF34D399.toInt()
            canvas.drawCircle(x + width * 0.018f, y + height * 0.025f, width * 0.005f, paint)
        }
    }
    return bitmap
}

internal fun samplePhotoJpeg(seed: Long): ByteArray {
    val bitmap = samplePhotoBitmap(seed)
    return ByteArrayOutputStream().use { out ->
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out))
        bitmap.recycle()
        out.toByteArray()
    }
}
