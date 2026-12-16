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
import android.webkit.GeolocationPermissions;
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
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) { return handle(url); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest r) {
                runOnUiThread(new Runnable() { public void run() {
                    if (has(Manifest.permission.CAMERA)) r.grant(r.getResources());
                    else { pendingCam = r; ask(new String[]{Manifest.permission.CAMERA}, 1); }
                }});
            }
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (has(Manifest.permission.ACCESS_FINE_LOCATION)) cb.invoke(origin, true, false);
                else { pendingGeo = cb; pendingGeoOrigin = origin; ask(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 2); }
            }
        });
        if (b != null) web.restoreState(b); else web.loadUrl(URL);
        ask(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA}, 0);
    }

    boolean handle(String url) {
        Uri u = Uri.parse(url);
        String sc = u.getScheme() == null ? "" : u.getScheme();
        if ((sc.equals("https") || sc.equals("http")) && HOST.equals(u.getHost())) return false;
        try {
            Intent i;
            if (sc.equals("intent")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                if (i.getPackage() != null && i.getAction() == null) {
                    Intent l = getPackageManager().getLaunchIntentForPackage(i.getPackage());
                    if (l != null) i = l;
                }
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

    boolean has(String p) { return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    void ask(String[] p, int code) { if (Build.VERSION.SDK_INT >= 23) requestPermissions(p, code); }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] res) {
        if (pendingCam != null && (code == 1 || code == 0)) {
            if (has(Manifest.permission.CAMERA)) pendingCam.grant(pendingCam.getResources()); else pendingCam.deny();
            pendingCam = null;
        }
        if (pendingGeo != null && (code == 2 || code == 0)) {
            pendingGeo.invoke(pendingGeoOrigin, has(Manifest.permission.ACCESS_FINE_LOCATION), false);
            pendingGeo = null;
        }
    }

    void hideBars() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) hideBars(); }
    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else moveTaskToBack(true); }
}
