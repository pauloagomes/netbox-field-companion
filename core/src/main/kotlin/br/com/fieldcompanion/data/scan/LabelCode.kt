package br.com.fieldcompanion.data.scan

/**
 * What a scanned barcode or QR code means to the Find screen (RFC §4.5). The code is only turned
 * into search text: it is never saved, and nothing but the resulting search leaves the phone.
 */
sealed interface LabelCode {
    /** Search NetBox (or the downloaded sites) for this asset tag, serial or device name. */
    data class Search(val query: String) : LabelCode

    /** Nothing readable in the code. */
    data object Empty : LabelCode

    /** A web link (e.g. a URL QR code). Not an asset tag, so it is not searched. */
    data object Link : LabelCode

    /** Longer than any NetBox name, asset tag or serial ([MAX_LENGTH]). */
    data object TooLong : LabelCode

    companion object {
        /** NetBox device `name` allows 64 characters; `asset_tag` and `serial` 50. */
        const val MAX_LENGTH = 64

        private val symbologyId = Regex("""^\][A-Za-z][0-9A-Za-z]""") // GS1 / AIM prefix such as ]C1, ]Q3, ]d2
        private val control = Regex("""[\p{Cc}\p{Cf}]+""")           // FNC1 (GS), CR/LF, zero-width marks
        private val spaces = Regex("""\s+""")
        private val scheme = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")

        fun interpret(raw: String?): LabelCode {
            if (raw == null) return Empty
            val text = raw.trim().replaceFirst(symbologyId, "")
                .replace(control, " ")
                .replace(spaces, " ")
                .trim()
            return when {
                text.isEmpty() -> Empty
                scheme.containsMatchIn(text) || text.startsWith("www.", ignoreCase = true) -> Link
                text.length > MAX_LENGTH -> TooLong
                else -> Search(text)
            }
        }
    }
}
