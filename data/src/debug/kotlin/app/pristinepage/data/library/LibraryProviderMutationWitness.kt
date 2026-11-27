package app.pristinepage.data.library

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReference

/** Debug-only process-local evidence. Teardown cannot remove a different recorder. No URI, bytes or file identity are retained. */
class LibraryProviderMutationWitness private constructor() : AutoCloseable {
    private val calls = AtomicIntegerArray(3)
    private val readAttempts = AtomicInteger()

    /** Counts of create, move, and writable open, including calls that throw. */
    fun counts(): List<Int> = List(calls.length(), calls::get)
    fun readAttemptCount(): Int = readAttempts.get()

    override fun close() {
        active.compareAndSet(this, null)
    }

    companion object {
        private val active = AtomicReference<LibraryProviderMutationWitness?>()

        fun start(): LibraryProviderMutationWitness = LibraryProviderMutationWitness().also {
            check(active.compareAndSet(null, it)) { "A library provider mutation witness is already active" }
        }

        internal fun create() { active.get()?.calls?.incrementAndGet(0) }
        internal fun move() { active.get()?.calls?.incrementAndGet(1) }
        internal fun writeOpen() { active.get()?.calls?.incrementAndGet(2) }
        internal fun readAttempt() { active.get()?.readAttempts?.incrementAndGet() }
    }
}

internal object LibraryProviderMutationObservation {
    fun create() = LibraryProviderMutationWitness.create()
    fun move() = LibraryProviderMutationWitness.move()
    fun writeOpen() = LibraryProviderMutationWitness.writeOpen()
    fun readAttempt() = LibraryProviderMutationWitness.readAttempt()
}
