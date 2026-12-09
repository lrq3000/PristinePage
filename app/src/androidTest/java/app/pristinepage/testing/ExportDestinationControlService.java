package app.pristinepage.testing;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Test APK only. The app cannot call a MANAGE_DOCUMENTS-protected provider's
 * control method, so this exported service runs in the same UID as the test
 * provider, seeds its cache, grants the selected document URI to the app across
 * UIDs, and broadcasts the result. It removes no app data and is absent from
 * the production source set.
 */
public final class ExportDestinationControlService extends Service {
    public static final String ACTION_RESULT = "app.pristinepage.debug.EXPORT_CONTROL_RESULT";
    private static final String AUTHORITY = "com.pristinepage.export.fixture.documents";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        Bundle result = new Bundle();
        String requestId = intent.getStringExtra("requestId");
        String appPackage = intent.getStringExtra("appPackage");
        result.putString("requestId", requestId);
        try {
            File directory = new File(getCacheDir(), "export-destinations");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Export directory unavailable");
            String action = intent.getStringExtra("action");
            if ("seed".equals(action)) {
                String name = intent.getStringExtra("name");
                if (!safe(name)) throw new IOException("Invalid export name");
                File file = new File(directory, name);
                if (file.exists() && !file.delete()) throw new IOException("Existing target could not be replaced");
                if (intent.hasExtra("text")) {
                    byte[] bytes = intent.getStringExtra("text").getBytes(StandardCharsets.UTF_8);
                    try (FileOutputStream stream = new FileOutputStream(file)) {
                        stream.write(bytes);
                    }
                } else if (!file.createNewFile()) {
                    throw new IOException("Empty target could not be created");
                }
                Uri uri = DocumentsContract.buildDocumentUri(AUTHORITY, name);
                if (appPackage != null) {
                    grantUriPermission(appPackage, uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                }
                result.putString("uri", uri.toString());
            } else if ("list".equals(action)) {
                ArrayList<String> names = new ArrayList<>();
                File[] files = directory.listFiles();
                if (files != null) {
                    for (File file : files) if (file.isFile() && !file.getName().startsWith(".")) names.add(file.getName());
                }
                Collections.sort(names);
                result.putStringArrayList("names", names);
            } else if ("clear".equals(action)) {
                File[] files = directory.listFiles();
                if (files != null) for (File file : files) file.delete();
            } else if ("failNextWrite".equals(action)) {
                File marker = new File(directory, ".fail-next-write");
                if (!marker.createNewFile() && !marker.exists()) throw new IOException("Marker could not be created");
            } else {
                throw new IOException("Unknown export control action");
            }
            result.putBoolean("ok", true);
        } catch (Exception failure) {
            result.putBoolean("ok", false);
            result.putString("error", failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }
        if (appPackage != null) sendBroadcast(new Intent(ACTION_RESULT).setPackage(appPackage).putExtras(result));
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    private static boolean safe(String name) {
        return name != null && !name.isEmpty() && !name.startsWith(".") && name.indexOf('/') < 0 &&
            name.indexOf('\\') < 0 && name.indexOf(':') < 0 && name.length() <= 200;
    }
}
