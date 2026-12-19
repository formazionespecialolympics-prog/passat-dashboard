package it.passat.dashboard;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

/** app 13: voce italiana per il saluto e gli avvisi (sintesi vocale di Android). Sceglie da sola una voce femminile italiana,
 *  con tono un po' più basso e lento; la pagina può cambiarla (setVoice) tra quelle installate sullo stereo. */
class VoiceOut {
    static TextToSpeech tts; static volatile String state = "spenta"; static volatile String chosen = ""; static volatile long spoken = 0;
    static String wanted = ""; static float pitch = 0.92f, rate = 0.94f;
    static AudioManager.OnAudioFocusChangeListener fl = new AudioManager.OnAudioFocusChangeListener() { public void onAudioFocusChange(int f) { } };
    static long failedAt = 0; static int engineTry = 0; static volatile boolean bad = false;
    static final String[] ENGINES = {null, "com.google.android.tts", "com.samsung.SMT", "com.svox.pico", "org.nobody.multitts", "com.github.olga_yakovleva.rhvoice.android", "com.reecedunn.espeak"};
    /** app 15: se il motore non parte riprova da solo (ogni 15 s) e prova anche i motori installati per nome, così dopo aver installato la voce di Google non serve riavviare lo stereo */
    static synchronized void init(final Context ctx) {
        if (tts != null && bad) { try { tts.shutdown(); } catch (Exception e) { } tts = null; bad = false; }
        if (tts != null) return;
        if (failedAt > 0 && System.currentTimeMillis() - failedAt < 15000) return;
        state = "avvio";
        wanted = ctx.getSharedPreferences("app", 0).getString("voice", "");
        final String eng = ENGINES[engineTry % ENGINES.length];
        TextToSpeech.OnInitListener li = new TextToSpeech.OnInitListener() { public void onInit(int st) {
            if (st != TextToSpeech.SUCCESS) {
                bad = true; engineTry++;
                if (engineTry % ENGINES.length == 0) { failedAt = System.currentTimeMillis(); state = "nessun motore di sintesi vocale"; } else state = "avvio";
                return;
            }
            failedAt = 0;
            try {
                int r = tts.setLanguage(Locale.ITALIAN);
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) state = "italiano non installato";
                else state = "pronta";
                pick(wanted);
                tts.setPitch(pitch); tts.setSpeechRate(rate);
                tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                final AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    public void onStart(String id) { }
                    public void onDone(String id) { spoken = System.currentTimeMillis(); if (am != null) am.abandonAudioFocus(fl); }
                    public void onError(String id) { if (am != null) am.abandonAudioFocus(fl); }
                });
            } catch (Exception e) { state = "errore: " + e; }
        }};
        try { tts = eng == null ? new TextToSpeech(ctx.getApplicationContext(), li) : new TextToSpeech(ctx.getApplicationContext(), li, eng); }
        catch (Exception e) { tts = null; engineTry++; failedAt = System.currentTimeMillis(); state = "nessun motore di sintesi vocale"; }
    }
    /** punteggio: italiano, locale (non rete), femminile se il nome o le caratteristiche lo dicono; voci Google femminili note */
    static int score(Voice v) {
        if (v == null || v.getLocale() == null || !"it".equals(v.getLocale().getLanguage())) return -1;
        String n = v.getName().toLowerCase(Locale.ROOT); int s = 10;
        if (!v.isNetworkConnectionRequired()) s += 5;
        for (String f : v.getFeatures()) if (f.toLowerCase(Locale.ROOT).contains("female")) s += 20;
        if (n.contains("female") || n.contains("#female") || n.contains("femmina") || n.contains("donna")) s += 20;
        if (n.contains("male") && !n.contains("female")) s -= 15;
        if (n.contains("-kda") || n.contains("-itb") || n.contains("-ita")) s += 12; // Google: voci femminili italiane
        if (v.getQuality() >= Voice.QUALITY_HIGH) s += 3;
        return s;
    }
    static void pick(String name) {
        try {
            Voice best = null; int bs = -1;
            for (Voice v : tts.getVoices()) {
                if (name != null && name.length() > 0 && v.getName().equals(name)) { best = v; break; }
                int s = score(v); if (s > bs) { bs = s; best = v; }
            }
            if (best != null) { tts.setVoice(best); chosen = best.getName(); }
        } catch (Exception e) { }
    }
    static boolean speak(Context ctx, String text, float vol) {
        init(ctx);
        if (!"pronta".equals(state) || text == null || text.length() == 0) return false;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.requestAudioFocus(fl, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        Bundle b = new Bundle(); b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Math.max(0.1f, Math.min(1f, vol)));
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "p" + System.currentTimeMillis()) == TextToSpeech.SUCCESS;
    }
    static String voices(Context ctx) {
        init(ctx); JSONArray a = new JSONArray();
        try { if (tts != null && tts.getVoices() != null) for (Voice v : tts.getVoices()) if (score(v) >= 0) a.put(v.getName()); } catch (Exception e) { }
        return a.toString();
    }
    static void setVoice(Context ctx, String name) { ctx.getSharedPreferences("app", 0).edit().putString("voice", name).apply(); wanted = name; if (tts != null) pick(name); }
    static String stateJson() {
        try { JSONObject o = new JSONObject(); o.put("stato", state); o.put("voce", chosen); o.put("parlato", spoken); return o.toString(); } catch (Exception e) { return "{}"; }
    }
}
