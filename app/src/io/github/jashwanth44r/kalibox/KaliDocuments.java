package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;

/** Exposes Kali Linux's /root, /home, and rootfs inside Android's system Files app. */
public final class KaliDocuments extends DocumentsProvider {
    private static final String ALL = "/";
    private static final String[] ROOT_COLS = {
            Root.COLUMN_ROOT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES
    };
    private static final String[] DOC_COLS = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    };

    static void notifyChanged(Context ctx) {
        ctx.getContentResolver().notifyChange(
                DocumentsContract.buildRootsUri(ctx.getPackageName() + ".documents"), null);
    }

    private Context ctx() {
        Context c = getContext();
        if (c == null) throw new IllegalStateException();
        return c;
    }

    private File root() {
        return KaliEnv.rootfsDir(ctx());
    }

    private File resolve(String id) throws FileNotFoundException {
        File base = root();
        File f = ALL.equals(id) ? base : new File(base, id);
        for (String part : id.split("/")) {
            if ("..".equals(part) || ".".equals(part)) throw new FileNotFoundException(id);
        }
        for (File k = f; !k.equals(base); k = k.getParentFile()) {
            if (k == null || Files.isSymbolicLink(k.toPath())) throw new FileNotFoundException(id);
        }
        if (!f.exists() || !idOf(f).equals(id)) throw new FileNotFoundException(id);
        return f;
    }

    private String idOf(File f) {
        String base = root().getPath();
        return f.getPath().equals(base) ? ALL : f.getPath().substring(base.length() + 1);
    }

    private static String mimeOf(File f) {
        if (f.isDirectory()) return Document.MIME_TYPE_DIR;
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < name.length()) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (m != null) return m;
        }
        return "application/octet-stream";
    }

    private void addRow(MatrixCursor c, File f) {
        String id = idOf(f);
        boolean dir = f.isDirectory();
        int flags = dir ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (!ALL.equals(id) && !"root".equals(id) && !"home".equals(id)) {
            flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
        }
        c.newRow()
                .add(Document.COLUMN_DOCUMENT_ID, id)
                .add(Document.COLUMN_DISPLAY_NAME, ALL.equals(id) ? "Kali /" : f.getName())
                .add(Document.COLUMN_MIME_TYPE, mimeOf(f))
                .add(Document.COLUMN_FLAGS, flags)
                .add(Document.COLUMN_SIZE, dir ? null : f.length())
                .add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLS);
        if (!KaliEnv.isInstalled(ctx())) return c;
        String title = ctx().getString(R.string.app_name);
        long free = root().getUsableSpace();
        File rootHome = new File(root(), "root");
        if (rootHome.isDirectory()) {
            c.newRow()
                    .add(Root.COLUMN_ROOT_ID, "root_home")
                    .add(Root.COLUMN_TITLE, title)
                    .add(Root.COLUMN_SUMMARY, "/root")
                    .add(Root.COLUMN_ICON, R.drawable.ic_launcher)
                    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY)
                    .add(Root.COLUMN_DOCUMENT_ID, "root")
                    .add(Root.COLUMN_AVAILABLE_BYTES, free);
        }
        c.newRow()
                .add(Root.COLUMN_ROOT_ID, "rootfs")
                .add(Root.COLUMN_TITLE, title)
                .add(Root.COLUMN_SUMMARY, "Kali /")
                .add(Root.COLUMN_ICON, R.drawable.ic_launcher)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_DOCUMENT_ID, ALL)
                .add(Root.COLUMN_AVAILABLE_BYTES, free);
        return c;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLS);
        addRow(c, resolve(documentId));
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLS);
        File[] files = resolve(parentDocumentId).listFiles();
        if (files != null) {
            for (File f : files) {
                if (Files.isSymbolicLink(f.toPath())) continue;
                addRow(c, f);
            }
        }
        return c;
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return ParcelFileDescriptor.open(resolve(documentId), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        if (displayName == null || displayName.isEmpty() || displayName.contains("/") || "..".equals(displayName)) {
            throw new FileNotFoundException("Invalid name");
        }
        File target = new File(resolve(parentDocumentId), displayName);
        if (Document.MIME_TYPE_DIR.equals(mimeType)) {
            if (!target.mkdir()) throw new FileNotFoundException("mkdir failed");
        } else {
            try {
                if (!target.createNewFile()) throw new FileNotFoundException("exists");
            } catch (IOException e) {
                throw new FileNotFoundException(e.getMessage());
            }
        }
        return idOf(target);
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        if (ALL.equals(documentId) || "root".equals(documentId) || "home".equals(documentId)) {
            throw new FileNotFoundException("Protected directory");
        }
        KaliEnv.deleteRecursive(resolve(documentId));
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        if (displayName == null || displayName.isEmpty() || displayName.contains("/") || "..".equals(displayName)) {
            throw new FileNotFoundException("Invalid name");
        }
        File src = resolve(documentId);
        File dst = new File(src.getParentFile(), displayName);
        if (!src.renameTo(dst)) throw new FileNotFoundException("rename failed");
        return idOf(dst);
    }
}
