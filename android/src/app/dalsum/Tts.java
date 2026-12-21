package app.dalsum;

import android.media.AudioAttributes;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 안내 문장을 기기의 글 읽기(TTS) 엔진으로 읽어 준다.
 * 문장과 문장 사이의 쉼까지 한 번에 줄 세워 두기 때문에, 화면이 꺼져 웹 화면의 타이머가 느려져도
 * 안내는 제 박자로 이어진다. 문장이 시작되고 끝날 때마다 웹 화면에 "tts" 사건으로 알린다.
 */
class Tts implements TextToSpeech.OnInitListener {
    private final MainActivity a;
    private TextToSpeech engine;
    private volatile int state;          // 0 준비 중 · 1 준비됨 · -1 쓸 수 없음
    private volatile String reason = "not-ready";
    private volatile CountDownLatch ready = new CountDownLatch(1);
    private volatile int gen;            // 재생 요청마다 1씩 올린다. 지난 요청에서 온 사건은 버린다.
    private volatile int lastIndex = -1;
    private long lastInit;

    Tts(MainActivity a) {
        this.a = a;
        init();
    }

    private synchronized void init() {
        lastInit = System.currentTimeMillis();
        state = 0;
        ready = new CountDownLatch(1);
        try {
            if (engine != null) engine.shutdown();
        } catch (Exception e) { /* 이미 닫혔다 */ }
        engine = new TextToSpeech(a.getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        try {
            if (status != TextToSpeech.SUCCESS) {
                fail("no-engine");
                return;
            }
            // 기본 언어(한국어)가 없어도 엔진 자체는 쓸 수 있다. 실제 언어는 재생할 때 고른 언어로 맞춘다.
            engine.setLanguage(Locale.KOREA);
            engine.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
            engine.setOnUtteranceProgressListener(new Listener());
            state = 1;
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "tts init", e);
            fail("no-engine");
        } finally {
            ready.countDown();
        }
    }

    private void fail(String why) {
        reason = why;
        state = -1;
    }

    /** 쓸 수 없는 상태였다면 다시 준비해 본다: 화면으로 돌아올 때 부른다(음성 자료를 방금 깔았을 수 있다). */
    synchronized void retryIfUnavailable() {
        if (state == -1 && engine != null && System.currentTimeMillis() - lastInit > 5000) init();
    }

    /** 준비 중이면 잠깐 기다린다. 이 호출은 화면의 스크립트를 멈춰 세우므로 오래 기다리지 않는다. */
    private boolean awaitReady(long ms) {
        if (state == 0) {
            try {
                ready.await(ms, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return state == 1;
    }

    private static Locale localeOf(String tag) {
        if (tag == null || tag.isEmpty()) return Locale.KOREA;
        Locale l = Locale.forLanguageTag(tag.replace('_', '-'));
        return (l == null || l.getLanguage().isEmpty()) ? Locale.KOREA : l;
    }

    private List<Voice> voicesFor(Locale want) {
        List<Voice> out = new ArrayList<Voice>();
        try {
            Set<Voice> all = engine.getVoices();
            if (all == null) return out;
            List<Voice> net = new ArrayList<Voice>();
            for (Voice v : all) {
                if (v == null || v.getLocale() == null || !want.getLanguage().equals(v.getLocale().getLanguage())) continue;
                Set<String> f = v.getFeatures();
                if (f != null && f.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                if (v.isNetworkConnectionRequired()) net.add(v); else out.add(v);
            }
            if (out.isEmpty()) out.addAll(net); // 기기 안의 음성이 없을 때만 통신이 필요한 음성을 보여 준다
            Collections.sort(out, new Comparator<Voice>() {
                @Override public int compare(Voice x, Voice y) { return x.getName().compareTo(y.getName()); }
            });
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "tts voices", e);
        }
        return out;
    }

    synchronized JSONArray voices(String langTag) throws Exception {
        JSONArray arr = new JSONArray();
        if (!awaitReady(1200)) return arr;
        Locale want = localeOf(langTag);
        int n = 1;
        for (Voice v : voicesFor(want)) {
            String label = want.getDisplayLanguage(want) + " " + n++ + (v.getQuality() >= Voice.QUALITY_HIGH ? " · 고음질" : "");
            arr.put(new JSONObject().put("id", v.getName()).put("name", label).put("lang", v.getLocale().toLanguageTag()));
        }
        return arr;
    }

    /** 고른 언어의 음성을 적용한다. 그 언어 음성이 기기에 없으면 false (조용히 다른 언어로 읽지 않는다). */
    private boolean applyVoice(String name, Locale want) {
        try {
            if (name != null && !name.isEmpty()) {
                for (Voice v : voicesFor(want)) {
                    if (name.equals(v.getName())) {
                        return engine.setVoice(v) == TextToSpeech.SUCCESS;
                    }
                }
            }
            int r = engine.setLanguage(want);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) return false;
            // setLanguage가 성공해도 실제 음성이 다른 언어일 수 있어 확인한다.
            Voice cur = engine.getVoice();
            return cur == null || cur.getLocale() == null || want.getLanguage().equals(cur.getLocale().getLanguage());
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "tts voice", e);
            return false;
        }
    }

    /** items[start…]를 차례로 읽는다. 각 항목은 {t: 문장, p: 읽은 뒤 쉬는 시간(ms)}. */
    synchronized JSONObject play(JSONObject args) throws Exception {
        if (!awaitReady(1500)) return new JSONObject().put("ok", false).put("reason", state == -1 ? reason : "not-ready");
        JSONArray items = args.optJSONArray("items");
        int start = Math.max(0, args.optInt("start", 0));
        if (items == null || start >= items.length()) return new JSONObject().put("ok", false).put("reason", "empty");
        final int my = ++gen;
        lastIndex = items.length() - 1;
        engine.stop();
        engine.setSpeechRate((float) clamp(args.optDouble("rate", 1.0), 0.4, 2.0));
        engine.setPitch((float) clamp(args.optDouble("pitch", 1.0), 0.5, 2.0));
        Locale want = localeOf(args.optString("lang", "ko-KR"));
        if (!applyVoice(args.optString("voice", ""), want)) {
            return new JSONObject().put("ok", false).put("reason", "no-voice").put("lang", want.toLanguageTag());
        }
        Bundle p = new Bundle();
        p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, (float) clamp(args.optDouble("volume", 1.0), 0.0, 1.0));
        for (int i = start; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            String id = my + ":" + i;
            int r = engine.speak(it.optString("t", ""), i == start ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, p, id + ":s");
            if (r != TextToSpeech.SUCCESS && i == start) {
                gen++;
                return new JSONObject().put("ok", false).put("reason", "speak-failed");
            }
            engine.playSilentUtterance(Math.max(1, it.optLong("p", 0)), TextToSpeech.QUEUE_ADD, id + ":p");
        }
        return new JSONObject().put("ok", true);
    }

    synchronized void stop() {
        gen++;
        try {
            if (engine != null && state == 1) engine.stop();
        } catch (Exception e) {
            Log.w(MainActivity.TAG, "tts stop", e);
        }
    }

    synchronized void shutdown() {
        gen++;
        try {
            if (engine != null) {
                engine.stop();
                engine.shutdown();
            }
        } catch (Exception e) { /* 닫는 중의 오류는 넘어간다 */ }
        engine = null;
        state = -1;
    }

    private static double clamp(double v, double lo, double hi) {
        return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }

    /** "요청번호:문장번호:종류(s 말하기 / p 쉼)" 꼴의 이름표를 풀어 웹 화면에 알린다. */
    private class Listener extends UtteranceProgressListener {
        private int[] parse(String id) {
            if (id == null) return null;
            String[] p = id.split(":");
            if (p.length != 3) return null;
            try {
                int g = Integer.parseInt(p[0]);
                if (g != gen) return null;
                return new int[] {Integer.parseInt(p[1]), "s".equals(p[2]) ? 1 : 0};
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Override
        public void onStart(String id) {
            int[] v = parse(id);
            if (v != null && v[1] == 1) a.emit("tts", "{\"type\":\"start\",\"i\":" + v[0] + "}");
        }

        @Override
        public void onDone(String id) {
            int[] v = parse(id);
            if (v == null) return;
            if (v[1] == 1) a.emit("tts", "{\"type\":\"done\",\"i\":" + v[0] + "}");
            else if (v[0] == lastIndex) a.emit("tts", "{\"type\":\"end\"}");
        }

        @Override
        public void onError(String id) {
            onDone(id); // 한 문장이 실패해도 다음으로 넘어간다
        }

        @Override
        public void onError(String id, int code) {
            onDone(id);
        }
    }
}
