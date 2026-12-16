package it.passat.dashboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ricerca automatica dei dati che la MCU / box CANBUS dello stereo rende disponibili.
 * Ogni produttore usa nomi diversi: qui si ascolta tutto ciò che è leggibile senza permessi speciali
 * (messaggi broadcast noti, impostazioni di sistema, app CANBUS del produttore, sensori, tasti volante)
 * e si passa alla pagina. Se non c'è niente, non succede niente.
 */
public class Mcu {
    static final Pattern KEY = Pattern.compile("(?i)(can|mcu|car|fuel|oil|petrol|temp|brake|light|lamp|ill|door|speed|rpm|gear|reverse|back|park|vehicle|outside|ambient|cool|water|engine)");
    static final Pattern PKG = Pattern.compile("(?i)(canbus|\\.can\\.|\\.can$|mcu|carinfo|car\\.info|vehicle|syu|microntek|fyt|nwd|hct|autochips|kld|\\.ts\\.|carset|carsetting|\\.car\\.|backcar)");
    static final String[] ACTIONS = {
        // elenco ampio di nomi usati da vari produttori di stereo cinesi: non verificati su questo modello
        "com.microntek.canbusdisplay", "com.microntek.irkeyDown", "com.microntek.light", "com.microntek.backcar", "com.microntek.canbus",
        "com.syu.canbus", "com.syu.ms.CANBUS", "com.syu.ms.toolkit", "com.fyt.canbus", "com.fyt.car.info",
        "com.nwd.action.ACTION_CANBUS", "com.nwd.can.CAR_INFO", "com.nwd.action.ACTION_CAN_INFO",
        "android.intent.action.CANBUS", "android.intent.action.CAN_INFO", "android.intent.action.CAR_INFO", "android.intent.action.CANBUS_INFO",
        "com.android.canbus", "com.android.canbus.info", "com.android.car.CANBUS", "car.intent.action.CANBUS",
        "com.autochips.canbus", "autochips.intent.action.CANBUS", "com.autochips.backcar", "com.autochips.illumination",
        "android.intent.action.ILLUMINATION", "android.intent.action.ILL", "android.intent.action.BACKLIGHT",
        "android.intent.action.HANDBRAKE", "android.intent.action.BRAKE", "com.car.handbrake", "com.android.handbrake",
        "android.intent.action.REVERSE", "android.intent.action.BACK_CAR", "android.intent.action.BACKCAR",
        "com.hct.canbus", "com.ts.canbus", "com.kld.canbus", "com.ecar.canbus", "com.qf.canbus", "com.xy.canbus",
        "com.canbus.info", "com.canbus.action", "com.android.mcu", "android.intent.action.MCU", "com.mcu.data",
        "com.android.outtemp", "android.intent.action.OUT_TEMP", "android.intent.action.FUEL", "com.car.fuel"
    };

    final Context ctx;
    final Handler h = new Handler(Looper.getMainLooper());
    final List<JSONObject> events = new ArrayList<JSONObject>();
    int seq = 0;
    long lastSensor = 0;

    Mcu(Context c) { ctx = c; }

    synchronized void push(String src, String name, Object value) {
        try {
            JSONObject o = new JSONObject();
            o.put("i", ++seq); o.put("t", System.currentTimeMillis()); o.put("s", src); o.put("k", name); o.put("v", value);
            events.add(o);
            if (events.size() > 400) events.remove(0);
        } catch (Exception e) { }
    }

    synchronized String since(int i) {
        JSONArray a = new JSONArray();
        for (JSONObject o : events) if (o.optInt("i") > i) a.put(o);
        return a.toString();
    }

    void start() {
        try {
            IntentFilter f = new IntentFilter();
            for (String a : ACTIONS) f.addAction(a);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    JSONObject ex = new JSONObject();
                    Bundle b = i.getExtras();
                    if (b != null) for (String k : b.keySet()) { try { Object v = b.get(k); ex.put(k, v == null ? JSONObject.NULL : (v instanceof Number || v instanceof Boolean ? v : String.valueOf(v))); } catch (Exception e) { } }
                    push("bc", i.getAction(), ex);
                }
            }, f);
        } catch (Exception e) { push("err", "broadcast", String.valueOf(e)); }
        for (final String table : new String[]{"system", "global", "secure"}) {
            try {
                ctx.getContentResolver().registerContentObserver(Uri.parse("content://settings/" + table), true, new ContentObserver(h) {
                    @Override public void onChange(boolean self, Uri uri) {
                        if (uri == null) return;
                        String k = uri.getLastPathSegment();
                        if (k == null || !KEY.matcher(k).find()) return;
                        push("set", table + "/" + k, readSetting(table, k));
                    }
                });
            } catch (Exception e) { }
        }
        try {
            SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
            int[] types = {Sensor.TYPE_LIGHT, Sensor.TYPE_AMBIENT_TEMPERATURE};
            for (int t : types) {
                Sensor s = sm.getDefaultSensor(t);
                if (s != null) sm.registerListener(new SensorEventListener() {
                    long last = 0;
                    public void onSensorChanged(SensorEvent e) {
                        long n = System.currentTimeMillis(); if (n - last < 3000) return; last = n;
                        push("sensor", e.sensor.getType() == Sensor.TYPE_LIGHT ? "luce" : "temperatura", (double) e.values[0]);
                    }
                    public void onAccuracyChanged(Sensor s, int a) { }
                }, s, SensorManager.SENSOR_DELAY_NORMAL);
            }
        } catch (Exception e) { }
    }

    void key(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        push("key", KeyEvent.keyCodeToString(e.getKeyCode()), e.getKeyCode());
    }

    String readSetting(String table, String k) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(Uri.parse("content://settings/" + table), new String[]{"value"}, "name=?", new String[]{k}, null);
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception e) { } finally { if (c != null) c.close(); }
        return null;
    }

    /** Fotografia completa di ciò che si trova: proprietà, impostazioni, app CANBUS e loro dati, sensori. */
    String scan() {
        JSONObject o = new JSONObject();
        try {
            o.put("modello", Build.MANUFACTURER + " " + Build.MODEL + " · " + Build.HARDWARE + " · Android " + Build.VERSION.RELEASE);
            o.put("firmware", Build.DISPLAY + " · " + Build.FINGERPRINT);
            JSONObject props = new JSONObject();
            try {
                Process p = Runtime.getRuntime().exec("getprop");
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String line;
                while ((line = r.readLine()) != null) {
                    int i = line.indexOf("]: [");
                    if (i < 0) continue;
                    String k = line.substring(1, i), v = line.substring(i + 4, line.length() - 1);
                    if (KEY.matcher(k).find() || k.contains("mcu") || k.contains("customer") || k.contains("platform") || k.contains("ui")) props.put(k, v);
                }
            } catch (Exception e) { props.put("errore", String.valueOf(e)); }
            o.put("proprieta", props);
            JSONObject set = new JSONObject();
            for (String table : new String[]{"system", "global", "secure"}) {
                Cursor c = null;
                try {
                    c = ctx.getContentResolver().query(Uri.parse("content://settings/" + table), new String[]{"name", "value"}, null, null, null);
                    while (c != null && c.moveToNext()) {
                        String k = c.getString(0);
                        if (k != null && KEY.matcher(k).find() && !k.startsWith("bluetooth") && !k.contains("wifi")) set.put(table + "/" + k, c.getString(1));
                    }
                } catch (Exception e) { } finally { if (c != null) c.close(); }
            }
            o.put("impostazioni", set);
            JSONArray pk = new JSONArray();
            PackageManager pm = ctx.getPackageManager();
            int flags = PackageManager.GET_RECEIVERS | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS | PackageManager.GET_ACTIVITIES;
            for (PackageInfo pi : pm.getInstalledPackages(0)) {
                String n = pi.packageName;
                if (!PKG.matcher(n).find() || n.startsWith("com.google") || n.equals(ctx.getPackageName())) continue;
                JSONObject a = new JSONObject();
                a.put("p", n);
                try {
                    PackageInfo full = pm.getPackageInfo(n, flags);
                    ApplicationInfo ai = full.applicationInfo;
                    a.put("nome", String.valueOf(pm.getApplicationLabel(ai)));
                    a.put("sistema", (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                    JSONArray rc = new JSONArray(); if (full.receivers != null) for (ActivityInfo x : full.receivers) rc.put(x.name + (x.exported ? "" : " (privato)"));
                    JSONArray sv = new JSONArray(); if (full.services != null) for (ServiceInfo x : full.services) sv.put(x.name + (x.exported ? "" : " (privato)"));
                    JSONArray ac = new JSONArray(); if (full.activities != null) for (ActivityInfo x : full.activities) if (x.exported) ac.put(x.name);
                    JSONArray pv = new JSONArray();
                    if (full.providers != null) for (ProviderInfo x : full.providers) {
                        JSONObject q = new JSONObject();
                        q.put("autorita", x.authority);
                        q.put("aperto", x.exported && x.readPermission == null);
                        if (x.exported && x.readPermission == null && x.authority != null) q.put("dati", sample(x.authority.split(";")[0]));
                        pv.put(q);
                    }
                    a.put("ricevitori", rc); a.put("servizi", sv); a.put("schermate", ac); a.put("provider", pv);
                } catch (Exception e) { a.put("errore", String.valueOf(e)); }
                pk.put(a);
            }
            o.put("app_canbus", pk);
            JSONArray se = new JSONArray();
            try { for (Sensor s : ((SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE)).getSensorList(Sensor.TYPE_ALL)) se.put(s.getName() + " (" + s.getType() + ")"); } catch (Exception e) { }
            o.put("sensori", se);
            o.put("ascolto", ACTIONS.length + " nomi di messaggi CANBUS noti");
        } catch (Exception e) { }
        return o.toString();
    }

    JSONArray sample(String auth) {
        JSONArray rows = new JSONArray();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(Uri.parse("content://" + auth), null, null, null, null);
            int n = 0;
            while (c != null && c.moveToNext() && n++ < 20) {
                JSONObject r = new JSONObject();
                for (int i = 0; i < c.getColumnCount(); i++) { try { r.put(c.getColumnName(i), c.getString(i)); } catch (Exception e) { } }
                rows.put(r);
            }
        } catch (Exception e) { rows.put("non leggibile: " + e.getClass().getSimpleName()); } finally { if (c != null) c.close(); }
        return rows;
    }
}
