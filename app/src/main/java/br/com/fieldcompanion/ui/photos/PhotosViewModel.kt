package br.com.fieldcompanion.ui.photos

import android.content.Context
import android.os.Bundle
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.model.PhotoCoordinates
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoStamp
import br.com.fieldcompanion.data.model.PhotoStampDraft
import br.com.fieldcompanion.data.model.PhotoStampField
import br.com.fieldcompanion.data.model.PhotoStampLabels
import br.com.fieldcompanion.data.model.PhotoStampTime
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUploadRef
import br.com.fieldcompanion.data.model.PhotoUpload
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps one capture, preview or upload on this navigation entry across activity recreation. A
 * camera capture in progress (target and temporary file name) is also in the saved state, so a
 * photo taken while the process was killed is still processed when the result comes back.
 */
internal class PhotosViewModel(
    private val saved: SavedStateHandle,
    private val renderStamp: (PhotoVariant, PhotoStamp) -> PhotoVariant?,
) : ViewModel() {
    constructor(saved: SavedStateHandle) : this(saved, PhotoVariant::withStamp)

    data class State(
        val busy: Boolean = false,
        val message: Int? = null,
        val canRetry: Boolean = false,
        val revision: Int = 0,
        val preview: Preview? = null,
    )

    data class Preview(
        val photo: PreparedPhoto,
        val stampEnabled: Boolean,
        val stampIncomplete: Boolean,
        val technicianUnavailable: Boolean,
        val labels: PhotoStampLabels? = null,
        val stampFailed: Boolean = false,
    ) {
        val canStamp get() = photo.stamped != null || technicianUnavailable || stampFailed
        val canSend get() = !stampEnabled || !stampFailed
        val selected: PhotoVariant get() = if (stampEnabled) photo.stamped ?: photo.clean else photo.clean
    }

    private data class Destination(
        val repository: FieldRepository,
        val target: PhotoTarget,
        val reference: PhotoUploadRef = PhotoUploadRef.create(),
    )

    private data class Selection(
        val destination: Destination,
        val preferences: PhotoStampPreferences.Options,
        val inventory: PhotoInventory?,
        val cameraFile: File? = null,
    )

    private data class Retry(
        val destination: Destination,
        val photo: PhotoVariant,
        val confirmBeforeSending: Boolean,
    )

    private var selection: Selection? = null
    private var processingFile: File? = null
    private var previewDestination: Destination? = null
    private var previewJob: Job? = null
    private var retry: Retry? = null
    private val stampLabels = MutableStateFlow<PhotoStampLabels?>(null)
    private val stampRetries = MutableStateFlow(0)
    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()

    init {
        captureStates[saved] = Unit
    }

    fun begin(
        repository: FieldRepository,
        target: PhotoTarget,
        preferences: PhotoStampPreferences.Options,
        inventory: PhotoInventory?,
    ): Boolean {
        if (_state.value.busy || !repository.isOnline.value) return false
        selection = Selection(
            Destination(repository, target), preferences, inventory,
        )
        retry = null
        _state.value = State(busy = true, revision = _state.value.revision)
        return true
    }

    fun cameraFile(context: Context): File? {
        val pending = selection ?: return null
        return File.createTempFile("photo-", ".jpg", photoCaptureDirectory(context).apply { mkdirs() })
            .also {
                selection = pending.copy(cameraFile = it)
                saved[SAVED_TYPE] = pending.destination.target.type.name
                saved[SAVED_ID] = pending.destination.target.id
                saved[SAVED_FILE] = it.name
                saved[SAVED_REFERENCE] = pending.destination.reference.value
                saved[SAVED_INVENTORY] = pending.inventory?.toCaptureBundle(
                    pending.destination.target.type, pending.preferences.fields,
                )
            }
    }

    fun cancel(message: Int? = null) {
        selection?.cameraFile?.delete()
        selection = null
        forgetSavedCapture()
        previewDestination = null
        previewJob?.cancel()
        finish(message)
    }

    /** The camera's answer. After process death [selection] is empty and comes back from the saved state. */
    fun captured(
        success: Boolean,
        context: Context,
        repository: FieldRepository,
        preferences: PhotoStampPreferences.Options,
        inventory: PhotoInventory?,
        labels: PhotoStampLabels = PhotoStampLabels(),
    ) {
        if (selection?.cameraFile == null) restoreCapture(context, repository, preferences, inventory)
        val file = selection?.cameraFile ?: return
        if (success) prepare(labels, file::inputStream) else cancel()
    }

    private fun restoreCapture(
        context: Context,
        repository: FieldRepository,
        preferences: PhotoStampPreferences.Options,
        inventory: PhotoInventory?,
    ) {
        val type = saved.get<String>(SAVED_TYPE)?.let { name -> PhotoObject.entries.firstOrNull { it.name == name } }
        val id = saved.get<Long>(SAVED_ID)?.takeIf { it > 0 }
        val name = saved.get<String>(SAVED_FILE)?.takeIf { CAPTURE_NAME.matches(it) }
        if (type == null || id == null || name == null) return forgetSavedCapture()
        val file = File(photoCaptureDirectory(context), name)
        if (!file.isFile) return forgetSavedCapture()
        selection = Selection(
            Destination(
                repository, PhotoTarget(type, id),
                PhotoUploadRef.parse(saved.get<String>(SAVED_REFERENCE)) ?: PhotoUploadRef.create(),
            ),
            preferences,
            saved.get<Bundle>(SAVED_INVENTORY)?.toPhotoInventory() ?: inventory,
            cameraFile = file,
        )
        _state.value = State(busy = true, revision = _state.value.revision)
    }

    private fun forgetSavedCapture() {
        clearCaptureKeys(saved)
    }

    fun updateStampLabels(labels: PhotoStampLabels) {
        stampLabels.value = labels
    }

    fun prepare(labels: PhotoStampLabels, open: () -> InputStream?) {
        val pending = selection ?: return
        updateStampLabels(labels)
        selection = null
        forgetSavedCapture()
        processingFile = pending.cameraFile
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val technicians = pending.destination.repository.photoTechnician
        val technician = technicians.value
        previewJob = viewModelScope.launch {
            lateinit var draft: PhotoStampDraft
            lateinit var stamp: PhotoStampDraft.Preview
            val photo = try {
                withContext(Dispatchers.IO) {
                    val captureTime = pending.cameraFile?.let { file ->
                        file.lastModified().takeIf { it > 0 }?.let(Instant::ofEpochMilli) ?: now
                    }
                    try {
                        (open() ?: throw IOException()).use { input ->
                            preparePhoto(input) { exif ->
                                val time = PhotoStampTime.resolve(
                                    exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                                    exif?.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                                    captureTime, now, zone,
                                )
                                val coordinates = if (PhotoStampField.GPS in pending.preferences.fields) {
                                    exif?.latLong?.let { PhotoCoordinates(it[0], it[1]) }
                                } else null
                                draft = PhotoStampDraft(
                                    pending.destination.target.type, pending.inventory ?: PhotoInventory(), time,
                                    pending.preferences.fields, coordinates, labels,
                                )
                                draft.preview(technician).also { stamp = it }.stamp
                            }
                        }
                    } finally {
                        pending.cameraFile?.delete()
                    }
                }
            } catch (_: PhotoTooLarge) {
                finish(R.string.photo_too_large)
                return@launch
            } catch (_: IOException) {
                finish(R.string.photo_unreadable)
                return@launch
            } catch (_: IllegalArgumentException) {
                finish(R.string.photo_unreadable)
                return@launch
            } catch (_: SecurityException) {
                finish(R.string.photo_unreadable)
                return@launch
            } finally {
                processingFile?.delete()
                processingFile = null
            }
            previewDestination = pending.destination
            val failed = photo.stamped == null && stamp.stamp.lines.isNotEmpty()
            _state.value = _state.value.copy(preview = Preview(
                photo.copy(clean = photo.clean.withAttachmentName(labels)),
                stampEnabled = pending.preferences.enabled && (photo.stamped != null || stamp.technicianUnavailable || failed),
                stampIncomplete = pending.inventory == null,
                technicianUnavailable = stamp.technicianUnavailable,
                labels = labels,
                stampFailed = failed,
            ))
            val names = if (PhotoStampField.TECHNICIAN in pending.preferences.fields) technicians else flowOf(null)
            var lastRetry = stampRetries.value
            combine(stampLabels.filterNotNull(), names, stampRetries) { activeLabels, name, retry ->
                Triple(activeLabels, draft.copy(labels = activeLabels).preview(name), retry)
            }.collectLatest { (activeLabels, updated, retry) ->
                val previous = _state.value.preview ?: return@collectLatest
                if (activeLabels == previous.labels && updated == stamp && retry == lastRetry) return@collectLatest
                val rendered = try {
                    withContext(Dispatchers.Default) { renderStamp(photo.clean, updated.stamp) }
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
                val preview = _state.value.preview ?: return@collectLatest
                stamp = updated
                lastRetry = retry
                _state.value = _state.value.copy(preview = preview.copy(
                    photo = PreparedPhoto(photo.clean.withAttachmentName(activeLabels), rendered),
                    technicianUnavailable = updated.technicianUnavailable,
                    labels = activeLabels,
                    stampFailed = rendered == null && updated.stamp.lines.isNotEmpty(),
                ))
            }
        }
    }

    private fun PhotoVariant.withAttachmentName(labels: PhotoStampLabels): PhotoVariant =
        copy(text = text.copy(name = labels.defaultAttachmentName))

    fun setStamp(enabled: Boolean) {
        val preview = _state.value.preview ?: return
        if (preview.canStamp) {
            _state.value = _state.value.copy(preview = preview.copy(stampEnabled = enabled))
        }
    }

    fun retryStamp() {
        if (_state.value.preview?.stampFailed == true) stampRetries.value += 1
    }

    fun sendPreview() {
        val pending = previewDestination ?: return
        val preview = _state.value.preview ?: return
        if (!preview.canSend || preview.labels != stampLabels.value || !pending.repository.isOnline.value) return
        val photo = preview.selected
        previewDestination = null
        previewJob?.cancel()
        _state.value = _state.value.copy(preview = null)
        viewModelScope.launch { send(pending, photo) }
    }

    fun retry(repository: FieldRepository, target: PhotoTarget) {
        val pending = retry ?: return
        if (pending.destination.repository !== repository || pending.destination.target != target) return
        if (_state.value.busy || !repository.isOnline.value) return
        _state.value = _state.value.copy(busy = true, canRetry = false, message = null)
        viewModelScope.launch { send(pending.destination, pending.photo, pending.confirmBeforeSending) }
    }

    private suspend fun send(destination: Destination, photo: PhotoVariant, confirmBeforeSending: Boolean = false) {
        when (destination.repository.uploadPhoto(
            destination.target, photo.jpeg, photo.text, destination.reference, confirmBeforeSending,
        )) {
            PhotoUpload.SENT -> {
                retry = null
                _state.value = State(message = R.string.photo_sent, revision = _state.value.revision + 1)
            }
            PhotoUpload.RETRYABLE -> {
                retry = Retry(destination, photo, confirmBeforeSending)
                finish(R.string.photo_retry_message, canRetry = true, refresh = true)
            }
            PhotoUpload.MAYBE_SENT -> {
                retry = Retry(destination, photo, confirmBeforeSending = true)
                finish(R.string.photo_maybe_sent, canRetry = true, refresh = true)
            }
            PhotoUpload.CONFIRMATION_UNAVAILABLE -> {
                retry = Retry(destination, photo, confirmBeforeSending = true)
                finish(R.string.photo_confirmation_unavailable, canRetry = true)
            }
            PhotoUpload.BUSY -> {
                retry = Retry(destination, photo, confirmBeforeSending)
                finish(R.string.photo_busy, canRetry = true)
            }
            PhotoUpload.NO_PERMISSION -> fail(R.string.photo_no_permission)
            PhotoUpload.TOO_LARGE -> fail(R.string.photo_too_large)
            PhotoUpload.FAILED -> fail(R.string.photo_upload_failed)
        }
    }

    private fun fail(message: Int) {
        retry = null
        finish(message)
    }

    private fun finish(message: Int?, canRetry: Boolean = false, refresh: Boolean = false) {
        val revision = _state.value.revision + if (refresh) 1 else 0
        _state.value = State(message = message, canRetry = canRetry, revision = revision)
    }

    override fun onCleared() {
        captureStates.remove(saved)
        forgetSavedCapture()
        selection?.cameraFile?.delete()
        processingFile?.delete()
    }

    companion object {
        // Accessed on Main. Include navigation entries retained while Account settings are open.
        private val captureStates = WeakHashMap<SavedStateHandle, Unit>()

        fun clearSessionCaptureState() {
            captureStates.keys.toList().forEach(::clearCaptureKeys)
        }

        private fun clearCaptureKeys(handle: SavedStateHandle) {
            handle.keys().filter { it.startsWith("photo.capture.") }.forEach { handle.remove<Any>(it) }
        }
    }
}

internal fun photoCaptureDirectory(context: Context) = File(context.cacheDir, "photo-capture")

private const val SAVED_TYPE = "photo.capture.type"
private const val SAVED_ID = "photo.capture.id"
private const val SAVED_FILE = "photo.capture.file"
private const val SAVED_REFERENCE = "photo.capture.reference"
private const val SAVED_INVENTORY = "photo.capture.inventory"

// Only the inventory fields selected for this capture are saved.
private fun PhotoInventory.toCaptureBundle(type: PhotoObject, fields: Set<PhotoStampField>): Bundle =
    Bundle().apply {
        if (PhotoStampField.OBJECT in fields || (type == PhotoObject.RACK && PhotoStampField.RACK in fields)) {
            name?.let { putString("name", it) }
        }
        if (PhotoStampField.SITE in fields) {
            site?.let { putString("site", it) }
            facility?.let { putString("facility", it) }
        }
        if (PhotoStampField.LOCATION in fields) location?.let { putString("location", it) }
        if (type == PhotoObject.DEVICE && PhotoStampField.RACK in fields) {
            rack?.let { putString("rack", it) }
            position?.let { putDouble("position", it) }
        }
        if (PhotoStampField.ASSET in fields) {
            assetTag?.let { putString("assetTag", it) }
            serial?.let { putString("serial", it) }
        }
        if (PhotoStampField.TENANT in fields) tenant?.let { putString("tenant", it) }
    }

private fun Bundle.toPhotoInventory(): PhotoInventory = PhotoInventory(
    name = getString("name"), site = getString("site"), facility = getString("facility"),
    location = getString("location"), rack = getString("rack"),
    position = if (containsKey("position")) getDouble("position") else null,
    assetTag = getString("assetTag"), serial = getString("serial"), tenant = getString("tenant"),
)
private val CAPTURE_NAME = Regex("photo-\\d+\\.jpg")

/** A capture younger than this may still get its camera result after a process restart. */
internal const val PHOTO_CAPTURE_MAX_AGE_MILLIS = 60 * 60 * 1000L

/** Removes camera files left by a killed process, except a capture that may still be resumed. */
internal fun cleanOldPhotoCaptures(context: Context, now: Long = System.currentTimeMillis()) {
    photoCaptureDirectory(context).listFiles()?.forEach { file ->
        val modified = file.lastModified()
        if (modified <= 0 || now - modified > PHOTO_CAPTURE_MAX_AGE_MILLIS || modified > now + PHOTO_CAPTURE_MAX_AGE_MILLIS) {
            file.delete()
        }
    }
}
