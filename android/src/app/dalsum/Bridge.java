package app.dalsum;

import android.app.AlarmManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * 웹 화면이 부르는 창구. 자바스크립트에서 DalsumNative.call("이름", "{…}")로 부르면
 * 결과를 JSON 글로 곧바로 돌려준다. 권한 창처럼 답이 늦는 일은 {"__pending":true}를 먼저 돌려주고
 * 나중에 MainActivity.resolve()로 알려 준다.
 */
class Bridge {
    private final MainActivity a;
    private final Tts tts;
    private final Object fileLock = new Object();

    Bridge(MainActivity a) {
        this.a = a;
        this.tts = new Tts(a);
    }

    void shutdown() {
        tts.shutdown();
    }

    void onResume() {
        tts.retryIfUnavailable();
    }

    @JavascriptInterface
    public boolean isDark() {
        return a.isDark();
    }

    @JavascriptInterface
    public String call(String method, String argsJson) {
        try {
            JSONObject args = argsJson == null || argsJson.isEmpty() ? new JSONObject() : new JSONObject(argsJson);
            JSONObject r = handle(method == null ? "" : method, args);
            return r == null ? "null" : r.toString();
        } catch (Throwable e) {
            Log.w(MainActivity.TAG, "bridge " + method, e);
            return "null";
        }
    }

    private static JSONObject ok() throws Exception {
        return new JSONObject().put("ok", true);
    }

    private JSONObject handle(String method, JSONObject args) throws Exception {
        switch (method) {
            case "state.load": {
                String json = readState();
                JSONObject r = new JSONObject();
                if (json != null) r.put("json", json);
                return r;
            }
            case "state.save":
                writeState(args.optString("json", ""));
                return ok();

            case "tts.voices":
                return new JSONObject().put("voices", tts.voices(args.optString("lang", "ko-KR")));
            case "tts.play":
                return tts.play(args);
            case "tts.stop":
                tts.stop();
                return ok();

            case "playback.start":
                a.askNotificationsOnce();
                PlaybackService.update(a, args.optString("title", "달숨"), args.optString("sub", ""), args.optBoolean("playing", true));
                return ok();
            case "playback.update":
                PlaybackService.update(a, args.optString("title", "달숨"), args.optString("sub", ""), args.optBoolean("playing", true));
                return ok();
            case "playback.stop":
                PlaybackService.stop(a);
                return ok();

            case "reminders.set":
                Reminders.save(a, args.optJSONArray("list"));
                Reminders.schedule(a);
                return ok();
            case "reminders.status":
                return new JSONObject().put("granted", a.notificationsAllowed()).put("exact", exactAlarms());
            case "reminders.request": {
                int cb = args.optInt("__cb", 0);
                if (cb > 0 && a.requestNotifications(cb)) return new JSONObject().put("__pending", true);
                return new JSONObject().put("granted", a.notificationsAllowed());
            }

            case "haptic":
                a.haptic(args.optString("kind", "light"));
                return ok();
            case "keepAwake":
                a.setKeepAwake(args.optBoolean("on", false));
                return ok();
            case "chrome":
                a.setChrome(args.optString("bg", "#0D0C11"), args.optBoolean("dark", true));
                return ok();
            case "share":
                a.share(args.optString("title", "달숨"), args.optString("text", ""));
                return ok();
            case "export":
                a.exportFile(args.optString("name", "dalsum-backup.json"), args.optString("text", ""), args.optString("mime", "application/json"));
                return ok();
            case "openSettings":
                a.openSettings(args.optString("what", ""));
                return ok();
            case "info":
                return new JSONObject().put("platform", "android").put("version", a.versionName()).put("sdk", Build.VERSION.SDK_INT);
            case "exit":
                a.ui.post(new Runnable() { @Override public void run() { PlaybackService.stop(a); a.finishAndRemoveTask(); } });
                return ok();
            default:
                return null;
        }
    }

    private boolean exactAlarms() {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) a.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    // 기록·일기·설정은 앱 전용 폴더의 파일 하나에 둔다. 쓰다가 꺼져도 깨지지 않게 임시 파일에 쓴 뒤 바꿔치기한다.
    private File stateFile() {
        return new File(a.getFilesDir(), "state.json");
    }

    private String readState() {
        synchronized (fileLock) {
            File f = stateFile();
            if (!f.exists()) return null;
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                String s = out.toString("UTF-8");
                return s.isEmpty() ? null : s;
            } catch (IOException e) {
                Log.w(MainActivity.TAG, "state.load", e);
                return null;
            } finally {
                if (in != null) try { in.close(); } catch (IOException e) { /* 읽기는 끝났다 */ }
            }
        }
    }

    private void writeState(String json) throws IOException {
        if (json == null || json.isEmpty()) return;
        synchronized (fileLock) {
            File tmp = new File(a.getFilesDir(), "state.json.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(json.getBytes("UTF-8"));
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(stateFile())) throw new IOException("rename failed");
        }
    }
}
