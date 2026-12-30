package com.aston.mingmingmusic;

import org.junit.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class MingmingUpdateRoutesTest {
    private static final String ORIGIN = "https://github.com/aston314/mingming-music-tv/releases/latest/download/update.json";
    private static final String[] P = MingmingUpdatePolicy.PROXIES;

    @Test public void coldAndRememberedProxyOrderNeverPromotesDirect() {
        assertEquals(Arrays.asList(Arrays.asList(P[0]+ORIGIN,P[1]+ORIGIN),
                Arrays.asList(P[2]+ORIGIN,P[3]+ORIGIN),Arrays.asList(ORIGIN)),
                MingmingUpdateRoutes.batches(ORIGIN,""));
        List<List<String>> warm = MingmingUpdateRoutes.batches(ORIGIN,P[2]);
        assertEquals(Arrays.asList(P[2]+ORIGIN),warm.get(0));
        List<String> flattened = new ArrayList<>();
        for (List<String> batch : warm) { assertTrue(batch.size() <= 2); flattened.addAll(batch); }
        assertEquals(5,flattened.size());
        assertEquals(ORIGIN,flattened.get(4));
        for (String proxy : P) assertEquals(1,java.util.Collections.frequency(flattened,proxy+ORIGIN));
        assertEquals("",MingmingUpdateRoutes.prefix(ORIGIN,ORIGIN));
        assertEquals(P[2],MingmingUpdateRoutes.prefix(ORIGIN,P[2]+ORIGIN));
    }

    @Test public void validatedMemoryExpiresAndIgnoresUnknownOrFutureRoutes() {
        long now = 100000000;
        assertEquals(P[1],MingmingUpdateRoutes.recent(P[1],now-1,now));
        assertEquals("",MingmingUpdateRoutes.recent(P[1],now-MingmingUpdateRoutes.ROUTE_MEMORY_MS,now));
        assertEquals("",MingmingUpdateRoutes.recent(P[1],now+1,now));
        assertEquals("",MingmingUpdateRoutes.recent("https://unknown.invalid/",now,now));
        assertEquals("",MingmingUpdateRoutes.recent("",now,now));
    }

    @Test public void onlySustainedLowSpeedFailsAndNewWindowAllowsRecovery() throws Exception {
        MingmingUpdateRoutes.SpeedWindow slow = new MingmingUpdateRoutes.SpeedWindow();
        slow.received(0,0); slow.received(1,9999);
        try { slow.received(2,10000); fail("slow route"); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("低速")); }
        MingmingUpdateRoutes.SpeedWindow fast = new MingmingUpdateRoutes.SpeedWindow();
        fast.received(0,0);
        fast.received(16*1024*10,10000);
        fast.received(16*1024*10+16*1024*10,20000);
    }
}
