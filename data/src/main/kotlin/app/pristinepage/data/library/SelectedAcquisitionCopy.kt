package app.pristinepage.data.library

import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.PageId
import java.io.InputStream

/** The copy borrows only the exact private originals; nothing here grants permission to access Files. */
internal class SelectedAcquisitionCopy(
    val proof: LocalLibraryRecipeEditJournal.AcquisitionProof,
    val originals: Map<ObjectId, () -> InputStream>,
) {
    init {
        require(proof.missingOriginals.toSet() == originals.keys)
    }
}

class SelectedAtelierPublishedPages internal constructor(val document: DocumentId, pages: List<PageId>) {
    val pages: List<PageId> = java.util.Collections.unmodifiableList(pages.toList())
}
