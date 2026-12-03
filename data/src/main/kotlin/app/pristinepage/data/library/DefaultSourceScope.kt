package app.pristinepage.data.library

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Source copy, recovery and derived execution queues are subordinate to the Default source scope. */
internal object DefaultSourceSubordinateLane : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<DefaultSourceSubordinateLane>
}

internal class DefaultSourceScopeBusy : IOException("The Default source store is busy")

/** One cooperative reader/cutover lock per physical Default store. Like FileOperationOwners, never open a second marker channel while this process holds the native lock. */
internal class DefaultSourceScope(
    private val store: Any,
    private val observeStore: () -> Any,
    private val openMarker: (shared: Boolean) -> Marker,
) {
    internal class Marker(val channel: FileChannel, val identity: Any, val requireCurrent: () -> Unit)

    internal class Lease internal constructor(private val verify: () -> Unit) :
        AbstractCoroutineContextElement(Key) {
        @Volatile private var active = true
        internal fun expire() { active = false }
        fun requireCurrent() {
            if (!active) throw IOException("The Default source loan has ended")
            verify()
        }
        companion object Key : CoroutineContext.Key<Lease>
    }

    private class Held(val marker: Marker, val lock: FileLock, val shared: Boolean, var readers: Int = 1)

    private class Pool {
        val monitor = Any()
        var knownMarker: Any? = null
        var held: Held? = null
        var closeFailed = false
    }

    private val pool = synchronized(pools) { pools.getOrPut(store, ::Pool) }

    suspend fun <T> read(held: Lease? = null, block: suspend (Lease) -> T): T {
        if (held == null) return acquire(shared = true, block)
        val context = currentCoroutineContext()
        context.ensureActive()
        if (context[Lease] !== held || context[Store]?.identity != store) order()
        withContext(Dispatchers.IO) { requireStore(); held.requireCurrent() }
        return coroutineScope { block(held) }
    }

    suspend fun <T> exclusive(block: suspend (Lease) -> T): T = acquire(shared = false, block)

    private suspend fun <T> acquire(shared: Boolean, block: suspend (Lease) -> T): T {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (context[Lease] != null || context[DefaultSourceSubordinateLane.Key] != null) order()
        // Keep ownership and cleanup on the acquisition side of the cancellable dispatcher handoff.
        return withContext(Dispatchers.IO) {
            ensureActive()
            val handle = enter(shared)
            val lease = Lease { requireStore(); verify(handle) }
            try {
                withContext(context.minusKey(Job) + lease + Store(store)) { ensureActive(); block(lease) }
            } finally {
                lease.expire()
                leave(handle)
            }
        }
    }

    private fun enter(shared: Boolean): Held = synchronized(pool.monitor) {
        if (pool.closeFailed) throw IOException("The previous Default source lock could not be closed")
        requireStore()
        val current = pool.held
        if (current != null) {
            if (!shared || !current.shared) busy()
            verify(current)
            current.readers++
            return@synchronized current
        }
        val marker = openMarker(shared)
        try {
            marker.requireCurrent()
            if (pool.knownMarker?.let { it != marker.identity } == true) {
                throw IOException("The Default source marker changed")
            }
            val lock = marker.channel.tryLock(0, 1, shared) ?: busy()
            if (lock.isShared != shared) throw IOException("The Default source lock mode is unavailable")
            val held = Held(marker, lock, shared)
            verify(held)
            pool.knownMarker = marker.identity
            pool.held = held
            held
        } catch (failure: Throwable) {
            try { close(marker.channel) } catch (closeFailure: IOException) { failure.addSuppressed(closeFailure) }
            if (failure is OverlappingFileLockException) busy()
            throw failure
        }
    }

    private fun leave(handle: Held) = synchronized(pool.monitor) {
        check(pool.held === handle)
        if (--handle.readers == 0) {
            // Closing the only channel releases the native lock even if cancellation occurred in the consumer.
            try { close(handle.marker.channel) } finally { pool.held = null }
        }
    }

    private fun close(channel: FileChannel) {
        try {
            channel.close()
        } catch (failure: IOException) {
            // Until this process exits the native state is uncertain; a second open cannot be used to recover it.
            pool.closeFailed = true
            throw failure
        }
    }

    private fun requireStore() {
        if (observeStore() != store) throw IOException("The physical Default store changed")
    }

    private fun verify(held: Held) {
        if (!held.lock.isValid) throw IOException("The Default source lock is unavailable")
        held.marker.requireCurrent()
    }

    private class Store(val identity: Any) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Store>
    }

    private companion object {
        val pools = HashMap<Any, Pool>()
        fun busy(): Nothing = throw DefaultSourceScopeBusy()
        fun order(): Nothing = throw IOException("The Default source scope must precede subordinate queues; nested reads require the existing loan")
    }
}
