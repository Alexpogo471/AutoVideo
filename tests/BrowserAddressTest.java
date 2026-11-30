package dev.autovideo.probe;

public final class BrowserAddressTest {
    private static int checks;
    public static void main(String[] args) {
        check("rutube.ru", "https://rutube.ru");
        check("  ya.ru  ", "https://ya.ru");
        check("www.google.com/search?q=a%26b#top", "https://www.google.com/search?q=a%26b#top");
        check("//vkvideo.ru/video-1_2", "https://vkvideo.ru/video-1_2");
        check("https://example.com/a b", "https://example.com/a%20b");
        check("http://example.org/", null);
        check("пример.рф", "https://xn--e1afmkfd.xn--p1ai");
        check("localhost:8443/test", "https://localhost:8443/test");
        check("example.com:8443/watch?q=x#part", "https://example.com:8443/watch?q=x#part");
        check("видео", "https://www.google.com/search?q=%D0%B2%D0%B8%D0%B4%D0%B5%D0%BE");
        check("трейлеры фильмов", "https://www.google.com/search?q=%D1%82%D1%80%D0%B5%D0%B9%D0%BB%D0%B5%D1%80%D1%8B+%D1%84%D0%B8%D0%BB%D1%8C%D0%BC%D0%BE%D0%B2");
        check("site:example.org cats & dogs", "https://www.google.com/search?q=site%3Aexample.org+cats+%26+dogs");
        check("", null);
        check("javascript:alert(1)", null);
        check("file:///sdcard/test", null);
        check("https://user:password@example.com/", null);
        check("user:password@example.com", null);
        check("https://example.com:99999/", null);
        check("https://", null);
        check("кот & dog", "yandex", "https://yandex.ru/search/?text=%D0%BA%D0%BE%D1%82+%26+dog");
        check("cats + dogs", "duckduckgo", "https://duckduckgo.com/?q=cats+%2B+dogs");
        check("cats", "google", "https://www.google.com/search?q=cats");
        check("cats", "unknown", "https://www.google.com/search?q=cats");
        check("cats", null, "https://www.google.com/search?q=cats");
        check("cats", " DuckDuckGo ", "https://duckduckgo.com/?q=cats");
        check("ya.ru", "google", "https://ya.ru");
        check("rutube.ru/video/a?x=1&y=2#part", "yandex", "https://rutube.ru/video/a?x=1&y=2#part");
        check("https://example.com/watch?q=dogs", "duckduckgo", "https://example.com/watch?q=dogs");
        check("https:/example.com", "yandex", null);
        check("https:example", "duckduckgo", null);
        check("user:password@localhost", "google", null);
        check("https://user:password@example.com", "yandex", null);
        check("javascript:\nalert(1)", "duckduckgo", null);
        check("https://example.com/%ZZ", "yandex", null);
        checkName("google", "Google");
        checkName("yandex", "Яндекс");
        checkName("duckduckgo", "DuckDuckGo");
        checkName("unknown", "Google");
        checkName(null, "Google");
        System.out.println("BrowserAddress: " + checks + " checks passed");
    }

    private static void check(String input, String expected) {
        String actual = BrowserAddress.resolve(input);
        checks++;
        if (!java.util.Objects.equals(expected, actual))
            throw new AssertionError(input + ": expected " + expected + ", got " + actual);
    }

    private static void check(String input, String provider, String expected) {
        String actual = BrowserAddress.resolve(input, provider);
        checks++;
        if (!java.util.Objects.equals(expected, actual))
            throw new AssertionError(provider + " / " + input + ": expected " + expected + ", got " + actual);
    }

    private static void checkName(String provider, String expected) {
        String actual = BrowserAddress.engineName(provider);
        checks++;
        if (!expected.equals(actual)) throw new AssertionError("Provider label: " + provider + " -> " + actual);
    }
}
