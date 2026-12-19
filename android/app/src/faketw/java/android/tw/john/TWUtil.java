package android.tw.john;

import android.os.Handler;
import android.os.Message;
import java.util.HashMap;
import java.util.Map;

/**
 * SOLO PER LA PROVA SULL'EMULATORE (compilata con -PfakeTw, mai nell'app vera).
 * Imita la classe Topway del firmware: accetta al massimo 20 codici per collegamento
 * (oltre fa chiudere l'app, come succedeva sullo stereo) e risponde alle richieste "write(codice, 255, 0)".
 */
public class TWUtil {
    final Map<String, Handler> hs = new HashMap<String, Handler>();
    short[] codes = new short[0];
    int n = 0;
    public TWUtil() { }
    public TWUtil(int type) { }
    public int open(short[] c) { if (c.length > 20) { android.os.Process.killProcess(android.os.Process.myPid()); } codes = c; return 0; }
    public void start() { }
    public void stop() { }
    public void close() { }
    public void addHandler(final String tag, final Handler h) {
        hs.put(tag, h);
        // come il box CAN Raise dello stereo di Alfonso (rapporto 16/12): arriva da solo, di continuo, a chi ha aperto 0x501
        if (has(0x501)) new Thread(new Runnable() { public void run() {
            int k = 0;
            while (hs.get(tag) == h) {
                k++;
                h.sendMessage(Message.obtain(h, 0x501, 0x41, 13, new byte[]{2, 3, (byte) (0x3b + k % 4), 0, 0, 5, 0x69, 0, (byte) 0x87, 3, 0x63, (byte) 0x88, 0x37}));
                if (k % 5 == 0) h.sendMessage(Message.obtain(h, 0x501, 0x24, 1, new byte[]{1}));
                try { Thread.sleep(250); } catch (InterruptedException e) { return; }
            }
        }}).start();
    }
    public void removeHandler(String tag) { hs.remove(tag); }
    boolean has(int w) { for (short s : codes) if ((s & 0xffff) == w) return true; return false; }
    public int write(int what, int a1, int a2) {
        if (a1 != 0xFF || !has(what)) return 0;
        n++;
        for (Handler h : hs.values()) {
            if (what == 0x204) h.sendMessage(Message.obtain(h, 0x204, 1, 0));
            if (what == 0x508) h.sendMessage(Message.obtain(h, 0x508, 125 + (n % 3), 0));
        }
        return 0;
    }
}
