package app.pristinepage.data.repository

import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.RepositoryFailure

/** Opaque transport hint. Room must authenticate the issuing activation and exact canonical job again on every use. */
data class NamedExportTicket(val activation: LibraryActivation, val jobId: JobId)

internal const val NAMED_EXPORT_ATTEMPTS = 3L

/** Transport can omit a positively blocked slot. An unavailable observation leaves admission to the exact worker. */
internal suspend fun NamedExportTicket.shouldOfferNamedWake(
    status: suspend (NamedExportTicket) -> NamedExportDisposition,
): Boolean = try {
    status(this) != NamedExportDisposition.OWNER_SLOT_BLOCKED
} catch (_: RepositoryFailure) {
    true
}

// For ALBUM_ARTIFACT only, checkpoint holds this immutable dispatch binding, never an encoder or PDF checkpoint.
internal fun namedExportScope(activation: LibraryActivation): ByteArray =
    "named-album-scope-v1/${activation.libraryId}/${activation.number}".encodeToByteArray()
