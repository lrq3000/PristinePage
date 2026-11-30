package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import android.system.Os
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Tests the real provider's second capacity gate without writing a fixture to fill the volume. */
object LibraryBackupCapacityWitness {
    /** Only the exact synthetic Files tree can return a lower value, after the real descriptor was checked. */
    class Refusal internal constructor(
        private val trees: Set<String>, private val measurement: Int, private val onRefusal: () -> Unit,
    ) : AutoCloseable {
        private val seen = AtomicInteger()
        fun measurements(): Int = seen.get()
        override fun close() { active.compareAndSet(this, null) }
        internal fun observe(tree: Uri, available: Long): Long {
            if (tree.toString() !in trees || seen.incrementAndGet() != measurement) return available
            onRefusal()
            return 0
        }
    }

    private val active = AtomicReference<Refusal?>()

    fun refuseSecondMeasurement(trees: Set<String>, onRefusal: () -> Unit): Refusal = refuse(trees, 2, onRefusal)

    fun refuseMeasurement(tree: Uri, measurement: Int): Refusal {
        require(measurement in 1..3)
        return refuse(setOf(tree.toString()), measurement) {}
    }

    private fun refuse(trees: Set<String>, measurement: Int, onRefusal: () -> Unit): Refusal {
        require(trees.isNotEmpty() && trees.all {
            Regex("content://com\\.android\\.externalstorage\\.documents/tree/(primary%3ADocuments%2F|home%3A)PristinePage-tree-[a-f0-9]{12}").matches(it)
        })
        return Refusal(trees.toSet(), measurement, onRefusal).also { check(active.compareAndSet(null, it)) }
    }

    internal fun observe(tree: Uri, available: Long): Long = active.get()?.observe(tree, available) ?: available

    suspend fun verifyRealProviderRefusal(context: Context, tree: Uri) {
        val destination = AndroidLibraryWritableFolder(context)
        destination.useTree(tree, AndroidLibraryWritableFolder.Access.LIVE_FILES_RESULT) { provider ->
            val required = provider.openDirectory(provider.root).use { anchor ->
                val volume = Os.fstatvfs(anchor.fileDescriptor)
                check(volume.f_frsize > 0 && volume.f_blocks > 0)
                val total = Math.multiplyExact(volume.f_frsize, volume.f_blocks)
                check(provider.capacity(provider.root, anchor) in 1..total)
                Math.addExact(total, 1L)
            }
            val before = provider.children(provider.root, 16).toSet()
            val publicationName = "PristinePage-backup-${UUID.randomUUID()}"
            check(before.none { it.name == publicationName })
            try {
                AndroidNewLibraryBackup.create(provider, publicationName, required, emptySet(),
                    LocalLibraryMoveAuthorization(context.filesDir.canonicalFile),
                    recordIntent = { error("Insufficient capacity reached the private intent boundary") }) { _, _ ->
                    error("Insufficient capacity reached provider publication")
                }
            } catch (_: BackupCapacityBeforePublication) {
                check(provider.children(provider.root, 16).toSet() == before)
                return@useTree
            }
            error("The provider accepted a requirement larger than the whole mounted volume")
        }
    }
}
