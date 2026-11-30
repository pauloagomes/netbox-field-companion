package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoCoordinates
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoStampDraft
import br.com.fieldcompanion.data.model.PhotoStampField
import br.com.fieldcompanion.data.model.PhotoStampLabels
import br.com.fieldcompanion.data.model.PhotoStampTime
import br.com.fieldcompanion.data.model.PhotoUploadRef
import br.com.fieldcompanion.data.model.composePhotoStamp
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoStampTest {
    @Test fun technicianArrivalUpdatesTheStampAndClearsTheWarning() = runBlocking {
        val time = PhotoStampTime(Instant.EPOCH.atZone(ZoneId.of("UTC")), captured = true)
        val draft = PhotoStampDraft(
            PhotoObject.DEVICE, PhotoInventory(name = "Teste"), time,
            setOf(PhotoStampField.OBJECT, PhotoStampField.TECHNICIAN), coordinates = null,
        )
        val updates = draft.previews(flowOf(null, "  ", "técnico-teste", "técnico-teste")).toList()
        assertEquals(2, updates.size)
        assertTrue(updates[0].technicianUnavailable)
        assertEquals(listOf("Teste"), updates[0].stamp.lines)
        assertFalse(updates[1].technicianUnavailable)
        assertEquals(listOf("Teste", "Technician técnico-teste"), updates[1].stamp.lines)
        assertTrue(updates[1].stamp.attachment.description.contains("Technician técnico-teste"))
        val disabled = draft.copy(fields = setOf(PhotoStampField.OBJECT)).previews(flowOf(null, "técnico-teste")).toList()
        assertEquals(1, disabled.size)
        assertEquals(listOf("Teste"), disabled.single().stamp.lines)
        assertFalse(disabled.single().technicianUnavailable)
    }

    @Test fun uploadReferenceFitsTheNetBoxLimitWithoutSplittingUnicode() {
        val ref = requireNotNull(PhotoUploadRef.parse("K3F9QX7P3R"))
        val text = PhotoAttachmentText("📷".repeat(50), "descrição")
        val attached = ref.attach(text)
        assertEquals("📷".repeat(37) + "… #K3F9QX7P3R", attached.name)
        assertEquals(50, attached.name.codePointCount(0, attached.name.length))
        assertEquals(text.description, attached.description)
        assertTrue(ref.matches(attached.name))
        assertFalse(ref.matches(attached.name + "X"))
        assertTrue(ref.matches(ref.attach(PhotoAttachmentText("Field photo")).name))
        assertTrue(ref.matches(ref.attach(PhotoAttachmentText("Foto de campo")).name))
    }

    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val now = Instant.parse("2026-11-29T01:25:00Z")
    private val captured = PhotoStampTime.resolve("2026:11:28 23:45:00", "+02:00", null, now, saoPaulo)
    private val device = PhotoInventory(
        name = "SW-TESTE-01", site = "Site A", facility = "Bloco 1", location = "Piso 2 / Sala 5",
        rack = "R01", position = 12.5, assetTag = "P123", serial = "S123", tenant = "Equipe A",
    )

    @Test fun defaultsIncludeInventoryAndExcludeOptInFields() {
        val stamp = composePhotoStamp(
            PhotoObject.DEVICE, device, captured, PhotoStampField.defaults,
            technician = "tecnico-teste", coordinates = PhotoCoordinates(1.5, -2.25),
        )
        assertEquals(listOf(
            "28/11/2026 18:45 (UTC-3)", "SW-TESTE-01", "Site Site A · Bloco 1",
            "Location Piso 2 / Sala 5", "Rack R01 · U 12,5",
        ), stamp.lines)
        assertEquals("SW-TESTE-01 28/11/2026 18:45", stamp.attachment.name)
        assertEquals(stamp.lines.joinToString("\n"), stamp.attachment.description)
    }

    @Test fun optedInFieldsSkipMissingValuesAndNormalizeWhitespace() {
        val stamp = composePhotoStamp(
            PhotoObject.DEVICE, PhotoInventory(assetTag = " \n ", serial = "S-1"),
            captured, PhotoStampField.entries.toSet() - PhotoStampField.TIME,
            technician = "tecnico\n teste", coordinates = PhotoCoordinates(1.5, -2.25),
        )
        assertEquals(listOf("Serial S-1", "Technician tecnico teste", "GPS 1,50000 · -2,25000"), stamp.lines)
        assertEquals(PhotoAttachmentText().name, stamp.attachment.name)
        val empty = composePhotoStamp(PhotoObject.DEVICE, device, captured, emptySet())
        assertTrue(empty.lines.isEmpty())
        assertEquals(PhotoAttachmentText(), empty.attachment)
    }

    @Test fun generatedLabelsCanBeProvidedByThePlatform() {
        val labels = PhotoStampLabels(
            defaultAttachmentName = "Default photo", sentAt = "Uploaded at", location = "Area",
            technician = "Operator",
        )
        val stamp = composePhotoStamp(
            PhotoObject.DEVICE, PhotoInventory(location = "Room 1"), captured,
            setOf(PhotoStampField.LOCATION, PhotoStampField.TECHNICIAN), technician = "Alex", labels = labels,
        )
        assertEquals(listOf("Area Room 1", "Operator Alex"), stamp.lines)
        val empty = composePhotoStamp(PhotoObject.DEVICE, device, captured, emptySet(), labels = labels)
        assertEquals("Default photo", empty.attachment.name)
    }

    @Test fun stampDateAndNumbersFollowTheProvidedDeviceLocale() {
        val fields = setOf(PhotoStampField.TIME, PhotoStampField.RACK, PhotoStampField.GPS)
        val inventory = PhotoInventory(rack = "R01", position = 12.5)
        val coordinates = PhotoCoordinates(1.5, -2.25)
        val us = composePhotoStamp(
            PhotoObject.DEVICE, inventory, captured.copy(captured = false), fields,
            coordinates = coordinates, labels = PhotoStampLabels(locale = Locale.US),
        )
        val ptBr = composePhotoStamp(
            PhotoObject.DEVICE, inventory, captured.copy(captured = false), fields,
            coordinates = coordinates, labels = PhotoStampLabels(locale = Locale.forLanguageTag("pt-BR")),
        )
        assertTrue(us.lines.first().startsWith("Sent at 11/28/26, 6:45 PM"))
        assertTrue(ptBr.lines.first().startsWith("Sent at 28/11/2026 18:45"))
        assertEquals("Rack R01 · U 12.5", us.lines[1])
        assertEquals("Rack R01 · U 12,5", ptBr.lines[1])
        assertEquals("GPS 1.50000 · -2.25000", us.lines[2])
        assertEquals("GPS 1,50000 · -2,25000", ptBr.lines[2])
    }

    @Test fun rackNameAppearsOnceAndHasNoPosition() {
        val fields = PhotoStampField.defaults - PhotoStampField.TIME
        val rack = PhotoInventory(name = "R01", position = 6.0)
        assertEquals(listOf("Rack R01"), composePhotoStamp(PhotoObject.RACK, rack, captured, fields).lines)
        assertEquals(listOf("Rack R01"), composePhotoStamp(
            PhotoObject.RACK, rack, captured, setOf(PhotoStampField.RACK),
        ).lines)
    }

    @Test fun galleryFallbackAndCameraUseDeviceOffsetIncludingMinutes() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val gallery = PhotoStampTime.resolve("2026:02:31 18:45:00", null, null, now, kolkata)
        assertFalse(gallery.captured)
        assertEquals("Sent at 29/11/2026 06:55 (UTC+5:30)", timestampLine(gallery))
        val camera = PhotoStampTime.resolve(null, null, now.minusSeconds(60), now, kolkata)
        assertTrue(camera.captured)
        assertEquals("29/11/2026 06:54 (UTC+5:30)", timestampLine(camera))
        val noOffset = PhotoStampTime.resolve("2026:11:28 18:45:00", null, null, now, saoPaulo)
        assertEquals("28/11/2026 18:45 (UTC-3)", timestampLine(noOffset))
    }

    @Test fun attachmentLimitsUseCharactersAndKeepTheTimeInTheSearchName() {
        val inventory = PhotoInventory(name = "📷".repeat(80), location = "L".repeat(250))
        val stamp = composePhotoStamp(PhotoObject.DEVICE, inventory, captured, PhotoStampField.defaults)
        val (name, description) = stamp.attachment
        assertEquals(PhotoAttachmentText.MAX_NAME, name.codePointCount(0, name.length))
        assertTrue(name.endsWith("… 28/11/2026 18:45"))
        assertEquals(PhotoAttachmentText.MAX_DESCRIPTION, description.codePointCount(0, description.length))
        assertTrue(description.endsWith("…"))
        assertTrue(stamp.lines.last().endsWith("L".repeat(250)))
    }

    private fun timestampLine(time: PhotoStampTime) = composePhotoStamp(
        PhotoObject.DEVICE, device, time, setOf(PhotoStampField.TIME),
    ).lines.single()
}
