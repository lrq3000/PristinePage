package app.pristinepage.image.provider

import java.io.ByteArrayInputStream
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundledModelProvisionerTest {
    @get:Rule val fixture = TemporaryFolder()

    private val bytes = "publication-model".encodeToByteArray()
    private val spec = ModelAssetSpec(
        "publication-demo", 1, bytes.size.toLong(),
        "79e4469769106609078c5157fa2682305f179b587c412ccbb4bc8cce6f65b801",
        peakInferenceBytes = null,
    )
    private val entry = BundledModelProvisioner.Entry("demo.onnx", spec)

    @Test
    fun absentAssetLeavesTheStoreAbsentInsteadOfInventingBytes() {
        val store = ModelAssetStore(fixture.root.toPath().resolve("models"))
        BundledModelProvisioner.provision(store, listOf(entry), open = { null })
        assertEquals(ModelAssetStatus.ABSENT, store.status(spec))
        assertFalse(Files.exists(fixture.root.toPath().resolve("models")))
    }

    @Test
    fun presentAssetIsInstalledOnceAndReusedWithoutAnotherRead() {
        val root = fixture.root.toPath().resolve("models")
        val store = ModelAssetStore(root)
        BundledModelProvisioner.provision(store, listOf(entry), open = { ByteArrayInputStream(bytes) })
        assertEquals(ModelAssetStatus.VERIFIED, store.status(spec))
        store.acquire(spec).use { assertArrayEquals(bytes, Files.readAllBytes(it.path)) }

        BundledModelProvisioner.provision(store, listOf(entry), open = { error("verified bytes must not be reopened") })
    }

    @Test
    fun corruptBundledBytesAreRejectedAndNeverPublished() {
        val root = fixture.root.toPath().resolve("models")
        val store = ModelAssetStore(root)
        val wrong = bytes.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(ModelAssetException::class.java) {
            BundledModelProvisioner.provision(store, listOf(entry), open = { ByteArrayInputStream(wrong) })
        }
        assertEquals(ModelAssetStatus.ABSENT, store.status(spec))
        assertEquals(0L, Files.list(root).use { it.count() })
    }

    @Test
    fun damagedExistingFileIsRepairedOnlyFromTheBundledAsset() {
        val root = fixture.root.toPath().resolve("models")
        val store = ModelAssetStore(root)
        store.install(spec) { ByteArrayInputStream(bytes) }
        val target = Files.list(root).use { it.findFirst().orElseThrow() }
        Files.write(target, byteArrayOf(1, 2, 3))

        BundledModelProvisioner.provision(store, listOf(entry), open = { ByteArrayInputStream(bytes) })
        assertEquals(ModelAssetStatus.VERIFIED, store.status(spec))
        store.acquire(spec).use { assertArrayEquals(bytes, Files.readAllBytes(it.path)) }
    }
}
