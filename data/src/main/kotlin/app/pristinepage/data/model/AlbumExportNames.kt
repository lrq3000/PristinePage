package app.pristinepage.data.model

import java.util.Locale

/** Names are derived from frozen review metadata, never from the current album or a private path. */
class AlbumExportNames(scope: AlbumExportScope) {
    private val stem = basename(scope.title)
    private val positions = scope.positions
    val jpegs: List<String> = positions.map { "${stem}_$it.jpg" }
    val pngs: List<String> = positions.map { "${stem}_$it.png" }
    val pdf = "$stem.pdf"
    val zip = "$stem.zip"

    /**
     * A single PNG is one direct `.png` image. A multi-page PNG export is an
     * ordered image set, so it uses the same `.zip` container convention as the
     * JPEG image ZIP; the members remain `.png` and are never re-encoded as
     * JPEG. The returned name states the container; the artifact MIME states
     * `image/png` for one page or `application/zip` for an image set, and the
     * export dialog states that the ZIP members are PNG.
     */
    fun file(format: ExportFormat): String = when (format) {
        ExportFormat.JPEG -> jpegs.single()
        ExportFormat.IMAGE_ZIP -> zip
        ExportFormat.PDF -> pdf
        ExportFormat.PNG -> if (positions.size == 1) pngs.single() else zip
    }

    private companion object {
        val reservedDevice = Regex("CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³]")

        fun basename(title: String): String {
            val clean = title.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }
                .joinToString("").trim { it == '.' || it.isWhitespace() }.ifBlank { "pristinepage" }
            // Reserve nine bytes for "_100.jpg" and a possible device-name prefix; never cut a Unicode code point.
            var end = 0
            var bytes = 0
            while (end < clean.length) {
                val point = clean.codePointAt(end)
                val length = when { point < 0x80 -> 1; point < 0x800 -> 2; point < 0x10000 -> 3; else -> 4 }
                if (bytes + length > 246) break
                bytes += length
                end += Character.charCount(point)
            }
            val truncated = clean.substring(0, end).trimEnd { it == '.' || it.isWhitespace() }
            val stem = truncated.substringBefore('.').trimEnd().uppercase(Locale.ROOT)
            return if (reservedDevice.matches(stem)) "_$truncated" else truncated
        }
    }
}
