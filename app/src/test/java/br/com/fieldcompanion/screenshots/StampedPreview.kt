package br.com.fieldcompanion.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoStamp
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.components.PresentActivityOverlay
import br.com.fieldcompanion.ui.photos.PhotoSendPreview
import br.com.fieldcompanion.ui.photos.PhotoVariant
import br.com.fieldcompanion.ui.photos.PhotosViewModel
import br.com.fieldcompanion.ui.photos.PreparedPhoto
import br.com.fieldcompanion.ui.photos.withStamp

/** Sample stamp lines: generic device, site and rack, a fixed date. */
internal val SAMPLE_STAMP = PhotoStamp(
    listOf("SW-CORE-01 · PAT-004513", "HQ · Core Rack 01 · U36", "15/01/2026 09:30"),
    PhotoAttachmentText("SW-CORE-01"),
)

/** The send preview as shown after taking a photo, with the stamp drawn by the app's own code. */
@Composable
internal fun StampedPreview(online: Boolean = true) {
    val preview = remember {
        val clean = PhotoVariant(samplePhotoJpeg(1))
        PhotosViewModel.Preview(
            PreparedPhoto(clean, clean.withStamp(SAMPLE_STAMP)),
            stampEnabled = true,
            stampIncomplete = false,
            technicianUnavailable = false,
        )
    }
    ActivityOverlayLayout {
        PresentActivityOverlay {
            PhotoSendPreview(preview, online, onStamp = {}, onSend = {}, onCancel = {})
        }
    }
}
