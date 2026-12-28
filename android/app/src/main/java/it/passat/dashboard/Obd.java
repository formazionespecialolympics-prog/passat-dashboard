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
    /** v2.9: prova DPF (solo lettura): risultato grezzo leggibile sullo schermo dello stereo. */
    volatile boolean wantProbe = false, probeBusy = false; volatile String probeMsg = "";
    final List<String> probe = new ArrayList<>();
    Thread th; Link link;
    boolean[] sup = new boolean[0x61]; boolean supKnown = false;
    static boolean fake = false;
    final Object kickLock = new Object(); int fails = 0; volatile boolean userOff = false;
    /** v14: ogni collegamento ha il suo numero: un vecchio tentativo rimasto appeso non può più andare avanti insieme al nuovo. */
    volatile int gen = 0;
    /** v14: socket che sta provando a collegarsi (s.connect() blocca): si chiude per interromperlo subito. */
    volatile BluetoothSocket pending;
    /** v14: messaggio chiaro per Alfonso, quando si riprova, quanti tentativi. */
    volatile String hint = ""; volatile long retryAt = 0; volatile int tries = 0;
    boolean alive(int g) { return run && g == gen; }
    /** v12: riprova subito (stereo riacceso, Bluetooth tornato) invece di aspettare. */
    void kick() { retryAt = 0; synchronized (kickLock) { kickLock.notifyAll(); } if ("spento".equals(state) && !userOff) { String a = prefs.getString("addr", ""); if (!a.isEmpty()) connect(a); } }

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
        userOff = false;
        // v14: se sta già lavorando sullo stesso adattatore non lo ricomincia da capo (la pagina e l'app lo chiedevano entrambe all'avvio)
        if (run && addr.equals(devAddr) && th != null && th.isAlive()) { kick(); return "ok"; }
        disconnect();
        devAddr = addr; run = true; state = "connessione"; hint = ""; tries = 0; fails = 0; retryAt = 0;
        prefs.edit().putString("addr", addr).apply();
        final int g = ++gen;
        th = new Thread(new Runnable() { public void run() { loop(g); } }, "obd");
        th.start();
        return "ok";
    }

    synchronized void disconnect() {
        run = false; gen++;
        BluetoothSocket p = pending; pending = null;
        if (p != null) try { p.close(); } catch (Exception e) { }
        if (link != null) try { link.close(); } catch (Exception e) { }
        if (th != null) th.interrupt();
        synchronized (kickLock) { kickLock.notifyAll(); }
        th = null; link = null; state = "spento"; hint = ""; retryAt = 0;
    }

    void startProbe() { synchronized (probe) { probe.clear(); } probeMsg = "in attesa…"; wantProbe = true; }
    void P(String t) { synchronized (probe) { probe.add(t); } L("prova: " + t); }

    void readDtc() { clearRes = ""; wantDtc = true; }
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
            o.put("probeBusy", wantProbe || probeBusy); o.put("probeMsg", probeMsg);
            JSONArray pa = new JSONArray(); synchronized (probe) { for (String t : probe) pa.put(t); } o.put("probe", pa);
            o.put("hint", hint); o.put("retryAt", retryAt); o.put("tries", tries);
            o.put("now", System.currentTimeMillis());
            JSONArray l = new JSONArray(); synchronized (log) { for (String s : log) l.put(s); } o.put("log", l);
            return o.toString();
        } catch (Exception e) { return "{\"state\":\"errore\"}"; }
    }

    // ---------- collegamento ----------
    /** Messaggio d'errore "parlante" per lo stereo. */
    static class Why extends Exception { Why(String m) { super(m); } }

    Link open(String addr, int g) throws Exception {
        if (addr.startsWith("FAKE")) { devName = "OBDII (finto)"; return new FakeElm(addr.equals("FAKE2")); }
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        if (ad == null) throw new Why("Lo stereo non ha il Bluetooth (o è bloccato).");
        if (!ad.isEnabled()) throw new Why("Il Bluetooth dello stereo è spento: accendilo e mi ricollego da solo.");
        BluetoothDevice d = ad.getRemoteDevice(addr);
        devName = d.getName() == null ? addr : d.getName();
        boolean bonded = false; try { bonded = d.getBondState() == BluetoothDevice.BOND_BONDED; } catch (Exception e) { }
        if (!bonded) L("attenzione: adattatore non associato");
        try { ad.cancelDiscovery(); } catch (Exception e) { }
        // v14: prova per primo il modo che ha funzionato l'ultima volta (gli ELM327 cinesi spesso vogliono il 2 o il 3)
        int first = prefs.getInt("meth", 0);
        int[] order = first == 1 ? new int[]{1, 2, 0} : first == 2 ? new int[]{2, 1, 0} : new int[]{0, 1, 2};
        Exception last = null;
        for (int m : order) {
            if (!alive(g)) break;
            BluetoothSocket s = null;
            try {
                if (m == 0) s = d.createRfcommSocketToServiceRecord(SPP);
                else if (m == 1) s = d.createInsecureRfcommSocketToServiceRecord(SPP);
                else s = (BluetoothSocket) d.getClass().getMethod("createRfcommSocket", int.class).invoke(d, 1);
                pending = s;
                s.connect();
                pending = null;
                if (!alive(g)) { try { s.close(); } catch (Exception x) { } break; }
                L("collegato (modo " + (m + 1) + ")");
                if (m != first) prefs.edit().putInt("meth", m).apply();
                return new SockLink(s);
            } catch (Exception e) { pending = null; last = e; L("modo " + (m + 1) + " fallito: " + e.getMessage()); try { if (s != null) s.close(); } catch (Exception x) { } Thread.sleep(500); }
        }
        if (!alive(g)) throw new InterruptedException();
        String m = last == null ? "" : String.valueOf(last.getMessage()).toLowerCase();
        if (!bonded) throw new Why("L'adattatore non è associato: associalo nelle impostazioni Bluetooth (PIN 1234 oppure 0000).");
        if (m.contains("refused") || m.contains("busy") || m.contains("resource")) throw new Why("L'adattatore è occupato: forse è collegato al telefono o a un'altra app (Torque, Car Scanner). Chiudila e mi ricollego.");
        throw new Why("L'adattatore non risponde: controlla che sia ben inserito nella presa OBD sotto il volante (lucina accesa). Se è collegato al telefono, scollegalo.");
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

    /** Attese tra un tentativo e l'altro: all'inizio veloci, poi più distanziate (massimo 30 s). */
    static final long[] WAIT = {2000, 3000, 5000, 8000, 12000, 20000, 30000};

    void waitRetry(long ms, int g) throws InterruptedException {
        retryAt = System.currentTimeMillis() + ms;
        synchronized (kickLock) { long end = retryAt; while (alive(g) && retryAt != 0 && System.currentTimeMillis() < end) kickLock.wait(Math.max(1, end - System.currentTimeMillis())); }
        retryAt = 0;
    }

    /** Il canale c'è ma l'adattatore risponde? (ATRV legge la batteria, risponde anche a quadro spento) */
    boolean elmAlive() throws Exception { String v = q("ATRV", 1500); return v.length() > 0 && !v.contains("TIMEOUT"); }

    void loop(final int g) {
        while (alive(g)) {
            String phase = "bt";
            try {
                tries++;
                state = "connessione"; L("collegamento a " + devAddr + " (tentativo " + tries + ")");
                if (tries > 1 && hint.isEmpty()) hint = "Mi ricollego all'adattatore…";
                link = open(devAddr, g);
                phase = "init";
                state = "inizializzazione"; hint = "Adattatore trovato, lo preparo…";
                String z = q("ATZ", 3000);
                if (z.length() == 0 || z.contains("TIMEOUT")) { Thread.sleep(800); z = q("ATZ", 3000); }
                if (z.length() == 0 || z.contains("TIMEOUT")) { z = q("ATI", 2000); }
                if (z.length() == 0 || z.contains("TIMEOUT")) throw new Why("L'adattatore si collega ma non risponde ai comandi: staccalo dalla presa OBD, aspetta 5 secondi e rimettilo.");
                Thread.sleep(300); // gli ELM327 cinesi dopo il reset mandano ancora qualche carattere
                elm = z.replace("\n", " ").trim(); L("ATZ → " + elm);
                for (String c : new String[]{"ATE0", "ATL0", "ATS1", "ATH0", "ATAT1"}) q(c, 1500);
                // v14: protocollo dell'ultima volta per primo (ATSPAx = prova quello, se non va cerca da solo)
                String pp = prefs.getString("proto", "");
                q(pp.matches("[1-9A-C]") ? "ATSPA" + pp : "ATSP0", 1500);
                phase = "ecu";
                state = "ricerca protocollo"; hint = "Cerco la centralina dell'auto…";
                String r = q("0100", pp.isEmpty() ? 20000 : 12000); L("0100 → " + r.replace("\n", " "));
                // v14: centralina addormentata (quadro spento): resto collegato all'adattatore e riprovo ogni 5 s, senza rifare il Bluetooth
                int sleepN = 0;
                while (alive(g) && !r.contains("41 00")) {
                    boolean noEcu = r.contains("UNABLE") || r.contains("NO DATA") || r.contains("ERROR") || r.contains("TIMEOUT") || r.contains("STOPPED") || r.contains("BUS");
                    if (!noEcu) throw new Why("Risposta strana dall'adattatore (" + r.replace("\n", " ") + "): lo riavvio.");
                    if (!elmAlive()) { phase = "lost"; throw new Why("Connessione persa con l'adattatore: mi ricollego."); }
                    sleepN++;
                    state = "attesa centralina"; hint = "Adattatore collegato ✓ ma l'auto non risponde: accendi il quadro (chiave girata) o il motore.";
                    if (sleepN == 1) L("centralina non risponde, aspetto il quadro");
                    retryAt = System.currentTimeMillis() + 5000;
                    synchronized (kickLock) { kickLock.wait(5000); } retryAt = 0;
                    if (sleepN % 6 == 0) q("ATSP0", 1500); // ogni 30 s ricerca completa
                    r = q("0100", 12000);
                }
                if (!alive(g)) break;
                supported(r, 0);
                if (sup[0x20]) supported(q("0120", 3000), 0x20);
                if (sup[0x40]) supported(q("0140", 3000), 0x40);
                proto = q("ATDPN", 1500).replace("\n", " ");
                String pn = proto.replace("A", "").trim(); if (pn.matches("[1-9A-C]")) prefs.edit().putString("proto", pn).apply();
                state = "connesso"; fails = 0; tries = 0; hint = ""; L("connesso, protocollo " + proto);
                phase = "run";
                String[] fast = {"010C", "010D", "0104", "010B", "0110"};
                String[] slow = {"0105", "010F", "0133", "015E", "0142", "0146", "012F", "0101"};
                int n = 0, miss = 0, empty = 0;
                while (alive(g)) {
                    if (wantClear) {
                        String c = q("04", 6000); clearRes = (!c.contains("7F") && java.util.regex.Pattern.compile("(^|[\\s:])44($|\\s)").matcher(c).find()) ? "ok" : (c.isEmpty() ? "nessuna risposta" : c); L("04 → " + c.replace("\n", " "));
                        wantClear = false; wantDtc = true;
                    }
                    if (wantProbe) { wantProbe = false; try { runProbe(); } finally { probeBusy = false; } throw new Why("Prova DPF finita: mi ricollego all'auto."); }
                    if (wantDtc) {
                        mil = q("0101", 3000); dtc = q("03", 5000); dtcPend = q("07", 3000); dtcAt = System.currentTimeMillis();
                        L("03 → " + dtc.replace("\n", " ")); wantDtc = false;
                    }
                    for (String c : fast) if (has(c)) {
                        String x = q(c, 1200);
                        if (x.equals("TIMEOUT")) empty++; else empty = 0;
                        if (x.contains("TIMEOUT") || x.contains("STOPPED") || x.contains("NO DATA") || x.contains("UNABLE")) miss++; else miss = 0;
                        // v14: 3 risposte vuote di fila = il Bluetooth è caduto (succede quando si avvia il motore): lo capisco in 4 s invece di 11
                        if (empty >= 3) { if (!elmAlive()) { phase = "lost"; throw new Why("Connessione persa (capita all'avviamento del motore): mi ricollego."); } empty = 0; }
                    }
                    String s = slow[n % slow.length];
                    if (has(s)) q(s, 1500);
                    if (n % 4 == 0) q("ATRV", 1000);
                    n++;
                    if (miss > 8) { phase = "ecuoff"; throw new Why(elmAlive() ? "L'auto ha smesso di rispondere (motore spento?): aspetto che riparta." : "Connessione persa con l'adattatore: mi ricollego."); }
                    Thread.sleep(60);
                }
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                if (!alive(g)) break;
                String msg = e instanceof Why ? e.getMessage() : phase.equals("bt") ? "L'adattatore non risponde: controlla che sia inserito nella presa OBD (lucina accesa)." : "Connessione persa con l'adattatore: mi ricollego.";
                state = "errore: " + msg; hint = msg; L("errore (" + phase + "): " + e.getMessage());
                if (link != null) try { link.close(); } catch (Exception x) { }
                link = null;
                // dopo una caduta in marcia si riprova subito; altrimenti attese crescenti
                long wait = phase.equals("lost") || phase.equals("ecuoff") || phase.equals("run") ? 1500 : WAIT[Math.min(fails, WAIT.length - 1)];
                fails++;
                try { waitRetry(wait, g); } catch (InterruptedException x) { break; }
            }
        }
        if (g == gen && link != null) try { link.close(); } catch (Exception x) { }
    }


    // ---------- prova DPF: protocollo VW TP2.0 (KWP2000) sopra il CAN grezzo, solo lettura ----------
    static String hx(int v) { return String.format("%02X", v & 0xFF); }
    static String hx3(int v) { return String.format("%03X", v & 0xFFF); }
    int tpSeq = 0;

    /** Righe tipo "740 B1" o "740 10 00 02 50 89" -> lista di frame (header + byte). */
    static List<int[]> frames(String r) {
        List<int[]> out = new ArrayList<>();
        for (String line : r.split("\n")) {
            String[] t = line.trim().split("\\s+");
            if (t.length < 2 || !t[0].matches("[0-9A-Fa-f]{3}")) continue;
            try {
                int[] f = new int[t.length - 1]; int k = 0;
                for (int i = 1; i < t.length; i++) f[k++] = Integer.parseInt(t[i], 16);
                out.add(f);
            } catch (Exception e) { }
        }
        return out;
    }

    String raw(String c, long to) throws Exception { return clean(link.xfer(c, to)); }

    /** Manda una richiesta KWP (max 5 byte) e rimette insieme la risposta; null se la centralina tace. */
    int[] kwp(int... d) throws Exception {
        StringBuilder b = new StringBuilder();
        b.append(hx(0x10 | (tpSeq & 15))).append("00").append(hx(d.length));
        for (int x : d) b.append(hx(x));
        tpSeq++;
        String r = raw(b.toString(), 1500);
        int len = -1; java.io.ByteArrayOutputStream pl = new java.io.ByteArrayOutputStream();
        for (int round = 0; round < 12; round++) {
            int lastNib = -1, lastSeq = 0;
            for (int[] f : frames(r)) {
                int nib = f[0] >> 4;
                if (nib == 0xB || nib == 0x9 || nib == 0xA) continue; // conferme e parametri
                if (nib > 3) continue;
                lastNib = nib; lastSeq = f[0] & 15;
                if (len < 0 && f.length >= 3) { len = (f[1] << 8) | f[2]; for (int i = 3; i < f.length; i++) pl.write(f[i]); }
                else for (int i = 1; i < f.length; i++) pl.write(f[i]);
            }
            if (len >= 0 && pl.size() >= len) {
                if (lastNib == 0 || lastNib == 2) raw("B" + Integer.toHexString((lastSeq + 1) & 15).toUpperCase(), 600);
                byte[] a = pl.toByteArray(); int[] o = new int[Math.min(len, a.length)];
                for (int i = 0; i < o.length; i++) o[i] = a[i] & 0xFF;
                return o;
            }
            if (lastNib == 0 || lastNib == 2) r = raw("B" + Integer.toHexString((lastSeq + 1) & 15).toUpperCase(), 1000);
            else break;
        }
        return null;
    }

    static String hexs(int[] a, int from) { StringBuilder s = new StringBuilder(); for (int i = from; i < a.length; i++) s.append(i > from ? " " : "").append(hx(a[i])); return s.toString(); }

    void runProbe() throws Exception {
        probeBusy = true; probeMsg = "PID standard…";
        P("PROVA DPF · adattatore " + elm);
        StringBuilder ok = new StringBuilder();
        for (int i = 1; i < sup.length; i++) if (sup[i]) ok.append(hx(i)).append(' ');
        P("PID standard letti: " + (ok.length() == 0 ? "nessuno" : ok.toString().trim()));
        String s60 = q("0160", 3000); P("0160 → " + s60.replace("\n", " "));
        for (String c : new String[]{"017A", "017B", "017C", "0178", "0179", "017F"}) { String x = q(c, 1500); if (!x.contains("NO DATA") && !x.contains("TIMEOUT")) P(c + " → " + x.replace("\n", " ")); }
        // --- canale TP2.0 verso la centralina motore (indirizzo 01) ---
        probeMsg = "apro il canale con il motore…";
        for (String c : new String[]{"ATSP6", "ATH1", "ATCAF0", "ATAT0", "ATST20", "ATSH200", "ATCRA201"}) q(c, 1500);
        String r = raw("01C00010000301", 2500);
        int[] setup = null; for (int[] f : frames(r)) if (f.length >= 7 && f[1] == 0xD0) setup = f;
        if (setup == null) {
            P("TP2.0: il motore NON risponde al canale: " + r.replace("\n", " | "));
            // seconda prova: ascolto senza filtro e attesa lunga (1 s)
            q("ATAR", 1500); q("ATSTFA", 1500);
            String r2 = raw("01C00010000301", 3000); P("TP2.0 senza filtro, attesa lunga → " + cut(r2));
            for (int[] f : frames(r2)) if (f.length >= 7 && f[1] == 0xD0) setup = f;
            if (setup == null) { isoProbe(); return; }
            q("ATCRA201", 1500);
        }
        int rxId = setup[2] | ((setup[3] & 0x0F) << 8), txId = setup[4] | ((setup[5] & 0x0F) << 8);
        P("TP2.0 canale aperto: invio su " + hx3(rxId) + ", risposte su " + hx3(txId));
        q("ATSH" + hx3(rxId), 1500); q("ATCRA" + hx3(txId), 1500);
        String pr = raw("A00F8AFF32FF", 1500); P("parametri → " + pr.replace("\n", " | "));
        tpSeq = 0;
        int[] s = kwp(0x10, 0x89);
        P("sessione 10 89 → " + (s == null ? "nessuna risposta" : hexs(s, 0)));
        int[] id = kwp(0x1A, 0x9B);
        P("identificazione → " + (id == null ? "nessuna risposta" : hexs(id, 0)));
        int found = 0, silent = 0;
        for (int g = 1; g <= 255 && alive(gen); g++) {
            probeMsg = "leggo i blocchi: " + g + " di 255 (trovati " + found + ")";
            int[] a = kwp(0x21, g);
            if (a == null) { if (++silent >= 4) { P("la centralina ha smesso di rispondere al blocco " + g); break; } raw("A3", 300); continue; }
            silent = 0;
            if (a.length >= 3 && a[0] == 0x61) {
                StringBuilder t = new StringBuilder("G" + g + ": ");
                for (int i = 2; i < a.length; i += 3) { if (i > 2) t.append(" | "); t.append(hexs(java.util.Arrays.copyOfRange(a, i, Math.min(a.length, i + 3)), 0)); }
                P(t.toString()); found++;
            }
        }
        P("FINE: " + found + " blocchi letti");
        try { raw("A8", 500); } catch (Exception e) { }
        probeMsg = "finito";
    }


    static String cut(String r) { String t = r.replace("\n", " | "); return t.length() > 110 ? t.substring(0, 110) + "…" : t; }

    /** Se il canale VW non si apre: richieste "normali" alla centralina (nome, versione, sessione KWP/UDS). */
    void isoProbe() throws Exception {
        probeMsg = "provo le richieste normali…";
        P("— altra strada: richieste normali (ISO-TP) —");
        for (String c : new String[]{"ATCAF1", "ATAT1", "ATST40", "ATSH7DF", "ATAR"}) q(c, 1500);
        for (String c : new String[]{"0902", "0904", "090A"}) P(c + " → " + cut(raw(c, 4000)));
        q("ATSH7E0", 1500); q("ATCRA7E8", 1500);
        for (String c : new String[]{"1003", "1089", "1A9B", "1A87", "22F190", "22F187", "22F18C", "2101", "2102", "2103"}) { probeMsg = "provo " + c; P(c + " → " + cut(raw(c, 2500))); }
        P("FINE prova alternativa");
        probeMsg = "finito";
    }

    /** Simulatore ELM327 per la prova sull'emulatore (che non ha il Bluetooth). Solo con BuildConfig.FAKE. */
    static class FakeElm implements Link {
        final long t0 = System.currentTimeMillis(); boolean cleared = false;
        /** FAKE2: centralina che dorme per i primi 8 s (quadro spento) */
        final boolean sleepy; FakeElm(boolean sleepy) { this.sleepy = sleepy; }
        static String h2(int v) { return String.format("%02X", v & 0xFF); }
        public String xfer(String c, long to) throws Exception {
            Thread.sleep(c.equals("0100") ? 600 : 15);
            double s = (System.currentTimeMillis() - t0) / 1000.0;
            if (c.equals("ATZ")) return "\r\rELM327 v1.5\r\r";
            if (sleepy && s < 8 && c.startsWith("01")) return "SEARCHING...\rUNABLE TO CONNECT\r\r";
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
