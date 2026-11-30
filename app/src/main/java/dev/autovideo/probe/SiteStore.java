package dev.autovideo.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small local library shared by the phone and projected browser. No account data is read. */
public final class SiteStore {
    private static final Object LOCK = new Object();
    private static final String FAVORITES = "browserFavoritesV1";
    private static final String RECENT = "browserRecentV1";
    private static final int FAVORITE_LIMIT = 32;
    private static final int RECENT_LIMIT = 12;
    private static final Set<String> PRIVATE_QUERY_KEYS = new HashSet<>(Arrays.asList("access_token", "refresh_token",
            "id_token", "token", "password", "passwd", "code", "state", "ticket", "session",
            "sessionid", "sid", "auth", "authorization", "signature", "sig", "key", "api_key"));
    private final SharedPreferences prefs;

    public static final class Entry {
        public final String title;
        public final String url;

        public Entry(String title, String url) {
            this.title = title;
            this.url = url;
        }
    }

    public SiteStore(Context context) {
        prefs = context.getSharedPreferences("probe", Context.MODE_PRIVATE);
    }

    public List<Entry> favorites() {
        synchronized (LOCK) { return read(FAVORITES, FAVORITE_LIMIT); }
    }

    public List<Entry> recent() {
        synchronized (LOCK) { return read(RECENT, RECENT_LIMIT); }
    }

    record HomeSections(String favorites, String recent) {
        List<Entry> favoriteSites() { return decode(favorites, FAVORITE_LIMIT); }
        List<Entry> recentSites() { return decode(recent, RECENT_LIMIT); }
    }

    HomeSections homeSections() {
        synchronized (LOCK) {
            return new HomeSections(prefs.getBoolean("showFavorites", true) ? encoded(FAVORITES) : "[]",
                    prefs.getBoolean("showHistory", true) ? encoded(RECENT) : "[]");
        }
    }

    public boolean isFavorite(String url) {
        return favorite(url) != null;
    }

    public Entry favorite(String url) {
        String normalized = normalize(url);
        if (normalized == null) return null;
        synchronized (LOCK) {
            for (Entry entry : read(FAVORITES, FAVORITE_LIMIT))
                if (entry.url.equals(normalized)) return entry;
        }
        return null;
    }

    public static boolean canFavorite(String url) {
        String normalized = normalize(url);
        return normalized != null && !isPrivateNavigation(normalized);
    }

    public static String suggestedTitle(String title, String url) {
        String normalized = normalize(url);
        return normalized == null ? "" : cleanTitle(title, normalized);
    }

    public void addFavorite(String title, String url) {
        String normalized = normalize(url);
        if (normalized == null || isPrivateNavigation(normalized)) return;
        synchronized (LOCK) {
            List<Entry> entries = read(FAVORITES, FAVORITE_LIMIT);
            entries.removeIf(entry -> entry.url.equals(normalized));
            entries.add(0, new Entry(cleanTitle(title, normalized), normalized));
            write(FAVORITES, entries, FAVORITE_LIMIT);
        }
    }

    public void removeFavorite(String url) {
        String normalized = normalize(url);
        if (normalized == null) return;
        synchronized (LOCK) {
            List<Entry> entries = read(FAVORITES, FAVORITE_LIMIT);
            entries.removeIf(entry -> entry.url.equals(normalized));
            write(FAVORITES, entries, FAVORITE_LIMIT);
        }
    }

    public void recordVisit(String title, String url) {
        if (!prefs.getBoolean("saveHistory", true)) return;
        String normalized = normalize(url);
        if (normalized == null || isPrivateNavigation(normalized)) return;
        synchronized (LOCK) {
            List<Entry> entries = read(RECENT, RECENT_LIMIT);
            entries.removeIf(entry -> entry.url.equals(normalized));
            entries.add(0, new Entry(cleanTitle(title, normalized), normalized));
            write(RECENT, entries, RECENT_LIMIT);
        }
    }

    public void clearRecent() {
        synchronized (LOCK) { prefs.edit().remove(RECENT).apply(); }
    }

    private String encoded(String key) {
        try { return prefs.getString(key, "[]"); }
        catch (ClassCastException invalidPreference) { return "[]"; }
    }

    private List<Entry> read(String key, int limit) {
        return decode(encoded(key), limit);
    }

    private static List<Entry> decode(String encoded, int limit) {
        if ("[]".equals(encoded)) return new ArrayList<>();
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray json = new JSONArray(encoded);
            for (int i = 0; i < json.length() && entries.size() < limit; i++) {
                JSONObject item = json.optJSONObject(i);
                if (item == null) continue;
                String url = normalize(item.optString("url", ""));
                if (url == null || isPrivateNavigation(url)) continue;
                boolean duplicate = false;
                for (Entry entry : entries) if (entry.url.equals(url)) { duplicate = true; break; }
                if (!duplicate) entries.add(new Entry(cleanTitle(item.optString("title", ""), url), url));
            }
        } catch (JSONException | RuntimeException ignored) {
            // A malformed entry must never prevent the launch screen opening.
        }
        return entries;
    }

    private void write(String key, List<Entry> entries, int limit) {
        JSONArray json = new JSONArray();
        for (int i = 0; i < entries.size() && i < limit; i++) {
            Entry entry = entries.get(i);
            JSONObject item = new JSONObject();
            try {
                item.put("title", entry.title);
                item.put("url", entry.url);
                json.put(item);
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString(key, json.toString()).apply();
    }

    private static String normalize(String value) {
        if (value == null || value.length() > 8192) return null;
        try {
            Uri uri = Uri.parse(value.trim()).normalizeScheme();
            String host = uri.getHost();
            if (host == null || host.isEmpty() || uri.getUserInfo() != null) return null;
            if (!"https".equals(uri.getScheme())) return null;
            return uri.toString();
        } catch (RuntimeException ignored) { return null; }
    }

    private static String cleanTitle(String title, String url) {
        String cleaned = title == null ? "" : title.replaceAll("[\\p{Cntrl}\\r\\n]+", " ").trim();
        if (cleaned.isEmpty()) cleaned = Uri.parse(url).getHost();
        return cleaned.substring(0, Math.min(cleaned.length(), 100));
    }

    private static boolean isPrivateNavigation(String value) {
        try {
            Uri uri = Uri.parse(value);
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (host.startsWith("accounts.") || host.startsWith("account.") || host.startsWith("auth.")
                    || host.startsWith("login.")) return true;
            String path = ((uri.getPath() == null ? "" : uri.getPath()) + "/"
                    + (uri.getFragment() == null ? "" : uri.getFragment())).toLowerCase(Locale.ROOT);
            if (path.matches(".*(?:^|[/#?&=_-])(?:signin|sign-in|login|log-in|logout|oauth|authorize|authorization|authenticate|activation|activate|callback|password|consent)(?:[/#?&=_-]|$).*"))
                return true;
            for (String key : uri.getQueryParameterNames())
                if (PRIVATE_QUERY_KEYS.contains(key.toLowerCase(Locale.ROOT))) return true;
            // Tokens are also carried in URL fragments by some login providers.
            String fragment = uri.getFragment();
            if (fragment != null) for (String key : PRIVATE_QUERY_KEYS)
                if (fragment.toLowerCase(Locale.ROOT).contains(key + "=")) return true;
            return false;
        } catch (RuntimeException ignored) { return true; }
    }
}
