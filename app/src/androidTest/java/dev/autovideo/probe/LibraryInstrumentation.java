package dev.autovideo.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Device tests with an isolated preferences file. Does not open sites or use real user data. */
public final class LibraryInstrumentation extends Instrumentation {
    private static final String TEST_PREFS = "autovideo_library_test";
    private final List<String> failures = new ArrayList<>();
    private final StringBuilder report = new StringBuilder();
    private int tests;
    private Context isolated;
    private SharedPreferences prefs;
    private String suite;
    private boolean preview;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        suite = arguments == null ? "" : arguments.getString("suite", "");
        preview = arguments != null && "true".equals(arguments.getString("preview"));
        start();
    }

    @Override public void onStart() {
        super.onStart();
        try {
            Context target = getTargetContext();
            isolated = new ContextWrapper(target) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                    return getBaseContext().getSharedPreferences(TEST_PREFS, mode);
                }
            };
            prefs = isolated.getSharedPreferences("ignored", Context.MODE_PRIVATE);
            if ("car-layout".equals(suite)) {
                test("head unit layouts, touch targets and projected settings", () -> CarLayoutChecks.run(this, preview));
                test("palettes, brightness and open screen state", () -> ThemeChecks.run(this));
            } else if ("themes".equals(suite)) {
                test("native palettes update both displays and preserve navigation", () -> ThemeChecks.run(this));
                if (preview) test("render native theme previews", () -> ThemeChecks.writePreview(this));
            } else {
                runGeneralChecks();
            }
        } catch (Throwable failure) {
            failures.add("runner: " + failure);
        } finally {
            if (prefs != null) prefs.edit().clear().commit();
        }
        report.append("AutoVideo library tests: ").append(tests).append(" run, ")
                .append(failures.size()).append(" failed\n");
        for (String failure : failures) report.append("FAIL ").append(failure).append('\n');
        Bundle result = new Bundle();
        result.putInt("tests", tests);
        result.putInt("failures", failures.size());
        result.putString("stream", "\n" + report);
        finish(failures.isEmpty() ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private void runGeneralChecks() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            test("local films refresh, deduplicate and resume across phone and car",
                    () -> LocalVideoChecks.run(isolated));
        }
        test("favorite update deduplicates and removal is exact", this::favorites);
        test("tile names are editable, bounded and fall back to the host", this::tileNames);
        test("projected touch preserves IDs, coordinates and cancellation", () -> ProjectedTouchChecks.run(this));
        test("wide pages fit, resize and retain touch coordinates", () -> {
            try { ViewportChecks.run(this); }
            catch (Exception error) { throw new AssertionError(error); }
        });
        test("bounded favorites and history retain newest entries", this::limits);
        test("history excludes account, activation and credential URLs", this::privacy);
        test("malformed JSON recovers without losing valid rows", this::corruption);
        test("library persists across store instances and clear is scoped", this::persistence);
        test("unsupported and credential-bearing addresses are rejected", this::invalidAddresses);
        test("playback state parses WebView results and bounds untrusted values", this::playbackParsing);
        test("playback restoration rejects private and disallowed URLs", this::playbackPrivacy);
        test("checkpoint fallback never authorizes automatic playback", this::playbackFallback);
        test("playback state filters invalid frame paths and limits media", this::playbackFrames);
        test("themes follow display mode and persist native settings", () -> ThemeChecks.run(this));
        test("head unit layouts, touch targets and projected settings", () -> CarLayoutChecks.run(this, false));
        test("video fullscreen respects gestures, opt-out and embedded players", () -> {
            try { VideoFullscreenChecks.run(this); }
            catch (Exception error) { throw new AssertionError(error); }
        });
        test("camera hold pauses and restores media without reloading", () -> {
            try { CameraPlaybackChecks.run(this); }
            catch (Exception error) { throw new AssertionError(error); }
        });
    }

    private void test(String name, Runnable action) {
        tests++;
        try {
            check(prefs.edit().clear().commit(), "test preferences reset failed");
            action.run();
            report.append("PASS ").append(name).append('\n');
        } catch (Throwable failure) {
            failures.add(name + ": " + failure.getMessage());
        }
    }

    private void favorites() {
        SiteStore store = new SiteStore(isolated);
        store.addFavorite("First", "https://example.org/a");
        store.addFavorite("Second", "https://example.org/b");
        store.addFavorite("Renamed", "  https://example.org/a  ");
        List<SiteStore.Entry> entries = store.favorites();
        check(entries.size() == 2, "updating a bookmark created a duplicate");
        check(entries.get(0).title.equals("Renamed") && entries.get(0).url.equals("https://example.org/a"),
                "updated bookmark is not first or title is stale");
        check(store.isFavorite("https://example.org/a"), "saved bookmark not recognized");
        store.removeFavorite("https://example.org/a");
        check(!store.isFavorite("https://example.org/a") && store.isFavorite("https://example.org/b"),
                "removal changed the wrong bookmark");
        store.recordVisit("Old", "https://example.org/a");
        store.recordVisit("New", "https://example.org/b");
        store.recordVisit("Revisited", "https://example.org/a");
        check(store.recent().size() == 2 && store.recent().get(0).title.equals("Revisited"),
                "a repeated visit must update and move the history entry");
    }

    private void limits() {
        SiteStore store = new SiteStore(isolated);
        for (int i = 0; i < 40; i++) {
            String url = "https://example.org/video/" + i;
            store.addFavorite("Favorite " + i, url);
            store.recordVisit("Visit " + i, url);
        }
        check(store.favorites().size() == 32, "favorite bound differs from 32");
        check(store.recent().size() == 12, "history bound differs from 12");
        check(store.favorites().get(0).url.endsWith("/39") && store.favorites().get(31).url.endsWith("/8"),
                "favorites evicted a recent entry");
        check(store.recent().get(0).url.endsWith("/39") && store.recent().get(11).url.endsWith("/28"),
                "history evicted a recent entry");
    }

    private void tileNames() {
        SiteStore store = new SiteStore(isolated);
        String url = "https://example.org/catalog";
        check(SiteStore.canFavorite(url), "ordinary site cannot be saved as a tile");
        check(SiteStore.suggestedTitle("  Каталог\nвидео\t ", url).equals("Каталог видео"),
                "suggested page title was not cleaned");
        check(SiteStore.suggestedTitle(null, url).equals("example.org"),
                "a page without a title needs a host suggestion");
        store.addFavorite("Мой каталог", url);
        check(store.favorite("  " + url + "  ").title.equals("Мой каталог"),
                "custom tile name or normalized lookup was lost");
        store.addFavorite("Новое имя", url);
        check(store.favorites().size() == 1 && store.favorite(url).title.equals("Новое имя"),
                "renaming created a duplicate tile");
        store.addFavorite("  ", url);
        check(store.favorite(url).title.equals("example.org"), "blank names need a host fallback");
        store.addFavorite("А".repeat(150), url);
        check(store.favorite(url).title.length() == 100, "long tile names were not bounded");
        prefs.edit().putBoolean("showFavorites", false).putBoolean("saveHistory", false).commit();
        store.addFavorite("Another", "https://example.org/other");
        check(store.favorites().size() == 2, "visibility or history settings disabled explicit tile saves");
    }

    private void privacy() {
        SiteStore store = new SiteStore(isolated);
        String[] excluded = {
                "https://accounts.google.com/v3/signin/identifier",
                "https://auth.example.org/continue",
                "https://example.org/sign-in",
                "https://example.org/oauth/callback",
                "https://video.example.org/#/activate",
                "https://example.org/watch?access_token=private",
                "https://example.org/watch?code=private&state=private",
                "https://example.org/watch?PaSsWoRd=private",
                "https://example.org/#access_token=private"
        };
        for (String url : excluded) {
            store.recordVisit("Account page", url);
            check(store.recent().isEmpty(), "private navigation was recorded: " + url);
            check(!SiteStore.canFavorite(url), "private navigation was offered as a tile: " + url);
            store.addFavorite("Account page", url);
            check(store.favorites().isEmpty(), "private navigation was saved as a tile: " + url);
        }
        store.recordVisit("Public search", "https://example.org/search?q=music");
        store.recordVisit("Public video", "https://video.example.org/#/watch?v=public-video");
        check(store.recent().size() == 2, "ordinary searches or videos were incorrectly filtered");
    }

    private void corruption() {
        SiteStore store = new SiteStore(isolated);
        prefs.edit().putString("browserFavoritesV1", "{ broken").commit();
        check(store.favorites().isEmpty(), "invalid JSON should be recoverable");
        store.addFavorite("Recovered", "https://example.org/recovered");
        check(store.favorites().size() == 1, "adding after damaged JSON failed");
        String mixed = "[null,42,{},"
                + "{\"title\":\"Bad\",\"url\":\"javascript:alert(1)\"},"
                + "{\"title\":\"Valid\",\"url\":\"https://example.org/a\"},"
                + "{\"title\":\"Duplicate\",\"url\":\"https://example.org/a\"},"
                + "{\"title\":\"Next\",\"url\":\"https://example.org/b\"}]";
        prefs.edit().putString("browserFavoritesV1", mixed).commit();
        check(store.favorites().size() == 2, "malformed or duplicate rows prevented valid rows loading");
        prefs.edit().putString("browserRecentV1", "[{\"title\":\"Old private entry\","
                + "\"url\":\"https://example.org/watch?token=private\"}]").commit();
        check(store.recent().isEmpty(), "history must filter private URLs already in storage");
        prefs.edit().putString("browserFavoritesV1", "[{\"title\":\"Old private entry\","
                + "\"url\":\"https://example.org/watch?token=private\"}]").commit();
        check(store.favorites().isEmpty(), "tiles must filter private URLs already in storage");
    }

    private void persistence() {
        SiteStore writer = new SiteStore(isolated);
        writer.addFavorite("Saved title", "https://example.org/saved");
        writer.recordVisit("Last page", "https://example.org/recent");
        check(prefs.edit().putBoolean("testFlush", true).commit(), "preferences flush failed");
        SiteStore reader = new SiteStore(isolated);
        check(reader.favorites().size() == 1 && reader.favorites().get(0).title.equals("Saved title"),
                "favorites did not survive store recreation");
        check(reader.recent().size() == 1 && reader.recent().get(0).title.equals("Last page"),
                "history did not survive store recreation");
        reader.clearRecent();
        check(writer.recent().isEmpty() && writer.isFavorite("https://example.org/saved"),
                "clearing history also removed favorites or was not visible to another instance");
    }

    private void invalidAddresses() {
        SiteStore store = new SiteStore(isolated);
        String[] invalid = {null, "", "about:blank", "javascript:alert(1)", "file:///sdcard/private",
                "intent://example", "http://example.org/", "https://user:password@example.org/",
                "http://video.example.org:8080/", "http://video.example.org.evil.example/"};
        for (String url : invalid) {
            store.addFavorite("Invalid", url);
            store.recordVisit("Invalid", url);
        }
        check(store.favorites().isEmpty() && store.recent().isEmpty(), "unsupported address was saved");
        store.addFavorite("  First\nSecond\t", "https://example.org/");
        check(store.favorites().size() == 1, "valid permitted addresses were rejected");
        check(store.favorites().get(0).title.equals("First Second"), "control characters leaked into bookmark title");
    }

    private void playbackParsing() {
        String input = "{\"url\":\"https://example.org/watch\",\"x\":-40,\"y\":2000000,\"media\":["
                + "{\"frame\":[],\"index\":0,\"time\":900000,\"duration\":\"Infinity\",\"playing\":true},"
                + "{\"frame\":[],\"index\":1,\"time\":\"NaN\",\"duration\":-30}]}";
        WebPlaybackState state = WebPlaybackState.fromJavascript(JSONObject.quote(input));
        check(state != null, "double-encoded WebView evaluateJavascript result was rejected");
        check(state.data.optInt("x") == 0 && state.data.optInt("y") == 1_000_000,
                "scroll offsets are outside the allowed bounds");
        JSONArray media = state.data.optJSONArray("media");
        check(media.length() == 2 && media.optJSONObject(0).optDouble("time") == 604800,
                "large playback time was not bounded");
        check(media.optJSONObject(0).optDouble("duration") == 0
                        && media.optJSONObject(1).optDouble("time") == 0
                        && media.optJSONObject(1).optDouble("duration") == 0,
                "nonfinite or negative playback values escaped validation");
        check(!media.optJSONObject(1).optBoolean("playing", true), "missing playing state must default to paused");
        check(WebPlaybackState.fromJavascript(input) != null, "object-form JSON was rejected");
        String[] malformed = {null, "", "null", "[]", "42", "{ broken", "\"not JSON\"",
                "{\"url\":\"javascript:alert(1)\"}"};
        for (String value : malformed)
            check(WebPlaybackState.fromJavascript(value) == null, "malformed state was accepted");
    }

    private void playbackPrivacy() {
        String[] excluded = {"https://accounts.google.com/continue", "https://login.example.org/",
                "https://example.org/oauth/callback", "https://video.example.org/#/activate",
                "https://example.org/%6cogin", "https://example.org/watch?%74oken=private",
                "https://example.org/watch#access_token=private", "https://example.org/watch?code=private",
                "https://user:password@example.org/video", "http://example.org/video",
                "http://video.example.org:8080/", "http://video.example.org.evil.example/", "file:///video.mp4"};
        for (String url : excluded)
            check(!WebPlaybackState.canRestore(url), "private or unsupported restore URL accepted: " + url);
        check(WebPlaybackState.canRestore("https://video.example.org/#/watch?v=public-video"),
                "ordinary video watch route was rejected");
        check(WebPlaybackState.canRestore("https://example.org/search?q=music"),
                "ordinary public search URL was rejected");
        check(!WebPlaybackState.canRestore("http://video.example.org/"), "cleartext playback was accepted");
    }

    private void playbackFallback() {
        WebPlaybackState checkpoint = WebPlaybackState.fromJavascript("{\"url\":\"https://example.org/watch\","
                + "\"x\":17,\"y\":42,\"media\":[{\"frame\":[],\"index\":0,\"time\":123,\"duration\":600,\"playing\":true},"
                + "{\"frame\":[0],\"index\":1,\"time\":12,\"duration\":80,\"playing\":true}]}");
        check(checkpoint != null, "test checkpoint did not parse");
        WebPlaybackState fallback = WebPlaybackState.fallback(checkpoint.url, checkpoint);
        check(fallback != null && fallback.data.optInt("y") == 42, "fallback lost the matching page position");
        JSONArray media = fallback.data.optJSONArray("media");
        check(media.length() == 2 && media.optJSONObject(0).optDouble("time") == 123,
                "fallback lost the media position");
        for (int i = 0; i < media.length(); i++)
            check(!media.optJSONObject(i).optBoolean("playing", true), "stale checkpoint authorized autoplay");
        check(checkpoint.data.optJSONArray("media").optJSONObject(0).optBoolean("playing"),
                "fallback mutated the original fresh capture");
        WebPlaybackState other = WebPlaybackState.fallback("https://example.org/other", checkpoint);
        check(other != null && other.data.optJSONArray("media").length() == 0 && other.data.optInt("y") == 0,
                "another page inherited old playback state");
        check(WebPlaybackState.fallback("https://example.org/login", checkpoint) == null,
                "fallback bypassed private-URL validation");
    }

    private void playbackFrames() {
        String invalid = "null,42,{\"index\":0},{\"frame\":[-1],\"index\":0},"
                + "{\"frame\":[8],\"index\":0},{\"frame\":[0,0,0],\"index\":0},"
                + "{\"frame\":[],\"index\":-1},{\"frame\":[],\"index\":16},";
        WebPlaybackState filtered = WebPlaybackState.fromJavascript("{\"url\":\"https://example.org/watch\",\"media\":["
                + invalid + "{\"frame\":[7,0],\"index\":15,\"time\":4}]}");
        check(filtered != null && filtered.data.optJSONArray("media").length() == 1,
                "invalid media frame paths or indices survived filtering");
        JSONObject kept = filtered.data.optJSONArray("media").optJSONObject(0);
        check(kept.optInt("index") == 15 && kept.optJSONArray("frame").length() == 2
                        && kept.optJSONArray("frame").optInt(0) == 7,
                "valid boundary frame path was changed");
        StringBuilder many = new StringBuilder("{\"url\":\"https://example.org/watch\",\"media\":[");
        for (int i = 0; i < 12; i++) {
            if (i > 0) many.append(',');
            many.append("{\"frame\":[],\"index\":").append(i).append("}");
        }
        many.append("]}");
        WebPlaybackState bounded = WebPlaybackState.fromJavascript(many.toString());
        check(bounded != null && bounded.data.optJSONArray("media").length() == 8,
                "unbounded media state would make restoration work grow without limit");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
