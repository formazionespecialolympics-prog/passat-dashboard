package it.passat.dashboard;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.content.pm.ResolveInfo;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Apre la dashboard a schermo intero, con telecamera, GPS e apertura delle app (Maps, radio, musica). */
public class MainActivity extends Activity {
    static final String URL = "https://formazionespecialolympics-prog.github.io/passat-dashboard/";
    static final String HOST = "formazionespecialolympics-prog.github.io";
    WebView web;
    Mcu mcu;
    Obd obd;
    boolean usbAttached = false;
    DvrCam dvr;
    Detector det;
    String pageHtml;
    static final int REQ_TREE = 77;
    volatile String lastLoc = "";
    android.location.LocationListener locL;

    /** GPS letto direttamente dall'app: sugli stereo il GPS del browser a volte non arriva. */
    void startGps() {
        if (locL != null || !has(Manifest.permission.ACCESS_FINE_LOCATION)) return;
        try {
            android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            locL = new android.location.LocationListener() {
                public void onLocationChanged(android.location.Location l) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("lat", l.getLatitude()); o.put("lon", l.getLongitude());
                        o.put("spd", l.hasSpeed() ? (Object) (double) l.getSpeed() : JSONObject.NULL);
                        o.put("hd", l.hasBearing() ? (Object) (double) l.getBearing() : JSONObject.NULL);
                        o.put("alt", l.hasAltitude() ? (Object) l.getAltitude() : JSONObject.NULL);
                        o.put("acc", l.hasAccuracy() ? (double) l.getAccuracy() : 30.0);
                        o.put("t", System.currentTimeMillis());
                        o.put("src", l.getProvider());
                        lastLoc = o.toString();
                    } catch (Exception e) { }
                }
                public void onStatusChanged(String p, int s, Bundle b) { }
                public void onProviderEnabled(String p) { }
                public void onProviderDisabled(String p) { }
            };
            for (String pr : new String[]{android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER}) {
                try { if (lm.getAllProviders().contains(pr)) lm.requestLocationUpdates(pr, 1000, 0, locL); } catch (Exception e) { }
            }
        } catch (Exception e) { locL = null; }
    }
    PermissionRequest pendingCam;
    GeolocationPermissions.Callback pendingGeo;
    String pendingGeoOrigin;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try { VoiceOut.init(this); } catch (Exception e) { }
        try { NeuralVoice.init(this); } catch (Throwable e) { }
        NeuralVoice.ev = new NeuralVoice.Ev() { public void on(final boolean start, final long ms) {
            runOnUiThread(new Runnable() { public void run() { try { if (web != null) web.evaluateJavascript("window.__novaAudio&&window.__novaAudio(" + (start ? 1 : 0) + "," + ms + ")", null); } catch (Throwable e) { } } });
        } };
        web = new WebView(this);
        setContentView(web);
        hideBars();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setTextZoom(100);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.FAKE); // solo nella build di prova (-PfakeTw), spento nell'APK normale // serve per le prove automatiche sull'emulatore // lo stereo ingrandisce i caratteri: la pagina ha già le sue misure
        DvrCam.fake = BuildConfig.FAKE;
        dvr = new DvrCam(this);
        Obd.fake = BuildConfig.FAKE;
        obd = new Obd(this);
        mcu = new Mcu(this);
        mcu.start();
        det = new Detector(this, dvr);
        // v12: l'OBD si ricollega da solo all'ultimo adattatore, senza aspettare la pagina
        final String lastObd = obd.prefs.getString("addr", "");
        if (!lastObd.isEmpty()) web_post(new Runnable() { public void run() { if ("spento".equals(obd.state)) obd.connect(lastObd); } }, 2500);
        // v12: accensione dello stereo dalla sospensione (schermo che si riaccende) e Bluetooth che torna: si riapre l'app e si ricollega l'OBD
        try {
            android.content.IntentFilter sf = new android.content.IntentFilter();
            sf.addAction(Intent.ACTION_SCREEN_ON); sf.addAction(Intent.ACTION_SCREEN_OFF); sf.addAction("android.bluetooth.adapter.action.STATE_CHANGED"); sf.addAction("android.bluetooth.device.action.ACL_CONNECTED");
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    String a = i.getAction() == null ? "" : i.getAction();
                    if (a.equals(Intent.ACTION_SCREEN_OFF)) { screenOffAt = System.currentTimeMillis(); return; }
                    // si riapre solo se lo schermo è rimasto spento più di un minuto (auto spenta), mai mentre Android chiede un permesso
                    if (a.equals(Intent.ACTION_SCREEN_ON)) { if (!resumed && !asking && screenOffAt > 0 && System.currentTimeMillis() - screenOffAt > 60000) AutoStart.launch(MainActivity.this, "SCREEN_ON"); screenOffAt = 0; }
                    obd.kick();
                }
            }, sf);
        } catch (Exception e) { }
        try {
            ((android.hardware.camera2.CameraManager) getSystemService(CAMERA_SERVICE)).registerAvailabilityCallback(new android.hardware.camera2.CameraManager.AvailabilityCallback() {
                @Override public void onCameraAvailable(String id) { unavailable.remove(id); mcu.push("cam", "camera " + id + " libera", 1); }
                @Override public void onCameraUnavailable(String id) { unavailable.add(id); mcu.push("cam", "camera " + id + " occupata", 0); }
            }, null);
        } catch (Exception e) { }
        try {
            android.content.IntentFilter uf = new android.content.IntentFilter();
            uf.addAction("android.hardware.usb.action.USB_DEVICE_ATTACHED"); uf.addAction("android.hardware.usb.action.USB_DEVICE_DETACHED");
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    android.hardware.usb.UsbDevice d = i.getParcelableExtra("device");
                    String t = (i.getAction().endsWith("ATTACHED") ? "collegato " : "scollegato ") + (d == null ? "?" : d.getProductName() + " vid " + Integer.toHexString(d.getVendorId()) + " pid " + Integer.toHexString(d.getProductId()) + " · " + usbIfs(d));
                    synchronized (usbLog) { usbLog.put(new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date()) + " " + t); }
                    mcu.push("usb", t, 1);
                    if (i.getAction().endsWith("ATTACHED")) { usbAttached = true; dvr.path = null; }
                }
            }, uf);
        } catch (Exception e) { }
        web.addJavascriptInterface(new Bridge(), "PassatApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) { return handle(url); }
            /* immagini della webcam F-Vision servite alla pagina come se venissero dal sito (così l'ADAS può analizzarle) */
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, android.webkit.WebResourceRequest req) { android.webkit.WebResourceResponse r = dvrResponse(req); return r != null ? r : offlineResponse(req); }
            /* v12: senza internet la pagina si apre lo stesso dalla copia salvata nell'app (stesso indirizzo, quindi stesse impostazioni) */
            @Override
            public void onReceivedError(WebView v, android.webkit.WebResourceRequest req, android.webkit.WebResourceError e) {
                if (req.isForMainFrame() && HOST.equals(req.getUrl().getHost()) && loadOffline()) return;
            }
        });
        // le richieste che passano dal service worker della pagina arrivano qui
        if (Build.VERSION.SDK_INT >= 24) try {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(new android.webkit.ServiceWorkerClient() {
                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(android.webkit.WebResourceRequest req) { return dvrResponse(req); }
            });
        } catch (Throwable t) { }
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest r) {
                runOnUiThread(new Runnable() { public void run() {
                    if (has(Manifest.permission.CAMERA)) r.grant(r.getResources());
                    else { pendingCam = r; if (!asking) ask(new String[]{Manifest.permission.CAMERA}, 1); }
                }});
            }
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (has(Manifest.permission.ACCESS_FINE_LOCATION)) cb.invoke(origin, true, true);
                else { pendingGeo = cb; pendingGeoOrigin = origin; }
            }
        });
        if (b != null) { web.restoreState(b); offlineShown = b.getBoolean("offlineShown", false); } else web.loadUrl(URL);
        // v2.9.4: appena Android dice che c'è una rete si prova subito (senza aspettare i 10 s)
        try {
            android.net.ConnectivityManager cmx = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (Build.VERSION.SDK_INT >= 24) cmx.registerDefaultNetworkCallback(new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) { try { backOnline(); } catch (Throwable t) { } }
            });
        } catch (Throwable t) { }
        initApkReceiver();
        // v15: se la copia salvata nell'app è stata aperta per un problema di rete passato, appena c'è internet si torna alla pagina online (controllo ogni 10 s)
        final android.os.Handler rh = new android.os.Handler(android.os.Looper.getMainLooper());
        rh.postDelayed(new Runnable() { public void run() {
            try { backOnline(); } catch (Throwable t) { }
            rh.postDelayed(this, 10000);
        } }, 10000);
        // aperta perché è stata collegata la webcam: la pagina accende la telecamera
        if (getIntent() != null && "android.hardware.usb.action.USB_DEVICE_ATTACHED".equals(getIntent().getAction())) usbAttached = true;
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) && has(Manifest.permission.CAMERA)) startGps();
        else ask(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.CAMERA, Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 0);
    }

    boolean handle(String url) {
        Uri u = Uri.parse(url);
        String sc = u.getScheme() == null ? "" : u.getScheme();
        if ((sc.equals("https") || sc.equals("http")) && HOST.equals(u.getHost())) return false;
        try {
            Intent i;
            if (sc.equals("intent")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                if (i.getPackage() != null && launch(i.getPackage())) return true;
                i.setComponent(null);
                try { startActivity(i); }
                catch (ActivityNotFoundException e) {
                    String fb = i.getStringExtra("browser_fallback_url");
                    if (fb != null) startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fb)));
                    else if (i.getPackage() != null) {
                        Intent l = getPackageManager().getLaunchIntentForPackage(i.getPackage());
                        if (l != null) startActivity(l);
                    }
                }
                return true;
            }
            i = new Intent(Intent.ACTION_VIEW, u);
            startActivity(i);
        } catch (Exception e) { /* nessuna app per questo link */ }
        return true;
    }

    /** Apre un'app dal nome del pacchetto (anche le app dello stereo senza collegamenti web). */
    boolean launch(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            Intent l = pm.getLaunchIntentForPackage(pkg);
            if (l == null) {
                Intent q = new Intent(Intent.ACTION_MAIN); q.setPackage(pkg);
                List<ResolveInfo> r = pm.queryIntentActivities(q, 0);
                if (r.isEmpty()) return false;
                l = new Intent(Intent.ACTION_MAIN);
                l.setClassName(pkg, r.get(0).activityInfo.name);
            }
            l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(l);
            return true;
        } catch (Exception e) { return false; }
    }


    final JSONArray usbLog = new JSONArray();
    final java.util.Set<String> unavailable = new java.util.HashSet<String>();

    static String usbIfs(android.hardware.usb.UsbDevice d) {
        StringBuilder b = new StringBuilder("produttore " + d.getManufacturerName() + " · interfacce:");
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            android.hardware.usb.UsbInterface f = d.getInterface(i);
            b.append(" [").append(f.getInterfaceClass()).append('/').append(f.getInterfaceSubclass()).append('/').append(f.getInterfaceProtocol()).append(" ep ").append(f.getEndpointCount()).append(']');
        }
        return b.toString();
    }

    JSONArray camDetail(android.hardware.camera2.CameraManager cm) {
        JSONArray a = new JSONArray();
        try {
            for (String id : cm.getCameraIdList()) {
                JSONObject o = new JSONObject();
                android.hardware.camera2.CameraCharacteristics c = cm.getCameraCharacteristics(id);
                o.put("id", id);
                o.put("facing", String.valueOf(c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)));
                o.put("livello", String.valueOf(c.get(android.hardware.camera2.CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)));
                o.put("orientamento", String.valueOf(c.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION)));
                o.put("occupata", unavailable.contains(id));
                try {
                    android.hardware.camera2.params.StreamConfigurationMap m = c.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    JSONArray sz = new JSONArray(); int k = 0;
                    if (m != null) for (android.util.Size z : m.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)) { if (k++ < 6) sz.put(z.getWidth() + "x" + z.getHeight()); }
                    o.put("formati", sz);
                } catch (Exception e) { }
                a.put(o);
            }
        } catch (Exception e) { a.put("errore " + e); }
        return a;
    }

    static final java.util.regex.Pattern DVR = java.util.regex.Pattern.compile("(?i)(dvr|recorder|dashcam|dash cam|行车|记录|usbcam|usb ?camera|uvc|carcam|camera)");

    /** App che possono tenere occupata la webcam (DVR e simili), con le librerie che usano. */
    JSONArray dvrApps(boolean detail) {
        JSONArray a = new JSONArray();
        try {
            PackageManager pm = getPackageManager();
            for (android.content.pm.ApplicationInfo ai : pm.getInstalledApplications(0)) {
                String n = ai.packageName, l = String.valueOf(pm.getApplicationLabel(ai));
                if (n.equals(getPackageName()) || n.startsWith("com.google") || !DVR.matcher(n + " " + l).find()) continue;
                if (!detail) { a.put(n); continue; }
                JSONObject o = new JSONObject();
                o.put("p", n); o.put("nome", l); o.put("sistema", (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0);
                JSONArray libs = new JSONArray(); JSONArray hits = new JSONArray();
                java.util.zip.ZipFile z = null;
                try {
                    z = new java.util.zip.ZipFile(ai.sourceDir);
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> en = z.entries();
                    java.util.Set<String> hs = new java.util.TreeSet<String>();
                    java.util.regex.Pattern kw = java.util.regex.Pattern.compile("(?i)(UVCCamera|libuvc|libusb|bulkTransfer|controlTransfer|MassStorage|scsi|getUserMedia|Camera2|android/hardware/Camera;|openCamera|v4l2|/dev/video[0-9]?|UsbDeviceConnection|claimInterface)");
                    while (en.hasMoreElements()) {
                        java.util.zip.ZipEntry e = en.nextElement();
                        String nm = e.getName();
                        if (nm.endsWith(".so")) libs.put(nm.substring(nm.lastIndexOf('/') + 1));
                        if (nm.endsWith(".dex") || nm.endsWith(".so")) {
                            if (e.getSize() > 40000000) continue;
                            java.io.InputStream in = z.getInputStream(e); java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[65536]; int k;
                            while ((k = in.read(buf)) > 0) bo.write(buf, 0, k); in.close();
                            java.util.regex.Matcher m = kw.matcher(new String(bo.toByteArray(), "ISO-8859-1"));
                            while (m.find() && hs.size() < 40) hs.add(m.group());
                        }
                    }
                    for (String h : hs) hits.put(h);
                } catch (Exception e) { libs.put("non leggibile: " + e.getClass().getSimpleName()); } finally { try { if (z != null) z.close(); } catch (Exception x) { } }
                java.util.Set<String> uniq = new java.util.TreeSet<String>(); for (int i = 0; i < libs.length(); i++) uniq.add(libs.optString(i));
                o.put("librerie", new JSONArray(uniq)); o.put("indizi", hits);
                a.put(o);
            }
        } catch (Exception e) { a.put("errore " + e); }
        return a;
    }


    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception e) { }
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
            Uri ch = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
            android.database.Cursor c = getContentResolver().query(ch, new String[]{android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
            if (c != null) {
                while (c.moveToNext()) if ("VSFILE".equalsIgnoreCase(c.getString(1)) || "avc".equals(c.getString(1))) { dvr.docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)); break; }
                c.close();
            }
            mcu.push("cam", "accesso alla webcam concesso", dvr.docUri != null ? 1 : 0);
        } catch (Exception e) { mcu.push("err", "accesso webcam", String.valueOf(e)); }
    }


    static java.io.File backupFile() { return new java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "passat-backup.json"); }
    long apkDlId = -1;
    void initApkReceiver() {
        try {
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, Intent i) {
                    long id = i.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                    if (id < 0 || id != apkDlId) return;
                    try {
                        android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                        Uri u = dm.getUriForDownloadedFile(id); if (u == null) return;
                        Intent in = new Intent(Intent.ACTION_VIEW); in.setDataAndType(u, "application/vnd.android.package-archive");
                        in.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(in);
                    } catch (Throwable t) { }
                }
            }, new android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE));
        } catch (Throwable t) { }
    }
    boolean online() {
        try { android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE); android.net.NetworkInfo n = cm.getActiveNetworkInfo(); return n != null && n.isConnected(); } catch (Exception e) { return true; }
    }
    String assetPage() {
        if (pageHtml != null) return pageHtml;
        try { java.io.InputStream in = getAssets().open("www/index.html"); pageHtml = new String(DvrCam.readAll(in, 8 << 20), "UTF-8"); in.close(); } catch (Exception e) { pageHtml = null; }
        return pageHtml;
    }
    volatile boolean offlineShown = false;
    volatile boolean probing = false;
    /** v16: dalla copia salvata si torna alla pagina online solo se il sito risponde davvero (wifi o hotspot senza dati non bastano: prima la pagina si ricaricava ogni 10 s) */
    void backOnline() {
        // v2.9.4 (app 26): niente più controllo online() qui, su alcuni stereo/hotspot dice «non connesso» anche con la rete; basta la prova vera sul sito
        if (!offlineShown || probing) return;
        probing = true;
        new Thread(new Runnable() { public void run() {
            boolean ok = false;
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(URL).openConnection();
                c.setConnectTimeout(4000); c.setReadTimeout(4000); c.setRequestMethod("HEAD");
                ok = c.getResponseCode() < 500; c.disconnect();
            } catch (Throwable t) { }
            probing = false;
            if (ok) runOnUiThread(new Runnable() { public void run() { if (offlineShown) { offlineShown = false; web.loadUrl(URL); } } });
        } }, "probe").start();
    }
    boolean loadOffline() {
        final String h = assetPage(); if (h == null || offlineShown) return false;
        offlineShown = true;
        runOnUiThread(new Runnable() { public void run() { web.loadDataWithBaseURL(URL, h, "text/html", "utf-8", URL); } });
        return true;
    }
    android.webkit.WebResourceResponse offlineResponse(android.webkit.WebResourceRequest req) {
        Uri u = req.getUrl();
        if (u == null || !HOST.equals(u.getHost()) || !"GET".equals(req.getMethod())) return null;
        String p = u.getPath() == null ? "" : u.getPath();
        if (!(p.equals("/passat-dashboard/") || p.equals("/passat-dashboard") || p.equals("/passat-dashboard/index.html"))) return null;
        if (online()) return null;
        String h = assetPage(); if (h == null) return null;
        // v2.9.4: prima la copia veniva servita da qui senza segnarlo, quindi offlineShown restava falso e non si tornava mai online
        if (req.isForMainFrame()) offlineShown = true;
        try { return new android.webkit.WebResourceResponse("text/html", "utf-8", new java.io.ByteArrayInputStream(h.getBytes("UTF-8"))); } catch (Exception e) { return null; }
    }
    void web_post(Runnable r, long ms) { new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(r, ms); }

    /** Immagine della webcam F-Vision per la pagina (indirizzo finto /__dvr.jpg sullo stesso sito). */
    android.webkit.WebResourceResponse dvrResponse(android.webkit.WebResourceRequest req) {
        Uri u = req.getUrl();
        if (u == null || u.getPath() == null || !u.getPath().endsWith("/__dvr.jpg") || !HOST.equals(u.getHost())) return null;
        long after = -1; boolean stream = false; try { String a = u.getQueryParameter("a"); if (a != null) { stream = true; after = Long.parseLong(a); } } catch (Exception e) { }
        long[] sq = {0};
        // v12: anche la prima richiesta (a=-1) passa dal lettore in sottofondo, così le immagini arrivano in continuo (e al riconoscimento veicoli)
        byte[] j = stream ? dvr.next(after, after < 0 ? 1500 : 250, sq) : dvr.frame();
        java.util.Map<String, String> hd = new java.util.HashMap<String, String>();
        hd.put("Cache-Control", "no-store"); hd.put("Access-Control-Allow-Origin", "*"); hd.put("X-Seq", String.valueOf(sq[0])); hd.put("X-Age", String.valueOf(dvr.latestAt == 0 ? -1 : System.currentTimeMillis() - dvr.latestAt)); hd.put("Access-Control-Expose-Headers", "X-Seq, X-Age");
        if (j != null && stream && sq[0] <= after) return new android.webkit.WebResourceResponse("text/plain", "utf-8", 204, "No Content", hd, new java.io.ByteArrayInputStream(new byte[0]));
        if (j == null) return new android.webkit.WebResourceResponse("text/plain", "utf-8", 404, "Not Found", hd, new java.io.ByteArrayInputStream(new byte[0]));
        return new android.webkit.WebResourceResponse("image/jpeg", null, 200, "OK", hd, new java.io.ByteArrayInputStream(j));
    }

    class Bridge {
        @JavascriptInterface public String listApps() {
            JSONArray out = new JSONArray();
            try {
                PackageManager pm = getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN); q.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> r = new ArrayList<ResolveInfo>(pm.queryIntentActivities(q, 0));
                final PackageManager fpm = pm;
                Collections.sort(r, new Comparator<ResolveInfo>() { public int compare(ResolveInfo a, ResolveInfo b) {
                    return String.valueOf(a.loadLabel(fpm)).compareToIgnoreCase(String.valueOf(b.loadLabel(fpm))); }});
                for (ResolveInfo i : r) {
                    JSONObject o = new JSONObject();
                    o.put("l", String.valueOf(i.loadLabel(pm)));
                    o.put("p", i.activityInfo.packageName);
                    out.put(o);
                }
            } catch (Exception e) { }
            return out.toString();
        }
        @JavascriptInterface public boolean openApp(final String pkg) {
            final boolean[] ok = {false};
            ok[0] = getPackageManager().getLaunchIntentForPackage(pkg) != null;
            runOnUiThread(new Runnable() { public void run() { launch(pkg); }});
            if (!ok[0]) { Intent q = new Intent(Intent.ACTION_MAIN); q.setPackage(pkg); ok[0] = !getPackageManager().queryIntentActivities(q, 0).isEmpty(); }
            return ok[0];
        }
        @JavascriptInterface public String version() { return String.valueOf(BuildConfig.VERSION_CODE); } // v2.8.1: era scritto a mano ("18") e non seguiva build.gradle
        /* v15: scarica la nuova versione dell'app (solo da GitHub) e, a download finito, apre l'installazione */
        @JavascriptInterface public boolean downloadApk(String url) {
            try {
                if (url == null || !url.startsWith("https://github.com/formazionespecialolympics-prog/")) return false;
                android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                String nm = url.substring(url.lastIndexOf('/') + 1); if (!nm.matches("passat-dashboard[A-Za-z0-9._-]*\\.apk")) nm = "passat-dashboard-nuovo.apk";
                java.io.File old = new java.io.File(getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS), nm); if (old.exists()) old.delete();
                android.app.DownloadManager.Request r = new android.app.DownloadManager.Request(Uri.parse(url));
                r.setTitle("Passat B6: nuova versione"); r.setMimeType("application/vnd.android.package-archive");
                r.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                r.setDestinationInExternalFilesDir(MainActivity.this, android.os.Environment.DIRECTORY_DOWNLOADS, nm);
                apkDlId = dm.enqueue(r); return true;
            } catch (Throwable t) { return false; }
        }
        /* v15: copia dei dati della pagina (impostazioni, viaggi, rifornimenti...) in Download/passat-backup.json: sopravvive alla disinstallazione dell'app */
        @JavascriptInterface public boolean writeBackup(String json) {
            try {
                java.io.File f = backupFile(), d = f.getParentFile(); d.mkdirs();
                java.io.File t = new java.io.File(d, "passat-backup.json.tmp");
                java.io.FileOutputStream o = new java.io.FileOutputStream(t); o.write(json.getBytes("UTF-8")); o.flush(); o.close();
                if (f.exists()) f.delete();
                return t.renameTo(f);
            } catch (Throwable e) { return false; }
        }
        @JavascriptInterface public String readBackup() {
            try {
                java.io.File f = backupFile(); if (!f.exists() || f.length() > (8 << 20)) return "";
                java.io.FileInputStream in = new java.io.FileInputStream(f); byte[] b = DvrCam.readAll(in, 8 << 20); in.close();
                return new String(b, "UTF-8");
            } catch (Throwable e) { return ""; }
        }
        @JavascriptInterface public String backupState() {
            try {
                JSONObject o = new JSONObject(); java.io.File f = backupFile();
                o.put("permesso", has(Manifest.permission.WRITE_EXTERNAL_STORAGE)); o.put("esiste", f.exists()); o.put("byte", f.length()); o.put("quando", f.lastModified());
                return o.toString();
            } catch (Throwable e) { return "{}"; }
        }
        @JavascriptInterface public boolean speak(String t, float vol) { return VoiceOut.speak(MainActivity.this, t, vol); }
        @JavascriptInterface public boolean speak2(String t, float vol, boolean urgent) { return VoiceOut.speak(MainActivity.this, t, vol, urgent); }
        @JavascriptInterface public String neuralState() { NeuralVoice.init(MainActivity.this); return NeuralVoice.stateJson(); }
        @JavascriptInterface public void setNeuralVoice(String v) { NeuralVoice.setVoice(MainActivity.this, v); }
        @JavascriptInterface public void setNeural(boolean on) { getSharedPreferences("app", 0).edit().putBoolean("neural", on).apply(); NeuralVoice.enabled = on; if (!on) NeuralVoice.cancel(); }
        @JavascriptInterface public String voiceState() { VoiceOut.init(MainActivity.this); return VoiceOut.stateJson(); }
        @JavascriptInterface public String voices() { return VoiceOut.voices(MainActivity.this); }
        @JavascriptInterface public void setVoice(String n) { VoiceOut.setVoice(MainActivity.this, n); }
        @JavascriptInterface public void setTone(float p, float r) { VoiceOut.setTone(MainActivity.this, p, r); }
        @JavascriptInterface public String voicesInfo() { return VoiceOut.voicesInfo(MainActivity.this); }
        @JavascriptInterface public boolean openTtsSettings() { try { Intent it = new Intent("com.android.settings.TTS_SETTINGS"); it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(it); return true; } catch (Exception e) { try { Intent it = new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA); it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(it); return true; } catch (Exception e2) { return false; } } }
        @JavascriptInterface public void newsFetch() { News.fetch(); }
        @JavascriptInterface public String newsGet() { return News.get(); }
        @JavascriptInterface public String detPoll(float vx, float vy) { return det.poll(vx, vy); }
        @JavascriptInterface public void setDetEngine(String e) { det.setEngine(e); }
        @JavascriptInterface public boolean autoStart() { return AutoStart.on(MainActivity.this); }
        @JavascriptInterface public void setAutoStart(boolean on) { getSharedPreferences("app", 0).edit().putBoolean("autostart", on).apply(); }
        @JavascriptInterface public boolean canOverlay() { return Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(MainActivity.this); }
        @JavascriptInterface public void askOverlay() { try { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception x) { } } }
        @JavascriptInterface public String lastAuto() { return getSharedPreferences("app", 0).getString("lastAuto", ""); }
        @JavascriptInterface public void tone(String spec, float vol) { Tone.play(MainActivity.this, spec, vol); }
        @JavascriptInterface public String toneState() { return Tone.played + "|" + Tone.last; }
        @JavascriptInterface public String obdDevices() { return obd.devices(); }
        @JavascriptInterface public String obdConnect(String addr) { return obd.connect(addr); }
        @JavascriptInterface public void obdDisconnect() { obd.disconnect(); obd.userOff = true; }
        @JavascriptInterface public String obdState() { return obd.stateJson(); }
        /** v14: "Riprova ora" senza aspettare la pausa tra un tentativo e l'altro */
        @JavascriptInterface public void obdRetry() { obd.userOff = false; String ad = obd.prefs.getString("addr", ""); if ("spento".equals(obd.state) && !ad.isEmpty()) obd.connect(ad); else obd.kick(); }
        @JavascriptInterface public void obdReadDtc() { obd.readDtc(); }
        @JavascriptInterface public void obdProbe() { obd.startProbe(); }
        @JavascriptInterface public void obdClearDtc() { obd.clearDtc(); }
        @JavascriptInterface public void openBtSettings() { try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { } }
        @JavascriptInterface public String info() {
            try {
                JSONObject o = new JSONObject();
                o.put("app", version());
                o.put("scala_testo", getResources().getConfiguration().fontScale);
                o.put("densita", getResources().getDisplayMetrics().density);
                o.put("schermo", getResources().getDisplayMetrics().widthPixels + "x" + getResources().getDisplayMetrics().heightPixels);
                o.put("permesso_camera", has(Manifest.permission.CAMERA));
                o.put("permesso_posizione", has(Manifest.permission.ACCESS_FINE_LOCATION));
                android.hardware.usb.UsbManager um = (android.hardware.usb.UsbManager) getSystemService(USB_SERVICE);
                JSONArray usb = new JSONArray();
                if (um != null) for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
                    String n = d.getProductName() == null ? "" : d.getProductName();
                    usb.put(n + " · vid " + Integer.toHexString(d.getVendorId()) + " pid " + Integer.toHexString(d.getProductId()) + " · classe " + d.getDeviceClass() + " · interfacce " + d.getInterfaceCount()
                        + (d.getInterfaceCount() > 0 ? " (prima classe " + d.getInterface(0).getInterfaceClass() + ")" : "") + " · " + usbIfs(d));
                }
                o.put("usb", usb);
                android.hardware.camera2.CameraManager cm = (android.hardware.camera2.CameraManager) getSystemService(CAMERA_SERVICE);
                JSONArray cams = new JSONArray();
                for (String id : cm.getCameraIdList()) {
                    android.hardware.camera2.CameraCharacteristics c = cm.getCameraCharacteristics(id);
                    Integer f = c.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                    cams.put("camera " + id + " · " + (f == null ? "?" : f == 0 ? "anteriore" : f == 1 ? "posteriore" : f == 2 ? "esterna (USB)" : String.valueOf(f)));
                }
                o.put("telecamere_android", cams);
                o.put("telecamere_dettaglio", camDetail(cm));
                JSONArray dv = new JSONArray();
                try { java.io.File[] fs = new java.io.File("/dev").listFiles(); if (fs != null) for (java.io.File f : fs) if (f.getName().startsWith("video")) dv.put(f.getName()); } catch (Exception e) { dv.put("non leggibile"); }
                o.put("dev_video", dv);
                o.put("app_dvr", dvrApps(true));
                o.put("usb_eventi", usbLog);
                o.put("webcam_file", dvr.info());
                o.put("permesso_memoria", has(Manifest.permission.READ_EXTERNAL_STORAGE));
                return o.toString();
            } catch (Exception e) { return "{\"errore\":\"" + e + "\"}"; }
        }
        @JavascriptInterface public void share(String text) {
            try {
                java.io.File f = new java.io.File(getCacheDir(), "rapporto-passat.txt");
                java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                out.write(text.getBytes("UTF-8")); out.close();
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "Rapporto dashboard Passat");
                i.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://" + ReportProvider.AUTH + "/rapporto-passat.txt"));
                i.putExtra(Intent.EXTRA_TEXT, text.length() > 3000 ? text.substring(0, 3000) + "\n… (il resto è nel file allegato)" : text);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent ch = Intent.createChooser(i, "Invia il rapporto");
                ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(ch);
            } catch (Exception e) { }
        }
        @JavascriptInterface public String location() { return lastLoc; }
        @JavascriptInterface public boolean usbAttached() { boolean v = usbAttached; usbAttached = false; return v; }
        @JavascriptInterface public String freeCamera() {
            StringBuilder b = new StringBuilder();
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                JSONArray l = dvrApps(false);
                for (int i = 0; i < l.length(); i++) { String p = l.optString(i); try { am.killBackgroundProcesses(p); if (b.length() > 0) b.append(", "); b.append(p); } catch (Exception e) { } }
            } catch (Exception e) { b.append("errore ").append(e); }
            return b.toString();
        }
        @JavascriptInterface public String mcuDeep(boolean on) { return mcu.deep(on); }
        @JavascriptInterface public String dvrInfo() { return dvr.info().toString(); }
        @JavascriptInterface public void dvrGrant() {
            runOnUiThread(new Runnable() { public void run() {
                try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE); } catch (Exception e) { }
            }});
        }
        @JavascriptInterface public String mcuScan() { return mcu.scan(); }
        @JavascriptInterface public String mcuEvents(int since) { return mcu.since(since); }
    }

    boolean has(String p) { return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    boolean asking = false;
    void ask(String[] p, int code) { if (Build.VERSION.SDK_INT >= 23) { asking = true; askingNow = true; requestPermissions(p, code); } }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] res) {
        asking = false; askingNow = false;
        startGps();
        if (pendingCam != null) {
            if (has(Manifest.permission.CAMERA)) pendingCam.grant(pendingCam.getResources()); else pendingCam.deny();
            pendingCam = null;
        }
        if (pendingGeo != null) {
            pendingGeo.invoke(pendingGeoOrigin, has(Manifest.permission.ACCESS_FINE_LOCATION), false);
            pendingGeo = null;
        }
    }

    boolean barsHidden = true;
    void hideBars() {
        if (!barsHidden) { web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE); getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) { try { mcu.key(e); } catch (Exception x) { } return super.dispatchKeyEvent(e); }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) hideBars(); }
    @Override protected void onStart() { super.onStart(); backOnline(); }
    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); o.putBoolean("offlineShown", offlineShown); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (i != null && "android.hardware.usb.action.USB_DEVICE_ATTACHED".equals(i.getAction())) usbAttached = true; }
    volatile boolean resumed = false; volatile long screenOffAt = 0; static volatile boolean fg = false, askingNow = false;
    int permTries = 0;
    @Override protected void onResume() {
        super.onResume(); resumed = true; fg = true; web.onResume();
        // v12: se una finestra dei permessi si è persa (posizione, camera, memoria), la si richiede ancora (al massimo 3 volte)
        if (!asking && permTries < 3 && Build.VERSION.SDK_INT >= 23 && (!has(Manifest.permission.ACCESS_FINE_LOCATION) || !has(Manifest.permission.CAMERA) || !has(Manifest.permission.READ_EXTERNAL_STORAGE))) {
            permTries++;
            web_post(new Runnable() { public void run() { if (!asking && resumed) ask(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.CAMERA, Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 0); } }, 1500);
        }
    }
    @Override protected void onPause() { resumed = false; fg = false; web.onPause(); super.onPause(); }
    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else moveTaskToBack(true); }
}
