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
    boolean usbAttached = false;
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
        WebView.setWebContentsDebuggingEnabled(true); // serve per le prove automatiche sull'emulatore // lo stereo ingrandisce i caratteri: la pagina ha già le sue misure
        mcu = new Mcu(this);
        mcu.start();
        web.addJavascriptInterface(new Bridge(), "PassatApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) { return handle(url); }
        });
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
        if (b != null) web.restoreState(b); else web.loadUrl(URL);
        // aperta perché è stata collegata la webcam: la pagina accende la telecamera
        if (getIntent() != null && "android.hardware.usb.action.USB_DEVICE_ATTACHED".equals(getIntent().getAction())) usbAttached = true;
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) && has(Manifest.permission.CAMERA)) startGps();
        else ask(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.CAMERA}, 0);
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
        @JavascriptInterface public String version() { return "5"; }
        @JavascriptInterface public String info() {
            try {
                JSONObject o = new JSONObject();
                o.put("app", "5");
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
                        + (d.getInterfaceCount() > 0 ? " (prima classe " + d.getInterface(0).getInterfaceClass() + ")" : ""));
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
        @JavascriptInterface public String mcuScan() { return mcu.scan(); }
        @JavascriptInterface public String mcuEvents(int since) { return mcu.since(since); }
    }

    boolean has(String p) { return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    boolean asking = false;
    void ask(String[] p, int code) { if (Build.VERSION.SDK_INT >= 23) { asking = true; requestPermissions(p, code); } }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] res) {
        asking = false;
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

    void hideBars() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) { try { mcu.key(e); } catch (Exception x) { } return super.dispatchKeyEvent(e); }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) hideBars(); }
    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (i != null && "android.hardware.usb.action.USB_DEVICE_ATTACHED".equals(i.getAction())) usbAttached = true; }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else moveTaskToBack(true); }
}
