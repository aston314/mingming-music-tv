package com.aston.mingmingmusic;

import org.junit.Test;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class MingmingUpdatePolicyTest {
    private static final String ORIGIN = "https://github.com/aston314/mingming-music-tv/releases/latest/download/update.json";
    private static final String DOWNLOAD = "https://github.com/aston314/mingming-music-tv/releases/download/v0.1.48/mingming-music-tv-0.1.48.apk";
    private static final String CERT = repeat('a'), HASH = repeat('b');
    private static String repeat(char value) { char[] chars = new char[64]; Arrays.fill(chars, value); return new String(chars); }

    @Test public void fixedDistinctRoutesUseDirectLast() {
        assertArrayEquals(new String[]{
                "https://ghfast.top/" + ORIGIN, "https://gh-proxy.com/" + ORIGIN,
                "https://v4.gh-proxy.org/" + ORIGIN, "https://gh-proxy.org/" + ORIGIN, ORIGIN
        }, MingmingUpdatePolicy.sources(ORIGIN));
    }

    @Test public void failedRoutesContinueUntilMiddleProxyOrDirectSucceeds() throws Exception {
        String[] routes = MingmingUpdatePolicy.sources(ORIGIN);
        List<String> attempts = new ArrayList<>();
        String result = MingmingUpdatePolicy.tryRoutes(routes, () -> {}, (source, index, count) -> {
            attempts.add(source); if (index < 2) throw new IOException("bad"); return source;
        });
        assertEquals(routes[2], result);
        assertEquals(Arrays.asList(routes).subList(0,3), attempts);
        attempts.clear();
        result = MingmingUpdatePolicy.tryRoutes(routes, () -> {}, (source, index, count) -> {
            attempts.add(source); if (index < count - 1) throw new IOException("bad"); return source;
        });
        assertEquals(ORIGIN, result);
        assertEquals(Arrays.asList(routes), attempts);
    }

    @Test public void finalFailureAfterDirectAndCancellationStopsWholeChain() throws Exception {
        String[] routes = MingmingUpdatePolicy.sources(ORIGIN);
        List<String> attempts = new ArrayList<>();
        try {
            MingmingUpdatePolicy.tryRoutes(routes, () -> {}, (source,index,count) -> { attempts.add(source); throw new IOException(source); });
            fail("all routes failed");
        } catch (IOException expected) { assertEquals(ORIGIN, expected.getMessage()); }
        assertEquals(5, attempts.size());
        attempts.clear();
        AtomicBoolean canceled = new AtomicBoolean();
        try {
            MingmingUpdatePolicy.tryRoutes(routes, () -> { if (canceled.get()) throw new IOException("cancelled"); },
                    (source,index,count) -> { attempts.add(source); canceled.set(true); throw new IOException("socket closed"); });
            fail("expected cancel");
        } catch (IOException expected) { assertEquals("cancelled", expected.getMessage()); }
        assertEquals(1, attempts.size());
    }

    @Test public void onlyHttpsGitHubReleaseAndCurrentProxyHopsAllowed() throws Exception {
        assertTrue(MingmingUpdatePolicy.trustedHop(new URL("https://ghfast.top/" + ORIGIN), "ghfast.top"));
        assertTrue(MingmingUpdatePolicy.trustedHop(new URL("https://release-assets.githubusercontent.com/a?token=1"), "github.com"));
        assertFalse(MingmingUpdatePolicy.trustedHop(new URL("http://github.com/a"), "github.com"));
        assertFalse(MingmingUpdatePolicy.trustedHop(new URL("https://github.com.evil.invalid/a"), "github.com"));
        assertFalse(MingmingUpdatePolicy.trustedHop(new URL("https://user@github.com/a"), "github.com"));
        assertFalse(MingmingUpdatePolicy.trustedHop(new URL("https://github.com:8443/a"), "github.com"));
        assertFalse(MingmingUpdatePolicy.trustedHop(new URL("https://gh-proxy.org/a"), "ghfast.top"));
    }

    @Test public void metadataAndSignerValidationRejectsWrongProductDowngradeAndStaleMirrors() throws Exception {
        String pkg = "com.aston.mingmingmusic";
        MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,pkg,"0.1.48",49,23,100,HASH,CERT,new String[]{CERT},DOWNLOAD);
        assertRejected(() -> MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,pkg,"0.1.48",49,24,100,HASH,CERT,new String[]{CERT},DOWNLOAD));
        assertRejected(() -> MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,pkg,"0.1.48",49,23,100,HASH,CERT,new String[]{HASH},DOWNLOAD));
        assertRejected(() -> MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,"wrong","0.1.48",49,23,100,HASH,CERT,new String[]{CERT},DOWNLOAD));
        assertRejected(() -> MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,pkg,"0.1.48",47,23,100,HASH,CERT,new String[]{CERT},DOWNLOAD));
        assertRejected(() -> MingmingUpdatePolicy.validateManifest(pkg,"0.1.47",48,23,pkg,"0.1.48",49,23,100,HASH,CERT,new String[]{CERT},"https://example.invalid/a.apk"));
        assertRejected(() -> MingmingUpdatePolicy.rejectStale(50,"0.1.49",HASH,49,"0.1.48",HASH));
        assertRejected(() -> MingmingUpdatePolicy.rejectStale(50,"0.1.49",HASH,50,"0.1.49",CERT));
        MingmingUpdatePolicy.rejectStale(50,"0.1.49",HASH,51,"0.1.50",CERT);
        assertTrue(MingmingUpdatePolicy.sameSigners(new String[]{CERT},new String[]{CERT}));
        assertFalse(MingmingUpdatePolicy.sameSigners(new String[]{CERT},new String[]{HASH}));
    }

    @Test public void legacyDailyAttemptIsNotMistakenForValidatedHourlyCheck() {
        Map<String,Long> prefs = new HashMap<>();
        prefs.put("last_auto_attempt", 100000L);
        assertEquals(0L, MingmingUpdatePolicy.restoredAttempt((key,fallback) -> prefs.containsKey(key) ? prefs.get(key) : fallback));
        prefs.put("last_attempt", 120000L);
        assertEquals(120000L, MingmingUpdatePolicy.restoredAttempt((key,fallback) -> prefs.containsKey(key) ? prefs.get(key) : fallback));
        assertFalse(MingmingUpdatePolicy.available(49,49));
    }

    @Test public void nativeAudioSafetyCannotBeBypassedByStaleUiTick() {
        assertFalse(MingmingUpdatePolicy.idlePlayback(true,"paused"));
        assertFalse(MingmingUpdatePolicy.idlePlayback(false,"playing"));
        assertFalse(MingmingUpdatePolicy.idlePlayback(false,"preparing"));
        assertFalse(MingmingUpdatePolicy.idlePlayback(false,"buffering"));
        assertTrue(MingmingUpdatePolicy.idlePlayback(false,"paused"));
        assertTrue(MingmingUpdatePolicy.idlePlayback(false,"idle"));
    }

    @Test public void clockDueSafePromptOnePerVersionAndFailureRetention() {
        long now = 10000000, interval = MingmingUpdatePolicy.CHECK_INTERVAL;
        assertTrue(MingmingUpdatePolicy.due(now,0));
        assertTrue(MingmingUpdatePolicy.due(now,now+1));
        assertFalse(MingmingUpdatePolicy.due(now,now-interval+1));
        assertTrue(MingmingUpdatePolicy.due(now,now-interval));
        assertTrue(MingmingUpdatePolicy.available(48,49));
        assertTrue(MingmingUpdatePolicy.mayPrompt(true,true,false,false,now,now,48,49,48,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(true,true,false,false,now,now,48,49,49,false));
        assertTrue(MingmingUpdatePolicy.mayPrompt(true,true,false,false,now,now,48,50,49,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(false,true,false,false,now,now,48,50,49,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(true,false,false,false,now,now,48,50,49,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(true,true,true,false,now,now,48,50,49,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(true,true,false,true,now,now,48,50,49,false));
        assertFalse(MingmingUpdatePolicy.mayPrompt(true,true,false,false,now,now-interval,48,50,49,false));
        assertTrue(MingmingUpdatePolicy.available(48,50)); // failure does not withdraw valid cached version
        assertFalse(MingmingUpdatePolicy.available(50,50));
    }

    interface Throwing { void run() throws Exception; }
    private static void assertRejected(Throwing check) throws Exception {
        try { check.run(); fail("expected rejection"); } catch (IOException expected) {}
    }
}
