package it.passat.dashboard;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/** Suoni di avviso ADAS generati in Java (AudioTrack sul flusso musica): sugli stereo il WebAudio del WebView a volte resta muto. */
class Tone {
    static final int SR = 22050;
    static volatile long played = 0; static volatile String last = "";
    static void play(final Context ctx, final String spec, final float vol) {
        new Thread(new Runnable() { public void run() {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            AudioManager.OnAudioFocusChangeListener fl = new AudioManager.OnAudioFocusChangeListener() { public void onAudioFocusChange(int f) { } };
            try {
                String[] parts = spec.split(",");
                int total = 0;
                for (String p : parts) total += (int) (SR * Integer.parseInt(p.split(":")[1].trim()) / 1000.0);
                total += SR / 20;
                short[] pcm = new short[total];
                int pos = 0; float v = Math.max(0f, Math.min(1f, vol));
                for (String p : parts) {
                    String[] fd = p.split(":"); double f = Double.parseDouble(fd[0].trim()); int n = (int) (SR * Integer.parseInt(fd[1].trim()) / 1000.0);
                    for (int i = 0; i < n && pos < total; i++, pos++) {
                        if (f <= 0) continue;
                        double env = Math.min(1, i / (SR * 0.008)) * Math.exp(-3.0 * i / n);
                        pcm[pos] = (short) (Math.sin(2 * Math.PI * f * i / SR) * env * v * 26000);
                    }
                }
                if (am != null) am.requestAudioFocus(fl, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
                AudioTrack t = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                        new AudioFormat.Builder().setSampleRate(SR).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                        total * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE);
                t.write(pcm, 0, total);
                t.play();
                Thread.sleep(total * 1000L / SR + 100);
                int head = t.getPlaybackHeadPosition();
                played = System.currentTimeMillis(); last = "suonati " + head + "/" + total + " campioni: " + spec;
                t.release();
            } catch (Exception e) {
                last = "errore: " + e;
            } finally {
                if (am != null) am.abandonAudioFocus(fl);
            }
        }}).start();
    }
}
