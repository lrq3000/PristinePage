package app.pristinepage.testing;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Test APK only. A real ACTION_SEND recipient selected through the system
 * chooser. It reads the app's FileProvider URI and broadcasts the exact bytes
 * and digest to the instrumentation process; it never writes outside its cache.
 */
public final class ExportShareRecipientActivity extends Activity {
    public static final String ACTION = "app.pristinepage.debug.SHARE_RECEIVED";
    public static final String TARGET = "app.pristinepage.debug";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent received = new Intent(ACTION).setPackage(TARGET);
        try {
            Uri uri = uri();
            if (uri == null) throw new IllegalArgumentException("No shared document URI");
            byte[] bytes;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IllegalArgumentException("Shared document is unreadable");
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                bytes = output.toByteArray();
            }
            String name = displayName(uri);
            received.putExtra("uri", uri.toString()).putExtra("name", name)
                .putExtra("bytes", bytes).putExtra("sha256", sha256(bytes));
            sendBroadcast(received);
            setResult(RESULT_OK);
        } catch (Exception failure) {
            received.putExtra("error", failure.getClass().getSimpleName() + ": " + failure.getMessage());
            sendBroadcast(received);
            setResult(RESULT_CANCELED);
        } finally {
            finish();
        }
    }

    private Uri uri() {
        ClipData clip = getIntent().getClipData();
        if (clip != null && clip.getItemCount() > 0) return clip.getItemAt(0).getUri();
        return getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
    }

    private String displayName(Uri uri) {
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        }
        String path = uri.getLastPathSegment();
        return path == null ? "shared" : path;
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder();
        for (byte value : digest) result.append(String.format(Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
