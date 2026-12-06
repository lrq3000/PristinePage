package app.pristinepage.image.decode

import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Application-scoped accounting shared by decode, retained previews and later render work, not one independent allowance per operation. Estimates do not measure total PSS/native decoder peaks; callers must include all concurrently owned buffers. */
class ImageAllocationBudget internal constructor(val capacityBytes: Long, private val beforeTokenAllocation: (() -> Unit)?) {
    constructor(capacityBytes: Long) : this(capacityBytes, null)
    private val remaining = MutableStateFlow(capacityBytes)
    val availableBytes = remaining.asStateFlow()
    init { require(capacityBytes > 0) }
    val usedBytes: Long get() = capacityBytes - remaining.value

    @Synchronized fun reserve(bytes: Long): AutoCloseable {
        if (bytes <= 0) refuse(OperationErrorCode.INVALID_INPUT, "invalid_image_allocation")
        // Subtraction is safe because 0<=used<=capacity; addition-first could wrap even when both values are positive.
        if (bytes > remaining.value) throw Denied(this, bytes)
        beforeTokenAllocation?.invoke()
        // Allocate the complete release token before charging the ledger. A failed allocation otherwise has no owner to return the charge.
        val reservation = Reservation(this, bytes)
        remaining.value -= bytes
        return reservation
    }

    @Synchronized private fun release(bytes: Long) { check(bytes in 1..usedBytes); remaining.value += bytes }
    private class Reservation(private val owner: ImageAllocationBudget, private val bytes: Long) : AutoCloseable {
        private val closed = AtomicBoolean(false)
        override fun close() { if (closed.compareAndSet(false, true)) owner.release(bytes) }
    }

    /** Internal evidence of the actual refusing ledger and request. Never crosses the render-result or repository public boundary. */
    internal class Denied(val ledger: ImageAllocationBudget, val requestedBytes: Long) :
        RepositoryFailure(OperationError(OperationErrorCode.RESOURCE_LIMIT, false, "image_allocation_limit", null))

    companion object {
        private const val APPLICATION_CAP_BYTES = 192L * 1024 * 1024

        @JvmStatic fun forMemoryClass(memoryClassMiB: Int): ImageAllocationBudget {
            require(memoryClassMiB > 0)
            val halfClass = memoryClassMiB.toLong() * 1024 * 1024 / 2
            return ImageAllocationBudget(halfClass.coerceIn(32L * 1024 * 1024, APPLICATION_CAP_BYTES))
        }
        private fun refuse(code: OperationErrorCode, key: String): Nothing = throw RepositoryFailure(OperationError(code, false, key, null))
    }
}
