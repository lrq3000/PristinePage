package app.pristinepage.data.library

import android.net.Uri
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReference

/** Debug-only process-local evidence. Teardown cannot remove a different recorder. No URI, bytes or file identity are retained. */
class LibraryProviderMutationWitness private constructor(private val beforeQuery: () -> Unit) : AutoCloseable {
    private val calls = AtomicIntegerArray(3)
    private val reads = AtomicIntegerArray(3)

    data class ReadCounts(val queries: Int, val fileOpens: Int, val assetOpens: Int)

    /** Counts of create, move, and writable open, including calls that throw. */
    fun counts(): List<Int> = List(calls.length(), calls::get)
    fun readCounts() = ReadCounts(reads.get(0), reads.get(1), reads.get(2))
    fun readAttemptCount(): Int = readCounts().let { it.queries + it.fileOpens + it.assetOpens }

    override fun close() {
        active.compareAndSet(this, null)
    }

    companion object {
        private val active = AtomicReference<LibraryProviderMutationWitness?>()

        fun start(): LibraryProviderMutationWitness = start {}

        fun start(beforeQuery: () -> Unit): LibraryProviderMutationWitness = LibraryProviderMutationWitness(beforeQuery).also {
            check(active.compareAndSet(null, it)) { "A library provider mutation witness is already active" }
        }

        internal fun create() { active.get()?.calls?.incrementAndGet(0) }
        internal fun move() { active.get()?.calls?.incrementAndGet(1) }
        internal fun writeOpen() { active.get()?.calls?.incrementAndGet(2) }
        internal fun query() {
            active.get()?.let {
                it.reads.incrementAndGet(0)
                it.beforeQuery()
            }
        }
        internal fun readOpen() { active.get()?.reads?.incrementAndGet(1) }
        internal fun assetOpen() { active.get()?.reads?.incrementAndGet(2) }
    }
}

internal object LibraryProviderMutationObservation {
    fun available(tree: Uri, measured: Long): Long = LibraryBackupCapacityWitness.observe(tree, measured)
    fun create() = LibraryProviderMutationWitness.create()
    fun move() = LibraryProviderMutationWitness.move()
    fun writeOpen() = LibraryProviderMutationWitness.writeOpen()
    fun query() = LibraryProviderMutationWitness.query()
    fun readOpen() = LibraryProviderMutationWitness.readOpen()
    fun assetOpen() = LibraryProviderMutationWitness.assetOpen()
}
