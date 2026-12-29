package com.aston.mingmingmusic;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.Arrays;
import java.util.Locale;

/** Product-specific, deterministic update policy shared by both download paths. */
final class MingmingUpdatePolicy {
    static final long CHECK_INTERVAL = 60L * 60 * 1000;
    static final long CACHE_RETENTION = 24L * 60 * 60 * 1000;
    static final long MAX_APK_BYTES = 100L * 1024 * 1024;
    static final String REPOSITORY = "aston314/mingming-music-tv";
    static final String[] PROXIES = {
            "https://ghfast.top/", "https://gh-proxy.com/",
            "https://v4.gh-proxy.org/", "https://gh-proxy.org/"
    };

    interface ClockStore { long getLong(String key, long fallback); }
    // The old 24-hour updater recorded only a version name, not a validated
    // manifest. Its attempt cannot suppress the first check of this updater.
    static long restoredAttempt(ClockStore store) { return store.getLong("last_attempt", 0); }
    static boolean idlePlayback(boolean wantPlay, String state) {
        return !wantPlay && !"playing".equals(state) && !"buffering".equals(state) && !"preparing".equals(state);
    }
    static boolean due(long now, long attempted) {
        return attempted <= 0 || now < attempted || now - attempted >= CHECK_INTERVAL;
    }
    static boolean available(int installed, int known) { return known > installed; }
    static boolean mayPrompt(boolean safe, boolean foreground, boolean busy, boolean failure,
                             long now, long lastSuccess, int installed, int latest, int notified, boolean manual) {
        return safe && foreground && !busy && available(installed, latest)
                && (manual || (!failure && !due(now, lastSuccess) && latest > notified));
    }
    static String[] sources(String origin) {
        String[] result = new String[PROXIES.length + 1];
        for (int i = 0; i < PROXIES.length; i++) result[i] = PROXIES[i] + origin;
        result[PROXIES.length] = origin;
        return result;
    }

    static boolean trustedHop(URL url, String routeHost) {
        String host = url.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getRef() != null
                || (url.getPort() != -1 && url.getPort() != 443)) return false;
        if ("github.com".equals(host) || "objects.githubusercontent.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host)
                || "github-releases.githubusercontent.com".equals(host)) return true;
        for (String prefix : PROXIES) {
            String proxy = URI.create(prefix).getHost();
            if (proxy.equals(routeHost) && proxy.equals(host)) return true;
        }
        return false;
    }
    static void validateManifest(String installedPackage, String installedName, int installedCode, int sdk,
                                 String packageName, String name, int code, int minSdk, long bytes,
                                 String sha, String certificate, String[] installedSigners, String download) throws IOException {
        if (!installedPackage.equals(packageName) || code < installedCode || code <= 0
                || code == installedCode && !installedName.equals(name)
                || name == null || !name.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9.-]+)?")
                || minSdk < 23 || minSdk > sdk || bytes <= 0 || bytes > MAX_APK_BYTES
                || sha == null || !sha.matches("[a-fA-F0-9]{64}")
                || certificate == null || !certificate.matches("[a-fA-F0-9]{64}")
                || installedSigners == null || installedSigners.length != 1
                || !certificate.equalsIgnoreCase(installedSigners[0]))
            throw new IOException("版本信息、设备或签名不匹配");
        String expected = "https://github.com/" + REPOSITORY + "/releases/download/v" + name
                + "/mingming-music-tv-" + name + ".apk";
        if (!expected.equals(download)) throw new IOException("安装包地址不是明明音乐正式发行文件");
    }
    static boolean sameSigners(String[] installed, String[] archive) {
        if (installed == null || archive == null || installed.length == 0 || installed.length != archive.length) return false;
        String[] left = installed.clone(), right = archive.clone();
        Arrays.sort(left); Arrays.sort(right);
        return Arrays.equals(left, right);
    }

    static void rejectStale(int previousCode, String previousName, String previousHash,
                            int code, String name, String hash) throws IOException {
        if (code < previousCode || code == previousCode
                && previousName != null && (!previousName.equals(name) || !previousHash.equals(hash)))
            throw new IOException("版本信息尚未刷新，请尝试下一条线路");
    }

    interface Cancellation { void check() throws IOException; }
    interface Route<T> { T attempt(String source, int index, int count) throws Exception; }

    // One candidate at a time. Cancellation is checked even after a failed route,
    // so aborting a potentially blocked connect/read cannot start another proxy.
    static <T> T tryRoutes(String[] sources, Cancellation cancellation, Route<T> route) throws Exception {
        Exception failure = null;
        for (int index = 0; index < sources.length; index++) {
            cancellation.check();
            try {
                T result = route.attempt(sources[index], index, sources.length);
                cancellation.check();
                return result;
            } catch (Exception error) {
                cancellation.check();
                failure = error;
            }
        }
        throw failure == null ? new IOException("更新服务不可用") : failure;
    }
    private MingmingUpdatePolicy() {}
}
