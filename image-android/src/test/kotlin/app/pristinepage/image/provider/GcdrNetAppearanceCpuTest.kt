package app.pristinepage.image.provider

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GcdrNetAppearanceCpuTest {
    @Test
    fun cancelledAvailabilityCheckIsNotCachedAsUnavailable() {
        val root = Files.createTempDirectory("gcdrnet-availability-")
        try {
            GcdrNetAppearanceCpu(root, supportedDevice = { true }).use { runtime ->
                var calls = 0
                assertThrows(CancellationException::class.java) {
                    runtime.availability {
                        calls++
                        if (calls == 2) throw CancellationException("cancelled during status")
                    }
                }
                assertEquals(ProviderAppearanceRuntime.Availability.NEEDS_MODEL, runtime.availability())
            }
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun anUnsupportedDeviceIsNotReportedAsAMissingOrBrokenModel() {
        val root = Files.createTempDirectory("gcdrnet-device-")
        try {
            GcdrNetAppearanceCpu(root, supportedDevice = { false }).use { runtime ->
                assertEquals(ProviderAppearanceRuntime.Availability.UNSUPPORTED, runtime.availability())
                assertEquals(ProviderAppearanceRuntime.Availability.UNSUPPORTED, runtime.availability())
            }
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
