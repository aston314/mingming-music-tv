package com.aston.mingmingmusic;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class MingmingUpdateFilesTest {
    private static final byte[] DATA = "synthetic APK bytes for policy regression".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private static final MingmingUpdateFiles.Monitor MONITOR = new MingmingUpdateFiles.Monitor() {
        public void check() {}
        public void progress(long bytes) {}
    };
    @Test public void exactSizeDigestAndProgressRetainCandidate() throws Exception {
        File part = File.createTempFile("update-test", ".part");
        try {
            String hash = MingmingUpdateFiles.hex(MessageDigest.getInstance("SHA-256").digest(DATA));
            MingmingUpdateFiles.copyChecked(new ByteArrayInputStream(DATA),part,DATA.length,hash,MONITOR);
            assertArrayEquals(DATA,Files.readAllBytes(part.toPath()));
        } finally { part.delete(); }
    }
    @Test public void badHashTruncatedOversizedAndCancellationDiscardPartial() throws Exception {
        File part = File.createTempFile("update-test", ".part");
        String hash = MingmingUpdateFiles.hex(MessageDigest.getInstance("SHA-256").digest(DATA));
        try {
            assertBad(part,DATA.length,"wrong",MONITOR);
            assertBad(part,DATA.length+1,hash,MONITOR);
            assertBad(part,DATA.length-1,hash,MONITOR);
            AtomicInteger checks = new AtomicInteger();
            assertBad(part,DATA.length,hash,new MingmingUpdateFiles.Monitor() {
                public void check() throws IOException { if (checks.incrementAndGet() >= 3) throw new IOException("cancelled"); }
                public void progress(long bytes) {}
            });
        } finally { part.delete(); }
    }
    private static void assertBad(File part,long length,String hash,MingmingUpdateFiles.Monitor monitor) throws Exception {
        try {
            MingmingUpdateFiles.copyChecked(new ByteArrayInputStream(DATA),part,length,hash,monitor);
            fail("expected rejected candidate");
        } catch (IOException expected) { assertFalse(part.exists()); }
    }
}
