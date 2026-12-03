package app.pristinepage.data.model

data class DocumentDeletionFootprint(
    val privateExports: Int,
    val frozenExports: Int,
    val activeShares: Int,
    val unresolvedWork: Int,
    val originalsRetained: Boolean,
    val replayMetadataRetained: Boolean,
    val blocked: Boolean,
)

data class DocumentDeletionReview internal constructor(
    val confirmationId: ConfirmationId,
    val documentId: DocumentId,
    val documentRevision: Long,
    val title: String,
    val pageCount: Int,
    val footprint: DocumentDeletionFootprint,
) {
    override fun toString(): String = "DocumentDeletionReview(pageCount=$pageCount, revision=$documentRevision, footprint=$footprint)"
}

/** Historical acknowledgement of that exact deletion; retained work may have progressed since it was committed. */
data class DocumentDeletionReceipt internal constructor(
    val documentRevision: Long,
    val footprint: DocumentDeletionFootprint,
)
