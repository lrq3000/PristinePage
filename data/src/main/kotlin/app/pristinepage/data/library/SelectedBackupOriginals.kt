package app.pristinepage.data.library

import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import java.io.IOException
import java.io.InputStream

/** One verified selected locator per object. Unlike Default's private blob paths, equivalent catalog references open the same physical provider object. */
internal class SelectedBackupOriginals private constructor(private val objects: List<ObjectId>) {
    fun <T> withReadLoan(requireCurrent: () -> Unit, open: (ObjectId) -> InputStream, consume: (List<Requirement>) -> T): T {
        requireCurrent()
        return ReadLoan(requireCurrent, open).use { loan ->
            val requirements = objects.map { id ->
                val budget = ReadBudget()
                Requirement(id) { loan.open(id, budget) }
            }
            consume(requirements)
        }.also { requireCurrent() }
    }

    // A fresh transfer authenticates, copies, then compares each exact source with its closed destination.
    private class ReadBudget(var remaining: Int = 3)

    private class ReadLoan(private val requireCurrent: () -> Unit, private val opener: (ObjectId) -> InputStream) : AutoCloseable {
        private val owner = Thread.currentThread()
        private var active = true
        private var held: Borrowed? = null

        fun open(id: ObjectId, budget: ReadBudget): InputStream {
            requireOwner()
            if (!active || held != null || budget.remaining == 0) unavailable()
            requireCurrent()
            budget.remaining--
            val input = opener(id)
            try {
                requireCurrent()
                return Borrowed(input).also { held = it }
            } catch (failure: Throwable) {
                try { input.close() } catch (closeFailure: Exception) { failure.addSuppressed(closeFailure) }
                throw failure
            }
        }

        override fun close() {
            requireOwner()
            active = false
            held?.close()
        }

        private fun requireOwner() {
            if (Thread.currentThread() !== owner) unavailable()
        }

        private inner class Borrowed(private var input: InputStream?) : InputStream() {
            private fun current(): InputStream {
                requireOwner()
                if (!active || held !== this) unavailable()
                return input ?: unavailable()
            }

            override fun read(): Int = current().read()
            override fun read(bytes: ByteArray, offset: Int, count: Int): Int = current().read(bytes, offset, count)

            override fun close() {
                requireOwner()
                val closing = input ?: return
                input = null
                try { closing.close() }
                finally { held = null }
            }
        }

        private fun unavailable(): Nothing = throw IOException("The selected backup original is outside its read loan")
    }

    companion object {
        fun admit(objects: Collection<ObjectId>, maximumBytes: Long, checkpoint: () -> Unit): SelectedBackupOriginals =
            SelectedBackupOriginals(LibraryBackupRead.admitOriginals(objects, maximumBytes, checkpoint).toList())
    }
}
