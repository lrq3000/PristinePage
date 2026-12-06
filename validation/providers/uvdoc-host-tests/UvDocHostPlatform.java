package app.pristinepage.data;

import app.pristinepage.core.image.RgbImage;
import app.pristinepage.data.model.JpegSettings;
import app.pristinepage.data.repository.ScopedCommittedOriginals;
import app.pristinepage.image.decode.ImageAllocationBudget;
import app.pristinepage.image.export.AlbumArtifactEncoder;
import app.pristinepage.image.export.AlbumJpegCodec;
import app.pristinepage.image.provider.NeuralPageDetection;
import java.io.File;
import java.io.OutputStream;
import java.nio.file.Path;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/** JVM bridge to the image module's internal constructors. The admission-only encoder must never render or call a platform codec. */
final class UvDocHostPlatform {
    static AlbumArtifactEncoder admissionEncoder(File scratch, ScopedCommittedOriginals originals, ImageAllocationBudget budget) {
        AlbumJpegCodec codec = new AlbumJpegCodec() {
            public boolean getReadbackSupported() { return true; }
            public void write(RgbImage image, OutputStream out, JpegSettings settings, Function0<Unit> checkpoint) {
                throw new AssertionError("Admission encoded pixels");
            }
            public void verify(File file, RgbImage image, JpegSettings settings, Function0<Unit> checkpoint) {
                throw new AssertionError("Admission produced an artifact");
            }
        };
        return new AlbumArtifactEncoder(scratch, originals, (request, continuation) -> {
            throw new AssertionError("Admission rendered pixels");
        }, budget, null, codec, checkpoint -> true);
    }

    static NeuralPageDetection service(Path models, ImageAllocationBudget budget) {
        return new NeuralPageDetection(() -> models, budget, () -> true, () -> true);
    }
}
