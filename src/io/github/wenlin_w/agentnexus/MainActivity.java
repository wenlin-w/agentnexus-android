package io.github.wenlin_w.agentnexus;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

/** The AgentNexus web UI in a WebView, plus the bits a browser tab cannot do. */
public class MainActivity extends Activity {
    private static final int REQ_FILES = 1, REQ_MIC = 2, REQ_NOTIFY = 3;

    private WebView web;
    private android.widget.FrameLayout root;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingMic;
    /** True from /v1/oidc/login until the browser is back on a server page (AN-129). */
    private boolean ssoInProgress;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        CrashLog.install(this);
        if (Nexus.server(this).isEmpty()) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        NotifyService.createChannels(this);
        web = new WebView(this);
        root = Insets.wrap(this, web);
        setup(web);
        // the page restores itself from the server; WebView.saveState() is
        // not used: its bundle can pass the ~1 MB limit, and then Android
        // kills the app as soon as another screen covers it
        web.loadUrl(target(getIntent()));
        showCrashLog();
        askNotificationPermission();
        NotifyService.start(this);
        if (!askRemoveOldApp()) checkUpdate(false);
    }

    /** The app's package name before 1.1.0: to Android that one is another app. */
    private static final String OLD_PACKAGE = "top.fastercdn.agentnexus";

    /** Asks to remove the app from before 1.1.0 while it is installed: it would
     *  keep its own notification connection (every notification twice) and
     *  keep offering this version as an upgrade. */
    private boolean askRemoveOldApp() {
        try {
            getPackageManager().getPackageInfo(OLD_PACKAGE, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        new AlertDialog.Builder(this).setTitle("请卸载旧版 App")
                .setMessage("从 1.1.0 起 App 换了应用标识，手机上还装着的旧版（1.0.x）成了另一个 App：它会把每条通知再发一遍，还会一直提示升级。卸载它不影响这个新版。")
                .setPositiveButton("卸载旧版", (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + OLD_PACKAGE)));
                    } catch (ActivityNotFoundException e) {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + OLD_PACKAGE)));
                    }
                })
                .setNegativeButton("以后", null).show();
        return true;
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (web == null) return;
        if (i.getBooleanExtra("reload", false) || i.hasExtra("path")) web.loadUrl(target(i));
    }


    private Speaker speaker;

    private synchronized Speaker speaker() {
        if (speaker == null) speaker = new Speaker(this, (run, state) -> runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window.dispatchEvent(new CustomEvent('nexus-tts',{detail:{run:" + run + ",state:'" + state + "'}}))", null);
        }));
        return speaker;
    }

    @Override
    protected void onDestroy() {
        if (speaker != null) speaker.shutdown();
        super.onDestroy();
    }

    private android.net.ConnectivityManager.NetworkCallback netCallback;

    @Override
    protected void onStart() {
        super.onStart();
        netCallback = new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network n) {
                runOnUiThread(() -> {
                    if (errorView != null) retryLoad(); // the page never loaded: try again now
                    else resumePage();
                });
            }
        };
        try { getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(netCallback); } catch (Exception e) { netCallback = null; }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (netCallback != null) {
            try { getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(netCallback); } catch (Exception ignored) {}
            netCallback = null;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush(); // so the service sees a fresh login
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null && Nexus.cookie(this) != null && NotifyService.connectedSince == 0) NotifyService.kick(this);
        if (errorView != null) retryLoad();
        else resumePage();
    }

    /** Lets the page catch up: its connection may have died while the app was in the background. */
    private void resumePage() {
        if (web != null) web.evaluateJavascript("window.dispatchEvent(new Event('nexus-resume'))", null);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else moveTaskToBack(true); // keep the page (and its state) alive
    }

    // ---------- the page didn't load ----------

    private boolean mainFailed;
    private String failedUrl;
    private android.view.View errorView;
    private android.widget.TextView errorText;
    private android.widget.Button retryButton;

    /** Covers the WebView's error page with what went wrong and a way to load again. */
    private void showLoadError(String url, String why) {
        if (root == null || isFinishing()) return;
        failedUrl = url;
        String host = Nexus.normalize(url); // the page that failed: the server, or the sign-in provider
        if (host.isEmpty()) host = Nexus.server(this);
        String msg = "打不开 " + host + "\n（" + why + "）\n\n请检查网络；网络恢复后会自动重新加载。";
        if (errorView != null) {
            errorText.setText(msg);
            retryButton.setEnabled(true);
            retryButton.setText("重新加载");
            return;
        }
        boolean night = Insets.night(this);
        int fg = night ? 0xffe6e8eb : 0xff1f2328, muted = night ? 0xff9aa1ab : 0xff59636e;
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setPadding(pad, pad, pad, pad);
        box.setBackgroundColor(night ? 0xff171a20 : 0xffffffff);
        box.setClickable(true); // nothing reaches the error page below
        android.widget.TextView title = new android.widget.TextView(this);
        title.setText("连不上主服务");
        title.setTextSize(20);
        title.setTextColor(fg);
        title.setGravity(android.view.Gravity.CENTER);
        errorText = new android.widget.TextView(this);
        errorText.setText(msg);
        errorText.setTextSize(14);
        errorText.setTextColor(muted);
        errorText.setGravity(android.view.Gravity.CENTER);
        errorText.setPadding(0, pad / 2, 0, pad);
        retryButton = new android.widget.Button(this);
        retryButton.setText("重新加载");
        retryButton.setOnClickListener(v -> retryLoad());
        android.widget.Button change = new android.widget.Button(this);
        change.setText("更换服务器");
        change.setOnClickListener(v -> startActivity(new Intent(this, SetupActivity.class)));
        box.addView(title);
        box.addView(errorText);
        box.addView(retryButton);
        box.addView(change);
        errorView = box;
        root.addView(box, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    private void hideLoadError() {
        if (errorView == null) return;
        root.removeView(errorView);
        errorView = null;
        errorText = null;
        retryButton = null;
        failedUrl = null;
    }

    private void retryLoad() {
        if (web == null || errorView == null || !retryButton.isEnabled()) return;
        retryButton.setEnabled(false);
        retryButton.setText("正在加载…");
        String url = failedUrl;
        web.loadUrl(url != null && !url.isEmpty() ? url : target(getIntent()));
    }

    private String target(Intent i) {
        String path = i == null ? null : i.getStringExtra("path");
        if (path == null || !path.startsWith("/")) path = "/";
        return Nexus.server(this) + path;
    }

    /** What made the app stop last time, for the user to copy and report. */
    private void showCrashLog() {
        final String log = CrashLog.take(this);
        if (log == null) return;
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText(log);
        tv.setTextIsSelectable(true);
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, 0);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("App 上次运行时出了问题")
                .setMessage("把下面的信息复制给开发者，可以帮忙找到原因：")
                .setView(sv)
                .setPositiveButton("复制", (d, w) -> {
                    android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("AgentNexus crash", log));
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null).show();
    }

    private void setup(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " " + Nexus.userAgent());
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false);
        w.addJavascriptInterface(new Bridge(), "AgentNexusApp");

        w.setWebViewClient(new WebViewClient() {
            // The page runs in a separate renderer process, which Android may
            // kill (e.g. while another screen covers the app). Unhandled, that
            // takes the whole app down; instead put in a fresh WebView.
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail d) {
                CrashLog.append(MainActivity.this, "网页渲染进程退出（" + (d.didCrash() ? "崩溃" : "被系统回收") + "），已重新加载");
                android.view.ViewGroup parent = (android.view.ViewGroup) view.getParent();
                if (parent != null) parent.removeView(view);
                view.destroy();
                if (view != web || parent == null || isFinishing() || isDestroyed()) return true;
                web = new WebView(MainActivity.this);
                setup(web);
                parent.addView(web, new android.widget.FrameLayout.LayoutParams(-1, -1));
                if (errorView != null) errorView.bringToFront();
                web.loadUrl(target(getIntent()));
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String url = u.toString();
                boolean onServer = Nexus.normalize(url).equals(Nexus.server(MainActivity.this));
                // AN-129: an external sign-in provider (OIDC / SSO) has to run in
                // this WebView — the callback sets the session cookie here, where
                // the app and its notification service read it; an external
                // browser would keep the cookie to itself. While signing in (nobody
                // logged in yet, or a /v1/oidc/… page started the flow) the
                // provider's pages stay inside; once logged in and back on the
                // server, other sites open in the browser as before. The rules are
                // in WebViewNav (tested on a plain JVM).
                int how = WebViewNav.decide(url, req.isForMainFrame(), onServer,
                        Nexus.cookie(MainActivity.this) != null, ssoInProgress);
                if (how == WebViewNav.EXTERNAL) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException ignored) {}
                    return true;
                }
                if (req.isForMainFrame()) { // a subframe of the provider's page doesn't change the flow
                    if (onServer) noteServerPage(url);
                    else ssoInProgress = true;
                }
                return false;
            }

            /** A server page: /v1/oidc/… is the sign-in flow, any other page ends it. */
            private void noteServerPage(String url) {
                ssoInProgress = WebViewNav.oidcPage(url);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (view != web) return;
                mainFailed = false;
                if (Nexus.normalize(url).equals(Nexus.server(MainActivity.this))) noteServerPage(url);
            }

            // The page itself couldn't be loaded (no network, the server
            // down or restarting): WebView shows a bare error page with no
            // way out, so cover it with one that can load again.
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, android.webkit.WebResourceError err) {
                if (view != web || !req.isForMainFrame()) return;
                mainFailed = true;
                showLoadError(req.getUrl().toString(), String.valueOf(err.getDescription()));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest req, android.webkit.WebResourceResponse resp) {
                if (view != web || !req.isForMainFrame() || resp.getStatusCode() < 500) return;
                mainFailed = true;
                showLoadError(req.getUrl().toString(), "HTTP " + resp.getStatusCode());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (view == web && !mainFailed) hideLoadError();
                CookieManager.getInstance().flush();
                if (Nexus.cookie(MainActivity.this) != null && NotifyService.connectedSince == 0) NotifyService.kick(MainActivity.this);
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                String[] types = params.getAcceptTypes();
                if (types != null && types.length > 0 && !types[0].isEmpty()) pick.putExtra(Intent.EXTRA_MIME_TYPES, types);
                try {
                    startActivityForResult(Intent.createChooser(pick, "选择文件"), REQ_FILES);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest req) {
                boolean mic = false;
                for (String r : req.getResources()) if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) mic = true;
                if (!mic) { req.deny(); return; }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    req.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                } else {
                    pendingMic = req;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                }
            }
        });

        w.setDownloadListener((url, ua, disposition, mime, length) -> {
            try {
                String name = URLUtil.guessFileName(url, disposition, mime);
                DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                        .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
                        .addRequestHeader("User-Agent", ua)
                        .setTitle(name)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                Toast.makeText(this, "开始下载：" + name, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "下载失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        if (req != REQ_FILES || fileCallback == null) { super.onActivityResult(req, result, data); return; }
        Uri[] uris = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                uris = new Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < uris.length; i++) uris[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                uris = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(uris);
        fileCallback = null;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req == REQ_MIC && pendingMic != null) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) pendingMic.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else pendingMic.deny();
            pendingMic = null;
        } else if (req == REQ_NOTIFY) {
            askBatteryOnce();
        }
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        } else {
            askBatteryOnce();
        }
    }

    /** Without this, many phones stop the background connection after a while. */
    private void askBatteryOnce() {
        if (Nexus.prefs(this).getBoolean("askedBattery", false) || ignoringBattery()) return;
        Nexus.prefs(this).edit().putBoolean("askedBattery", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("保持后台连接")
                .setMessage("为了在锁屏和后台也能收到授权请求，请允许 AgentNexus 不受电池优化限制。部分手机还需要在系统设置里允许「自启动」。")
                .setPositiveButton("去设置", (d, w) -> openBatterySettings())
                .setNegativeButton("以后再说", null)
                .show();
    }

    private boolean ignoringBattery() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void openBatterySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void openNotificationSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    /** Looks for a newer app release (at most once a day unless asked). */
    private void checkUpdate(boolean manual) {
        long last = Nexus.prefs(this).getLong("updateChecked", 0);
        if (!manual && System.currentTimeMillis() - last < 24 * 3600 * 1000L) return;
        new Thread(() -> {
            String msg = null, apk = null, ver = null;
            try {
                String body = Nexus.getText(this, "/v1/releases/android" + (manual ? "?refresh=1" : ""));
                JSONObject latest = body == null ? null : new JSONObject(body).optJSONObject("latest");
                Nexus.prefs(this).edit().putLong("updateChecked", System.currentTimeMillis()).apply();
                if (latest == null) msg = body == null ? "需要先登录" : "还没有发布过 App 的版本";
                else {
                    ver = latest.optString("version");
                    if (SseReader.compareVersions(ver, Nexus.VERSION) > 0) apk = latest.optString("apkUrl");
                    else msg = "已是最新版 " + Nexus.VERSION;
                }
            } catch (Exception e) {
                msg = "检查更新失败：" + e.getMessage();
            }
            final String m = msg, url = apk, v = ver;
            runOnUiThread(() -> {
                if (url != null && !isFinishing()) {
                    new AlertDialog.Builder(this).setTitle("App 有新版本 " + v)
                            .setMessage("当前 " + Nexus.VERSION + "。下载安装包后点开即可升级（需要允许安装未知来源应用）。")
                            .setPositiveButton("下载", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))))
                            .setNegativeButton("以后", null).show();
                } else if (manual && m != null) {
                    Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                }
            });
        }, "nexus-update").start();
    }

    /** window.AgentNexusApp in the page. Called on a WebView thread. */
    private class Bridge {
        /** Read text aloud; see Speaker. Returns the run id the nexus-tts event will carry. */
        @JavascriptInterface public int speak(String json) { return speaker().speak(json); }
        @JavascriptInterface public void stopSpeaking() { if (speaker != null) speaker.stop(); }

    @JavascriptInterface public String version() { return Nexus.VERSION; }

        @JavascriptInterface public String status() {
            try {
                return new JSONObject()
                        .put("version", Nexus.VERSION)
                        .put("server", Nexus.server(MainActivity.this))
                        .put("state", NotifyService.state)
                        .put("connected", NotifyService.connectedSince > 0)
                        .put("notifications", Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                        .put("battery", ignoringBattery())
                        .toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface public void openNotificationSettings() { runOnUiThread(MainActivity.this::openNotificationSettings); }
        @JavascriptInterface public void openBatterySettings() { runOnUiThread(MainActivity.this::openBatterySettings); }
        @JavascriptInterface public void checkUpdate() { runOnUiThread(() -> MainActivity.this.checkUpdate(true)); }
        @JavascriptInterface public void reconnect() { NotifyService.kick(MainActivity.this); }
        @JavascriptInterface public void changeServer() {
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, SetupActivity.class)));
        }
    }
}
