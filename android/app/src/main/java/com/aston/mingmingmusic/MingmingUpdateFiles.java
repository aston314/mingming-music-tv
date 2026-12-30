package com.aston.mingmingmusic;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Locale;

/** A candidate is complete only if all bounded bytes and the digest match metadata. */
final class MingmingUpdateFiles {
    interface Monitor {
        void check() throws IOException;
        void progress(long bytes) throws IOException;
    }
    static void readProbe(InputStream input, long bytes) throws IOException {
        int expected = (int) Math.min(bytes, MingmingUpdateRoutes.PROBE_BYTES);
        if (expected < 4) throw new IOException("安装包大小不匹配");
        byte[] prefix = new byte[expected];
        int total = 0;
        while (total < expected) {
            int count = input.read(prefix, total, expected - total);
            if (count < 0) throw new IOException("更新线路未返回完整探测数据");
            if (count > 0) total += count;
        }
        if (prefix[0] != 'P' || prefix[1] != 'K' || prefix[2] != 3 || prefix[3] != 4)
            throw new IOException("更新线路没有返回安装包数据");
    }
    static void copyChecked(InputStream input, File partial, long bytes, String expectedHash, Monitor monitor) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        boolean complete = false;
        try {
            monitor.check();
            if (bytes <= 0 || bytes > MingmingUpdatePolicy.MAX_APK_BYTES) throw new IOException("安装包大小无效");
            try (FileOutputStream output = new FileOutputStream(partial)) {
                byte[] buffer = new byte[32768]; long total = 0; int count;
                while ((count = input.read(buffer)) != -1) {
                    monitor.check();
                    total += count;
                    if (total > bytes) throw new IOException("安装包超过版本信息大小");
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    monitor.progress(total);
                }
                monitor.check();
                if (total != bytes) throw new IOException("安装包下载不完整");
            }
            if (partial.length() != bytes || !expectedHash.equals(hex(digest.digest()))) throw new IOException("安装包校验失败");
            monitor.check();
            complete = true;
        } finally { if (!complete) partial.delete(); }
    }
    static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
    private MingmingUpdateFiles() {}
}
