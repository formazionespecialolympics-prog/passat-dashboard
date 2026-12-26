package it.passat.dashboard;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/**
 * Riconoscimento di auto, camion, moto, bici e pedoni fatto dall'app (TensorFlow Lite, modello COCO SSD MobileNet
 * quantizzato) sulle immagini della webcam F-Vision. Gira in un filo a parte: la pagina non deve più caricare
 * TensorFlow.js e resta fluida. Due passate alternate come prima: immagine intera e riquadro verso il punto di fuga.
 */
public class Detector {
    // indici dell'uscita del modello (riga della labelmap meno 1): 9 = semaforo, 12 = stop
    static final String[] LAB = {"person", "bicycle", "car", "motorcycle", null, "bus", null, "truck", null, "traffic light", null, null, "stop sign"};
    static final int IN = 300;
    final Context ctx; final DvrCam dvr;
    org.tensorflow.lite.Interpreter tfl; String err = "";
    volatile long lastAsk = 0; Thread th;
    volatile float cx = .5f, cy = .5f;
    volatile JSONArray full = new JSONArray(), crop = new JSONArray();
    volatile long fullAt = 0, cropAt = 0; volatile int ms = 0, runs = 0, srcW = 0, srcH = 0; volatile float gain = 1f, luma = 0f;
    volatile long fullFrameAt = 0, cropFrameAt = 0; volatile int lagMs = 0;
    long lastSeq = -1; int pass = 0; volatile int seen = 0;
    ByteBuffer inBuf; int[] px = new int[IN * IN];

    Detector(Context c, DvrCam d) { ctx = c; dvr = d; }

    boolean ensure() {
        if (tfl != null) return true;
        try {
            AssetFileDescriptor fd = ctx.getAssets().openFd("detect.tflite");
            FileInputStream in = new FileInputStream(fd.getFileDescriptor());
            MappedByteBuffer m = in.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getDeclaredLength());
            org.tensorflow.lite.Interpreter.Options o = new org.tensorflow.lite.Interpreter.Options();
            o.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            tfl = new org.tensorflow.lite.Interpreter(m, o);
            inBuf = ByteBuffer.allocateDirect(IN * IN * 3).order(ByteOrder.nativeOrder());
            return true;
        } catch (Throwable t) { err = String.valueOf(t); return false; }
    }

    /** Chiamata dalla pagina: risultati più recenti; tiene acceso il filo di riconoscimento per 3 secondi. */
    synchronized String poll(float vx, float vy) {
        lastAsk = System.currentTimeMillis(); cx = vx; cy = vy;
        if (tfl == null && !ensure()) return "{\"ok\":false,\"err\":" + JSONObject.quote(err) + "}";
        if (th == null || !th.isAlive()) { th = new Thread(new Runnable() { public void run() { loop(); } }, "det"); th.setPriority(Thread.NORM_PRIORITY - 1); th.start(); }
        try {
            JSONObject o = new JSONObject(); long now = System.currentTimeMillis();
            o.put("ok", true); o.put("err", err); o.put("seen", seen); o.put("ms", ms); o.put("gain", Math.round(gain * 100) / 100.0); o.put("luma", Math.round(luma)); o.put("runs", runs); o.put("w", srcW); o.put("h", srcH);
            o.put("lag", lagMs); o.put("full", full); o.put("fullAge", fullAt == 0 ? 99999 : now - fullAt); o.put("fullLag", fullFrameAt == 0 ? 99999 : now - fullFrameAt);
            o.put("crop", crop); o.put("cropAge", cropAt == 0 ? 99999 : now - cropAt); o.put("cropLag", cropFrameAt == 0 ? 99999 : now - cropFrameAt);
            return o.toString();
        } catch (Exception e) { return "{\"ok\":false}"; }
    }

    void loop() {
        while (System.currentTimeMillis() - lastAsk < 3000) {
            byte[] j; long s, at;
            synchronized (dvr.lock) { j = dvr.latest; s = dvr.seq; at = dvr.latestAt; }
            if (j == null || s == lastSeq) { try { Thread.sleep(15); } catch (InterruptedException e) { break; } continue; }
            lastSeq = s; seen++;
            try { run(j, at); } catch (Throwable t) { java.io.StringWriter sw = new java.io.StringWriter(); t.printStackTrace(new java.io.PrintWriter(sw)); err = sw.toString().substring(0, Math.min(600, sw.toString().length())); try { Thread.sleep(200); } catch (InterruptedException e) { break; } }
        }
        th = null;
    }

    void run(byte[] j, long frameAt) {
        long t0 = System.currentTimeMillis();
        BitmapFactory.Options b0 = new BitmapFactory.Options(); b0.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(j, 0, j.length, b0);
        int W = b0.outWidth, H = b0.outHeight; if (W <= 0 || H <= 0) { err = "dimensioni immagine non lette"; return; }
        boolean isCrop = (pass++ % 2) == 1;
        BitmapFactory.Options op = new BitmapFactory.Options(); op.inSampleSize = isCrop ? 1 : (W >= 1000 ? 2 : 1); op.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = BitmapFactory.decodeByteArray(j, 0, j.length, op); if (b == null) { err = "immagine non decodificata"; return; }
        float sc = (float) W / b.getWidth();
        int ox = 0, oy = 0, rw = b.getWidth(), rh = b.getHeight();
        if (isCrop) { // riquadro centrale ingrandito: oggetti lontani e piccoli
            rw = Math.round(b.getWidth() * .5f); rh = Math.round(Math.min(b.getHeight(), rw * .75f));
            ox = Math.max(0, Math.min(b.getWidth() - rw, Math.round(cx * b.getWidth() - rw / 2f)));
            oy = Math.max(0, Math.min(b.getHeight() - rh, Math.round(cy * b.getHeight() - rh * .35f)));
        }
        Bitmap src = isCrop ? Bitmap.createBitmap(b, ox, oy, rw, rh) : b;
        Bitmap in = Bitmap.createScaledBitmap(src, IN, IN, true);
        in.getPixels(px, 0, IN, 0, 0, IN, IN);
        inBuf.rewind();
        // di notte (immagine scura) si schiarisce: l'infrarosso e le luci lasciano le auto quasi nere
        long ls = 0; for (int p = 0; p < px.length; p += 7) ls += (((px[p] >> 16) & 0xFF) * 3 + ((px[p] >> 8) & 0xFF) * 6 + (px[p] & 0xFF)) / 10;
        float mean = ls / (float) ((px.length + 6) / 7); luma = mean;
        float g = mean < 90f ? Math.min(2.4f, 110f / Math.max(mean, 25f)) : 1f; gain = g;
        for (int p : px) {
            int cr = (p >> 16) & 0xFF, cg = (p >> 8) & 0xFF, cb = p & 0xFF;
            if (g > 1.01f) { cr = Math.min(255, Math.round(cr * g)); cg = Math.min(255, Math.round(cg * g)); cb = Math.min(255, Math.round(cb * g)); }
            inBuf.put((byte) cr); inBuf.put((byte) cg); inBuf.put((byte) cb);
        }
        inBuf.rewind();
        float[][][] loc = new float[1][10][4]; float[][] cls = new float[1][10]; float[][] scr = new float[1][10]; float[] num = new float[1];
        Map<Integer, Object> out = new HashMap<Integer, Object>(); out.put(0, loc); out.put(1, cls); out.put(2, scr); out.put(3, num);
        tfl.runForMultipleInputsOutputs(new Object[]{inBuf}, out);
        JSONArray a = new JSONArray(); int n = Math.min(10, (int) num[0]);
        float thr0 = isCrop ? .40f : .44f;
        for (int i = 0; i < n; i++) {
            int c = (int) cls[0][i]; if (c < 0 || c >= LAB.length || LAB[c] == null) continue;
            // di notte semafori e stop hanno punteggi più bassi
            float thr = (c == 9 || c == 12) ? (gain > 1.3f ? .28f : .35f) : thr0;
            if (scr[0][i] < thr) continue;
            float y0 = loc[0][i][0], x0 = loc[0][i][1], y1 = loc[0][i][2], x1 = loc[0][i][3];
            float bx = (ox + x0 * rw) * sc, by = (oy + y0 * rh) * sc, bw = (x1 - x0) * rw * sc, bh = (y1 - y0) * rh * sc;
            if (bw < 4 || bh < 4) continue;
            try { JSONObject d = new JSONObject(); d.put("class", LAB[c]); d.put("score", Math.round(scr[0][i] * 100) / 100.0);
                JSONArray bb = new JSONArray(); bb.put(Math.round(bx)); bb.put(Math.round(by)); bb.put(Math.round(bw)); bb.put(Math.round(bh)); d.put("bbox", bb); a.put(d); } catch (Exception e) { }
        }
        if (in != src) in.recycle(); if (src != b) src.recycle(); b.recycle();
        srcW = W; srcH = H; long now = System.currentTimeMillis();
        if (isCrop) { crop = a; cropAt = now; cropFrameAt = frameAt; } else { full = a; fullAt = now; fullFrameAt = frameAt; }
        if (frameAt > 0) lagMs = (int) (lagMs * .7 + (now - frameAt) * .3);
        ms = (int) (ms * .7 + (now - t0) * .3); runs++;
    }
}
