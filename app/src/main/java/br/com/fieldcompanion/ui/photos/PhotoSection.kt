package br.com.fieldcompanion.ui.photos

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.fieldcompanion.R
import androidx.compose.ui.graphics.ImageBitmap
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoStampLabels
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.ActivityOverlaySurface
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.OfflineNote
import br.com.fieldcompanion.ui.components.PresentActivityOverlay
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

internal class PhotoSection(
    val online: Boolean,
    val upload: PhotosViewModel.State,
    val photos: Load<List<PhotoAttachment>>,
    val add: () -> Unit,
    val retryUpload: () -> Unit,
    val reload: () -> Unit,
    val view: (PhotoAttachment) -> Unit,
)

@Composable
internal fun rememberPhotoSection(target: PhotoTarget?, inventory: PhotoInventory?): PhotoSection? {
    val repository = LocalRepository.current
    if (!repository.photosAvailable) return null

    val model: PhotosViewModel = viewModel()
    val upload by model.state.collectAsState()
    val online by repository.isOnline.collectAsState()
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    val preferences = remember(context) { PhotoStampPreferences(context) }
    val locales = LocalConfiguration.current.locales
    val stampLabels = remember(context, locales) {
        PhotoStampLabels(
            defaultAttachmentName = context.getString(R.string.photo_attachment_default_name),
            sentAt = context.getString(R.string.photo_stamp_sent_at_prefix),
            site = context.getString(R.string.photo_stamp_site_prefix),
            location = context.getString(R.string.photo_stamp_location_prefix),
            rack = context.getString(R.string.photo_stamp_rack_prefix),
            assetTag = context.getString(R.string.photo_stamp_asset_tag_prefix),
            serial = context.getString(R.string.photo_stamp_serial_prefix),
            tenant = context.getString(R.string.photo_stamp_tenant_prefix),
            technician = context.getString(R.string.photo_stamp_technician_prefix),
            gps = context.getString(R.string.photo_stamp_gps_prefix),
            locale = locales[0],
        )
    }
    SideEffect { model.updateStampLabels(stampLabels) }
    var chooseSource by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val photos by rememberLoad(repository, target, online, upload.revision, refresh) {
        if (online && target != null) repository.photos(target) else emptyList()
    }

    // These launchers stay registered even if detail data reloads or the lazy list scrolls.
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        model.captured(success, context, repository, preferences.read(), inventory, stampLabels)
    }
    fun launchCamera() {
        try {
            val file = model.cameraFile(context) ?: return
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.photo-files", file))
        } catch (_: IOException) {
            model.cancel(R.string.photo_unreadable)
        } catch (_: ActivityNotFoundException) {
            model.cancel(R.string.photo_camera_unavailable)
        } catch (_: SecurityException) {
            model.cancel(R.string.photo_camera_permission)
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else model.cancel(R.string.photo_camera_permission)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) model.cancel() else model.prepare(stampLabels) { resolver.openInputStream(uri) }
    }

    if (chooseSource && online && target != null) {
        AlertDialog(
            onDismissRequest = { chooseSource = false },
            title = { Text(stringResource(R.string.photo_add)) },
            confirmButton = {
                TextButton(onClick = {
                    chooseSource = false
                    if (model.begin(repository, target, preferences.read(), inventory)) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            launchCamera()
                        } else {
                            cameraPermission.launch(Manifest.permission.CAMERA)
                        }
                    }
                }) { Text(stringResource(R.string.photo_camera)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    chooseSource = false
                    if (model.begin(repository, target, preferences.read(), inventory)) {
                        try {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            model.cancel(R.string.photo_picker_unavailable)
                        }
                    }
                }) { Text(stringResource(R.string.photo_gallery)) }
            },
        )
    }

    val selectedPhoto = (photos as? Load.Ready)?.value?.firstOrNull { it.id == selectedId }
    val preview = upload.preview
    when {
        preview != null -> PresentActivityOverlay {
            PhotoSendPreview(
                preview, online, model::setStamp, model::sendPreview, onCancel = { model.cancel() },
                updatingLanguage = preview.labels != stampLabels,
                onRetryStamp = model::retryStamp,
            )
        }
        online && selectedPhoto != null -> PresentActivityOverlay {
            FullScreenPhoto(repository, selectedPhoto, onClose = { selectedId = null })
        }
    }

    return target?.let {
        PhotoSection(
            online, upload, photos,
            add = { chooseSource = true },
            retryUpload = { model.retry(repository, target) },
            reload = { refresh++ },
            view = { selectedId = it.id },
        )
    }
}

internal fun LazyListScope.photoItems(section: PhotoSection?) {
    if (section == null) return
    item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(stringResource(R.string.photos_title))
            FieldButton(
                stringResource(R.string.photo_add), section.add, Modifier.fillMaxWidth(),
                enabled = section.online && !section.upload.busy,
            )
            if (!section.online) OfflineNote(stringResource(R.string.photo_offline))
            if (section.upload.busy && section.upload.preview == null) PhotoMessage(R.string.photo_in_progress)
            section.upload.message?.let { PhotoMessage(it) }
            if (section.upload.canRetry) {
                FieldButton(
                    stringResource(R.string.photo_try_again), section.retryUpload,
                    Modifier.fillMaxWidth(), enabled = section.online,
                )
            }
        }
    }

    if (!section.online) return
    when (val photos = section.photos) {
        Load.Loading -> item { LoadingRow() }
        is Load.Failed -> item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoMessage(R.string.photo_list_failed)
                FieldButton(stringResource(R.string.photo_reload), section.reload, Modifier.fillMaxWidth())
            }
        }
        is Load.Ready -> {
            if (photos.value.isEmpty()) item { PhotoMessage(R.string.photo_empty) }
            items(photos.value, key = { "photo-${it.id}" }) { photo ->
                val repository = LocalRepository.current
                val name = photo.name.ifBlank { stringResource(R.string.photo_untitled) }
                Column(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { section.view(photo) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PhotoPreview(repository, photo, null, maxSide = THUMBNAIL_SIDE, Modifier.fillMaxWidth().height(112.dp))
                    Text(name, style = Field.type.small, color = Field.colors.fg)
                }
            }
        }
    }
}

@Composable
private fun PhotoMessage(message: Int) {
    Text(stringResource(message), style = Field.type.small, color = Field.colors.muted)
}

@Composable
private fun PhotoPreview(
    repository: FieldRepository,
    photo: PhotoAttachment,
    name: String?,
    maxSide: Int,
    modifier: Modifier,
) {
    // The viewer shows the cached thumbnail at once while its larger version loads.
    val decodeContext = LocalPhotoDecodeContext.current
    val placeholder = remember(repository, photo, maxSide) {
        if (maxSide > THUMBNAIL_SIDE) PhotoBitmaps.get(repository, photo, THUMBNAIL_SIDE) else null
    }
    val preview by rememberLoad(repository, photo, maxSide) {
        PhotoBitmaps.get(repository, photo, maxSide) ?: run {
            if (photo.tooManyPixels()) throw FieldError.Server()
            val bitmap = decodeAttachment(repository, photo, maxSide, decodeContext)
            PhotoBitmaps.put(repository, photo, maxSide, bitmap)
            bitmap
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        when (val result = preview) {
            Load.Loading -> if (placeholder != null) {
                Image(placeholder, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else {
                LoadingRow()
            }
            is Load.Failed -> PhotoMessage(R.string.photo_preview_failed)
            is Load.Ready -> Image(result.value, name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

/** The downloaded bytes live only inside this call; the reduced bitmap is what stays. */
private suspend fun decodeAttachment(
    repository: FieldRepository,
    photo: PhotoAttachment,
    maxSide: Int,
    decodeContext: CoroutineContext,
): ImageBitmap {
    val bytes = repository.photoImage(photo)
    return withContext(decodeContext) { decodePhoto(bytes, maxSide).asImageBitmap() }
}

@Composable
internal fun FullScreenPhoto(repository: FieldRepository, photo: PhotoAttachment, onClose: () -> Unit) {
    val label = photo.name.ifBlank { stringResource(R.string.photo_untitled) }
    ActivityOverlaySurface(label, color = Color.Black, onBack = onClose) {
        Column(
            Modifier.fillMaxSize().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PhotoPreview(
                repository, photo, label,
                maxSide = FULL_SCREEN_SIDE, Modifier.weight(1f).fillMaxWidth(),
            )
            FieldButton(stringResource(R.string.photo_close), onClose, Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun PhotoSendPreview(
    preview: PhotosViewModel.Preview,
    online: Boolean,
    onStamp: (Boolean) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    updatingLanguage: Boolean = false,
    onRetryStamp: () -> Unit = {},
) {
    val selected = preview.selected
    val decodeContext = LocalPhotoDecodeContext.current
    val image by rememberLoad(selected) {
        withContext(decodeContext) { decodePhoto(selected.jpeg, 1200).asImageBitmap() }
    }
    val title = stringResource(R.string.photo_send_preview)
    ActivityOverlaySurface(title, color = MaterialTheme.colorScheme.surface, onBack = onCancel) {
        Column(
            Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Reserve space for the actions before measuring the preview. On a short screen the
            // image gives up space first, then the stamp options and notices can scroll.
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val visibleImage = if (updatingLanguage) Load.Loading else image
                        when (val result = visibleImage) {
                            Load.Loading -> LoadingRow()
                            is Load.Failed -> PhotoMessage(R.string.photo_preview_failed)
                            is Load.Ready -> Image(result.value, title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PhotoStampSwitch(
                        stringResource(R.string.photo_stamp_this_photo),
                        checked = preview.stampEnabled,
                        enabled = preview.canStamp,
                        onChange = onStamp,
                    )
                    if (preview.stampEnabled && preview.stampFailed && !updatingLanguage) {
                        PhotoMessage(R.string.photo_stamp_render_failed)
                        TextButton(onClick = onRetryStamp) { Text(stringResource(R.string.photo_stamp_retry)) }
                    }
                    if (preview.stampEnabled && preview.technicianUnavailable) PhotoMessage(R.string.photo_technician_unavailable)
                    if (preview.stampIncomplete) PhotoMessage(R.string.photo_stamp_incomplete)
                    if (!online) OfflineNote(stringResource(R.string.photo_offline))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f, fill = false).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.photo_cancel))
                }
                TextButton(
                    onClick = onSend,
                    modifier = Modifier.weight(1f, fill = false).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    enabled = online && preview.canSend && !updatingLanguage && image is Load.Ready,
                ) {
                    Text(stringResource(R.string.photo_send))
                }
            }
        }
    }
}
