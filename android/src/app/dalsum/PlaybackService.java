package app.dalsum;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

/**
 * 재생 중임을 알림으로 보여 주는 서비스. 이 서비스가 떠 있는 동안에는 화면을 꺼도
 * 앱이 정리되지 않아 소리와 안내가 이어진다. 알림·잠금 화면·이어폰 버튼의 조작을 웹 화면에 전한다.
 */
public class PlaybackService extends Service {
    static final String ACT_UPDATE = "app.dalsum.UPDATE";
    static final String ACT_PLAY = "app.dalsum.PLAY";
    static final String ACT_PAUSE = "app.dalsum.PAUSE";
    static final String ACT_STOP = "app.dalsum.STOP";
    private static final int NOTE_ID = 41;
    private static volatile PlaybackService instance;
    // 아래 둘은 화면(메인) 스레드에서만 읽고 쓴다
    private static boolean starting;        // 띄워 달라고 했지만 아직 뜨지 않았다
    private static boolean stopWhenStarted; // 뜨는 도중에 끄라는 요청이 왔다

    private final Handler ui = new Handler(Looper.getMainLooper());
    private MediaSession session;
    private PowerManager.WakeLock wake;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private boolean pausedByFocus;
    private boolean noisyOn;
    private String title = "달숨", sub = "";
    private boolean playing;
    private int ticks;

    /** 제목·상태를 바꾼다. 서비스가 없으면 띄운다(재생을 시작할 때, 앱이 앞에 있을 때만 불린다). */
    static void update(final Context c, final String title, final String sub, final boolean playing) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                PlaybackService s = instance;
                if (s != null) {
                    s.apply(title, sub, playing);
                    return;
                }
                try {
                    stopWhenStarted = false;
                    starting = true;
                    c.startForegroundService(new Intent(c, PlaybackService.class).setAction(ACT_UPDATE)
                        .putExtra("title", title).putExtra("sub", sub).putExtra("playing", playing));
                } catch (Exception e) {
                    starting = false;
                    Log.w(MainActivity.TAG, "start service", e); // 뒤에 있을 때는 띄울 수 없다: 소리는 그대로 두고 넘어간다
                }
            }
        });
    }

    static void stop(final Context c) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                PlaybackService s = instance;
                if (s == null) {
                    if (starting) stopWhenStarted = true; // 다 뜬 다음에 스스로 끈다
                    return;
                }
                instance = null; // 곧바로 다시 재생하면 새 서비스를 띄우게 한다
                s.stopSelf();
            }
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Reminders.ensureChannels(this);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dalsum:play");
            wake.setReferenceCounted(false);
        }
        session = new MediaSession(this, "dalsum");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { remote("play"); }
            @Override public void onPause() { remote("pause"); }
            @Override public void onStop() { remote("stop"); }
            @Override public void onCustomAction(String action, Bundle extras) { if ("stop".equals(action)) remote("stop"); }
        });
        session.setActive(true);
        show();          // 뜨자마자 알림을 붙인다(붙이기 전에 멈추면 시스템이 앱을 죽인다)
        instance = this;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? null : intent.getAction();
        starting = false;
        if (stopWhenStarted) {
            stopWhenStarted = false;
            if (instance == this) instance = null;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACT_UPDATE.equals(act)) {
            apply(intent.getStringExtra("title"), intent.getStringExtra("sub"), intent.getBooleanExtra("playing", true));
        } else if (ACT_PLAY.equals(act)) {
            remote("play");
        } else if (ACT_PAUSE.equals(act)) {
            remote("pause");
        } else if (ACT_STOP.equals(act)) {
            remote("stop");
        }
        return START_NOT_STICKY;
    }

    private void remote(String action) {
        if (MainActivity.current == null) {
            if (instance == this) instance = null;
            stopSelf(); // 화면이 사라졌으면 조작할 것이 없다
            return;
        }
        MainActivity.emitToCurrent("remote", "{\"action\":\"" + action + "\"}");
    }

    void apply(String t, String s, boolean play) {
        if (t != null && !t.isEmpty()) title = t;
        if (s != null) sub = s;
        playing = play;
        holdWake(play);
        ticks = 0;
        if (play) {
            pausedByFocus = false;
            takeFocus();
        }
        watchNoisy(play);
        ui.removeCallbacks(tick);
        if (play) ui.postDelayed(tick, 1000);
        session.setMetadata(new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, sub)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "달숨")
            .build());
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
            .addCustomAction("stop", getString(R.string.act_stop), R.drawable.ic_stop)
            .setState(play ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, play ? 1f : 0f)
            .build());
        show();
    }

    // 화면이 꺼지면 웹 화면의 타이머가 느려진다. 재생 중에는 1초마다 깨워 시간 계산이 밀리지 않게 한다.
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            MainActivity.emitToCurrent("tick", "null");
            if (++ticks % 300 == 0) holdWake(true); // 5분마다 다시 잡는다: 밤새 틀어도 이어지고, 멈추면 길어야 10분 뒤 풀린다
            ui.postDelayed(this, 1000);
        }
    };

    /** 재생하는 동안 기기가 잠들지 않게 잡아 둔다. 놓는 것을 잊어도 10분 뒤에는 저절로 풀린다. */
    private void holdWake(boolean on) {
        try {
            if (wake == null) return;
            if (on) wake.acquire(10 * 60 * 1000L);
            else if (wake.isHeld()) wake.release();
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "wake", e);
        }
    }

    private PendingIntent action(String act, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlaybackService.class).setAction(act),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void show() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, Reminders.CH_PLAY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(sub)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setColor(0xFF1B3566)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play),
                getString(playing ? R.string.act_pause : R.string.act_play),
                action(playing ? ACT_PAUSE : ACT_PLAY, 1)).build())
            .addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.act_stop), action(ACT_STOP, 2)).build())
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1));
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTE_ID, n);
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "foreground", e);
        }
    }

    // 전화가 오거나 다른 앱이 소리를 틀면 잠시 멈추고, 끝나면 이어 간다.
    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override public void onAudioFocusChange(int change) {
            if (change == AudioManager.AUDIOFOCUS_LOSS) {
                focus = null;
                pausedByFocus = false;
                if (playing) remote("pause");
            } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (playing) {
                    pausedByFocus = true;
                    remote("pause");
                }
            } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                if (pausedByFocus) {
                    pausedByFocus = false;
                    remote("play");
                }
            }
        }
    };

    private void takeFocus() {
        if (audio == null || focus != null) return;
        try {
            AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build())
                .setOnAudioFocusChangeListener(focusListener, ui)
                .build();
            if (audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = req;
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "focus", e);
        }
    }

    // 이어폰이 빠지면 스피커로 소리가 새지 않게 멈춘다.
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (playing) remote("pause");
        }
    };

    private void watchNoisy(boolean on) {
        if (on == noisyOn) return;
        try {
            if (on) {
                IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, f, Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(noisy, f);
            } else {
                unregisterReceiver(noisy);
            }
            noisyOn = on;
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "noisy", e);
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (instance == this) instance = null;
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        playing = false;
        ui.removeCallbacks(tick);
        watchNoisy(false);
        try {
            if (audio != null && focus != null) audio.abandonAudioFocusRequest(focus);
        } catch (Exception e) { /* 이미 놓았다 */ }
        focus = null;
        holdWake(false);
        if (session != null) {
            session.setActive(false);
            session.release();
        }
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
