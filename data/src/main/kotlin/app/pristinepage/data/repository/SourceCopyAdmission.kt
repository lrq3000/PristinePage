package app.pristinepage.data.repository

import app.pristinepage.data.library.DefaultSourceSubordinateLane
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One process-wide copy/hash admission shared by new ingestion and recovery, not two independent budgets. Decoder/native allocation remains the inspector/renderer's separate admission responsibility. */
internal object SourceCopyAdmission {
    val mutex = Mutex()
    suspend fun <T> withLock(copy: suspend () -> T): T =
        mutex.withLock { withContext(DefaultSourceSubordinateLane) { copy() } }
}
