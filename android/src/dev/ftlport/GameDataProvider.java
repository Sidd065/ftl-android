package dev.ftlport;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Android/data/<pkg>/files (Game Data, Logs) in the system's file picker, as
 * "FTL". From Android 11 on, other apps can't reach Android/data, and the
 * picker doesn't show it either; through this, an app the player allows (a mod
 * editor that patches ftl.dat, a file manager) can read and replace the game's
 * data and read the logs, as the Files app allows on iOS. What it writes is
 * picked up by GameData.prepare the next time the game starts.
 *
 * Document ids are paths below that folder: "root", "root/Game Data/ftl.dat".
 */
public final class GameDataProvider extends DocumentsProvider {
    static final String AUTHORITY = "dev.ftlport.files";
    private static final String ROOT = "root";

    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE,
            Root.COLUMN_DOCUMENT_ID, Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};

    @Override
    public boolean onCreate() {
        return true;
    }

    private File base() {
        File ext = getContext().getExternalFilesDir(null);
        return ext != null ? ext : getContext().getFilesDir();
    }

    private File fileOf(String id) throws FileNotFoundException {
        if (id.equals(ROOT)) return base();
        if (!id.startsWith(ROOT + "/")) throw new FileNotFoundException(id);
        String rel = id.substring(ROOT.length() + 1);
        for (String part : rel.split("/"))
            if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new FileNotFoundException(id);
        return new File(base(), rel);
    }

    private String idOf(File f) {
        String b = base().getPath(), p = f.getPath();
        return p.equals(b) ? ROOT : ROOT + p.substring(b.length());
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        //noinspection ResultOfMethodCallIgnored
        GameData.dir(getContext()).mkdirs();
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Root.COLUMN_ROOT_ID, ROOT);
        row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY);
        row.add(Root.COLUMN_TITLE, getContext().getString(R.string.app_name));
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT);
        row.add(Root.COLUMN_ICON, R.mipmap.ic_launcher);
        row.add(Root.COLUMN_AVAILABLE_BYTES, base().getUsableSpace());
        return c;
    }

    private void addRow(MatrixCursor c, File f) {
        boolean dir = f.isDirectory();
        int flags = Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
        if (dir) flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        else flags |= Document.FLAG_SUPPORTS_WRITE;
        if (f.equals(base())) flags = Document.FLAG_DIR_SUPPORTS_CREATE;  // the root itself stays
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, idOf(f));
        row.add(Document.COLUMN_DISPLAY_NAME, f.equals(base()) ? getContext().getString(R.string.app_name) : f.getName());
        row.add(Document.COLUMN_MIME_TYPE, dir ? Document.MIME_TYPE_DIR : mimeOf(f.getName()));
        row.add(Document.COLUMN_FLAGS, flags);
        row.add(Document.COLUMN_SIZE, dir ? null : f.length());
        row.add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
    }

    private static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String mime = ext.equals("log") || ext.equals("txt") ? "text/plain" : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime != null ? mime : "application/octet-stream";
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        File f = fileOf(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        addRow(c, f);
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        File dir = fileOf(parentDocumentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        File[] kids = dir.listFiles();
        if (kids != null)
            for (File k : kids)
                if (!k.getName().endsWith(".tmp")) addRow(c, k);  // GameData.copy's half-written files
        return c;
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File f = fileOf(documentId);
        if (f.isDirectory()) throw new FileNotFoundException(documentId);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        File dir = fileOf(parentDocumentId);
        if (displayName.contains("/") || displayName.equals(".") || displayName.equals(".."))
            throw new FileNotFoundException(displayName);
        File f = new File(dir, displayName);
        try {
            boolean made = Document.MIME_TYPE_DIR.equals(mimeType) ? f.mkdirs() : f.createNewFile();
            if (!made && !f.exists()) throw new FileNotFoundException("couldn't create " + displayName);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        return idOf(f);
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        File f = fileOf(documentId);
        if (f.equals(base()) || displayName.contains("/")) throw new FileNotFoundException(displayName);
        File to = new File(f.getParentFile(), displayName);
        // replaces a file of that name: a new ftl.dat written beside it, then put in its place in one step
        if (!f.renameTo(to)) throw new FileNotFoundException("couldn't rename " + f.getName());
        return idOf(to);
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        File f = fileOf(documentId);
        if (f.equals(base())) throw new FileNotFoundException(documentId);
        Mods.deleteTree(f);
        if (f.exists()) throw new FileNotFoundException("couldn't delete " + f.getName());
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        return documentId.equals(parentDocumentId) || documentId.startsWith(parentDocumentId + "/");
    }

    // The way from the root (or `parentDocumentId`) to a document: the picker opens there
    // when an app asks it to start at that document (EXTRA_INITIAL_URI).
    @Override
    public DocumentsContract.Path findDocumentPath(String parentDocumentId, String childDocumentId)
            throws FileNotFoundException {
        String start = parentDocumentId != null ? parentDocumentId : ROOT;
        if (!fileOf(childDocumentId).exists() || !isChildDocument(start, childDocumentId))
            throw new FileNotFoundException(childDocumentId);
        List<String> ids = new ArrayList<>();
        for (String id = childDocumentId; ; id = id.substring(0, id.lastIndexOf('/'))) {
            ids.add(0, id);
            if (id.equals(start)) break;
        }
        return new DocumentsContract.Path(parentDocumentId == null ? ROOT : null, ids);
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        File f = fileOf(documentId);
        return f.isDirectory() ? Document.MIME_TYPE_DIR : mimeOf(f.getName());
    }
}
