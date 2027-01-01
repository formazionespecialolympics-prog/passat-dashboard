package it.passat.dashboard;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;
import kotlin.jvm.functions.Function1;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** app 30: voce neurale italiana offline di Nova (Piper «paola» con sherpa-onnx), inclusa nell'app. Funziona senza internet.
 *  I file della voce sono negli asset (nova/); alla prima accensione vengono copiati nella memoria dell'app (~1 minuto).
 *  Se qualcosa non va, lo stato resta diverso da «pronta» e VoiceOut usa la voce di serie dello stereo. */
class NeuralVoice {
    static volatile String state = "spenta"; static volatile long synthMs = 0, firstMs = 0, audioMs = 0, count = 0;
    static volatile int gen = 0; static volatile boolean enabled = true;
    static OfflineTts tts; static AudioTrack track; static int trackRate = 0;
    static final String VER = "1";
    interface Ev { void on(boolean start, long endInMs); }
    static volatile Ev ev; static volatile boolean talking = false;
    static void fire(boolean start, long ms) { try { Ev e = ev; if (e != null) e.on(start, ms); } catch (Throwable x) { } }
    static final ExecutorService ex = Executors.newSingleThreadExecutor();

    static volatile String voice = "paola"; static volatile int sid = 0;

    static synchronized void init(final Context ctx) {
        if (!"spenta".equals(state)) return;
        state = "preparazione";
        enabled = ctx.getSharedPreferences("app", 0).getBoolean("neural", true);
        voice = ctx.getSharedPreferences("app", 0).getString("nvoice", "paola");
        if (!"sara".equals(voice)) voice = "paola";
        final boolean sara = "sara".equals(voice); final String ap = sara ? "nova-sara" : "nova";
        new Thread(new Runnable() { public void run() {
            try {
                File dir = new File(ctx.getFilesDir(), ap), mark = new File(dir, "ok-" + VER);
                if (!mark.exists()) {
                    deleteRec(dir); dir.mkdirs();
                    BufferedReader r = new BufferedReader(new InputStreamReader(ctx.getAssets().open(ap + "/files.txt")));
                    String l; byte[] buf = new byte[65536];
                    while ((l = r.readLine()) != null) {
                        l = l.trim(); if (l.length() == 0) continue;
                        File f = new File(dir, l); f.getParentFile().mkdirs();
                        InputStream in = ctx.getAssets().open(ap + "/" + l); FileOutputStream o = new FileOutputStream(f); int n;
                        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                        o.close(); in.close();
                    }
                    r.close(); mark.createNewFile();
                }
                OfflineTtsModelConfig m = new OfflineTtsModelConfig();
                if (sara) {
                    m.setKokoro(new OfflineTtsKokoroModelConfig(new File(dir, "model.int8.onnx").getPath(), new File(dir, "voices.bin").getPath(), new File(dir, "tokens.txt").getPath(),
                        new File(dir, "espeak-ng-data").getPath(), "", "it", "", 1.0f));
                    sid = 35;
                } else {
                    OfflineTtsVitsModelConfig v = new OfflineTtsVitsModelConfig();
                    v.setModel(new File(dir, "model.onnx").getPath()); v.setTokens(new File(dir, "tokens.txt").getPath()); v.setDataDir(new File(dir, "espeak-ng-data").getPath());
                    v.setNoiseScale(0.6f); v.setNoiseScaleW(0.8f); v.setLengthScale(1.05f);
                    m.setVits(v); sid = 0;
                }
                m.setNumThreads(4); m.setProvider("cpu");
                OfflineTtsConfig c = new OfflineTtsConfig(); c.setModel(m);
                OfflineTts old = tts; tts = new OfflineTts(null, c);
                if (old != null) { try { old.release(); } catch (Throwable x) { } }
                try { tts.generate("Ciao, sono Nova.", sid, 1.0f); } catch (Throwable w) { }
                state = "pronta";
            } catch (Throwable t) { state = "errore: " + t; }
        } }, "nova-init").start();
    }

    /** Cambia voce (paola o sara): la prossima frase usa quella nuova appena pronta. */
    static void setVoice(Context ctx, String name) {
        ctx.getSharedPreferences("app", 0).edit().putString("nvoice", "sara".equals(name) ? "sara" : "paola").apply();
        cancel(); state = "spenta"; init(ctx);
    }

    static boolean ready() { return enabled && "pronta".equals(state) && tts != null; }

    static void deleteRec(File f) { if (f.isDirectory()) { File[] a = f.listFiles(); if (a != null) for (File x : a) deleteRec(x); } f.delete(); }

    static void cancel() {
        gen++; if (talking) { talking = false; fire(false, 0); }
        try { AudioTrack t = track; if (t != null) { t.pause(); t.flush(); } } catch (Throwable e) { }
    }

    static boolean speak(final Context ctx, final String text, final float vol, final float speed) {
        if (!ready() || text == null || text.trim().length() == 0) return false;
        cancel(); final int my = gen;
        ex.submit(new Runnable() { public void run() { try { say(ctx, text, vol, speed, my); } catch (Throwable e) { state = "errore: " + e; } } });
        return true;
    }

    static void say(Context ctx, String text, float vol, float speed, final int my) {
        if (my != gen) return;
        int rate = tts.sampleRate();
        if (track == null || trackRate != rate) {
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
            track = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                Math.max(min * 4, rate * 4), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            trackRate = rate;
        }
        final AudioTrack t = track; t.setVolume(Math.max(0.1f, Math.min(1f, vol)));
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.requestAudioFocus(VoiceOut.fl, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        final long t0 = System.currentTimeMillis(); final long[] first = {0}, samples = {0};
        t.play();
        final float sp = Math.max(0.6f, Math.min(1.4f, speed));
        for (String part : chunks(text)) {
            if (my != gen) break;
            tts.generateWithCallback(part, sid, sp, new Function1<float[], Integer>() {
                public Integer invoke(float[] s) {
                    if (my != gen) return 0;
                    if (first[0] == 0) { first[0] = System.currentTimeMillis() - t0; talking = true; fire(true, 0); }
                    samples[0] += s.length; t.write(s, 0, s.length, AudioTrack.WRITE_BLOCKING);
                    return my != gen ? 0 : 1;
                }
            });
        }
        synthMs = System.currentTimeMillis() - t0; firstMs = first[0]; audioMs = samples[0] * 1000L / rate; count++;
        if (my == gen) {
            long left = 0; try { left = Math.max(0, (samples[0] - (t.getPlaybackHeadPosition() & 0xFFFFFFFFL)) * 1000L / rate); } catch (Throwable e) { }
            talking = false; fire(false, left + 150);
            try { t.stop(); } catch (Throwable e) { }
        }
        if (am != null) am.abandonAudioFocus(VoiceOut.fl);
    }

    /* Il primo pezzo è corto (fino alla prima virgola o punto dopo ~18 caratteri): l'audio parte prima, il resto si prepara mentre il primo suona. */
    static java.util.List<String> chunks(String text) {
        java.util.ArrayList<String> o = new java.util.ArrayList<String>();
        String t = text.trim();
        if (t.length() > 50) {
            int cut = -1;
            for (int i = 18; i < Math.min(t.length() - 12, 70); i++) { char ch = t.charAt(i); if (ch == ',' || ch == ';' || ch == ':' || ch == '.' || ch == '!' || ch == '?') { cut = i + 1; break; } }
            if (cut > 0) { o.add(t.substring(0, cut).trim()); t = t.substring(cut).trim(); }
        }
        if (t.length() > 0) o.add(t);
        return o;
    }

    static String stateJson() {
        try { JSONObject o = new JSONObject(); o.put("stato", state); o.put("attiva", enabled); o.put("sintesi_ms", synthMs); o.put("primo_ms", firstMs); o.put("audio_ms", audioMs); o.put("frasi", count); o.put("voce", voice); return o.toString(); } catch (Exception e) { return "{}"; }
    }
}
