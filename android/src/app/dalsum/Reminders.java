package app.dalsum;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * 정한 시각의 명상 알림. 웹 화면이 넘겨준 목록을 기기에 저장해 두고, 알림마다 "다음에 울릴 때" 하나만 걸어 둔다.
 * 울리고 나면(ReminderReceiver) 그다음 것을 다시 건다. 기기를 껐다 켜면 BootReceiver가 다시 건다.
 */
final class Reminders {
    static final String PREFS = "dalsum";
    static final String KEY = "reminders";
    static final String CH_PLAY = "play";
    static final String CH_REMIND = "remind";
    static final String ACTION = "app.dalsum.REMIND";
    private static final int MAX = 8;

    private Reminders() {}

    static NotificationManager manager(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    static void ensureChannels(Context c) {
        NotificationManager nm = manager(c);
        if (nm == null) return;
        NotificationChannel play = new NotificationChannel(CH_PLAY, c.getString(R.string.ch_play), NotificationManager.IMPORTANCE_LOW);
        play.setDescription(c.getString(R.string.ch_play_desc));
        play.setShowBadge(false);
        play.setSound(null, null);
        nm.createNotificationChannel(play);
        NotificationChannel remind = new NotificationChannel(CH_REMIND, c.getString(R.string.ch_remind), NotificationManager.IMPORTANCE_DEFAULT);
        remind.setDescription(c.getString(R.string.ch_remind_desc));
        nm.createNotificationChannel(remind);
    }

    static void save(Context c, JSONArray list) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, list == null ? "[]" : list.toString()).apply();
    }

    static JSONArray load(Context c) {
        try {
            return new JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static PendingIntent intent(Context c, int idx) {
        return PendingIntent.getBroadcast(c, idx,
            new Intent(c, ReminderReceiver.class).setAction(ACTION).putExtra("idx", idx),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 지금부터 가장 가까운 울릴 때(밀리초)를 찾는다. 켜진 요일이 없으면 0. days[0]이 일요일이다. */
    static long nextTime(JSONObject r, long now) {
        JSONArray days = r.optJSONArray("days");
        int hour = r.optInt("hour", 8), minute = r.optInt("minute", 0);
        for (int d = 0; d <= 7; d++) {
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(now);
            cal.add(Calendar.DAY_OF_YEAR, d);
            cal.set(Calendar.HOUR_OF_DAY, hour);
            cal.set(Calendar.MINUTE, minute);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= now + 1000) continue;
            int dow = cal.get(Calendar.DAY_OF_WEEK) - 1; // 일요일 = 0
            if (dayOn(days, dow)) return cal.getTimeInMillis();
        }
        return 0;
    }

    /** 요일 값은 1/0으로 오지만 true/false로 와도 같게 읽는다. 목록이 없으면 매일로 본다. */
    private static boolean dayOn(JSONArray days, int i) {
        if (days == null || i >= days.length()) return true;
        Object v = days.opt(i);
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        return false;
    }

    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        JSONArray list = load(c);
        long now = System.currentTimeMillis();
        for (int i = 0; i < MAX; i++) {
            PendingIntent pi = intent(c, i);
            am.cancel(pi);
            JSONObject r = i < list.length() ? list.optJSONObject(i) : null;
            if (r == null || !r.optBoolean("enabled", false)) continue;
            long at = nextTime(r, now);
            if (at == 0) continue;
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); // 정확한 알림이 꺼져 있으면 몇 분 늦을 수 있다
            } catch (SecurityException e) {
                Log.w(MainActivity.TAG, "exact alarm", e);
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        }
    }
}
