package dev.autovideo.probe;

import java.net.URI;
import java.util.Locale;

/** Only known mobile aliases are rewritten; arbitrary m.* sites can be separate services. */
final class DesktopSitePolicy {
    private DesktopSitePolicy() { }

    static String preferenceHost(String url) {
        try {
            String host = new URI(url).getHost();
            if (host == null) return "";
            host = desktopHost(host.toLowerCase(Locale.ROOT));
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (Exception invalid) { return ""; }
    }

    static String desktopUrl(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null) return url;
            String replacement = desktopHost(host.toLowerCase(Locale.ROOT));
            if (replacement.equalsIgnoreCase(host)) return url;
            return "https://" + replacement + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
                    + (uri.getRawPath() == null ? "" : uri.getRawPath())
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                    + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        } catch (Exception invalid) { return url; }
    }

    private static String desktopHost(String host) {
        return switch (host) {
            case "m.vk.com" -> "vk.com";
            case "m.vkvideo.ru" -> "vkvideo.ru";
            case "m.rutube.ru" -> "rutube.ru";
            case "m.kinopoisk.ru" -> "www.kinopoisk.ru";
            case "m.twitch.tv" -> "www.twitch.tv";
            default -> host;
        };
    }
}
