package app.dalsum;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/** 걸어 둔 시각이 되면 알림을 띄우고, 다음에 울릴 때를 다시 건다. */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            int idx = intent == null ? -1 : intent.getIntExtra("idx", -1);
            JSONArray list = Reminders.load(c);
            JSONObject r = idx >= 0 && idx < list.length() ? list.optJSONObject(idx) : null;
            if (r != null && r.optBoolean("enabled", false)) {
                Reminders.ensureChannels(c);
                PendingIntent open = PendingIntent.getActivity(c, 100 + idx,
                    new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification n = new Notification.Builder(c, Reminders.CH_REMIND)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(r.optString("label", c.getString(R.string.app_name)))
                    .setContentText(r.optString("body", ""))
                    .setStyle(new Notification.BigTextStyle().bigText(r.optString("body", "")))
                    .setColor(0xFF1B3566)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build();
                NotificationManager nm = Reminders.manager(c);
                if (nm != null) nm.notify(200 + idx, n);
            }
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "reminder", e);
        }
        Reminders.schedule(c);
    }
}
