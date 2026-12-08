package app.pristinepage.image.provider

import android.os.Build
import android.os.Process

/**
 * The single capability predicate shared by every neural provider.
 *
 * ONNX Runtime Android 1.32.0 ships arm64-v8a native libraries here, and the
 * product baseline is API 26+ on a 64-bit process. A model asset alone is not
 * permission to open a native session: an x86-only or 32-bit guest must receive
 * an honest UNSUPPORTED state rather than a crash or a silent hide.
 */
internal object NeuralDeviceCapability {
    val supported: Boolean
        get() = Build.VERSION.SDK_INT >= 26 &&
            Process.is64Bit() &&
            "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
}
