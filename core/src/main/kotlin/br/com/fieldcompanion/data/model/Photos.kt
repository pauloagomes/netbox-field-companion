package br.com.fieldcompanion.data.model

enum class PhotoObject(val netBoxType: String) {
    DEVICE("dcim.device"),
    RACK("dcim.rack"),
}

data class PhotoTarget(val type: PhotoObject, val id: Long)

/** [width] and [height] come from NetBox's `image_width`/`image_height`; null when not sent. */
data class PhotoAttachment(
    val id: Long,
    val name: String,
    val imageUrl: String,
    val width: Int? = null,
    val height: Int? = null,
)

enum class PhotoUpload {
    SENT, NO_PERMISSION, TOO_LARGE, RETRYABLE, FAILED, BUSY,

    /** The whole photo was sent but no answer came, and NetBox may have stored it: check before resending. */
    MAYBE_SENT,

    /** The previous attempt could not be checked, so this retry did not issue a POST. */
    CONFIRMATION_UNAVAILABLE,
}

const val MAX_PHOTO_UPLOAD_BYTES = 5 * 1024 * 1024
