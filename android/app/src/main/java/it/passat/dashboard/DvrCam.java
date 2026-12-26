package it.passat.dashboard;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.system.Os;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Webcam USB F-Vision ("GENERAL - AUDIO", USB 1902:3241) che lo stereo vede come chiavetta:
 * il video in diretta è il file VSFILE nella sua memoria (intestazione di 8704 byte e poi immagini JPEG).
 * Qui si cerca il file e se ne legge l'ultima immagine, senza usare il codice dell'app del produttore.
 * Ogni lettura riapre il file; si prova anche la lettura diretta (O_DIRECT) per non ricevere immagini vecchie dalla cache.
 */
public class DvrCam {
    static final String[] NAMES = {"VSFILE", "avc"};
    final Context ctx;
    String path;           // file trovato
    Uri docUri;            // oppure documento concesso dall'utente (Storage Access Framework)
    String mode = "";      // come si riesce a leggere
    String lastErr = "";
    int frames = 0;
    int readSize = 1 << 20; int jpgSize = 0;   // si legge solo la coda necessaria (circa 3 immagini), non 1 MB ogni volta
    // produttore in sottofondo: legge di continuo l'ultima immagine mentre la pagina disegna la precedente
    final Object lock = new Object(); byte[] latest; long seq = 0; volatile long lastAsk = 0; Thread prod; int fps10 = 0;
    long lastHash = 0; int same = 0;
    volatile long latestAt = 0; volatile int readMs = 0; volatile long fileAge = -1; volatile int gapMs = 0; long prevPub = 0;   // misure dei ritardi (mostrate in Diagnosi)
    static boolean fake;   // solo per la prova sull'emulatore

    DvrCam(Context c) { ctx = c; }

    static List<String> mounts() {
        List<String> out = new ArrayList<String>();
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/mounts"));
            String l;
            while ((l = r.readLine()) != null) {
                String[] p = l.split(" ");
                if (p.length < 3) continue;
                String m = p[1];
                if (m.contains("usb") || m.contains("udisk") || m.startsWith("/storage/") || m.startsWith("/mnt/media_rw/") || p[2].contains("vfat") || p[2].contains("exfat") || p[2].contains("fuse"))
                    out.add(p[0] + " " + m + " " + p[2] + " " + (p.length > 3 ? p[3] : ""));
            }
            r.close();
        } catch (Exception e) { out.add("non leggibile: " + e); }
        return out;
    }

    Set<File> roots() {
        Set<File> s = new LinkedHashSet<File>();
        for (String l : mounts()) { String[] p = l.split(" "); if (p.length > 1 && !p[1].contains("emulated")) s.add(new File(p[1])); }
        File[] st = new File("/storage").listFiles();
        if (st != null) for (File f : st) if (f.isDirectory() && !f.getName().equals("emulated") && !f.getName().equals("self")) s.add(f);
        File[] ext = ctx.getExternalFilesDirs(null);
        if (ext != null) for (File f : ext) { if (f == null) continue; String a = f.getAbsolutePath(); int i = a.indexOf("/Android/"); if (i > 0) s.add(new File(a.substring(0, i))); }
        if (fake) s.add(new File("/sdcard/Download/dvrtest"));
        return s;
    }

    File search(File dir, int depth) {
        if (dir == null || depth > 3) return null;
        for (String n : NAMES) { File f = new File(dir, n); if (f.isFile()) return f; }
        if (depth == 3) return null;
        File[] ch = dir.listFiles();
        if (ch != null) for (File c : ch) if (c.isDirectory() && !c.getName().startsWith(".") && !c.getName().equals("Android")) { File r = search(c, depth + 1); if (r != null) return r; }
        return null;
    }

    synchronized String locate() {
        if (path != null && new File(path).isFile()) return path;
        path = null;
        for (File r : roots()) { File f = search(r, 0); if (f != null) { path = f.getAbsolutePath(); break; } }
        return path;
    }

    /** Legge fino a 1 MB dalla fine del file (l'immagine più recente è in fondo). */
    byte[] readRaw() throws Exception {
        if (docUri != null && path == null) {
            InputStream in = ctx.getContentResolver().openInputStream(docUri);
            try { return readAll(in, 4 << 20); } finally { in.close(); }
        }
        String p = locate();
        if (p == null) throw new IllegalStateException("VSFILE non trovato");
        File f = new File(p);
        // 1) lettura diretta, senza cache del sistema
        if (!"normale".equals(mode)) {
            try {
                int odirect = Build.SUPPORTED_ABIS.length > 0 && Build.SUPPORTED_ABIS[0].startsWith("arm") ? 0x10000 : 0x4000;
                FileDescriptor fd = Os.open(p, android.system.OsConstants.O_RDONLY | odirect, 0);
                try {
                    long len = f.length(); int want = (int) Math.min(Math.max(len, 0), readSize); want = (want + 4095) & ~4095; if (want == 0) want = 1 << 20;
                    long start = Math.max(0, len - want) & ~4095L;
                    java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocateDirect(want + 4096);
                    int off = (int) ((4096 - (addr(bb) & 4095)) & 4095);
                    bb.position(off); bb.limit(off + want);
                    java.nio.ByteBuffer sl = bb.slice();
                    int tot = 0;
                    while (sl.hasRemaining()) { int n = Os.pread(fd, sl, start + tot); if (n <= 0) break; tot += n; }
                    byte[] out = new byte[tot]; sl.flip(); sl.get(out, 0, tot);
                    mode = "diretta";
                    return out;
                } finally { Os.close(fd); }
            } catch (Throwable t) { if (!"diretta".equals(mode)) { mode = "normale"; lastErr = "lettura diretta: " + t; } }
        }
        // 2) lettura normale, riaprendo ogni volta
        FileInputStream in = new FileInputStream(f);
        try { long len = f.length(); if (len > (1 << 20)) in.skip(len - (1 << 20)); return readAll(in, 1 << 20); } finally { in.close(); }
    }

    static long addr(java.nio.ByteBuffer b) {
        try { java.lang.reflect.Field fl = java.nio.Buffer.class.getDeclaredField("address"); fl.setAccessible(true); return fl.getLong(b); } catch (Throwable t) { return 0; }
    }

    static byte[] readAll(InputStream in, int max) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() >= max) break; }
        return bo.toByteArray();
    }

    /** L'ultima immagine JPEG completa nel file, o null. */
    synchronized byte[] frame() {
        try {
            byte[] b = readRaw();
            try { if (path != null) fileAge = System.currentTimeMillis() - new File(path).lastModified(); } catch (Throwable t0) { }
            int end = -1;
            for (int i = b.length - 2; i >= 1; i--) if ((b[i] & 0xff) == 0xFF && (b[i + 1] & 0xff) == 0xD9) { end = i + 2; break; }
            if (end < 0) { if (readSize < (1 << 20)) { readSize = 1 << 20; return frame(); } lastErr = "nessuna immagine nel file (" + b.length + " byte)"; return null; }
            int st = -1;
            for (int i = end - 4; i >= 0; i--) if ((b[i] & 0xff) == 0xFF && (b[i + 1] & 0xff) == 0xD8 && (b[i + 2] & 0xff) == 0xFF) { st = i; break; }
            if (st < 0) { if (readSize < (1 << 20)) { readSize = 1 << 20; return frame(); } lastErr = "immagine incompleta"; return null; }
            byte[] jpg = java.util.Arrays.copyOfRange(b, st, end);
            jpgSize = jpg.length; readSize = Math.min(1 << 20, Math.max(256 << 10, ((jpgSize * 3) + 4095) & ~4095));
            long h = java.util.Arrays.hashCode(jpg);
            if (h == lastHash) same++; else { same = 0; lastHash = h; }
            if (same > 400) { path = null; same = 0; } // v12: immagine ferma da troppo: si ricerca il file (webcam staccata e ricollegata)
            frames++;
            return jpg;
        } catch (Throwable t) { lastErr = String.valueOf(t); return null; }
    }

    /** Immagine più nuova di quella che la pagina ha già (after), aspettando al massimo waitMs. */
    byte[] next(long after, long waitMs, long[] outSeq) {
        lastAsk = System.currentTimeMillis();
        synchronized (lock) {
            if (prod == null || !prod.isAlive()) { prod = new Thread(new Runnable() { public void run() { loop(); } }, "dvr"); prod.start(); }
            long until = System.currentTimeMillis() + waitMs;
            while (seq <= after || latest == null) { long w = until - System.currentTimeMillis(); if (w <= 0) break; try { lock.wait(w); } catch (InterruptedException e) { break; } }
            outSeq[0] = seq; return latest;
        }
    }

    void loop() {
        long t0 = System.currentTimeMillis(); int n = 0; long prevHash = 0;
        while (System.currentTimeMillis() - lastAsk < 3000) {
            long r0 = System.currentTimeMillis();
            byte[] j = frame();
            readMs = (int) (readMs * .8 + (System.currentTimeMillis() - r0) * .2);
            if (j == null) { try { Thread.sleep(150); } catch (InterruptedException e) { break; } continue; }
            if (lastHash != prevHash) { prevHash = lastHash; long pn = System.currentTimeMillis(); if (prevPub > 0) gapMs = (int) (gapMs * .8 + (pn - prevPub) * .2); prevPub = pn; synchronized (lock) { latest = j; latestAt = pn; seq++; lock.notifyAll(); } n++; }
            else { try { Thread.sleep(8); } catch (InterruptedException e) { break; } }
            long now = System.currentTimeMillis(); if (now - t0 >= 2000) { fps10 = (int) (n * 10000L / (now - t0)); n = 0; t0 = now; }
        }
        synchronized (lock) { prod = null; }
    }

    JSONObject info() {
        JSONObject o = new JSONObject();
        try {
            o.put("file", locate() == null ? (docUri != null ? docUri.toString() : JSONObject.NULL) : path);
            o.put("lettura", mode);
            o.put("immagini_lette", frames);
            o.put("uguali_di_fila", same);
            o.put("immagini_al_secondo", fps10 / 10.0);
            o.put("lettura_kb", readSize >> 10);
            o.put("kb_immagine", jpgSize >> 10);
            o.put("ms_lettura", readMs);
            o.put("ms_tra_immagini_nuove", gapMs);
            o.put("eta_file_ms", fileAge);
            o.put("eta_ultima_immagine_ms", latestAt == 0 ? -1 : System.currentTimeMillis() - latestAt);
            o.put("errore", lastErr);
            o.put("montaggi", new JSONArray(mounts()));
            JSONArray st = new JSONArray(); File[] fs = new File("/storage").listFiles(); if (fs != null) for (File f : fs) st.put(f.getName() + (f.canRead() ? "" : " (non leggibile)"));
            o.put("storage", st);
        } catch (Exception e) { }
        return o;
    }
}
