package dev.autovideo.probe;

import java.net.IDN;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Locale;

/** Resolves explicit addresses locally; ordinary text uses the selected search provider. */
final class BrowserAddress {
    private BrowserAddress() { }

    static String resolve(String input) {
        return resolve(input, "google");
    }

    static String resolve(String input, String searchEngine) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty() || value.length() > 8192) return null;
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.matches("(?s)^(javascript|data|file|content|intent|mailto|tel):.*")) return null;
        if ((lower.startsWith("https:") && !lower.startsWith("https://"))
                || (lower.startsWith("http:") && !lower.startsWith("http://"))) return null;
        if (value.startsWith("//")) value = "https:" + value;
        if (value.contains("://")) return address(value);

        String authority = value.split("[/#?]", 2)[0];
        int userInfoEnd = authority.indexOf('@');
        if (userInfoEnd >= 0 && authority.substring(0, userInfoEnd).contains(":")) return null;
        boolean hostLike = !authority.matches(".*\\s.*")
                && (authority.contains(".") || authority.startsWith("[")
                    || authority.equals("localhost") || authority.startsWith("localhost:"));
        if (hostLike) return address("https://" + value);
        String base = switch (normalizedEngine(searchEngine)) {
            case "yandex" -> "https://yandex.ru/search/?text=";
            case "duckduckgo" -> "https://duckduckgo.com/?q=";
            default -> "https://www.google.com/search?q=";
        };
        try { return base + URLEncoder.encode(value, "UTF-8"); }
        catch (java.io.UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }

    static String engineName(String searchEngine) {
        return switch (normalizedEngine(searchEngine)) {
            case "yandex" -> "Яндекс";
            case "duckduckgo" -> "DuckDuckGo";
            default -> "Google";
        };
    }

    private static String normalizedEngine(String value) {
        return value == null ? "google" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String address(String value) {
        try {
            URI uri = new URI(value.replace(" ", "%20"));
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https")) return null;
            String authority = uri.getRawAuthority();
            if (authority == null || authority.isEmpty() || authority.contains("@")) return null;
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null) {
                // java.net.URI does not recognize a Unicode host until IDN conversion.
                String[] parts = authority.split(":", -1);
                if (parts.length > 2 || parts[0].isEmpty()) return null;
                host = IDN.toASCII(parts[0], IDN.USE_STD3_ASCII_RULES);
                if (parts.length == 2) port = Integer.parseInt(parts[1]);
            }
            if (port < -1 || port > 65535 || host.isEmpty()) return null;
            return scheme + "://" + host.toLowerCase(Locale.ROOT) + (port == -1 ? "" : ":" + port)
                    + (uri.getRawPath() == null ? "" : uri.getRawPath())
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                    + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        } catch (Exception invalid) { return null; }
    }
}
