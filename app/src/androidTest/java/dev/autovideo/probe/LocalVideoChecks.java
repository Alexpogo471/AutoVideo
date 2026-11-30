package dev.autovideo.probe;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsProvider;

import java.io.FileNotFoundException;
import java.util.Arrays;
import java.util.HashSet;

final class LocalVideoChecks {
    private static final String AUTHORITY = "dev.autovideo.test.movies";
    private static final String ROOT = "movies";
    private static final String FEATURE = "movies/feature";

    static void run(Context isolated) {
        MoviesProvider provider = new MoviesProvider();
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.applicationInfo = isolated.getApplicationInfo();
        info.exported = true;
        info.grantUriPermissions = true;
        info.readPermission = info.writePermission = Manifest.permission.MANAGE_DOCUMENTS;
        provider.attachInfo(isolated, info);
        ContentResolver resolver = ContentResolver.wrap(provider);
        Context testContext = new ContextWrapper(isolated) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
        Uri tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT);
        Uri file = DocumentsContract.buildDocumentUri(AUTHORITY, FEATURE);
        Uri sameFileInTree = DocumentsContract.buildDocumentUriUsingTree(tree, FEATURE);
        require("video/mp4".equals(resolver.getType(file)), "test provider lost the extensionless film's MIME type");
        LocalVideoLibrary phone = new LocalVideoLibrary(testContext);
        CancellationSignal scan = new CancellationSignal();
        require(!phone.addSelection(tree, true, 0), "selection without a read grant was saved");
        require(phone.list(scan).videos.isEmpty(), "empty library exposed a file");
        // The system picker supplies grants in production. Seed its returned URIs in isolated preferences.
        isolated.getSharedPreferences(LocalVideoLibrary.PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(LocalVideoLibrary.SOURCES, new HashSet<>(Arrays.asList("T" + tree, "D" + file)))
                .commit();
        LocalVideoLibrary.Listing first = phone.list(scan);
        require(first.videos.size() == 2, "duplicate or non-video file in the folder listing");
        require(first.videos.get(0).uri.equals(file), "individual read grant was not preferred for duplicate: "
                + first.videos.get(0).uri + ", unavailable sources=" + first.unavailableSources);
        require(first.videos.get(0).title.equals("A feature"), "lost provider's display name");
        require(first.videos.get(1).title.equals("B trailer.MKV"), "lost nested video with generic MIME type");
        require(first.unavailableSources == 1, "inaccessible subdirectory was not reported");
        LocalVideoLibrary car = new LocalVideoLibrary(testContext);
        phone.savePosition(sameFileInTree, 73_200);
        require(car.position(file) == 73_200, "resume point lost across folder/file pick and store recreation");
        require(car.position(first.videos.get(1).uri) == 0, "another movie inherited the resume point");
        car.savePosition(file, 0);
        require(phone.position(sameFileInTree) == 0, "completed film retained its resume point");

        CancellationSignal canceled = new CancellationSignal();
        provider.cancelAtRoot = canceled;
        provider.childQueries = 0;
        try {
            car.list(canceled);
            throw new AssertionError("canceled scan returned a partial movie list");
        } catch (OperationCanceledException expected) {
            require(provider.childQueries == 1, "canceled scan still visited a subdirectory");
        }
        provider.newDownload = true;
        provider.fileQueries = 0;
        LocalVideoLibrary.Listing refresh = car.list(scan);
        require(refresh.videos.size() == 3 && refresh.videos.get(2).title.equals("C new.mp4"),
                "new download missing after refresh");
        require(provider.fileQueries == 1, "picked .mp4 required multiple document queries");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class MoviesProvider extends DocumentsProvider {
        private static final String[] DEFAULT_COLUMNS = {
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
        };
        boolean newDownload;
        CancellationSignal cancelAtRoot;
        int childQueries, fileQueries;

        @Override public boolean onCreate() { return true; }

        @Override public boolean isChildDocument(String parentId, String childId) {
            return childId.startsWith(parentId + "/");
        }

        @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
            if (!FEATURE.equals(id)) throw new FileNotFoundException();
            fileQueries++;
            MatrixCursor cursor = new MatrixCursor(projection == null ? DEFAULT_COLUMNS : projection);
            row(cursor, FEATURE, newDownload ? "A feature.mp4" : "A feature", "video/mp4");
            return cursor;
        }

        @Override public Cursor queryChildDocuments(String parent, String[] columns, String order)
                throws FileNotFoundException {
            childQueries++;
            MatrixCursor cursor = new MatrixCursor(columns == null ? DEFAULT_COLUMNS : columns);
            if (ROOT.equals(parent)) {
                row(cursor, ROOT + "/unavailable", "missing", Document.MIME_TYPE_DIR);
                row(cursor, ROOT + "/nested", "nested", Document.MIME_TYPE_DIR);
                row(cursor, FEATURE, "A feature", "video/mp4");
                row(cursor, ROOT + "/cover", "cover.jpg", "image/jpeg");
                if (newDownload) row(cursor, ROOT + "/new", "C new.mp4", "video/mp4");
                if (cancelAtRoot != null) {
                    cancelAtRoot.cancel();
                    cancelAtRoot = null;
                }
            } else if ((ROOT + "/nested").equals(parent)) {
                row(cursor, parent + "/trailer", "B trailer.MKV", "application/octet-stream");
            } else {
                throw new FileNotFoundException();
            }
            return cursor;
        }

        private void row(MatrixCursor cursor, String id, String name, String mime) {
            cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
                    .add(Document.COLUMN_DISPLAY_NAME, name).add(Document.COLUMN_MIME_TYPE, mime);
        }

        @Override public Cursor queryRoots(String[] columns) { throw new UnsupportedOperationException(); }
        @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) {
            throw new UnsupportedOperationException();
        }
    }
}
