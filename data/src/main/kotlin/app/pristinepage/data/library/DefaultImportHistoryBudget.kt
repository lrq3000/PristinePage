package app.pristinepage.data.library

import java.io.IOException

/** The writer must not create an attempt whose own retained evidence will exceed the reader's bounds. */
internal class DefaultImportHistoryBudget(private val retainedAttempts: Int) {
    private var remainingBytes = MAX_READ_BYTES

    init { require(retainedAttempts in 0..MAX_ATTEMPTS) }

    fun chargeRetainedEvidence(bytes: Long) {
        require(bytes > 0)
        if (bytes > remainingBytes) throw IOException("Retained library import evidence exceeds the verification budget")
        remainingBytes -= bytes
    }

    fun requireNextSlot() {
        if (retainedAttempts == MAX_ATTEMPTS) throw IOException("The retained library import history is full")
    }

    /** The catalog is already closed. Reserve the maximum intent size without opening the source again just to size the record. */
    fun requireCandidate(catalogBytes: Long) {
        require(catalogBytes > 0)
        if (catalogBytes > remainingBytes - DefaultLibraryImportIntent.MAX_BYTES) {
            throw IOException("There is not enough verification capacity for this library import")
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 128
        private const val MAX_READ_BYTES = 128L * 1024 * 1024
    }
}
