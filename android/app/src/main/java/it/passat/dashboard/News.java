package it.passat.dashboard;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/** app 29: scarica i titoli ANSA (la pagina da sola non può: il sito non permette le richieste da altre pagine). Solo https://www.ansa.it, max 400 KB. */
class News {
    static final String URL_RSS = "https://www.ansa.it/sito/ansait_rss.xml";
    static volatile String xml = ""; static volatile long at = 0; static volatile boolean busy = false;
    static void fetch() {
        if (busy || System.currentTimeMillis() - at < 60000) return;
        busy = true;
        new Thread(new Runnable() { public void run() {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(URL_RSS).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000); c.setRequestProperty("User-Agent", "PassatDashboard");
                if (c.getResponseCode() == 200) {
                    InputStream in = c.getInputStream(); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
                    while ((n = in.read(b)) > 0 && o.size() < 400000) o.write(b, 0, n);
                    xml = o.toString("UTF-8"); at = System.currentTimeMillis();
                }
            } catch (Exception e) { } finally { if (c != null) c.disconnect(); busy = false; }
        } }).start();
    }
    static String get() { try { JSONObject o = new JSONObject(); o.put("at", at); o.put("xml", xml); return o.toString(); } catch (Exception e) { return "{}"; } }
}
