package it.passat.dashboard;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Adattatore OBD2 ELM327 Bluetooth "classico" (profilo seriale SPP).
 * L'adattatore va prima associato nelle impostazioni Bluetooth dello stereo (PIN di solito 1234 o 0000).
 * Qui si apre il canale seriale, si inizializza l'ELM327 e si leggono i PID standard a ciclo continuo.
 * Le risposte grezze vanno alla pagina, che le decodifica e le mostra.
 */
public class Obd {
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    interface Link { String xfer(String cmd, long timeoutMs) throws Exception; void close(); }

    final Context ctx;
    final SharedPreferences prefs;
    volatile String state = "spento", devName = "", devAddr = "", proto = "", elm = "";
    final Map<String, String[]> resp = new LinkedHashMap<>();
    final List<String> log = new ArrayList<>();
    volatile String dtc = null, dtcPend = null, mil = null; volatile long dtcAt = 0;
    volatile boolean wantDtc = false, wantClear = false, run = false;
    volatile String clearRes = "";
    Thread th; Link link;
    boolean[] sup = new boolean[0x61]; boolean supKnown = false;
    static boolean fake = false;
    final Object kickLock = new Object(); int fails = 0; volatile boolean userOff = false;
    /** v12: riprova subito (stereo riacceso, Bluetooth tornato) invece di aspettare. */
    void kick() { synchronized (kickLock) { kickLock.notifyAll(); } if ("spento".equals(state) && !userOff) { String a = prefs.getString("addr", ""); if (!a.isEmpty()) connect(a); } }

    Obd(Context c) { ctx = c; prefs = c.getSharedPreferences("obd", 0); }

    void L(String s) { synchronized (log) { log.add(new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date()) + " " + s); while (log.size() > 40) log.remove(0); } }

    String devices() {
        JSONArray a = new JSONArray();
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad != null && ad.isEnabled()) {
                for (BluetoothDevice d : ad.getBondedDevices()) {
                    String n = d.getName() == null ? "" : d.getName();
                    JSONObject o = new JSONObject();
                    o.put("name", n); o.put("addr", d.getAddress());
                    o.put("obd", n.matches("(?i).*(obd|elm|v-?link|vgate|icar|konnwei|carista|scan|kiwi|veepeak|327).*"));
                    a.put(o);
                }
            }
            if (fake) { JSONObject o = new JSONObject(); o.put("name", "OBDII (finto)"); o.put("addr", "FAKE"); o.put("obd", true); a.put(o); }
            JSONObject r = new JSONObject();
            r.put("bt", ad == null ? "assente" : ad.isEnabled() ? "acceso" : "spento");
            r.put("list", a); r.put("last", prefs.getString("addr", ""));
            return r.toString();
        } catch (Exception e) { return "{\"bt\":\"errore: " + e.getClass().getSimpleName() + "\",\"list\":[]}"; }
    }

    synchronized String connect(final String addr) {
        disconnect();
        userOff = false;
        devAddr = addr; run = true; state = "connessione";
        prefs.edit().putString("addr", addr).apply();
        th = new Thread(new Runnable() { public void run() { loop(); } }, "obd");
        th.start();
        return "ok";
    }

    synchronized void disconnect() {
        run = false;
        if (link != null) try { link.close(); } catch (Exception e) { }
        if (th != null) th.interrupt();
        th = null; link = null; state = "spento";
    }

    void readDtc() { wantDtc = true; }
    void clearDtc() { wantClear = true; }

    String stateJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("state", state); o.put("dev", devName); o.put("addr", devAddr); o.put("proto", proto); o.put("elm", elm);
            JSONObject r = new JSONObject();
            synchronized (resp) { for (Map.Entry<String, String[]> e : resp.entrySet()) { JSONObject x = new JSONObject(); x.put("r", e.getValue()[0]); x.put("t", Long.parseLong(e.getValue()[1])); r.put(e.getKey(), x); } }
            o.put("resp", r);
            o.put("dtc", dtc); o.put("pend", dtcPend); o.put("mil", mil); o.put("dtcAt", dtcAt); o.put("clear", clearRes);
            o.put("busy", wantDtc || wantClear);
            o.put("now", System.currentTimeMillis());
            JSONArray l = new JSONArray(); synchronized (log) { for (String s : log) l.put(s); } o.put("log", l);
            return o.toString();
        } catch (Exception e) { return "{\"state\":\"errore\"}"; }
    }

    // ---------- collegamento ----------
    Link open(String addr) throws Exception {
        if ("FAKE".equals(addr)) { devName = "OBDII (finto)"; return new FakeElm(); }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) throw new Exception("Bluetooth assente");
        if (!ad.isEnabled()) throw new Exception("Bluetooth spento");
        BluetoothDevice d = ad.getRemoteDevice(addr);
        devName = d.getName() == null ? addr : d.getName();
        try { ad.cancelDiscovery(); } catch (Exception e) { }
        Exception last = null;
        for (int m = 0; m < 3 && run; m++) {
            BluetoothSocket s = null;
            try {
                if (m == 0) s = d.createRfcommSocketToServiceRecord(SPP);
                else if (m == 1) s = d.createInsecureRfcommSocketToServiceRecord(SPP);
                else s = (BluetoothSocket) d.getClass().getMethod("createRfcommSocket", int.class).invoke(d, 1);
                s.connect();
                L("collegato (metodo " + (m + 1) + ")");
                return new SockLink(s);
            } catch (Exception e) { last = e; L("tentativo " + (m + 1) + " fallito: " + e.getMessage()); try { if (s != null) s.close(); } catch (Exception x) { } Thread.sleep(400); }
        }
        throw last == null ? new Exception("interrotto") : last;
    }

    static class SockLink implements Link {
        final BluetoothSocket s; final InputStream in; final OutputStream out;
        SockLink(BluetoothSocket s) throws Exception { this.s = s; in = s.getInputStream(); out = s.getOutputStream(); }
        public String xfer(String cmd, long to) throws Exception {
            while (in.available() > 0) in.read();
            out.write((cmd + "\r").getBytes("ASCII")); out.flush();
            StringBuilder b = new StringBuilder(); long end = System.currentTimeMillis() + to;
            while (System.currentTimeMillis() < end) {
                if (in.available() > 0) { int c = in.read(); if (c < 0) throw new Exception("collegamento chiuso"); if (c == '>') return b.toString(); b.append((char) c); }
                else Thread.sleep(8);
            }
            return b.toString() + (b.length() == 0 ? "TIMEOUT" : "");
        }
        public void close() { try { s.close(); } catch (Exception e) { } }
    }

    static String clean(String r) { return r == null ? "" : r.replace("\r", "\n").replace("SEARCHING...", "").replaceAll("\n+", "\n").trim(); }

    String q(String c, long to) throws Exception {
        String r = clean(link.xfer(c, to));
        long now = System.currentTimeMillis();
        synchronized (resp) { resp.put(c, new String[]{r, String.valueOf(now)}); }
        return r;
    }

    void supported(String r, int base) {
        // risposta tipo "41 00 BE 1F B8 13": 32 bit, il primo bit è il PID base+1
        String[] p = r.replace("\n", " ").trim().split("\\s+");
        for (int i = 0; i + 5 < p.length + 0; i++) {
            if (p[i].equals("41") && p[i + 1].equalsIgnoreCase(String.format("%02X", base))) {
                try {
                    long v = Long.parseLong(p[i + 2] + p[i + 3] + p[i + 4] + p[i + 5], 16);
                    for (int b = 0; b < 32; b++) if (((v >> (31 - b)) & 1) == 1 && base + b + 1 < sup.length) sup[base + b + 1] = true;
                    supKnown = true;
                } catch (Exception e) { }
                return;
            }
        }
    }

    boolean has(String cmd) { if (!supKnown) return true; int pid = Integer.parseInt(cmd.substring(2), 16); return pid < sup.length && sup[pid]; }

    void loop() {
        while (run) {
            try {
                state = "connessione"; L("collegamento a " + devAddr);
                link = open(devAddr);
                state = "inizializzazione";
                String z = q("ATZ", 2500); elm = z.replace("\n", " ").trim(); L("ATZ → " + elm);
                for (String c : new String[]{"ATE0", "ATL0", "ATS1", "ATH0", "ATAT1", "ATSP0"}) q(c, 1500);
                state = "ricerca protocollo";
                String r = q("0100", 12000); L("0100 → " + r.replace("\n", " "));
                if (!r.contains("41 00")) {
                    if (r.contains("UNABLE") || r.contains("NO DATA") || r.contains("ERROR") || r.contains("TIMEOUT")) throw new Exception("la centralina non risponde (" + r.replace("\n", " ") + "): accendi il quadro o il motore");
                    throw new Exception("risposta inattesa: " + r);
                }
                supported(r, 0);
                if (sup[0x20]) supported(q("0120", 3000), 0x20);
                if (sup[0x40]) supported(q("0140", 3000), 0x40);
                proto = q("ATDPN", 1500).replace("\n", " ");
                state = "connesso"; fails = 0; L("connesso, protocollo " + proto);
                String[] fast = {"010C", "010D", "0104", "010B", "0110"};
                String[] slow = {"0105", "010F", "0133", "015E", "0142", "0146", "012F", "0101"};
                int n = 0, miss = 0;
                while (run) {
                    if (wantClear) {
                        String c = q("04", 6000); clearRes = c.contains("44") ? "ok" : c; L("04 → " + c.replace("\n", " "));
                        wantClear = false; wantDtc = true;
                    }
                    if (wantDtc) {
                        mil = q("0101", 3000); dtc = q("03", 6000); dtcPend = q("07", 6000); dtcAt = System.currentTimeMillis();
                        L("03 → " + dtc.replace("\n", " ")); wantDtc = false;
                    }
                    for (String c : fast) if (has(c)) { String x = q(c, 1200); if (x.contains("TIMEOUT") || x.contains("STOPPED")) miss++; else miss = 0; }
                    String s = slow[n % slow.length];
                    if (has(s)) q(s, 1500);
                    if (n % 4 == 0) q("ATRV", 1000);
                    n++;
                    if (miss > 8) throw new Exception("nessuna risposta dalla centralina");
                    Thread.sleep(60);
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                if (!run) break;
                state = "errore: " + e.getMessage(); L(state);
                if (link != null) try { link.close(); } catch (Exception x) { }
                link = null;
                fails++; long wait = Math.min(30000, 4000L * fails); // riprova sempre, sempre più distanziato (massimo 30 s)
                try { synchronized (kickLock) { kickLock.wait(wait); } } catch (InterruptedException x) { break; }
            }
        }
        if (link != null) try { link.close(); } catch (Exception x) { }
    }

    /** Simulatore ELM327 per la prova sull'emulatore (che non ha il Bluetooth). Solo con BuildConfig.FAKE. */
    static class FakeElm implements Link {
        final long t0 = System.currentTimeMillis(); boolean cleared = false;
        static String h2(int v) { return String.format("%02X", v & 0xFF); }
        public String xfer(String c, long to) throws Exception {
            Thread.sleep(c.equals("0100") ? 600 : 15);
            double s = (System.currentTimeMillis() - t0) / 1000.0;
            if (c.equals("ATZ")) return "\r\rELM327 v1.5\r\r";
            if (c.equals("ATDPN")) return "A6\r\r";
            if (c.equals("ATRV")) return String.format(java.util.Locale.US, "%.1fV\r\r", 14.1 + 0.1 * Math.sin(s / 5));
            if (c.startsWith("AT")) return "OK\r\r";
            switch (c) {
                case "0100": return "SEARCHING...\r41 00 BE 3F B8 13\r\r";
                case "0120": return "41 20 80 07 A0 19\r\r";
                case "0140": return "41 40 FE D0 00 04\r\r";
                case "010C": { int rpm = (int) (1800 + 600 * Math.sin(s / 3)); int v = rpm * 4; return "41 0C " + h2(v >> 8) + " " + h2(v) + "\r\r"; }
                case "010D": return "41 0D " + h2((int) (72 + 20 * Math.sin(s / 3))) + "\r\r";
                case "0104": return "41 04 " + h2((int) ((40 + 25 * Math.sin(s / 3)) * 2.55)) + "\r\r";
                case "010B": return "41 0B " + h2((int) (160 + 40 * Math.sin(s / 3))) + "\r\r";
                case "0110": { int v = (int) ((32 + 12 * Math.sin(s / 3)) * 100); return "41 10 " + h2(v >> 8) + " " + h2(v) + "\r\r"; }
                case "0105": return "41 05 " + h2((int) Math.min(90, 35 + s * 3) + 40) + "\r\r";
                case "010F": return "41 0F " + h2(18 + 40) + "\r\r";
                case "0133": return "41 33 " + h2(100) + "\r\r";
                case "015E": return "NO DATA\r\r";
                case "0142": return "NO DATA\r\r";
                case "0146": return "41 46 " + h2(13 + 40) + "\r\r";
                case "012F": return "NO DATA\r\r";
                case "0101": return cleared ? "41 01 00 07 65 00\r\r" : "41 01 82 07 65 00\r\r";
                case "03": return cleared ? "43 00\r\r" : "43 02 04 01 02 34\r\r";
                case "07": return cleared ? "47 00\r\r" : "47 01 03 80\r\r";
                case "04": cleared = true; return "44\r\r";
            }
            return "NO DATA\r\r";
        }
        public void close() { }
    }
}
