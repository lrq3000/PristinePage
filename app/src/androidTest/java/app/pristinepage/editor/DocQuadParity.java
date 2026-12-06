package app.pristinepage.editor;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import app.pristinepage.core.geometry.DocQuadGeometry;
import app.pristinepage.core.image.RgbImage;
import app.pristinepage.image.provider.DocQuadCpuRuntime;
import app.pristinepage.image.provider.DocQuadHeads;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import kotlin.Unit;
import static org.junit.Assert.*;

/** Test-only observation of the detached production heads. Do not expose a debug export API in the application just to obtain numerical parity evidence. */
final class DocQuadParity {
    static void compare(File root, File verifiedModel, String name) throws Exception {
        Bitmap bitmap = BitmapFactory.decodeFile(new File(root, name + ".png").getPath());
        assertNotNull(bitmap);
        assertEquals(256, bitmap.getWidth());
        assertEquals(256, bitmap.getHeight());
        byte[] rgb = new byte[3 * 256 * 256];
        int[] row = new int[256];
        int index = 0;
        try {
            for (int y = 0; y < 256; y++) {
                bitmap.getPixels(row, 0, 256, 0, y, 256, 1);
                for (int color : row) {
                    rgb[index++] = (byte)(color >> 16);
                    rgb[index++] = (byte)(color >> 8);
                    rgb[index++] = (byte)color;
                }
            }
        } finally { bitmap.recycle(); }
        ByteBuffer reference = ByteBuffer.wrap(Files.readAllBytes(new File(root, name + ".heads.f32le").toPath())).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(81920, reference.remaining());
        try (RgbImage raster = new RgbImage(256, 256, 768, rgb)) {
            float[] input = DocQuadGeometry.INSTANCE.preprocess(raster, () -> Unit.INSTANCE);
            long start = System.nanoTime();
            DocQuadHeads heads = DocQuadCpuRuntime.INSTANCE.getInference().run(verifiedModel.toPath(), input, () -> Unit.INSTANCE);
            long elapsed = (System.nanoTime() - start) / 1000000;
            for (String plane : new String[]{"mask", "corners"}) {
                Field field = DocQuadHeads.class.getDeclaredField(plane);
                field.setAccessible(true);
                float[] actual = (float[]) field.get(heads);
                double max = 0, sum = 0;
                for (float v : actual) {
                    double error = Math.abs(v - reference.getFloat());
                    max = Math.max(max, error);
                    sum += error;
                }
                Log.i("DocQuadWitness", name + "/" + plane + " maxAbs=" + max + " meanAbs=" + sum / actual.length + " loadAndRunMs=" + elapsed);
                assertTrue(name + "/" + plane + ": " + max, max <= 0.001);
            }
            assertFalse(reference.hasRemaining());
        }
    }
}
