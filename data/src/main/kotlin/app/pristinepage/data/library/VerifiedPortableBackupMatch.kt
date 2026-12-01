package app.pristinepage.data.library

import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import java.io.IOException
import java.io.InputStream

/** Both inputs are already admitted portable snapshots. An ordinary backup has a new library ID but keeps these saved rows. */
internal fun matchesVerifiedPortableBackup(
    active: RoomLibrarySavedCatalog.Snapshot, incoming: RoomLibrarySavedCatalog.Snapshot, maximumOriginalBytes: Long,
    openActive: (ObjectId) -> InputStream?, openIncoming: (ObjectId) -> InputStream?, checkpoint: () -> Unit,
): Boolean {
    if (active.originals.toSet() != incoming.originals.toSet() || active.sources.toSet() != incoming.sources.toSet() ||
        active.days.toSet() != incoming.days.toSet() || libraryAlbumDifference(active.albums, incoming.albums, checkpoint) != null
    ) return false
    val originals = LibraryBackupRead.admitOriginals(active.originals.map { ObjectId(it.byteSha256, it.byteCount) },
        maximumOriginalBytes, checkpoint)
    for (id in originals) {
        checkpoint()
        val local = openActive(id) ?: throw IOException("An active library original is unavailable")
        local.use {
            val backup = openIncoming(id) ?: throw IOException("A backup original is unavailable")
            backup.use { compareExactLibraryObjects(local, it, id, checkpoint) }
        }
    }
    return true
}
