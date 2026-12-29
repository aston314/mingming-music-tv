package com.aston.mingmingmusic;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.JavascriptInterface;
import android.widget.FrameLayout;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile WebView web;
    private volatile boolean ready, destroyed;
    private boolean explicitExit;
    private boolean backPending;
    private AlertDialog exitDialog;
    private volatile int startupGeneration;
    private Thread startupWorker;
    private FrameLayout root;
    private StartupView startup;
    private MingmingAppUpdater appUpdater;
    private boolean activityForeground;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        immersive();
        root = new FrameLayout(this);
        startup = new StartupView(this, new Runnable() { @Override public void run() { restartStartup(); } });
        root.addView(startup, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        startCoreService();
        waitForCore();
    }
    private void immersive() { getWindow().getDecorView().setSystemUiVisibility(5894); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        immersive();
        if (web != null && !destroyed) {
            web.requestFocus();
            web.evaluateJavascript("window.MingmingTVForeground&&window.MingmingTVForeground()", null);
        } else if (!destroyed && !ready) {
            startCoreService();
            waitForCore();
        }
    }
    private void restartStartup() {
        ready = false;
        if (appUpdater != null) { appUpdater.destroy(); appUpdater = null; }
        if (web != null) { root.removeView(web); web.destroy(); web = null; }
        startup.setVisibility(View.VISIBLE); startup.setStatus("正在准备音乐服务", true);
        startCoreService();
        waitForCore();
    }
    private void startCoreService() {
        Intent intent = new Intent(this, CoreService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
    }
    private void waitForCore() {
        final int generation = ++startupGeneration;
        if (startupWorker != null) startupWorker.interrupt();
        startupWorker = new Thread(new Runnable() { @Override public void run() {
            long until = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < until && !Thread.currentThread().isInterrupted()) {
                final CoreEndpoint endpoint = CoreService.endpoint();
                if (endpoint != null && check(endpoint)) {
                    handler.post(new Runnable() { @Override public void run() {
                        if (!destroyed && generation == startupGeneration) load(endpoint);
                    } });
                    return;
                }
                try { Thread.sleep(200); } catch (InterruptedException ignored) { return; }
            }
            handler.post(new Runnable() { @Override public void run() {
                if (!destroyed && generation == startupGeneration) startup.setStatus("音乐服务启动失败，请重试", false);
            } });
        } }, "mingming-wait");
        startupWorker.start();
    }
    private boolean check(CoreEndpoint endpoint) { HttpURLConnection c = null; try { c = (HttpURLConnection) new URL(endpoint.url + "health").openConnection(); c.setConnectTimeout(1000); c.setReadTimeout(1000); return c.getResponseCode() == 200; } catch (Exception e) { return false; } finally { if (c != null) c.disconnect(); } }
    @SuppressLint("SetJavaScriptEnabled") private void load(final CoreEndpoint endpoint) {
        startup.setStatus("正在加载音乐界面", true);
        if (appUpdater != null) { appUpdater.destroy(); appUpdater = null; }
        web = new WebView(this);
        final WebView page = web;
        final int generation = startupGeneration;
        web.setBackgroundColor(Color.rgb(16, 23, 19)); web.setFocusable(true); web.setFocusableInTouchMode(true);
        web.getSettings().setJavaScriptEnabled(true); web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false); web.getSettings().setAllowContentAccess(false);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new MusicBridge(), "MingmingNativePlayer");
        web.addJavascriptInterface(new AppBridge(), "MingmingTVApp");
        web.addJavascriptInterface(new MingmingTVPreferences(this), "MingmingTVPreferences");
        appUpdater = new MingmingAppUpdater(this, new MingmingAppUpdater.Host() {
            @Override public boolean trusted() { return ready && !destroyed && web == page && startupGeneration == generation; }
            @Override public boolean foreground() { return activityForeground && !isFinishing(); }
            @Override public void restoreFocus() { if (trusted()) { page.requestFocus(); immersive(); } }
            @Override public void allowPrompt(MingmingAppUpdater.PromptCheck result) {
                if (!trusted() || !foreground() || !updatePromptSafeNative()) { result.result(false); return; }
                page.evaluateJavascript("typeof window.MingmingTVUpdatePromptSafe==='function'&&window.MingmingTVUpdatePromptSafe()===true",
                        value -> result.result("true".equals(value) && trusted() && foreground() && updatePromptSafeNative()));
            }
        });
        web.addJavascriptInterface(appUpdater.new Bridge(), "MingmingTVUpdates");
        web.setWebViewClient(new WebViewClient() {
            private boolean failed;
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) { return !url.startsWith(endpoint.url); }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame() && page == web && !destroyed) { failed = true; startup.setStatus("音乐界面加载失败，请重试", false); }
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (failed || destroyed || page != web || generation != startupGeneration) return;
                ready = true; startup.pauseAnimation(); startup.setVisibility(View.GONE); view.requestFocus(); immersive(); if (appUpdater != null) appUpdater.start();
            }
        });
        root.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        web.loadUrl(endpoint.url);
        handler.postDelayed(new Runnable() { @Override public void run() {
            if (!destroyed && generation == startupGeneration && !ready && page == web) startup.setStatus("音乐界面加载超时，请重试", false);
        } }, 30000);
    }
    private boolean updatePromptSafeNative() {
        if (exitDialog != null || backPending || !hasWindowFocus()) return false;
        try {
            JSONObject value = new JSONObject(CoreService.playbackState());
            String playback = value.optString("state");
            return MingmingUpdatePolicy.idlePlayback(value.optBoolean("wantPlay"), playback);
        } catch (Exception unknown) { return false; }
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (exitDialog != null) return super.dispatchKeyEvent(event);
        if (isBackKeyCode(code)) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) onBackPressed();
            return true;
        }
        if (ready && web != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                web.evaluateJavascript("window.MingmingTVKey&&window.MingmingTVKey(" + code + ");", null);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
    static boolean isBackKeyCode(int code) { return code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE; }
    private static final class MusicBridge {
        @JavascriptInterface public String read() { return CoreService.playbackState(); }
        @JavascriptInterface public void command(String operation, String payload) { CoreService.playerCommand(operation, payload); }
    }
    private final class AppBridge {
        @JavascriptInterface public void exit() {
            runOnUiThread(new Runnable() { @Override public void run() {
                if (destroyed) return;
                confirmExit();
            } });
        }
    }
    @Override public void onBackPressed() {
        if (destroyed || explicitExit || backPending) return;
        if (exitDialog != null) { exitDialog.cancel(); return; }
        if (appUpdater != null && appUpdater.back()) return;
        if (!ready || web == null) { showExitConfirmation(); return; }
        backPending = true;
        web.evaluateJavascript("window.MingmingTVBack?window.MingmingTVBack():false", new ValueCallback<String>() {
            @Override public void onReceiveValue(String handled) {
                backPending = false;
                if (!destroyed && !explicitExit && !"true".equals(handled)) showExitConfirmation();
            }
        });
    }
    private void showExitConfirmation() {
        if (exitDialog != null || destroyed || explicitExit) return;
        exitDialog = new AlertDialog.Builder(this)
            .setTitle("退出" + getString(com.aston.mingmingmusic.R.string.app_name) + "？")
            .setNegativeButton("取消", null)
            .setPositiveButton("退出", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface dialog, int which) { confirmExit(); }
            }).create();
        exitDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) {
                exitDialog = null;
                if (!destroyed && !explicitExit) { immersive(); if (web != null) web.requestFocus(); }
            }
        });
        exitDialog.show();
        exitDialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
    private void confirmExit() {
        if (destroyed || explicitExit) return;
        explicitExit = true;
        // Stop and checkpoint the player before tearing down the Activity.
        CoreService.exitPlayback();
        finish();
    }
    private void cancelPhoneInput() {
        final CoreEndpoint endpoint = CoreService.endpoint();
        if (endpoint == null) return;
        new Thread(new Runnable() { public void run() {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(endpoint.url + "api/scan/cancel").openConnection();
                connection.setRequestMethod("POST"); connection.setConnectTimeout(1500); connection.setReadTimeout(1500);
                connection.setDoOutput(true); connection.getOutputStream().close(); connection.getResponseCode();
            } catch (Exception ignored) {} finally { if (connection != null) connection.disconnect(); }
        } }, "mingming-phone-cancel").start();
    }
    @Override protected void onResume() { super.onResume(); activityForeground = true; immersive(); if (startup != null) startup.resumeAnimation(); if (appUpdater != null) appUpdater.resume(); if (web != null) { web.onResume(); web.evaluateJavascript("window.MingmingTVForeground&&window.MingmingTVForeground()", null); } }
    @Override protected void onPause() { activityForeground = false; if (appUpdater != null) appUpdater.pause(); cancelPhoneInput(); CoreService.backgroundPlayback(); if (startup != null) startup.pauseAnimation(); if (web != null) { web.evaluateJavascript("window.MingmingTVBackground&&window.MingmingTVBackground()", null); web.onPause(); } super.onPause(); }
    @Override protected void onDestroy() { destroyed = true; activityForeground = false; if (appUpdater != null) appUpdater.destroy(); startupGeneration++; if (startupWorker != null) startupWorker.interrupt(); handler.removeCallbacksAndMessages(null); if (exitDialog != null) exitDialog.dismiss(); if (startup != null) startup.pauseAnimation(); if (web != null) { web.destroy(); web = null; } if (explicitExit) CoreService.exitPlayback(); super.onDestroy(); }
}
