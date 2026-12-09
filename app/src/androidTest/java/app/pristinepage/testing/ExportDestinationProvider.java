package app.pristinepage.testing;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Test APK only. A create-capable local document provider used by the production
 * ACTION_CREATE_DOCUMENT/Save as path. It is not part of the app and never grants
 * without an explicit test seed call.
 */
public final class ExportDestinationProvider extends android.provider.DocumentsProvider {
    private static final String AUTHORITY = "com.pristinepage.export.fixture.documents";
    private static final String ROOT = "export-root";
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
    private boolean failNextWrite;

    @Override
    public boolean onCreate() {
        return directory().isDirectory() || directory().mkdirs();
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor rows = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        MatrixCursor.RowBuilder row = rows.newRow();
        for (String column : rows.getColumnNames()) {
            row.add(switch (column) {
                case Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID -> ROOT;
                case Root.COLUMN_TITLE -> "PristinePage Export QA";
                case Root.COLUMN_SUMMARY -> "Synthetic local export destination";
                case Root.COLUMN_FLAGS -> Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE;
                case Root.COLUMN_MIME_TYPES -> "application/pdf\napplication/zip\nimage/jpeg";
                default -> null;
            });
        }
        return rows;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor rows = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        append(rows, documentId);
        return rows;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        if (!ROOT.equals(parentDocumentId)) throw new FileNotFoundException("Unknown export directory");
        MatrixCursor rows = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        File[] files = directory().listFiles();
        if (files != null) {
            Arrays.sort(files, (left, right) -> left.getName().compareTo(right.getName()));
            for (File file : files) if (file.isFile()) append(rows, file.getName());
        }
        return rows;
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        return ROOT.equals(parentDocumentId) && safe(documentId) && destination(documentId).isFile();
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        if (!ROOT.equals(parentDocumentId) || !safe(displayName)) throw new FileNotFoundException("Invalid export target");
        File file = destination(displayName);
        try {
            if (!file.createNewFile()) throw new FileNotFoundException("Export target already exists");
            return DocumentsContract.buildDocumentUri(AUTHORITY, displayName).toString();
        } catch (java.io.IOException failure) {
            throw new FileNotFoundException("Export target could not be created: " + failure.getMessage());
        }
    }

    @Override
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) signal.throwIfCanceled();
        File file = destination(id);
        if (!safe(id) || !file.isFile()) throw new FileNotFoundException("Unknown export document");
        if ("r".equals(mode)) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        if (!"rw".equals(mode) && !"w".equals(mode)) throw new FileNotFoundException("Unsupported export mode");
        if (failNextWrite) {
            failNextWrite = false;
            throw new FileNotFoundException("Synthetic export write refusal");
        }
        // No truncation: the app must observe the existing size and refuse a non-empty target.
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle result = new Bundle();
        if ("seed".equals(method)) {
            String name = extras == null ? null : extras.getString("name");
            if (name == null || !safe(name)) return result;
            File file = destination(name);
            try {
                if (file.exists() && !file.delete()) throw new java.io.IOException("Existing target could not be replaced");
                if (extras.containsKey("bytes")) {
                    byte[] bytes = extras.getByteArray("bytes");
                    java.io.FileOutputStream stream = new java.io.FileOutputStream(file);
                    try { stream.write(bytes == null ? new byte[0] : bytes); } finally { stream.close(); }
                } else if (!file.createNewFile()) {
                    throw new java.io.IOException("Empty target could not be created");
                }
                String caller = extras.getString("appPackage");
                if (caller == null) caller = getCallingPackage();
                if (caller != null) {
                    getContext().grantUriPermission(caller,
                        DocumentsContract.buildDocumentUri(AUTHORITY, name),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION |
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                }
                result.putString("uri", DocumentsContract.buildDocumentUri(AUTHORITY, name).toString());
                result.putBoolean("ok", true);
            } catch (java.io.IOException failure) {
                result.putString("error", failure.getMessage());
            }
            return result;
        }
        if ("failNextWrite".equals(method)) {
            failNextWrite = true;
            result.putBoolean("ok", true);
            return result;
        }
        if ("list".equals(method)) {
            File[] files = directory().listFiles();
            ArrayList<String> names = new ArrayList<>();
            if (files != null) for (File file : files) if (file.isFile()) names.add(file.getName());
            java.util.Collections.sort(names);
            result.putStringArrayList("names", names);
            result.putBoolean("ok", true);
            return result;
        }
        if ("clear".equals(method)) {
            File[] files = directory().listFiles();
            if (files != null) for (File file : files) file.delete();
            result.putBoolean("ok", true);
            return result;
        }
        return result;
    }

    private File directory() {
        return new File(getContext().getCacheDir(), "export-destinations");
    }

    private File destination(String id) {
        return new File(directory(), id);
    }

    private static boolean safe(String id) {
        return id != null && !id.isEmpty() && !id.startsWith(".") && id.indexOf('/') < 0 &&
            id.indexOf('\\') < 0 && id.indexOf(':') < 0 && id.length() <= 200;
    }

    private void append(MatrixCursor rows, String id) throws FileNotFoundException {
        boolean root = ROOT.equals(id);
        File file = root ? directory() : destination(id);
        if (!root && (!safe(id) || !file.isFile())) throw new FileNotFoundException("Unknown export document");
        MatrixCursor.RowBuilder row = rows.newRow();
        for (String column : rows.getColumnNames()) {
            row.add(switch (column) {
                case Document.COLUMN_DOCUMENT_ID -> id;
                case Document.COLUMN_DISPLAY_NAME -> root ? "PristinePage Export QA" : id;
                case Document.COLUMN_MIME_TYPE -> root ? Document.MIME_TYPE_DIR : mime(id);
                case Document.COLUMN_FLAGS -> root ? Document.FLAG_DIR_SUPPORTS_CREATE : 0;
                case Document.COLUMN_SIZE -> root ? null : file.length();
                case Document.COLUMN_LAST_MODIFIED -> file.lastModified();
                default -> null;
            });
        }
    }

    private static String mime(String id) {
        String lower = id.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }
}
