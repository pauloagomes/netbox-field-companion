package br.com.fieldcompanion.data.model

import java.security.SecureRandom
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.ResolverStyle
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class PhotoStampField(val enabledByDefault: Boolean) {
    TIME(true), OBJECT(true), SITE(true), LOCATION(true), RACK(true),
    ASSET(false), TENANT(false), TECHNICIAN(false), GPS(false);

    companion object {
        val defaults = entries.filter { it.enabledByDefault }.toSet()
    }
}

data class PhotoInventory(
    val name: String? = null,
    val site: String? = null,
    val facility: String? = null,
    val location: String? = null,
    val rack: String? = null,
    val position: Double? = null,
    val assetTag: String? = null,
    val serial: String? = null,
    val tenant: String? = null,
)

data class PhotoCoordinates(val latitude: Double, val longitude: Double)

data class PhotoStampTime(val value: ZonedDateTime, val captured: Boolean) {
    companion object {
        fun resolve(
            dateTimeOriginal: String?,
            offsetTimeOriginal: String?,
            cameraCapture: Instant?,
            now: Instant,
            deviceZone: ZoneId,
        ): PhotoStampTime {
            val original = dateTimeOriginal?.let { parseDateTime { LocalDateTime.parse(it.trim(), exifDate) } }
            if (original != null) {
                val offset = offsetTimeOriginal?.let { parseDateTime { ZoneOffset.of(it.trim()) } }
                val local = if (offset == null) original.atZone(deviceZone)
                    else original.atOffset(offset).atZoneSameInstant(deviceZone)
                return PhotoStampTime(local, captured = true)
            }
            return PhotoStampTime((cameraCapture ?: now).atZone(deviceZone), captured = cameraCapture != null)
        }
    }
}

data class PhotoAttachmentText(val name: String = "Field photo", val description: String = "") {
    init {
        require(name.isNotBlank() && name.codePointCount(0, name.length) <= MAX_NAME)
        require(description.codePointCount(0, description.length) <= MAX_DESCRIPTION)
    }

    companion object {
        const val MAX_NAME = 50
        const val MAX_DESCRIPTION = 200
    }
}

/** A random reference for one logical upload, shared by its manual retries. */
@JvmInline
value class PhotoUploadRef private constructor(val value: String) {
    private val suffix get() = " #$value"

    fun attach(text: PhotoAttachmentText): PhotoAttachmentText =
        text.copy(name = text.name.limitedTo(PhotoAttachmentText.MAX_NAME - suffix.length) + suffix)

    fun matches(name: String): Boolean = name.endsWith(suffix)

    companion object {
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private const val LENGTH = 10
        private val random = SecureRandom()

        fun create(): PhotoUploadRef = PhotoUploadRef(buildString(LENGTH) {
            repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        })

        fun parse(value: String?): PhotoUploadRef? = value
            ?.takeIf { it.length == LENGTH && it.all { char -> char in ALPHABET } }
            ?.let(::PhotoUploadRef)
    }
}

data class PhotoStamp(val lines: List<String>, val attachment: PhotoAttachmentText)

data class PhotoStampLabels(
    val defaultAttachmentName: String = "Field photo",
    val sentAt: String = "Sent at",
    val site: String = "Site",
    val location: String = "Location",
    val rack: String = "Rack",
    val assetTag: String = "Asset tag",
    val serial: String = "Serial",
    val tenant: String = "Tenant",
    val technician: String = "Technician",
    val gps: String = "GPS",
    val locale: Locale = Locale.forLanguageTag("pt-BR"),
)

/** Inputs retained in memory so a late authenticated username can update the preview. */
data class PhotoStampDraft(
    val type: PhotoObject,
    val inventory: PhotoInventory,
    val time: PhotoStampTime,
    val fields: Set<PhotoStampField>,
    val coordinates: PhotoCoordinates?,
    val labels: PhotoStampLabels = PhotoStampLabels(),
) {
    data class Preview(val stamp: PhotoStamp, val technicianUnavailable: Boolean)

    fun preview(technician: String?): Preview {
        val name = technician.clean()
        return Preview(
            composePhotoStamp(type, inventory, time, fields, name, coordinates, labels),
            technicianUnavailable = PhotoStampField.TECHNICIAN in fields && name == null,
        )
    }

    fun previews(technicians: Flow<String?>): Flow<Preview> =
        technicians.map(::preview).distinctUntilChanged()
}

fun composePhotoStamp(
    type: PhotoObject,
    inventory: PhotoInventory,
    time: PhotoStampTime,
    fields: Set<PhotoStampField>,
    technician: String? = null,
    coordinates: PhotoCoordinates? = null,
    labels: PhotoStampLabels = PhotoStampLabels(),
): PhotoStamp {
    val name = inventory.name.clean()
    val objectName = name.takeIf { PhotoStampField.OBJECT in fields }
    val rack = if (type == PhotoObject.RACK) name else inventory.rack.clean()
    val position = inventory.position?.takeIf { it.isFinite() && it > 0 }
        ?.let { "U " + formatPosition(it, labels.locale) }
    val includeTime = PhotoStampField.TIME in fields
    val lines = buildList {
        fun line(field: PhotoStampField, value: String?) {
            if (field in fields && value != null) add(value)
        }
        if (includeTime) {
            val prefix = if (time.captured) "" else "${labels.sentAt} "
            add(prefix + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(labels.locale).format(time.value) + " (" + formatOffset(time.value.offset) + ")")
        }
        line(PhotoStampField.OBJECT, objectName?.let { if (type == PhotoObject.RACK) "${labels.rack} $it" else it })
        line(PhotoStampField.SITE, joined(inventory.site.clean(), inventory.facility.clean())?.let { "${labels.site} $it" })
        line(PhotoStampField.LOCATION, inventory.location.clean()?.let { "${labels.location} $it" })
        if (type == PhotoObject.DEVICE || objectName == null) {
            line(PhotoStampField.RACK, joined(rack?.let { "${labels.rack} $it" }, position.takeIf { type == PhotoObject.DEVICE }))
        }
        line(PhotoStampField.ASSET, joined(
            inventory.assetTag.clean()?.let { "${labels.assetTag} $it" },
            inventory.serial.clean()?.let { "${labels.serial} $it" },
        ))
        line(PhotoStampField.TENANT, inventory.tenant.clean()?.let { "${labels.tenant} $it" })
        line(PhotoStampField.TECHNICIAN, technician.clean()?.let { "${labels.technician} $it" })
        if (PhotoStampField.GPS in fields && coordinates != null &&
            coordinates.latitude in -90.0..90.0 && coordinates.longitude in -180.0..180.0
        ) {
            add(String.format(labels.locale, "${labels.gps} %.5f · %.5f", coordinates.latitude, coordinates.longitude))
        }
    }
    val nameInStamp = objectName ?: rack.takeIf { type == PhotoObject.RACK && PhotoStampField.RACK in fields }
    val searchTime = if (includeTime) localizedDateTime(time.value, labels.locale) else null
    val nameLimit = PhotoAttachmentText.MAX_NAME - (searchTime?.let { it.length + 1 } ?: 0)
    val searchName = listOfNotNull(nameInStamp?.limitedTo(nameLimit), searchTime).joinToString(" ")
    val description = lines.joinToString("\n").limitedTo(PhotoAttachmentText.MAX_DESCRIPTION)
    return PhotoStamp(lines, PhotoAttachmentText(searchName.ifBlank { labels.defaultAttachmentName }, description))
}

private val exifDate = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val whitespace = Regex("[\\p{Z}\\s\\p{Cc}]+")

private fun localizedDateTime(value: ZonedDateTime, locale: Locale): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale).format(value)

private fun String?.clean() = this?.replace(whitespace, " ")?.trim()?.takeIf { it.isNotEmpty() }

private fun joined(vararg values: String?) = values.filterNotNull().joinToString(" · ").takeIf { it.isNotEmpty() }

private fun String.limitedTo(limit: Int): String =
    if (codePointCount(0, length) <= limit) this else substring(0, offsetByCodePoints(0, limit - 1)).trimEnd() + "…"

private fun formatPosition(value: Double, locale: Locale): String = DecimalFormat(
    "0.################", DecimalFormatSymbols.getInstance(locale),
).apply {
    isGroupingUsed = false
    maximumFractionDigits = 16
}.format(value)

private fun formatOffset(offset: ZoneOffset): String {
    if (offset == ZoneOffset.UTC) return "UTC"
    val parts = offset.id.drop(1).split(':')
    val minutes = if (parts[1] == "00" && parts.size == 2) "" else ":" + parts.drop(1).joinToString(":")
    return "UTC" + offset.id.first() + parts[0].toInt() + minutes
}

private inline fun <T> parseDateTime(parse: () -> T): T? = try {
    parse()
} catch (_: DateTimeException) {
    null
}
