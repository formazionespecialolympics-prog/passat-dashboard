package it.passat.dashboard;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;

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
    // v4.21: seconda scelta, EfficientDet-Lite0 int8 (320x320, 90 classi COCO, uscita grezza: i riquadri si calcolano qui con le ancore)
    static final int EN = 320, NA = 19206, NC = 90;
    static final int[] WANT = {0, 1, 2, 3, 5, 7, 9, 12};
    final Context ctx; final DvrCam dvr;
    org.tensorflow.lite.Interpreter tfl; String err = "";
    volatile long lastAsk = 0; Thread th;
    volatile float cx = .5f, cy = .5f;
    volatile JSONArray full = new JSONArray(), crop = new JSONArray();
    volatile long fullAt = 0, cropAt = 0; volatile int ms = 0, runs = 0, srcW = 0, srcH = 0; volatile float gain = 1f, luma = 0f;
    volatile long fullFrameAt = 0, cropFrameAt = 0; volatile int lagMs = 0;
    long lastSeq = -1; int pass = 0; volatile int seen = 0;
    ByteBuffer inBuf; int[] px = new int[IN * IN];
    volatile String engine = "ssd"; org.tensorflow.lite.Interpreter eff; String effErr = "";
    ByteBuffer effIn, effSc, effBx; int scIdx = -1, bxIdx = -1; float[] anc; int[] pxE = new int[EN * EN];
    volatile int infMs = 0; byte[] fillBuf;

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

    /** Scelta del motore dalla pagina: "ssd" (attuale, di serie) o "eff" (EfficientDet-Lite0). */
    synchronized void setEngine(String e) {
        String n = "eff".equals(e) ? "eff" : "ssd";
        if (n.equals(engine)) return;
        engine = n; full = new JSONArray(); crop = new JSONArray(); fullAt = 0; cropAt = 0; ms = 0; infMs = 0; runs = 0; pass = 0;
    }

    boolean ensureEff() {
        if (eff != null) return true;
        try {
            AssetFileDescriptor fd = ctx.getAssets().openFd("efficientdet_lite0.tflite");
            FileInputStream in = new FileInputStream(fd.getFileDescriptor());
            MappedByteBuffer m = in.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getDeclaredLength());
            org.tensorflow.lite.Interpreter.Options o = new org.tensorflow.lite.Interpreter.Options();
            o.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            org.tensorflow.lite.Interpreter t = new org.tensorflow.lite.Interpreter(m, o);
            int sc = -1, bx = -1;
            for (int i = 0; i < t.getOutputTensorCount(); i++) {
                int[] sh = t.getOutputTensor(i).shape();
                if (sh.length == 3 && sh[1] == NA && sh[2] == NC) sc = i; else if (sh.length == 3 && sh[1] == NA && sh[2] == 4) bx = i;
            }
            if (sc < 0 || bx < 0) throw new IllegalStateException("uscite del modello inattese");
            scIdx = sc; bxIdx = bx;
            effIn = ByteBuffer.allocateDirect(EN * EN * 3).order(ByteOrder.nativeOrder());
            effSc = ByteBuffer.allocateDirect(NA * NC * 4).order(ByteOrder.nativeOrder());
            effBx = ByteBuffer.allocateDirect(NA * 4 * 4).order(ByteOrder.nativeOrder());
            anc = buildAnchors();
            eff = t; effErr = "";
            return true;
        } catch (Throwable t) { effErr = "EfficientDet: " + t; return false; }
    }

    /** Ancore standard di EfficientDet (livelli 3-7, 3 scale x 3 forme, lato base 4 x passo), ordine: riga, colonna, ancora. */
    static float[] buildAnchors() {
        float[] a = new float[NA * 4]; int k = 0;
        float[] ar = {1f, 2f, .5f};
        for (int l = 3; l <= 7; l++) {
            int st = 1 << l, n = (int) Math.ceil(EN / (double) st);
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
                for (int sc = 0; sc < 3; sc++) for (int q = 0; q < 3; q++) {
                    double b = 4.0 * st * Math.pow(2.0, sc / 3.0);
                    a[k++] = (y + .5f) * st; a[k++] = (x + .5f) * st; a[k++] = (float) (b / Math.sqrt(ar[q])); a[k++] = (float) (b * Math.sqrt(ar[q]));
                }
        }
        return a;
    }

    /** Chiamata dalla pagina: risultati più recenti; tiene acceso il filo di riconoscimento per 3 secondi. */
    synchronized String poll(float vx, float vy) {
        lastAsk = System.currentTimeMillis(); cx = vx; cy = vy;
        if (tfl == null && !ensure()) return "{\"ok\":false,\"err\":" + JSONObject.quote(err) + "}";
        if ("eff".equals(engine) && eff == null && !ensureEff()) { engine = "ssd"; err = effErr; } // modello mancante (app vecchia): si torna all'attuale e lo si dice
        if (th == null || !th.isAlive()) { th = new Thread(new Runnable() { public void run() { loop(); } }, "det"); th.setPriority(Thread.NORM_PRIORITY - 1); th.start(); }
        try {
            JSONObject o = new JSONObject(); long now = System.currentTimeMillis();
            o.put("ok", true); o.put("err", err); o.put("seen", seen); o.put("ms", ms); o.put("inf", infMs); o.put("engine", engine); o.put("gain", Math.round(gain * 100) / 100.0); o.put("luma", Math.round(luma)); o.put("runs", runs); o.put("w", srcW); o.put("h", srcH);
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
        final boolean E = "eff".equals(engine) && eff != null; final int S = E ? EN : IN; final int[] pp = E ? pxE : px; final ByteBuffer ib = E ? effIn : inBuf;
        BitmapFactory.Options b0 = new BitmapFactory.Options(); b0.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(j, 0, j.length, b0);
        int W = b0.outWidth, H = b0.outHeight; if (W <= 0 || H <= 0) { err = "dimensioni immagine non lette"; return; }
        boolean isCrop = (pass++ % 2) == 1;
        BitmapFactory.Options op = new BitmapFactory.Options(); op.inSampleSize = isCrop ? 1 : (W >= 1000 ? 2 : 1); op.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = null, src;
        int ox = 0, oy = 0, rw, rh; float sc;
        if (isCrop) { // riquadro centrale ingrandito: oggetti lontani e piccoli. v4.22.4: si decodifica solo quel riquadro, non tutta l'immagine
            rw = Math.round(W * .5f); rh = Math.round(Math.min(H, rw * .75f));
            ox = Math.max(0, Math.min(W - rw, Math.round(cx * W - rw / 2f)));
            oy = Math.max(0, Math.min(H - rh, Math.round(cy * H - rh * .35f)));
            try { BitmapRegionDecoder rd = BitmapRegionDecoder.newInstance(j, 0, j.length, false); try { b = rd.decodeRegion(new Rect(ox, oy, ox + rw, oy + rh), op); } finally { rd.recycle(); } } catch (Throwable t) { b = null; }
            if (b != null && (b.getWidth() != rw || b.getHeight() != rh)) { b.recycle(); b = null; }
            if (b != null) { src = b; sc = 1f; }
            else { // se il riquadro non si decodifica da solo, si fa come prima
                Bitmap full = BitmapFactory.decodeByteArray(j, 0, j.length, op); if (full == null) { err = "immagine non decodificata"; return; }
                sc = (float) W / full.getWidth();
                rw = Math.round(full.getWidth() * .5f); rh = Math.round(Math.min(full.getHeight(), rw * .75f));
                ox = Math.max(0, Math.min(full.getWidth() - rw, Math.round(cx * full.getWidth() - rw / 2f)));
                oy = Math.max(0, Math.min(full.getHeight() - rh, Math.round(cy * full.getHeight() - rh * .35f)));
                src = Bitmap.createBitmap(full, ox, oy, rw, rh); b = full;
                if (src == full) b = null;
            }
        } else {
            b = BitmapFactory.decodeByteArray(j, 0, j.length, op); if (b == null) { err = "immagine non decodificata"; return; }
            sc = (float) W / b.getWidth(); rw = b.getWidth(); rh = b.getHeight(); src = b;
        }
        Bitmap in = Bitmap.createScaledBitmap(src, S, S, true);
        in.getPixels(pp, 0, S, 0, 0, S, S);
        ib.rewind();
        // di notte (immagine scura) si schiarisce: l'infrarosso e le luci lasciano le auto quasi nere
        long ls = 0; for (int p = 0; p < pp.length; p += 7) ls += (((pp[p] >> 16) & 0xFF) * 3 + ((pp[p] >> 8) & 0xFF) * 6 + (pp[p] & 0xFF)) / 10;
        float mean = ls / (float) ((pp.length + 6) / 7); luma = mean;
        float g = mean < 90f ? Math.min(2.4f, 110f / Math.max(mean, 25f)) : 1f; gain = g;
        if (fillBuf == null || fillBuf.length != pp.length * 3) fillBuf = new byte[pp.length * 3];
        final byte[] fb0 = fillBuf; int fi = 0;
        if (g > 1.01f) {
            for (int p : pp) { fb0[fi++] = (byte) Math.min(255, Math.round(((p >> 16) & 0xFF) * g)); fb0[fi++] = (byte) Math.min(255, Math.round(((p >> 8) & 0xFF) * g)); fb0[fi++] = (byte) Math.min(255, Math.round((p & 0xFF) * g)); }
        } else {
            for (int p : pp) { fb0[fi++] = (byte) (p >> 16); fb0[fi++] = (byte) (p >> 8); fb0[fi++] = (byte) p; }
        }
        ib.put(fb0);
        ib.rewind();
        JSONArray a = new JSONArray(); long ti = System.currentTimeMillis();
        if (E) {
            decodeEff(ib, isCrop, a, ox, oy, rw, rh, sc);
            infMs = (int) (infMs * .7 + (System.currentTimeMillis() - ti) * .3);
            if (in != src) in.recycle(); if (b != null && src != b) src.recycle(); if (b != null) b.recycle(); else src.recycle();
            finish(a, isCrop, W, H, frameAt, t0); return;
        }
        float[][][] loc = new float[1][10][4]; float[][] cls = new float[1][10]; float[][] scr = new float[1][10]; float[] num = new float[1];
        Map<Integer, Object> out = new HashMap<Integer, Object>(); out.put(0, loc); out.put(1, cls); out.put(2, scr); out.put(3, num);
        tfl.runForMultipleInputsOutputs(new Object[]{inBuf}, out);
        infMs = (int) (infMs * .7 + (System.currentTimeMillis() - ti) * .3);
        int n = Math.min(10, (int) num[0]);
        float thr0 = isCrop ? .28f : .28f; // v2.9.3: anche i deboli; la pagina li accetta solo con forma e posizione da veicolo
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
        if (in != src) in.recycle(); if (b != null && src != b) src.recycle(); if (b != null) b.recycle(); else src.recycle();
        finish(a, isCrop, W, H, frameAt, t0);
    }

    void finish(JSONArray a, boolean isCrop, int W, int H, long frameAt, long t0) {
        srcW = W; srcH = H; long now = System.currentTimeMillis();
        if (isCrop) { crop = a; cropAt = now; cropFrameAt = frameAt; } else { full = a; fullAt = now; fullFrameAt = frameAt; }
        if (frameAt > 0) lagMs = (int) (lagMs * .7 + (now - frameAt) * .3);
        ms = (int) (ms * .7 + (now - t0) * .3); runs++;
    }

    /** Esegue EfficientDet e trasforma l'uscita grezza in riquadri (soglia per classe, poi NMS per classe), nello stesso formato dell'altro motore. */
    void decodeEff(ByteBuffer ib, boolean isCrop, JSONArray res, int ox, int oy, int rw, int rh, float sc) {
        Map<Integer, Object> out = new HashMap<Integer, Object>(); effSc.rewind(); effBx.rewind(); out.put(scIdx, effSc); out.put(bxIdx, effBx);
        eff.runForMultipleInputsOutputs(new Object[]{ib}, out);
        effSc.rewind(); effBx.rewind(); java.nio.FloatBuffer fs = effSc.asFloatBuffer(), fb = effBx.asFloatBuffer();
        final int MAX = 240; int[] ci = new int[MAX], cc = new int[MAX]; float[] cs = new float[MAX]; int nc = 0;
        for (int i = 0; i < NA; i++) {
            int base = i * NC;
            for (int w = 0; w < WANT.length; w++) {
                int c = WANT[w]; float s = fs.get(base + c);
                float thr = (c == 9 || c == 12) ? (gain > 1.3f ? .22f : .28f) : .22f; // v2.9.3: deboli per la pagina
                if (s < thr) continue;
                if (nc < MAX) { ci[nc] = i; cc[nc] = c; cs[nc] = s; nc++; }
                else { int mn = 0; for (int q = 1; q < MAX; q++) if (cs[q] < cs[mn]) mn = q; if (s > cs[mn]) { ci[mn] = i; cc[mn] = c; cs[mn] = s; } }
            }
        }
        // ordine per punteggio (inserimento) e NMS per classe
        Integer[] ord = new Integer[nc]; for (int q = 0; q < nc; q++) ord[q] = q;
        final float[] csf = cs; java.util.Arrays.sort(ord, new java.util.Comparator<Integer>() { public int compare(Integer x, Integer y) { return Float.compare(csf[y], csf[x]); } });
        float[][] kept = new float[10][4]; int[] kc = new int[10]; float[] ks = new float[10]; int nk = 0;
        for (int oi = 0; oi < nc && nk < 10; oi++) {
            int q = ord[oi], i = ci[q]; int ai = i * 4, bi = i * 4;
            float yc = fb.get(bi) * anc[ai + 2] + anc[ai], xc = fb.get(bi + 1) * anc[ai + 3] + anc[ai + 1];
            float h = (float) Math.exp(fb.get(bi + 2)) * anc[ai + 2], w = (float) Math.exp(fb.get(bi + 3)) * anc[ai + 3];
            float x0 = Math.max(0, xc - w / 2) / EN, y0 = Math.max(0, yc - h / 2) / EN, x1 = Math.min(EN, xc + w / 2) / EN, y1 = Math.min(EN, yc + h / 2) / EN;
            if (x1 <= x0 || y1 <= y0) continue;
            boolean dup = false;
            for (int k = 0; k < nk && !dup; k++) {
                if (kc[k] != cc[q]) continue;
                float ix = Math.min(x1, kept[k][2]) - Math.max(x0, kept[k][0]), iy = Math.min(y1, kept[k][3]) - Math.max(y0, kept[k][1]);
                if (ix <= 0 || iy <= 0) continue;
                float inter = ix * iy, un = (x1 - x0) * (y1 - y0) + (kept[k][2] - kept[k][0]) * (kept[k][3] - kept[k][1]) - inter;
                if (inter / un > .45f) dup = true;
            }
            if (dup) continue;
            kept[nk][0] = x0; kept[nk][1] = y0; kept[nk][2] = x1; kept[nk][3] = y1; kc[nk] = cc[q]; ks[nk] = cs[q]; nk++;
            float bx = (ox + x0 * rw) * sc, by = (oy + y0 * rh) * sc, bw = (x1 - x0) * rw * sc, bh = (y1 - y0) * rh * sc;
            if (bw < 4 || bh < 4) continue;
            try { JSONObject d = new JSONObject(); d.put("class", LAB[cc[q]]); d.put("score", Math.round(cs[q] * 100) / 100.0);
                JSONArray bb = new JSONArray(); bb.put(Math.round(bx)); bb.put(Math.round(by)); bb.put(Math.round(bw)); bb.put(Math.round(bh)); d.put("bbox", bb); res.put(d); } catch (Exception e) { }
        }
    }
}
