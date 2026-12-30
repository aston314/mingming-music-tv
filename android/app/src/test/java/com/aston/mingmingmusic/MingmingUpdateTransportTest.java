package com.aston.mingmingmusic;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class MingmingUpdateTransportTest {
    private static final String ORIGIN = "https://github.com/aston314/mingming-music-tv/releases/latest/download/update.json";
    private static final String[] P = MingmingUpdatePolicy.PROXIES;
    private static final byte[] VALID = "validated fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    static class Connection extends HttpURLConnection {
        final InputStream stream;
        final AtomicBoolean disconnected = new AtomicBoolean();
        final Runnable closed;
        int code = 200;
        String redirect;
        Connection(URL url, InputStream stream, Runnable closed) { super(url); this.stream=stream; this.closed=closed; }
        @Override public void connect() {}
        @Override public void disconnect() { if (disconnected.compareAndSet(false,true)) closed.run(); }
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() { return code; }
        @Override public String getHeaderField(String name) { return "Location".equals(name) ? redirect : null; }
        @Override public InputStream getInputStream() { return stream; }
    }

    private static String validatedBody(MingmingUpdateTransport.Attempt attempt) throws Exception {
        try (InputStream in = attempt.stream(attempt.open())) {
            byte[] bytes = new byte[64]; int n = in.read(bytes);
            if (n != VALID.length || !Arrays.equals(Arrays.copyOf(bytes,n),VALID) || in.read()!=-1)
                throw new IOException("invalid manifest");
            return "ok";
        }
    }

    @Test public void malformedOrEmptyBodyContinuesToMiddleProxyAndNoDirect() throws Exception {
        List<String> visited = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger active = new AtomicInteger(), max = new AtomicInteger();
        MingmingUpdateTransport t = new MingmingUpdateTransport("test",url -> {
            visited.add(url.toString()); int count=active.incrementAndGet(); max.accumulateAndGet(count,Math::max);
            byte[] bytes = url.toString().startsWith(P[2]) ? VALID : new byte[0];
            return new Connection(url,new ByteArrayInputStream(bytes),active::decrementAndGet);
        });
        try {
            String winner=null;
            for (List<String> batch : MingmingUpdateRoutes.batches(ORIGIN,"")) {
                List<MingmingUpdateTransport.Result<String>> results=t.batch(batch,()->{},1000,true,MingmingUpdateTransportTest::validatedBody);
                if (!results.isEmpty()) { winner=results.get(0).source; break; }
            }
            assertEquals(P[2]+ORIGIN,winner);
            assertFalse(visited.contains(ORIGIN));
            assertTrue(max.get()<=2);
        } finally { t.shutdown(); }
    }

    @Test public void onlyAfterAllProxiesFailDirectCanSucceed() throws Exception {
        List<String> visited = Collections.synchronizedList(new ArrayList<>());
        MingmingUpdateTransport t = new MingmingUpdateTransport("test",url -> {
            visited.add(url.toString());
            return new Connection(url,new ByteArrayInputStream(url.toString().equals(ORIGIN)?VALID:new byte[0]),()->{});
        });
        try {
            String winner=null;
            for (List<String> batch : MingmingUpdateRoutes.batches(ORIGIN,"")) {
                List<MingmingUpdateTransport.Result<String>> results=t.batch(batch,()->{},1000,true,MingmingUpdateTransportTest::validatedBody);
                if (!results.isEmpty()) { winner=results.get(0).source; break; }
            }
            assertEquals(ORIGIN,winner);
            assertEquals(5,visited.size()); assertEquals(ORIGIN,visited.get(4));
        } finally { t.shutdown(); }
    }

    @Test public void validBodyCancelsLosingConnectionAndRedirectCannotEscapeAllowlist() throws Exception {
        CountDownLatch slowStarted=new CountDownLatch(1), disconnected=new CountDownLatch(1);
        MingmingUpdateTransport t = new MingmingUpdateTransport("test",url -> {
            if (url.toString().startsWith(P[0])) {
                InputStream slow = new InputStream() {
                    @Override public int read() throws IOException {
                        slowStarted.countDown();
                        try { if(!disconnected.await(4,TimeUnit.SECONDS)) throw new IOException("fixture stalled"); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        throw new IOException("cancelled");
                    }
                };
                return new Connection(url,slow,disconnected::countDown);
            }
            if (url.toString().startsWith(P[1])) {
                try { if(!slowStarted.await(2,TimeUnit.SECONDS)) throw new IOException("slow route not started"); }
                catch(InterruptedException e){ Thread.currentThread().interrupt(); throw new IOException(e); }
                return new Connection(url,new ByteArrayInputStream(VALID),()->{});
            }
            Connection redirect = new Connection(url,new ByteArrayInputStream(VALID),()->{});
            redirect.code=302; redirect.redirect="https://not-trusted.invalid/update.json"; return redirect;
        });
        try {
            List<MingmingUpdateTransport.Result<String>> results=t.batch(Arrays.asList(P[0]+ORIGIN,P[1]+ORIGIN),
                    ()->{},3000,true,MingmingUpdateTransportTest::validatedBody);
            assertEquals(P[1]+ORIGIN,results.get(0).source);
            assertTrue(disconnected.await(2,TimeUnit.SECONDS));
            try { t.request(ORIGIN,()->{},1000,MingmingUpdateTransportTest::validatedBody); fail("untrusted redirect"); }
            catch(IOException expected) { assertTrue(expected.getMessage().contains("不可信")); }
            AtomicBoolean canceled=new AtomicBoolean(true);
            try { t.batch(Arrays.asList(P[0]+ORIGIN),()->{if(canceled.get())throw new IOException("cancelled");},
                    1000,true,MingmingUpdateTransportTest::validatedBody); fail("operation cancelled"); }
            catch(IOException expected){ assertEquals("cancelled",expected.getMessage()); }
        } finally { t.shutdown(); }
    }
}
