package app.dalsum;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 화면 하나짜리 앱. 화면 자체는 assets/www 안의 웹 화면이고, 이 클래스는 그것을 담는 그릇이다.
 * 웹 화면은 가상의 주소(https://appassets.androidplatform.net/)로 불러오지만 실제로는
 * 앱 안의 파일만 읽는다. 그 밖의 주소는 모두 막는다.
 */
public class MainActivity extends Activity {
    static final String TAG = "dalsum";
    static final String HOST = "appassets.androidplatform.net";
    static final String START = "https://" + HOST + "/index.html";
    static final int REQ_FILE = 11, REQ_EXPORT = 12, REQ_NOTIF = 13;

    /** 서비스·알림 버튼이 화면에 말을 걸 때 쓰는 현재 화면. 화면이 닫히면 비운다. */
    static volatile MainActivity current;

    WebView web;
    Bridge bridge;
    final Handler ui = new Handler(Looper.getMainLooper());
    private ValueCallback<Uri[]> fileCb;
    private OnBackInvokedCallback backCallback;
    private String exportText;
    private int notifCb;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // targetSdk 36에서는 예측 뒤로 가기가 기본이라 onBackPressed가 불리지 않을 수 있다.
        // 기기 뒤로 가기(버튼·제스처)를 콜백으로 직접 받아 화면 안 뒤로 가기로 넘긴다.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            backCallback = new OnBackInvokedCallback() {
                @Override public void onBackInvoked() { handleBack(0); }
            };
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
        current = this;
        Reminders.ensureChannels(this);
        Reminders.schedule(this);
        bridge = new Bridge(this);
        buildWeb();
    }

    private void buildWeb() {
        try {
            WebView.setWebContentsDebuggingEnabled(false);
            web = new WebView(this);
        } catch (RuntimeException | LinkageError e) {
            // 기기의 'Android 시스템 WebView'가 꺼져 있거나 업데이트 중이면 웹 화면을 만들 수 없다.
            // 앱이 꺼지는 대신 무슨 일인지, 어떻게 하면 되는지 알려 준다.
            Log.e(TAG, "webview", e);
            web = null;
            showWebViewMissing();
            return;
        }
        web.setBackgroundColor(0xFF0D0C11);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); // 종소리·배경음을 손대지 않아도 이어 틀 수 있게
        s.setTextZoom(100);                            // 기기 글자 크기 설정이 화면 배치를 깨지 않게
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setAllowFileAccess(false);
        // 백업 파일을 고를 때 받은 주소(content://)를 읽을 수 있게 둔다. 화면이 그런 주소를 직접 불러오는 일은
        // 아래 Client.shouldInterceptRequest 가 모두 막는다.
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(false);               // 인터넷을 쓰지 않으므로 필요 없다
        web.addJavascriptInterface(bridge, "DalsumNative");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());
        setContentView(web, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.loadUrl(START);
    }

    private void showWebViewMissing() {
        TextView t = new TextView(this);
        t.setText(R.string.webview_missing);
        t.setTextColor(0xFFE9ECF5);
        t.setTextSize(16);
        t.setLineSpacing(0, 1.45f);
        t.setGravity(Gravity.CENTER);
        int pad = (int) (32 * getResources().getDisplayMetrics().density);
        t.setPadding(pad, pad, pad, pad);
        t.setBackgroundColor(0xFF0D0C11);
        setContentView(t, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ───────────── 웹 화면에 파일 내주기 ─────────────

    private static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
        switch (ext) {
            case "html": return "text/html";
            case "js": return "text/javascript";
            case "css": return "text/css";
            case "json": return "application/json";
            case "webmanifest": return "application/manifest+json";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "webp": return "image/webp";
            case "jpg": case "jpeg": return "image/jpeg";
            case "ico": return "image/x-icon";
            case "woff2": return "font/woff2";
            case "txt": return "text/plain";
            default: return "application/octet-stream";
        }
    }

    private static WebResourceResponse empty(int code, String reason) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason, new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }

    private WebResourceResponse asset(String path) {
        if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
        if (path.contains("..")) return empty(404, "Not Found");
        String rel = "www" + path;
        try {
            InputStream in = getAssets().open(rel, AssetManager.ACCESS_STREAMING);
            String mime = mimeOf(rel);
            boolean text = mime.startsWith("text/") || mime.contains("json") || mime.contains("svg");
            Map<String, String> h = new HashMap<String, String>();
            h.put("Cache-Control", "no-cache");
            h.put("X-Content-Type-Options", "nosniff");
            return new WebResourceResponse(mime, text ? "utf-8" : null, 200, "OK", h, in);
        } catch (IOException e) {
            return empty(404, "Not Found");
        }
    }

    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            String scheme = u.getScheme();
            if ("https".equals(scheme) && HOST.equals(u.getHost())) return asset(u.getPath());
            if ("data".equals(scheme) || "blob".equals(scheme)) return null;
            return empty(403, "Blocked"); // 앱 밖 주소는 하나도 내보내지 않는다
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if ("https".equals(u.getScheme()) && HOST.equals(u.getHost())) return false;
            if ("tel".equals(u.getScheme())) {
                // 전화번호는 걸지 않고 전화 앱의 번호판만 띄운다
                try { startActivity(new Intent(Intent.ACTION_DIAL, u)); } catch (Exception e) { Log.w(TAG, "dial", e); }
            }
            // 결제 페이지 같은 바깥 https 주소는 앱 안에서 열지 않고 기기의 브라우저에 넘긴다(사람이 누른 경우에만)
            else if ("https".equals(u.getScheme()) && r.hasGesture()) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { Log.w(TAG, "open", e); }
            }
            return true;
        }

        @Override
        public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            // 웹 화면을 그리던 프로세스가 죽으면 화면을 새로 만든다
            if (v == web) {
                ViewGroup p = (ViewGroup) v.getParent();
                if (p != null) p.removeView(v);
                v.destroy();
                web = null;
                PlaybackService.stop(MainActivity.this);
                ui.post(new Runnable() { @Override public void run() { if (!isFinishing()) buildWeb(); } });
            }
            return true;
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (fileCb != null) fileCb.onReceiveValue(null);
            fileCb = cb;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            try {
                startActivityForResult(i, REQ_FILE);
            } catch (Exception e) {
                fileCb = null;
                cb.onReceiveValue(null);
            }
            return true;
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage m) {
            Log.d(TAG, m.message() + " (" + m.sourceId() + ":" + m.lineNumber() + ")");
            return true;
        }
    }

    // ───────────── 웹 화면으로 말 걸기 ─────────────

    /** JSON 글을 자바스크립트 코드 안에 그대로 넣어도 안전하게 다듬는다. */
    static String js(String json) {
        return json == null ? "null" : json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    void evalJs(final String code) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (web != null) web.evaluateJavascript(code, null);
            }
        });
    }

    /** 웹 화면에 사건을 알린다. 예: emit("tts", "{\"type\":\"end\"}") */
    void emit(String event, String json) {
        evalJs("window.__dalsum&&window.__dalsum.emit('" + event + "'," + js(json) + ")");
    }

    /** 나중에 답하기로 한 호출에 답을 돌려준다. */
    void resolve(int cb, String json) {
        if (cb > 0) evalJs("window.__dalsum&&window.__dalsum.resolve(" + cb + "," + js(json) + ")");
    }

    static void emitToCurrent(String event, String json) {
        MainActivity a = current;
        if (a != null) a.emit(event, json);
    }

    // ───────────── 기기 기능 ─────────────

    boolean isDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    void setChrome(final String bg, final boolean dark) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    int c = Color.parseColor(bg);
                    Window w = getWindow();
                    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                    w.setStatusBarColor(c);
                    w.setNavigationBarColor(c);
                    View d = w.getDecorView();
                    int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    int f = d.getSystemUiVisibility();
                    d.setSystemUiVisibility(dark ? (f & ~light) : (f | light));
                    if (web != null) web.setBackgroundColor(c);
                } catch (Exception e) {
                    Log.w(TAG, "chrome", e);
                }
            }
        });
    }

    void setKeepAwake(final boolean on) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    void haptic(String kind) {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if ("success".equals(kind)) v.vibrate(VibrationEffect.createWaveform(new long[] {0, 14, 70, 22}, -1));
            else if ("medium".equals(kind)) v.vibrate(VibrationEffect.createOneShot(18, 120));
            else v.vibrate(VibrationEffect.createOneShot(10, 70));
        } catch (Exception e) {
            Log.w(TAG, "haptic", e);
        }
    }

    void share(final String title, final String text) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_SUBJECT, title);
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, title));
                } catch (Exception e) {
                    Log.w(TAG, "share", e);
                }
            }
        });
    }

    /** 저장할 곳을 고르는 창을 띄운다. 고르면 onActivityResult에서 실제로 쓴다. */
    void exportFile(final String name, final String text, final String mime) {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    exportText = text;
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType(mime == null || mime.isEmpty() ? "application/json" : mime);
                    i.putExtra(Intent.EXTRA_TITLE, name);
                    startActivityForResult(i, REQ_EXPORT);
                } catch (Exception e) {
                    exportText = null;
                    Toast.makeText(MainActivity.this, R.string.export_fail, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    void openSettings(final String what) {
        ui.post(new Runnable() {
            @Override public void run() {
                Intent i;
                if ("tts".equals(what)) {
                    i = new Intent("com.android.settings.TTS_SETTINGS");
                } else if ("notifications".equals(what)) {
                    i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                } else if ("alarms".equals(what) && Build.VERSION.SDK_INT >= 31) {
                    i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName()));
                } else {
                    i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                }
                try {
                    startActivity(i);
                } catch (Exception e) {
                    try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception e2) { Log.w(TAG, "settings", e2); }
                }
            }
        });
    }

    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.4.0";
        }
    }

    boolean notificationsAllowed() {
        return Reminders.manager(this).areNotificationsEnabled();
    }

    /**
     * 알림 권한을 묻는다(Android 13부터 필요). 창을 띄웠으면 true를 돌려주고,
     * 사용자가 고른 뒤 resolve(cb, {granted})로 알려 준다.
     */
    boolean requestNotifications(final int cb) {
        if (Build.VERSION.SDK_INT < 33) return false;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false;
        ui.post(new Runnable() {
            @Override public void run() {
                if (notifCb > 0 && notifCb != cb) resolve(notifCb, "{\"granted\":false}");
                notifCb = cb;
                requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        });
        return true;
    }

    /** 처음 재생할 때 한 번만 알림 권한을 묻는다: 잠금 화면의 조작 버튼이 알림으로 뜨기 때문. */
    void askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return;
        SharedPreferences sp = getSharedPreferences(Reminders.PREFS, MODE_PRIVATE);
        if (sp.getBoolean("askedNotif", false)) return;
        sp.edit().putBoolean("askedNotif", true).apply();
        requestNotifications(0);
    }

    // ───────────── 화면 생애 ─────────────

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req != REQ_NOTIF) return;
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        int cb = notifCb;
        notifCb = 0;
        resolve(cb, "{\"granted\":" + ok + "}");
        if (ok) Reminders.schedule(this);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        Uri uri = res == RESULT_OK && data != null ? data.getData() : null;
        if (req == REQ_FILE) {
            ValueCallback<Uri[]> cb = fileCb;
            fileCb = null;
            if (cb != null) cb.onReceiveValue(uri == null ? null : new Uri[] {uri});
        } else if (req == REQ_EXPORT) {
            String text = exportText;
            exportText = null;
            if (uri == null || text == null) return; // 고르지 않고 닫았다
            boolean ok = false;
            OutputStream out = null;
            try {
                out = getContentResolver().openOutputStream(uri, "wt");
                if (out != null) {
                    out.write(text.getBytes("UTF-8"));
                    out.flush();
                    ok = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "export", e);
            } finally {
                if (out != null) try { out.close(); } catch (IOException e) { ok = false; }
            }
            Toast.makeText(this, ok ? R.string.export_ok : R.string.export_fail, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        emit("systemTheme", "{\"dark\":" + isDark() + "}");
    }

    @Override
    public void onBackPressed() { handleBack(0); }

    // 기기 뒤로 가기: 먼저 화면(웹) 쪽에 닫을 것/뒤로 갈 화면이 있는지 묻는다.
    // 확인 창·시트·재생 화면·쌓인 페이지·이전 탭이 있으면 그쪽에서 하나씩 뒤로 가고,
    // 더 뒤로 갈 곳이 없을 때(false)만 앱을 끝내지 않고 백그라운드로 보낸다.
    // 재생 서비스는 건드리지 않으므로 틀어 둔 소리는 백그라운드에서도 이어진다.
    private void handleBack(final int attempt) {
        if (web == null) { moveTaskToBack(true); return; }
        web.evaluateJavascript("(function(){try{return window.__dalsum?window.__dalsum.back():null}catch(e){return false}})()", new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                if ("true".equals(v)) return; // 화면 안에서 뒤로 갔다
                if ("false".equals(v)) { moveTaskToBack(true); return; } // 첫 화면: 백그라운드로
                // null: 화면이 아직 준비되지 않음. 잠깐 기다렸다 다시 묻고, 그래도 안 되면 백그라운드로
                if (attempt < 5 && web != null) {
                    web.postDelayed(new Runnable() { @Override public void run() { handleBack(attempt + 1); } }, 200);
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (bridge != null) bridge.onResume(); // 설정에서 음성을 새로 깔고 돌아왔을 수 있다
        emit("resume", "null");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onDestroy() {
        if (backCallback != null && android.os.Build.VERSION.SDK_INT >= 33) {
            try { getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback); } catch (Exception ignored) {}
            backCallback = null;
        }
        if (current == this) current = null;
        PlaybackService.stop(this);
        if (bridge != null) bridge.shutdown();
        if (web != null) {
            ViewGroup p = (ViewGroup) web.getParent();
            if (p != null) p.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
