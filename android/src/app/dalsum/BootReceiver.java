package app.dalsum;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 기기를 다시 켜거나, 앱을 새로 깔거나, 시각·시간대가 바뀌면 알림 시각을 다시 건다. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        Reminders.schedule(c);
    }
}
