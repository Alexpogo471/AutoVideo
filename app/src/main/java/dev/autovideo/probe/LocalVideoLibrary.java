package dev.autovideo.probe;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class LocalVideoLibrary {
    static final String PREFS = "localVideos";
    static final String SOURCES = "sources";
    private static final Object SOURCE_LOCK = new Object();
    private static final String[] COLUMNS = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE
    };
    private static final Set<String> EXTENSIONS = new HashSet<>(Arrays.asList(
            "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "3gpp", "3g2", "3gpp2",
            "ts", "mts", "m2ts", "mpg", "mpeg", "ogv", "flv", "wmv", "vob"));
    private final ContentResolver resolver;
    private final SharedPreferences prefs;

    static final class Video {
        final Uri uri;
        final String title;

        Video(Uri uri, String title) {
            this.uri = uri;
            this.title = title;
        }
    }

    static final class Listing {
        final List<Video> videos;
        final int unavailableSources;

        Listing(List<Video> videos, int unavailableSources) {
            this.videos = videos;
            this.unavailableSources = unavailableSources;
        }
    }

    LocalVideoLibrary(Context context) {
        resolver = context.getContentResolver();
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    boolean addSelection(Uri uri, boolean folder, int resultFlags) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || (resultFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
                || (folder && !DocumentsContract.isTreeUri(uri))) return false;
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException | IllegalArgumentException e) {
            return false;
        }
        synchronized (SOURCE_LOCK) {
            Set<String> sources = new HashSet<>(prefs.getStringSet(SOURCES, Collections.emptySet()));
            if (sources.add((folder ? "T" : "D") + uri)) {
                prefs.edit().putStringSet(SOURCES, sources).apply();
            }
        }
        return true;
    }

    // A provider can block on I/O. Both the phone and projected UI call this off the main thread.
    Listing list(CancellationSignal cancel) {
        cancel.throwIfCanceled();
        List<String> sources = new ArrayList<>(prefs.getStringSet(SOURCES, Collections.emptySet()));
        Collections.sort(sources); // Prefer an individually granted URI when the folder also contains it.
        Map<String, Video> found = new HashMap<>();
        int unavailable = 0;
        for (String source : sources) {
            cancel.throwIfCanceled();
            try {
                Uri uri = Uri.parse(source.substring(1));
                boolean available = source.startsWith("T")
                        ? readTree(uri, found, cancel) : readFile(uri, found, cancel);
                if (!available) unavailable++;
            } catch (RuntimeException e) {
                cancel.throwIfCanceled();
                // A removed volume or a revoked grant must not hide other sources.
                unavailable++;
            }
        }
        cancel.throwIfCanceled();
        List<Video> videos = new ArrayList<>(found.values());
        Collator collator = Collator.getInstance();
        videos.sort((left, right) -> {
            int byName = collator.compare(left.title, right.title);
            return byName == 0 ? left.uri.compareTo(right.uri) : byName;
        });
        return new Listing(videos, unavailable);
    }

    private boolean readFile(Uri uri, Map<String, Video> found, CancellationSignal cancel) {
        String[] projection = { Document.COLUMN_DISPLAY_NAME };
        try (Cursor cursor = resolver.query(uri, projection, null, null, null, cancel)) {
            if (cursor == null || !cursor.moveToFirst()) return false;
            String name = cursor.getString(0);
            if (addVideo(found, uri, name, null)) return true;
            cancel.throwIfCanceled();
            return addVideo(found, uri, name, resolver.getType(uri));
        }
    }

    private boolean readTree(Uri tree, Map<String, Video> found, CancellationSignal cancel) {
        ArrayDeque<String> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.add(DocumentsContract.getTreeDocumentId(tree));
        boolean available = true;
        while (!pending.isEmpty()) {
            cancel.throwIfCanceled();
            String directory = pending.removeFirst();
            if (!visited.add(directory)) continue;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, directory);
            try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null, cancel)) {
                if (cursor == null) {
                    available = false;
                    continue;
                }
                while (cursor.moveToNext()) {
                    cancel.throwIfCanceled();
                    String id = cursor.getString(0);
                    if (id == null || id.isEmpty()) continue;
                    String mime = cursor.getString(2);
                    if (Document.MIME_TYPE_DIR.equals(mime)) {
                        pending.addLast(id);
                    } else {
                        Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        addVideo(found, uri, cursor.getString(1), mime);
                    }
                }
            } catch (RuntimeException e) {
                cancel.throwIfCanceled();
                available = false;
            }
        }
        return available;
    }

    private static boolean addVideo(Map<String, Video> found, Uri uri, String name, String mime) {
        if (name == null || name.trim().isEmpty()) {
            String tail = uri.getLastPathSegment();
            if (tail == null) tail = "";
            name = tail.substring(Math.max(tail.lastIndexOf('/'), tail.lastIndexOf(':')) + 1);
        }
        if (!isVideo(name, mime)) return false;
        found.putIfAbsent(documentKey(uri), new Video(uri, name.isEmpty() ? "Видео" : name));
        return true;
    }

    private static boolean isVideo(String name, String mime) {
        if (mime != null && mime.toLowerCase(Locale.ROOT).startsWith("video/")) return true;
        int dot = name.lastIndexOf('.');
        return dot >= 0 && EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    // The same document has different playback URIs when picked on its own or through a tree.
    private static String documentKey(Uri uri) {
        try {
            return DocumentsContract.buildDocumentUri(uri.getAuthority(),
                    DocumentsContract.getDocumentId(uri)).toString();
        } catch (IllegalArgumentException e) {
            return uri.toString();
        }
    }

    long position(Uri uri) {
        return prefs.getLong("position:" + documentKey(uri), 0);
    }

    void savePosition(Uri uri, long millis) {
        String key = "position:" + documentKey(uri);
        SharedPreferences.Editor editor = prefs.edit();
        if (millis > 0) editor.putLong(key, millis);
        else editor.remove(key);
        editor.apply();
    }
}
