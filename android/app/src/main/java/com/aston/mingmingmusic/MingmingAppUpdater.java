package com.aston.mingmingmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Native, single-flight update workflow. Only user-confirmed downloads reach the installer. */
final class MingmingAppUpdater {
    interface PromptCheck { void result(boolean allowed); }
    interface Host {
        boolean trusted();
        boolean foreground();
        void restoreFocus();
        void allowPrompt(PromptCheck result);
    }
    private static final Object IO_LOCK = new Object();
    private static final Set<File> ACTIVE_PARTS = Collections.synchronizedSet(new HashSet<>());
    private final Activity activity;
    private final Host host;
    private final SharedPreferences preferences;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicInteger generation = new AtomicInteger();
    private final File directory, apk;
    private final MingmingUpdateTransport transport = new MingmingUpdateTransport("MingmingMusic/" + BuildConfig.VERSION_NAME);
    private volatile boolean destroyed;
    private volatile String snapshot = "{}";
    private boolean started, checking, downloading, safe, manualPrompt, promptPending, failure;
    private boolean waitingPermission;
    private long lastAttempt, lastSuccess, lastDueTick, downloaded;
    private int notifiedCode, routeIndex, routeTotal;
    private String state = "idle", message = "";
    private Manifest latest, verifiedTarget;
    private AlertDialog dialog;
    private ProgressBar progress;
    private TextView progressText;

    MingmingAppUpdater(Activity value, Host valueHost) {
        activity = value; host = valueHost;
        preferences = activity.getSharedPreferences("MingmingMusicUpdates", Activity.MODE_PRIVATE);
        directory = new File(activity.getCacheDir(), "app-updates");
        apk = new File(directory, "update.apk");
        lastAttempt = MingmingUpdatePolicy.restoredAttempt(preferences::getLong);
        lastSuccess = preferences.getLong("last_success", 0);
        notifiedCode = preferences.getInt("notified_code", 0);
        if (BuildConfig.DEBUG) { state = "unsupported"; message = "调试版不覆盖更新，请使用正式版"; }
        else {
            try { latest = parseManifest(preferences.getString("validated_manifest", "")); }
            catch (Exception ignored) { latest = null; lastSuccess = 0; }
            failure = preferences.getBoolean("check_failed", false);
            setKnownState();
            if (failure) { state = "error"; message = "上次检查失败，请稍后重试"; }
        }
        publish();
    }

    private static final class Manifest {
        final int code, minSdk;
        final long bytes;
        final String name, packageName, sha256, certificate, url, notes, json;
        Manifest(JSONObject value, String installedPackage, String[] installedSigners) throws Exception {
            if (value.getInt("schema") != 1) throw new IOException("不支持的版本信息格式");
            code = value.getInt("version_code"); minSdk = value.getInt("min_sdk"); bytes = value.getLong("size");
            name = value.getString("version_name"); packageName = value.getString("package_name");
            sha256 = value.getString("sha256").toLowerCase(Locale.ROOT);
            certificate = value.getString("signing_certificate_sha256").toLowerCase(Locale.ROOT);
            url = value.getString("download_url"); notes = value.optString("release_notes", "");
            MingmingUpdatePolicy.validateManifest(installedPackage, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
                    Build.VERSION.SDK_INT, packageName, name, code, minSdk, bytes, sha256, certificate, installedSigners, url);
            if (notes.length() > 16000) throw new IOException("版本说明过长");
            json = value.toString();
        }
    }

    private Manifest parseManifest(String json) throws Exception {
        if (json == null || json.isEmpty() || json.length() > 65536) throw new IOException("版本信息无效");
        PackageInfo installed = activity.getPackageManager().getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
        return new Manifest(new JSONObject(json), installed.packageName, signerHashes(installed.signatures));
    }

    final class Bridge {
        @JavascriptInterface public String getStatus() { return host.trusted() ? snapshot : "{}"; }
        @JavascriptInterface public void check() {
            if (host.trusted()) activity.runOnUiThread(() -> { if (host.trusted() && host.foreground()) checkNow(); });
        }
        @JavascriptInterface public void install() {
            if (host.trusted()) activity.runOnUiThread(() -> {
                if (!host.trusted() || !host.foreground() || !available() || checking || downloading || dialog != null) return;
                manualPrompt = false;
                showUpdatePrompt(latest);
            });
        }
        @JavascriptInterface public void tick(boolean allowed) {
            if (host.trusted()) activity.runOnUiThread(() -> {
                if (destroyed || !host.trusted()) return;
                safe = allowed;
                dueCheck(false);
                maybePrompt();
            });
        }
    }

    void start() {
        if (started || destroyed) return;
        started = true;
        runWorker(this::cleanupCache);
        dueCheck(true);
    }
    void resume() {
        if (destroyed) return;
        safe = false; // Fresh page safety must arrive after focus restoration.
        if (waitingPermission) {
            waitingPermission = false;
            if (Build.VERSION.SDK_INT >= 26 && activity.getPackageManager().canRequestPackageInstalls()
                    && verifiedTarget != null && verifiedTarget == latest && "ready".equals(state)) {
                // A user requested this permission. Reconfirm on a safe page, and
                // verify the cached APK again before handing it to the installer.
                manualPrompt = true;
            }
        }
        dueCheck(true);
        publish();
    }
    void pause() { safe = false; }
    private void dueCheck(boolean forceTick) {
        if (!started || destroyed || BuildConfig.DEBUG || !host.foreground() || checking || downloading
                || dialog != null || waitingPermission) return;
        long elapsed = SystemClock.elapsedRealtime();
        if (!forceTick && lastDueTick > 0 && elapsed >= lastDueTick && elapsed - lastDueTick < 60000) return;
        lastDueTick = elapsed;
        if (MingmingUpdatePolicy.due(System.currentTimeMillis(), lastAttempt)) checkNow();
    }

    private boolean available() { return latest != null && latest.code > BuildConfig.VERSION_CODE; }
    private void setKnownState() {
        state = available() ? "available" : latest != null ? "latest" : "idle";
        message = available() ? "发现新版本 " + latest.name : latest != null ? "已是最新版本" : "尚未检查更新";
    }
    private void checkNow() {
        if (destroyed || downloading || BuildConfig.DEBUG || !host.foreground() || dialog != null) return;
        if (checking) return;
        checking = true; state = "checking"; message = "正在检查更新…";
        lastAttempt = System.currentTimeMillis();
        preferences.edit().putLong("last_attempt", lastAttempt).apply();
        routeIndex = 0; routeTotal = 0; publish();
        final int epoch = generation.incrementAndGet();
        final Manifest previous = latest;
        runWorker(() -> {
            Manifest found = null; String error = "暂时无法连接更新服务，请稍后重试";
            try { found = fetchManifest(previous, epoch); } catch (Exception exception) { error = friendly(exception); }
            final Manifest result = found; final String failureText = error;
            activity.runOnUiThread(() -> {
                if (!valid(epoch)) return;
                checking = false; routeIndex = routeTotal = 0;
                failure = result == null;
                if (failure) {
                    state = "error"; message = "检查失败：" + failureText + (available() ? "（保留上次有效版本）" : "");
                    manualPrompt = false;
                    preferences.edit().putBoolean("check_failed", true).apply();
                } else {
                    latest = result;
                    if (verifiedTarget != null && (result.code != verifiedTarget.code || !result.sha256.equals(verifiedTarget.sha256))) verifiedTarget = null;
                    lastSuccess = System.currentTimeMillis();
                    preferences.edit().putString("validated_manifest", result.json)
                            .putLong("last_success", lastSuccess).putBoolean("check_failed", false).apply();
                    setKnownState();
                    if (!available()) manualPrompt = false;
                }
                publish();
                maybePrompt();
            });
        });
    }

    private String recentRoute(String kind) {
        return MingmingUpdateRoutes.recent(preferences.getString("update_route_" + kind, ""),
                preferences.getLong("update_route_time_" + kind, 0), System.currentTimeMillis());
    }

    private void rememberRoute(String kind, String origin, String source) {
        preferences.edit().putString("update_route_" + kind, MingmingUpdateRoutes.prefix(origin, source))
                .putLong("update_route_time_" + kind, System.currentTimeMillis()).apply();
    }

    private Manifest fetchManifest(Manifest previous, int epoch) throws Exception {
        String endpoint = BuildConfig.UPDATE_ENDPOINT;
        if (endpoint == null || endpoint.isEmpty()) throw new IOException("未配置更新地址");
        String origin = endpoint + (endpoint.indexOf('?') >= 0 ? "&" : "?") + "check=" + System.currentTimeMillis();
        String recent = recentRoute("manifest");
        MingmingUpdateTransport.Guard guard = () -> ensureValid(epoch);
        MingmingUpdateTransport.Work<Manifest> read = attempt -> {
            Manifest candidate = readManifest(attempt);
            if (previous != null) MingmingUpdatePolicy.rejectStale(previous.code, previous.name, previous.sha256,
                    candidate.code, candidate.name, candidate.sha256);
            return candidate;
        };
        int tried = 0, total = MingmingUpdatePolicy.PROXIES.length + 1;
        Exception failure = new IOException("暂时无法连接更新服务，请稍后重试");
        for (List<String> batch : MingmingUpdateRoutes.batches(origin, recent)) {
            ensureValid(epoch);
            routeProgress(epoch, tried, total, false, origin.equals(batch.get(0)), batch.size() > 1);
            tried += batch.size();
            try {
                List<MingmingUpdateTransport.Result<Manifest>> results;
                if (batch.size() == 1)
                    results = Collections.singletonList(transport.request(batch.get(0), guard, MingmingUpdateRoutes.MANIFEST_MS, read));
                else results = transport.batch(batch, guard, MingmingUpdateRoutes.MANIFEST_MS, true, read);
                if (!results.isEmpty()) {
                    MingmingUpdateTransport.Result<Manifest> winner = results.get(0);
                    ensureValid(epoch);
                    rememberRoute("manifest", origin, winner.source);
                    return winner.value;
                }
            } catch (Exception error) { ensureValid(epoch); failure = error; }
        }
        throw failure;
    }

    private Manifest readManifest(MingmingUpdateTransport.Attempt attempt) throws Exception {
        HttpURLConnection request = attempt.open();
        try (InputStream stream = attempt.stream(request); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = stream.read(buffer)) != -1) {
                attempt.check();
                if (output.size() + count > 65536) throw new IOException("版本信息过大");
                output.write(buffer, 0, count);
            }
            attempt.check();
            return parseManifest(output.toString("UTF-8"));
        }
    }

    private void checkPackageLength(HttpURLConnection request, long bytes) throws IOException {
        String lengthText = request.getHeaderField("Content-Length");
        if (lengthText != null && Long.parseLong(lengthText) != bytes) throw new IOException("安装包大小不匹配");
    }

    // Same GET as the full transfer; no HEAD success or header-only shortcut.
    private boolean probePackage(MingmingUpdateTransport.Attempt attempt, Manifest target) throws Exception {
        HttpURLConnection request = attempt.open();
        checkPackageLength(request, target.bytes);
        try (InputStream stream = attempt.stream(request)) {
            try { MingmingUpdateFiles.readProbe(stream, target.bytes); }
            finally { attempt.endProbeResponse(); }
        }
        attempt.check();
        return true;
    }

    private void routeProgress(int epoch, int index, int count, boolean large, boolean direct, boolean probe) {
        activity.runOnUiThread(() -> {
            if (!valid(epoch)) return;
            routeIndex = Math.min(index + 1, count); routeTotal = count;
            String prefix = index == 0 ? "正在连接" : "当前线路失败，正在尝试";
            String route = direct ? "GitHub 直连" : probe ? "可用更新代理" : "更新线路";
            message = prefix + route + "（" + routeIndex + "/" + count + "）";
            if (large) {
                downloaded = 0;
                if (progress != null) progress.setIndeterminate(true);
                if (progressText != null) progressText.setText(message);
            }
            publish();
        });
    }

    private boolean canPrompt() {
        return !destroyed && host.trusted() && dialog == null && !waitingPermission
                && MingmingUpdatePolicy.mayPrompt(safe, host.foreground(), checking || downloading, failure,
                System.currentTimeMillis(), lastSuccess, BuildConfig.VERSION_CODE, latest == null ? 0 : latest.code,
                notifiedCode, manualPrompt);
    }
    private void maybePrompt() {
        if (!canPrompt() || promptPending) return;
        Manifest target = latest;
        promptPending = true;
        host.allowPrompt(allowed -> {
            promptPending = false;
            if (!allowed || target != latest || !canPrompt()) return;
            manualPrompt = false;
            showUpdatePrompt(target);
        });
    }
    private void showUpdatePrompt(final Manifest target) {
        if (dialog != null || destroyed || !host.foreground()) return;
        AlertDialog next = new AlertDialog.Builder(activity).setTitle("发现新版本 " + target.name)
                .setMessage((target.notes.isEmpty() ? "明明音乐有新版本可以安装。" : target.notes) + "\n\n覆盖升级会保留账号和播放记录。")
                .setNegativeButton("稍后", null).setPositiveButton("立即更新", null).create();
        next.setOnShowListener(d -> {
            next.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
            next.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> beginDownload(target));
        });
        show(next);
        notifiedCode = Math.max(notifiedCode, target.code);
        preferences.edit().putInt("notified_code", notifiedCode).apply();
    }
    private void show(AlertDialog next) {
        dialog = next;
        next.setOnDismissListener(d -> {
            if (dialog == next) dialog = null;
            if (!destroyed) host.restoreFocus();
        });
        next.show();
    }
    private void beginDownload(final Manifest target) {
        if (destroyed || downloading || checking || target != latest || !available()) return;
        dismissDialog();
        downloading = true; downloaded = 0; routeIndex = routeTotal = 0; state = "downloading";
        message = "正在下载 " + target.name; publish();
        final int epoch = generation.incrementAndGet();
        LinearLayout panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * activity.getResources().getDisplayMetrics().density); panel.setPadding(pad,pad,pad,pad);
        progressText = new TextView(activity); progressText.setText("正在连接下载服务…"); progressText.setTextSize(17);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true); progress.setMax(100); panel.addView(progressText);
        panel.addView(progress, new LinearLayout.LayoutParams(-1,-2));
        AlertDialog next = new AlertDialog.Builder(activity).setTitle("下载更新").setView(panel)
                .setNegativeButton("取消", (d, which) -> cancelDownload()).create();
        next.setOnCancelListener(d -> cancelDownload());
        next.setOnShowListener(d -> next.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus());
        show(next);
        runWorker(() -> download(target, epoch));
    }

    private void cleanupCache() {
        directory.mkdirs();
        File[] files = directory.listFiles();
        long now = System.currentTimeMillis();
        if (files != null) for (File file : files) {
            if (file.getName().endsWith(".part") && !ACTIVE_PARTS.contains(file)) file.delete();
        }
        if (apk.isFile()) {
            PackageInfo info = activity.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (info == null || info.versionCode <= BuildConfig.VERSION_CODE || now < apk.lastModified()
                    || now - apk.lastModified() > MingmingUpdatePolicy.CACHE_RETENTION) apk.delete();
        }
    }
    private void download(Manifest target, int epoch) {
        File partial = new File(directory, "update-" + UUID.randomUUID() + ".part");
        ACTIVE_PARTS.add(partial);
        boolean posted = false;
        try {
            if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("无法创建更新缓存");
            if (apk.isFile() && apk.length() == target.bytes) {
                try {
                    if (target.sha256.equals(hash(apk, epoch))) {
                        verifyArchive(target, apk);
                        ensureValid(epoch);
                        postCompleted(target, epoch, null, null);
                        posted = true; return;
                    }
                } catch (Exception badCache) { ensureValid(epoch); }
            }
            ensureValid(epoch);
            if (apk.exists() && !apk.delete()) throw new IOException("无法清理旧安装包");
            String recent = recentRoute("apk");
            MingmingUpdateTransport.Guard guard = () -> ensureValid(epoch);
            int tried = 0, total = MingmingUpdatePolicy.PROXIES.length + 1;
            Exception failure = new IOException("下载暂时不可用");
            for (List<String> batch : MingmingUpdateRoutes.batches(target.url, recent)) {
                ensureValid(epoch);
                List<String> sources = new ArrayList<>();
                boolean direct = target.url.equals(batch.get(0));
                if (batch.size() == 1 && (direct || (recent + target.url).equals(batch.get(0)))) {
                    sources.add(batch.get(0));
                } else {
                    routeProgress(epoch, tried, total, true, false, true);
                    try {
                        for (MingmingUpdateTransport.Result<Boolean> result :
                                transport.batch(batch, guard, MingmingUpdateRoutes.FIRST_BYTE_MS, false,
                                        attempt -> probePackage(attempt, target))) sources.add(result.source);
                    } catch (Exception error) { ensureValid(epoch); failure = error; }
                }
                int attemptIndex = tried;
                tried += batch.size();
                for (String source : sources) {
                    ensureValid(epoch);
                    routeProgress(epoch, attemptIndex++, total, true, direct, false);
                    if (partial.exists() && !partial.delete()) throw new IOException("无法清理未完成的安装包");
                    try {
                        // Exactly one complete transfer at a time, always from byte zero.
                        transport.request(source, guard, 10 * 60 * 1000, attempt -> {
                            downloadFrom(attempt, target, partial, epoch);
                            ensureValid(epoch);
                            verifyArchive(target, partial);
                            ensureValid(epoch);
                            return Boolean.TRUE;
                        });
                        ensureValid(epoch);
                        postCompleted(target, epoch, partial, source); posted = true;
                        return;
                    } catch (Exception error) {
                        partial.delete(); ensureValid(epoch); failure = error;
                    }
                }
            }
            throw failure;
        } catch (Exception exception) {
            String text = friendly(exception);
            activity.runOnUiThread(() -> {
                if (!valid(epoch)) return;
                downloading = false; routeIndex = routeTotal = 0; state = "error"; message = "下载失败：" + text;
                dismissDialog(); publish(); showFailure(message);
            });
        } finally { if (!posted || !partial.exists()) { partial.delete(); ACTIVE_PARTS.remove(partial); } }
    }
    private void downloadFrom(MingmingUpdateTransport.Attempt attempt, Manifest target, File partial, int epoch) throws Exception {
        HttpURLConnection request = attempt.open();
        try (InputStream input = attempt.stream(request)) {
            checkPackageLength(request, target.bytes);
            MingmingUpdateFiles.copyChecked(input, partial, target.bytes, target.sha256, new MingmingUpdateFiles.Monitor() {
                private long last;
                private final MingmingUpdateRoutes.SpeedWindow speed = new MingmingUpdateRoutes.SpeedWindow();
                public void check() throws IOException { attempt.check(); }
                public void progress(long bytes) throws IOException {
                    long now = SystemClock.elapsedRealtime();
                    speed.received(bytes, now);
                    if (now - last > 250) { updateProgress(bytes, target.bytes, epoch); last = now; }
                }
            });
        }
    }
    private void postCompleted(Manifest target, int epoch, File partial, String successfulRoute) {
        activity.runOnUiThread(() -> {
            if (!valid(epoch)) { if (partial != null) { partial.delete(); ACTIVE_PARTS.remove(partial); } return; }
            // Promotion happens on the same thread as cancellation; an obsolete
            // attempt cannot replace the fixed, provider-visible verified APK.
            if (partial != null && (!partial.renameTo(apk))) {
                partial.delete(); ACTIVE_PARTS.remove(partial); downloading = false; state = "error"; message = "无法保存已验证安装包";
                dismissDialog(); publish(); showFailure(message); return;
            }
            if (partial != null) ACTIVE_PARTS.remove(partial);
            if (successfulRoute != null) rememberRoute("apk", target.url, successfulRoute);
            downloading = false; downloaded = target.bytes; routeIndex = routeTotal = 0; state = "ready";
            verifiedTarget = target; message = "安装包已验证，可以安装"; dismissDialog(); publish();
            if (host.foreground() && host.trusted()) launchInstaller(target);
        });
    }
    private void updateProgress(long bytes, long total, int epoch) {
        activity.runOnUiThread(() -> {
            if (!valid(epoch) || !downloading) return;
            downloaded = bytes; publish();
            if (progress != null) { progress.setIndeterminate(false); progress.setProgress((int)(bytes * 100 / total)); }
            if (progressText != null) progressText.setText(String.format(Locale.ROOT,
                    "已下载 %.1f / %.1f MB · %d%%", bytes / 1048576.0, total / 1048576.0, bytes * 100 / total));
        });
    }
    private void verifyArchive(Manifest target, File value) throws Exception {
        PackageManager manager = activity.getPackageManager();
        PackageInfo archive = manager.getPackageArchiveInfo(value.getPath(), PackageManager.GET_SIGNATURES);
        PackageInfo installed = manager.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNATURES);
        if (archive == null || !installed.packageName.equals(archive.packageName) || archive.versionCode <= installed.versionCode
                || archive.versionCode != target.code || !target.name.equals(archive.versionName)
                || !MingmingUpdatePolicy.sameSigners(signerHashes(installed.signatures), signerHashes(archive.signatures)))
            throw new IOException("安装包应用、版本或签名不匹配");
        if (Build.VERSION.SDK_INT >= 24 && (archive.applicationInfo == null || archive.applicationInfo.minSdkVersion != target.minSdk || archive.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT))
            throw new IOException("设备 Android 版本不满足安装要求");
    }
    private static String[] signerHashes(Signature[] signatures) throws Exception {
        if (signatures == null) return new String[0];
        String[] result = new String[signatures.length];
        for (int i = 0; i < signatures.length; i++) result[i] = MingmingUpdateFiles.hex(MessageDigest.getInstance("SHA-256").digest(signatures[i].toByteArray()));
        return result;
    }
    private String hash(File value, int epoch) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(value)) {
            byte[] buffer = new byte[32768]; int count;
            while ((count = input.read(buffer)) != -1) { ensureValid(epoch); digest.update(buffer, 0, count); }
        }
        return MingmingUpdateFiles.hex(digest.digest());
    }
    private void launchInstaller(Manifest target) {
        if (destroyed || target != verifiedTarget || !apk.isFile() || apk.length() != target.bytes || !host.foreground()) return;
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            AlertDialog permission = new AlertDialog.Builder(activity).setTitle("允许安装更新")
                    .setMessage("请在系统设置中允许明明音乐安装更新，然后返回继续安装。")
                    .setNegativeButton("稍后", null).setPositiveButton("去设置", (d, which) -> {
                        try { waitingPermission = true; activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()))); }
                        catch (Exception exception) { waitingPermission = false; message = "设备无法打开安装权限设置"; publish(); }
                    }).create();
            permission.setOnShowListener(d -> permission.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus());
            show(permission); return;
        }
        try {
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(Uri.parse("content://" + activity.getPackageName() + ".updates/apk"), "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(install);
        } catch (Exception exception) { message = "设备无法打开系统安装界面"; publish(); showFailure(message); }
    }
    private void showFailure(String text) {
        if (dialog != null || destroyed || !host.foreground()) return;
        show(new AlertDialog.Builder(activity).setTitle("更新未完成").setMessage(text).setPositiveButton("知道了", null).create());
    }
    private void cancelDownload() {
        if (!downloading) return;
        generation.incrementAndGet(); transport.cancel();
        downloading = false; downloaded = 0; routeIndex = routeTotal = 0; setKnownState(); message = "已取消下载";
        dismissDialog(); publish();
    }
    private void dismissDialog() {
        if (dialog != null) { AlertDialog old = dialog; dialog = null; old.dismiss(); }
        progress = null; progressText = null;
    }
    private void runWorker(Runnable action) {
        worker.execute(() -> { synchronized (IO_LOCK) { if (!destroyed) action.run(); } });
    }
    private boolean valid(int epoch) { return !destroyed && generation.get() == epoch; }
    private void ensureValid(int epoch) throws IOException {
        if (!valid(epoch) || Thread.currentThread().isInterrupted()) throw new IOException("更新操作已取消");
    }
    private String friendly(Exception value) {
        if (value instanceof java.net.SocketTimeoutException) return "连接超时，请稍后重试";
        if (value instanceof java.net.UnknownHostException) return "暂时无法连接更新地址";
        return value.getMessage() == null ? "网络或文件校验失败" : value.getMessage();
    }
    private void publish() {
        try {
            JSONObject value = new JSONObject();
            value.put("supported", !BuildConfig.DEBUG); value.put("current_version", BuildConfig.VERSION_NAME);
            value.put("current_code", BuildConfig.VERSION_CODE); value.put("state", state); value.put("message", message);
            value.put("available", available()); value.put("checking", checking); value.put("downloading", downloading);
            value.put("failure", failure); value.put("last_attempt", lastAttempt); value.put("last_success", lastSuccess);
            value.put("latest_version", latest == null ? "" : latest.name); value.put("latest_code", latest == null ? 0 : latest.code);
            value.put("latest_notes", latest == null ? "" : latest.notes); value.put("size", latest == null ? 0 : latest.bytes);
            value.put("route_index", routeIndex); value.put("route_total", routeTotal); value.put("downloaded", downloaded);
            snapshot = value.toString();
        } catch (Exception ignored) {}
    }
    boolean back() {
        if (dialog == null || !dialog.isShowing()) return false;
        dialog.cancel(); return true;
    }
    void destroy() {
        if (destroyed) return;
        destroyed = true; safe = false; generation.incrementAndGet();
        transport.shutdown();
        dismissDialog(); worker.shutdownNow();
    }
}
