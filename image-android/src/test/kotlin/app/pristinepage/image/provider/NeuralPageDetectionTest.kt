package app.pristinepage.image.provider

import app.pristinepage.image.decode.ImageAllocationBudget
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The detection asset follows the same repair and budget contract as the curved provider, without opening a native session. */
class NeuralPageDetectionTest {
    @get:Rule val fixture = TemporaryFolder()
    private val bytes = "hello".encodeToByteArray()
    private val spec = ModelAssetSpec(
        "docquad", 1, 5,
        "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
        peakInferenceBytes = 8_000_000,
    )
    private val manifest = ProviderRegistry.docQuad.copy(asset = spec)

    @Test
    fun corruptedDetectionAssetIsRepairedAndAValidOneIsReacquired() {
        val root = fixture.newFolder("models").toPath()
        val asset = asset(root)
        Files.write(asset, "wrong".encodeToByteArray())
        val service = detection(root)
        assertEquals(NeuralPageDetection.Availability.INVALID_MODEL, service.availability())
        service.importModel({}) { ByteArrayInputStream(bytes) }
        assertEquals(NeuralPageDetection.Availability.READY, service.availability())
        Files.write(asset, "WRONG".encodeToByteArray())
        assertEquals(NeuralPageDetection.Availability.INVALID_MODEL, service.availability())
        service.importModel({}) { ByteArrayInputStream(bytes) }
        assertEquals(NeuralPageDetection.Availability.READY, service.availability())
        assertEquals(bytes.size.toLong(), Files.size(asset))
    }

    @Test
    fun aSelectableDetectorWithoutEnoughLedgerCapacityReportsInsufficientMemory() {
        val root = fixture.newFolder("models").toPath()
        Files.write(asset(root), bytes)
        assertEquals(NeuralPageDetection.Availability.INSUFFICIENT_MEMORY, detection(root, capacity = 1L).availability())
    }

    @Test
    fun aThrowingCpuProbeIsReportedAsUnavailableRatherThanEscapingTheEditor() {
        val root = fixture.newFolder("models").toPath()
        Files.write(asset(root), bytes)
        val service = detection(root, cpuAvailable = { throw IllegalStateException("runtime probe failed") })
        assertEquals(NeuralPageDetection.Availability.UNAVAILABLE, service.availability())
    }

    private fun detection(root: Path, capacity: Long = 96L * 1024 * 1024, cpuAvailable: () -> Boolean = { true }) = NeuralPageDetection(
        modelsDirectory = { root },
        budget = ImageAllocationBudget(capacity),
        supportedBuild = { true },
        cpuAvailable = cpuAvailable,
        detectionManifest = manifest,
    )

    private fun asset(root: Path): Path = root.resolve("docquad-v1-${spec.sha256}.asset")
}
