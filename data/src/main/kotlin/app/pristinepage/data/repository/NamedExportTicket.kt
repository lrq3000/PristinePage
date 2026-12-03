package app.pristinepage.data.repository

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId

/** Opaque transport hint. Room must authenticate the issuing activation and exact canonical job again on every use. */
data class NamedExportTicket(val activation: LibraryActivation, val jobId: JobId)

internal const val NAMED_EXPORT_ATTEMPTS = 3L

// For ALBUM_ARTIFACT only, checkpoint holds this immutable dispatch binding, never an encoder or PDF checkpoint.
internal fun namedExportScope(activation: LibraryActivation): ByteArray =
    "named-album-scope-v1/${activation.libraryId}/${activation.number}".encodeToByteArray()
