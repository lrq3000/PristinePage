package app.pristinepage.testing;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;

/**
 * Test APK only. The app cannot call a MANAGE_DOCUMENTS-protected provider's
 * control method, so this exported bound service runs in the same UID as the
 * test provider, seeds its cache, grants the selected document URI to the app
 * across UIDs, and replies through a Messenger. It removes no app data and is
 * absent from the production source set.
 */
public final class ExportDestinationControlService extends Service {
    static final int CONTROL = 1;
    private static final String AUTHORITY = "com.pristinepage.export.fixture.documents";
    private final Messenger messenger = new Messenger(new Handler(Looper.getMainLooper(), this::handle));

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    private boolean handle(Message message) {
        if (message.what != CONTROL || message.replyTo == null) return false;
        Bundle result = control(message.getData());
        Message reply = Message.obtain(null, CONTROL);
        reply.setData(result);
        try {
            message.replyTo.send(reply);
        } catch (RemoteException ignored) {
            // The test process can disappear while a control reply is in flight.
        }
        return true;
    }

    private Bundle control(Bundle request) {
        Bundle result = new Bundle();
        result.putString("requestId", request == null ? null : request.getString("requestId"));
        try {
            if (request == null) throw new IOException("Missing control request");
            String appPackage = request.getString("appPackage");
            File directory = new File(getCacheDir(), "export-destinations");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Export directory unavailable");
            String action = request.getString("action");
            if ("seed".equals(action)) {
                String name = request.getString("name");
                if (!safe(name)) throw new IOException("Invalid export name");
                File file = new File(directory, name);
                if (file.exists() && !file.delete()) throw new IOException("Existing target could not be replaced");
                if (request.containsKey("text")) {
                    byte[] bytes = request.getString("text").getBytes(StandardCharsets.UTF_8);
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
        return result;
    }

    private static boolean safe(String name) {
        return name != null && !name.isEmpty() && !name.startsWith(".") && name.indexOf('/') < 0 &&
            name.indexOf('\\') < 0 && name.indexOf(':') < 0 && name.length() <= 200;
    }
}
