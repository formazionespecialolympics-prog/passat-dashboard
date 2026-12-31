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
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

/** app 13: voce italiana per il saluto e gli avvisi (sintesi vocale di Android). Sceglie da sola una voce femminile italiana,
 *  con tono un po' più basso e lento; la pagina può cambiarla (setVoice) tra quelle installate sullo stereo. */
class VoiceOut {
    static TextToSpeech tts; static volatile String state = "spenta"; static volatile String chosen = ""; static volatile long spoken = 0;
    static String wanted = ""; static volatile String engine = ""; static Context appCtx; static float pitch = 1.0f, rate = 1.0f;
    static AudioManager.OnAudioFocusChangeListener fl = new AudioManager.OnAudioFocusChangeListener() { public void onAudioFocusChange(int f) { } };
    static synchronized void init(final Context ctx) {
        if (tts != null) return;
        state = "avvio";
        wanted = ctx.getSharedPreferences("app", 0).getString("voice", "");
        pitch = ctx.getSharedPreferences("app", 0).getFloat("vpitch", pitch); rate = ctx.getSharedPreferences("app", 0).getFloat("vrate", rate);
        appCtx = ctx.getApplicationContext();
        /* app 30: se c'è il motore vocale di Google lo usa sempre (le voci di serie degli stereo cinesi sono le più robotiche) */
        String eng = null;
        try { ctx.getPackageManager().getPackageInfo("com.google.android.tts", 0); eng = "com.google.android.tts"; } catch (Exception e) { }
        engine = eng != null ? "Google" : "di serie";
        TextToSpeech.OnInitListener il = new TextToSpeech.OnInitListener() { public void onInit(int st) {
            if (st != TextToSpeech.SUCCESS) { state = "nessun motore di sintesi vocale"; return; }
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
        } };
        tts = eng != null ? new TextToSpeech(appCtx, il, eng) : new TextToSpeech(appCtx, il);
    }
    /** punteggio: italiano, locale (non rete), femminile se il nome o le caratteristiche lo dicono; voci Google femminili note */
    static int score(Voice v) {
        if (v == null || v.getLocale() == null || !"it".equals(v.getLocale().getLanguage())) return -1;
        String n = v.getName().toLowerCase(Locale.ROOT); int s = 10;
        if (v.isNetworkConnectionRequired()) s += online() ? 10 : -60; else s += 3;
        s += v.getQuality() / 40;
        for (String f : v.getFeatures()) if (f.toLowerCase(Locale.ROOT).contains("female")) s += 20;
        if (n.contains("female") || n.contains("#female") || n.contains("femmina") || n.contains("donna")) s += 20;
        if (n.contains("male") && !n.contains("female")) s -= 15;
        if (n.contains("-kda") || n.contains("-itb") || n.contains("-ita")) s += 12; // Google: voci femminili italiane
        return s;
    }
    static boolean online() {
        try { NetworkInfo n = ((ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo(); return n != null && n.isConnected(); } catch (Exception e) { return false; }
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
    static boolean speak(Context ctx, String text, float vol) { return speak(ctx, text, vol, false); }
    /** app 30: urgent = avviso di pericolo: parte subito con la voce di serie. Il resto usa la voce neurale di Nova, se pronta. */
    static boolean speak(Context ctx, String text, float vol, boolean urgent) {
        init(ctx);
        if (!urgent && NeuralVoice.ready()) { try { if (tts != null) tts.stop(); } catch (Exception e) { } if (NeuralVoice.speak(ctx, text, vol, rate)) { spoken = System.currentTimeMillis(); return true; } }
        NeuralVoice.cancel();
        if ("pronta".equals(state) && (wanted == null || wanted.length() == 0)) pick(""); /* automatica: sceglie la migliore adesso (con o senza internet) */
        if (!"pronta".equals(state) || text == null || text.length() == 0) return false;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.requestAudioFocus(fl, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        Bundle b = new Bundle(); b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Math.max(0.1f, Math.min(1f, vol)));
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "p" + System.currentTimeMillis()) == TextToSpeech.SUCCESS;
    }
    /** elenco con qualità e se serve internet, per la scelta in Impostazioni */
    static String voicesInfo(Context ctx) {
        init(ctx); JSONArray a = new JSONArray();
        try { if (tts != null && tts.getVoices() != null) for (Voice v : tts.getVoices()) if (score(v) >= 0) { JSONObject o = new JSONObject(); o.put("n", v.getName()); o.put("q", v.getQuality()); o.put("net", v.isNetworkConnectionRequired()); a.put(o); } } catch (Exception e) { }
        return a.toString();
    }
    static String voices(Context ctx) {
        init(ctx); JSONArray a = new JSONArray();
        try { if (tts != null && tts.getVoices() != null) for (Voice v : tts.getVoices()) if (score(v) >= 0) a.put(v.getName()); } catch (Exception e) { }
        return a.toString();
    }
    /** app 27: tono della voce (più bassa e lenta = più calda); la pagina lo chiede in base alla scelta in Impostazioni */
    static void setTone(Context ctx, float p, float r) {
        pitch = Math.max(0.6f, Math.min(1.2f, p)); rate = Math.max(0.6f, Math.min(1.2f, r));
        ctx.getSharedPreferences("app", 0).edit().putFloat("vpitch", pitch).putFloat("vrate", rate).apply();
        try { if (tts != null) { tts.setPitch(pitch); tts.setSpeechRate(rate); } } catch (Exception e) { }
    }
    static void setVoice(Context ctx, String name) { ctx.getSharedPreferences("app", 0).edit().putString("voice", name).apply(); wanted = name; if (tts != null) pick(name); }
    static String stateJson() {
        try { JSONObject o = new JSONObject(); o.put("stato", state); o.put("voce", chosen); o.put("parlato", spoken); o.put("auto", wanted == null || wanted.length() == 0); o.put("motore", engine); return o.toString(); } catch (Exception e) { return "{}"; }
    }
}
