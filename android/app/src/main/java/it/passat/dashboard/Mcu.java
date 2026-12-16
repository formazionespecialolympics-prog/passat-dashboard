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
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import android.os.Binder;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Parcel;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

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
    final List<String> mined = new ArrayList<String>();
    final JSONObject services = new JSONObject();

    /** Legge i nomi dei messaggi dentro l'app CANBUS del produttore (es. com.tw.carinfoservice) e si mette in ascolto di quelli. */
    void mine() {
        new Thread(new Runnable() { public void run() {
            Set<String> acts = new LinkedHashSet<String>();
            Pattern str = Pattern.compile("[A-Za-z][A-Za-z0-9_$]*(\\.[A-Za-z0-9_$]+){2,}");
            try {
                PackageManager pm = ctx.getPackageManager();
                for (PackageInfo pi : pm.getInstalledPackages(0)) {
                    String n = pi.packageName;
                    if (!PKG.matcher(n).find() || n.startsWith("com.google") || n.equals(ctx.getPackageName())) continue;
                    ZipFile z = null;
                    try {
                        z = new ZipFile(pi.applicationInfo.sourceDir);
                        java.util.Enumeration<? extends ZipEntry> en = z.entries();
                        while (en.hasMoreElements()) {
                            ZipEntry e = en.nextElement();
                            if (!e.getName().endsWith(".dex")) continue;
                            InputStream in = z.getInputStream(e);
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            byte[] buf = new byte[65536]; int k;
                            while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
                            in.close();
                            Matcher m = str.matcher(new String(bo.toByteArray(), "ISO-8859-1"));
                            while (m.find()) {
                                String t = m.group();
                                if (t.length() > 90 || t.startsWith("android.") && !t.startsWith("android.intent.action.") || t.startsWith("java.") || t.startsWith("androidx.")) continue;
                                String last = t.substring(t.lastIndexOf('.') + 1);
                                boolean looksAction = t.toLowerCase().contains("action") || last.equals(last.toUpperCase()) && last.length() > 2;
                                boolean ours = t.startsWith(n.substring(0, Math.min(n.length(), n.indexOf('.', 4) > 0 ? n.indexOf('.', 4) : n.length()))) || t.contains(".tw.") || t.toLowerCase().contains("can") || t.toLowerCase().contains("car");
                                if (looksAction && ours && !Character.isUpperCase(t.charAt(0))) acts.add(t);
                            }
                        }
                    } catch (Exception e) { } finally { try { if (z != null) z.close(); } catch (Exception x) { } }
                    probe(n);
                }
            } catch (Exception e) { }
            synchronized (mined) { mined.clear(); int c = 0; for (String a : acts) { if (c++ > 600) break; mined.add(a); } }
            h.post(new Runnable() { public void run() {
                try {
                    IntentFilter f = new IntentFilter();
                    synchronized (mined) { for (String a : mined) f.addAction(a); }
                    if (f.countActions() > 0) ctx.registerReceiver(receiver, f);
                    push("info", "ascolto messaggi trovati nelle app CANBUS", f.countActions());
                } catch (Exception e) { push("err", "ascolto", String.valueOf(e)); }
            }});
        }}).start();
    }

    /** Prova a collegarsi ai servizi dell'app CANBUS per leggerne il nome dell'interfaccia. */
    void probe(String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SERVICES);
            if (pi.services == null) return;
            final String pkgF = pkg;
            for (final ServiceInfo si : pi.services) {
                if (!si.exported) continue;
                final Intent i = new Intent(); i.setComponent(new ComponentName(pkg, si.name));
                h.post(new Runnable() { public void run() {
                    try {
                        boolean ok = ctx.bindService(i, new ServiceConnection() {
                            public void onServiceConnected(ComponentName c, IBinder b) {
                                String d; try { d = b.getInterfaceDescriptor(); } catch (Exception e) { d = "?" + e; }
                                try { services.put(si.name, d); } catch (Exception e) { }
                                push("svc", si.name, d);
                                final String dd = d; final IBinder bb = b;
                                if (d != null && !d.startsWith("?") && d.length() > 0) work.post(new Runnable() { public void run() { reflect(pkgF, si.name, bb, dd); }});
                            }
                            public void onServiceDisconnected(ComponentName c) { }
                        }, Context.BIND_AUTO_CREATE);
                        try { services.put(si.name, ok ? "collegamento…" : "rifiutato"); } catch (Exception e) { }
                    } catch (Exception e) { try { services.put(si.name, "errore " + e.getClass().getSimpleName()); } catch (Exception x) { } }
                }});
            }
        } catch (Exception e) { }
    }

    final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            JSONObject ex = new JSONObject();
            Bundle b = i.getExtras();
            if (b != null) for (String k : b.keySet()) { try { Object v = b.get(k); ex.put(k, v == null ? JSONObject.NULL : (v instanceof Number || v instanceof Boolean ? v : v instanceof byte[] ? hex((byte[]) v) : v instanceof int[] ? java.util.Arrays.toString((int[]) v) : String.valueOf(v))); } catch (Exception e) { } }
            push("bc", i.getAction(), ex);
        }
    };
    static String hex(byte[] a) { StringBuilder sb = new StringBuilder(); for (int i = 0; i < a.length && i < 64; i++) sb.append(String.format("%02x ", a[i])); return sb.toString().trim(); }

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
            ctx.registerReceiver(receiver, f);
            mine();
        } catch (Exception e) { push("err", "broadcast", String.valueOf(e)); }
        // se l'ascolto della MCU ha già funzionato una volta senza problemi, riparte da solo
        if (twOk() && !twCrashed()) h.postDelayed(new Runnable() { public void run() { deep(true); }}, 3000);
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
            o.put("ascolto", ACTIONS.length + " nomi noti + " + mined.size() + " trovati nelle app CANBUS");
            JSONArray mm = new JSONArray(); synchronized (mined) { for (String a : mined) mm.put(a); }
            o.put("messaggi_trovati", mm);
            o.put("servizi_canbus", services);
            o.put("interfacce_canbus", aidl);
            o.put("topway", topwayInfo());
            JSONObject sm = new JSONObject();
            synchronized (summary) { for (Map.Entry<String, java.util.LinkedHashSet<String>> e : summary.entrySet()) sm.put(e.getKey() + " ×" + sumCount.get(e.getKey()), new JSONArray(e.getValue())); }
            o.put("mcu_riassunto", sm);
        } catch (Exception e) { }
        return o.toString();
    }


    // ---------- lettura delle interfacce dei servizi CANBUS (AIDL) con il codice dell'app stessa ----------
    final HandlerThread wt = new HandlerThread("mcu"); { wt.start(); }
    final Handler work = new Handler(wt.getLooper());
    final JSONObject aidl = new JSONObject();
    final Map<String, String> lastVal = new HashMap<String, String>();
    final List<Object> keep = new ArrayList<Object>();

    static String sig(Method m) {
        StringBuilder b = new StringBuilder(m.getReturnType().getSimpleName()).append(' ').append(m.getName()).append('(');
        Class<?>[] p = m.getParameterTypes();
        for (int i = 0; i < p.length; i++) { if (i > 0) b.append(", "); b.append(p[i].getName()); }
        return b.append(')').toString();
    }

    static Object js(Object v) {
        if (v == null) return JSONObject.NULL;
        if (v instanceof Number || v instanceof Boolean || v instanceof String) return v;
        if (v instanceof byte[]) return hex((byte[]) v);
        if (v instanceof int[]) return java.util.Arrays.toString((int[]) v);
        if (v instanceof float[]) return java.util.Arrays.toString((float[]) v);
        if (v instanceof String[]) return java.util.Arrays.toString((String[]) v);
        if (v instanceof Bundle) { JSONObject o = new JSONObject(); Bundle b = (Bundle) v; for (String k : b.keySet()) { try { o.put(k, js(b.get(k))); } catch (Exception e) { } } return o; }
        return String.valueOf(v);
    }

    void reflect(String pkg, String svc, IBinder b, String desc) {
        String sh = svc.substring(svc.lastIndexOf('.') + 1);
        try {
            Context pc = ctx.createPackageContext(pkg, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            ClassLoader cl = pc.getClassLoader();
            Class<?> itf = cl.loadClass(desc);
            Object px = cl.loadClass(desc + "$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
            JSONArray ms = new JSONArray();
            final List<Method> getters = new ArrayList<Method>();
            for (Method m : itf.getMethods()) {
                ms.put(sig(m));
                String n = m.getName().toLowerCase();
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 0 && m.getReturnType() != void.class && n.matches("^(get|is|has|read|query|fetch).*")) getters.add(m);
                if (pt.length == 1 && pt[0].isInterface() && android.os.IInterface.class.isAssignableFrom(pt[0])
                        && n.matches(".*(register|add|set|listen|callback|observer|bind).*") && !n.matches(".*(unregister|remove|unbind|clear).*")) {
                    try { Object cb = callback(cl, pt[0]); keep.add(cb); m.invoke(px, cb); push("aidl", sh + ": in ascolto con " + m.getName(), pt[0].getSimpleName()); }
                    catch (Throwable t) { push("err", sh + "." + m.getName(), String.valueOf(t.getCause() != null ? t.getCause() : t)); }
                }
            }
            synchronized (aidl) { aidl.put(sh + " (" + desc + ")", ms); }
            push("aidl", sh + ": metodi letti", ms.length());
            keep.add(px);
            poll(sh, px, getters, 0);
        } catch (Throwable t) { push("err", "interfaccia " + sh, String.valueOf(t)); try { synchronized (aidl) { aidl.put(sh, "non leggibile: " + t); } } catch (Exception e) { } }
    }

    void poll(final String sh, final Object px, final List<Method> getters, final int round) {
        for (Method m : getters) {
            try {
                Object v = js(m.invoke(px));
                String k = sh + "." + m.getName(), sv = String.valueOf(v);
                if (!sv.equals(lastVal.get(k))) { lastVal.put(k, sv); push("aidl", k, v); }
            } catch (Throwable t) { if (round == 0) push("err", sh + "." + m.getName(), String.valueOf(t.getCause() != null ? t.getCause() : t)); }
        }
        if (!getters.isEmpty() && round < 100000) work.postDelayed(new Runnable() { public void run() { poll(sh, px, getters, round + 1); }}, 2000);
    }

    /** Crea un "ascoltatore" per l'interfaccia di callback dell'app CANBUS: ogni chiamata ricevuta viene decodificata e passata alla pagina. */
    Object callback(ClassLoader cl, final Class<?> cbItf) throws Exception {
        String d0 = cbItf.getName();
        final Map<Integer, Method> byCode = new HashMap<Integer, Method>();
        try {
            Class<?> st = cl.loadClass(cbItf.getName() + "$Stub");
            for (Field f : st.getDeclaredFields()) {
                f.setAccessible(true);
                if (f.getName().equals("DESCRIPTOR") && Modifier.isStatic(f.getModifiers())) d0 = String.valueOf(f.get(null));
                if (f.getName().startsWith("TRANSACTION_") && f.getType() == int.class) {
                    String mn = f.getName().substring(12);
                    for (Method m : cbItf.getMethods()) if (m.getName().equals(mn)) byCode.put(f.getInt(null), m);
                }
            }
        } catch (Throwable t) { }
        final String d = d0;
        final String sh = cbItf.getSimpleName();
        final Binder bnd = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                if (code == INTERFACE_TRANSACTION) { if (reply != null) reply.writeString(d); return true; }
                try { data.enforceInterface(d); } catch (Throwable t) { }
                Method m = byCode.get(code);
                JSONArray args = new JSONArray();
                try {
                    if (m != null) for (Class<?> t : m.getParameterTypes()) args.put(readArg(data, t));
                    else args.put("codice " + code + ", " + data.dataAvail() + " byte");
                } catch (Throwable t) { args.put("…" + t.getClass().getSimpleName()); }
                push("cb", sh + "." + (m == null ? "codice" + code : m.getName()), args);
                if (reply != null) try { reply.writeNoException(); } catch (Throwable t) { }
                return true;
            }
        };
        return Proxy.newProxyInstance(cl, new Class<?>[]{cbItf}, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                String n = m.getName();
                if (n.equals("asBinder")) return bnd;
                if (n.equals("hashCode")) return System.identityHashCode(p);
                if (n.equals("equals")) return a != null && a[0] == p;
                if (n.equals("toString")) return "PassatCallback";
                Class<?> r = m.getReturnType();
                if (r == boolean.class) return false; if (r == int.class) return 0; if (r == long.class) return 0L; if (r == float.class) return 0f; if (r == double.class) return 0d;
                return null;
            }
        });
    }

    static Object readArg(Parcel p, Class<?> t) {
        if (t == int.class) return p.readInt();
        if (t == long.class) return p.readLong();
        if (t == boolean.class) return p.readInt() != 0;
        if (t == float.class) return (double) p.readFloat();
        if (t == double.class) return p.readDouble();
        if (t == byte.class) return (int) p.readByte();
        if (t == String.class) return p.readString();
        if (t == byte[].class) { byte[] b = p.createByteArray(); return b == null ? JSONObject.NULL : hex(b); }
        if (t == int[].class) return java.util.Arrays.toString(p.createIntArray());
        if (t == float[].class) return java.util.Arrays.toString(p.createFloatArray());
        if (t == String[].class) return java.util.Arrays.toString(p.createStringArray());
        if (t == Bundle.class) return p.readInt() != 0 ? js(Bundle.CREATOR.createFromParcel(p)) : JSONObject.NULL;
        int n = p.dataAvail(); byte[] raw = new byte[Math.min(n, 64)];
        try { int pos = p.dataPosition(); byte[] all = p.marshall(); System.arraycopy(all, pos, raw, 0, raw.length); } catch (Throwable e) { }
        return t.getSimpleName() + ": " + hex(raw);
    }

    // ---------- MCU Topway (classe TWUtil del firmware), ricerca solo su richiesta ----------
    Class<?> twClass; String twWhere = ""; Handler twH;

    Class<?> findTw() {
        if (twClass != null) return twClass;
        String[] names = {"android.tw.john.TWUtil", "com.tw.john.TWUtil", "android.tw.TWUtil", "com.tw.TWUtil"};
        for (String n : names) { try { twClass = Class.forName(n); twWhere = "framework: " + n; return twClass; } catch (Throwable t) { } }
        try {
            java.io.File[] js = new java.io.File("/system/framework").listFiles();
            if (js != null) for (java.io.File f : js) {
                if (!f.getName().endsWith(".jar")) continue;
                ZipFile z = null;
                try {
                    z = new ZipFile(f);
                    ZipEntry e = z.getEntry("classes.dex"); if (e == null) continue;
                    InputStream in = z.getInputStream(e); ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] buf = new byte[65536]; int k;
                    while ((k = in.read(buf)) > 0) bo.write(buf, 0, k); in.close();
                    Matcher m = Pattern.compile("L([a-zA-Z0-9_/]*TWUtil);").matcher(new String(bo.toByteArray(), "ISO-8859-1"));
                    if (m.find()) {
                        String cn = m.group(1).replace('/', '.');
                        twClass = new dalvik.system.PathClassLoader(f.getAbsolutePath(), ctx.getClassLoader()).loadClass(cn);
                        twWhere = f.getName() + ": " + cn; return twClass;
                    }
                } catch (Throwable t) { twWhere = "errore " + f.getName() + ": " + t; } finally { try { if (z != null) z.close(); } catch (Exception x) { } }
            }
        } catch (Throwable t) { }
        return null;
    }

    JSONObject topwayInfo() {
        JSONObject o = new JSONObject();
        try {
            Class<?> c = findTw();
            o.put("trovata", c != null); o.put("dove", twWhere);
            if (c != null) { JSONArray a = new JSONArray(); for (Method m : c.getDeclaredMethods()) a.put(sig(m)); o.put("metodi", a); }
            o.put("ricerca_attiva", !twConns.isEmpty()); o.put("chiusa_in_passato", twCrashed()); o.put("funzionava", twOk());
        } catch (Throwable t) { try { o.put("errore", String.valueOf(t)); } catch (Exception e) { } }
        return o;
    }

    static Method find(Class<?> c, String name, Class<?>... p) { try { return c.getMethod(name, p); } catch (Throwable t) { return null; } }

    /*
     * Codici dei messaggi MCU Topway usati da altre app per questi stereo (non ufficiali, da verificare sul campo):
     * 0x102/0x114 retroilluminazione, 0x204 luci (1 = notte), 0x20B retromarcia, 0x505 porte, 0x507 radar,
     * 0x508 temperatura esterna, 0x509 clima, 0x50C tensione, 0x501 dati grezzi del box CAN, 0x10A versione MCU.
     * Il collegamento accetta pochi codici per volta: si apre a gruppi di 10 (aprirne migliaia insieme faceva chiudere l'app).
     */
    static int[] twCodes(boolean small) {
        if (small) return new int[]{0x204, 0x508, 0x505, 0x20B, 0x50C, 0x509, 0x507, 0x501, 0x10A, 0x102};
        List<Integer> l = new ArrayList<Integer>();
        for (int base : new int[]{0x0100, 0x0200, 0x0300, 0x0500, 0x0600, 0x0700}) for (int i = 0; i < 16; i++) l.add(base + i);
        for (int c : new int[]{0x0210, 0x0112, 0x0114, 0x0404, 0x9E00, 0x9E11, 0x9F10, 0x9F1B, 0x9F1C, 0x9F1D}) if (!l.contains(c)) l.add(c);
        int[] a = new int[l.size()]; for (int i = 0; i < a.length; i++) a[i] = l.get(i); return a;
    }
    static final java.util.Map<Integer, String> TW_NAMES = new HashMap<Integer, String>();
    static { TW_NAMES.put(0x204, "luci"); TW_NAMES.put(0x508, "temp. esterna"); TW_NAMES.put(0x505, "porte"); TW_NAMES.put(0x20B, "retromarcia");
             TW_NAMES.put(0x50C, "tensione"); TW_NAMES.put(0x509, "clima"); TW_NAMES.put(0x507, "radar"); TW_NAMES.put(0x501, "box CAN"); TW_NAMES.put(0x10A, "versione MCU");
             TW_NAMES.put(0x102, "retroilluminazione"); TW_NAMES.put(0x114, "luminosità"); }

    final List<Object> twConns = new ArrayList<Object>();
    final java.util.TreeMap<String, java.util.LinkedHashSet<String>> summary = new java.util.TreeMap<String, java.util.LinkedHashSet<String>>();
    final Map<String, Integer> sumCount = new HashMap<String, Integer>();
    final Map<Integer, Object> twByCode = new HashMap<Integer, Object>();
    Runnable twAsk;
    android.content.SharedPreferences prefs() { return ctx.getSharedPreferences("mcu", Context.MODE_PRIVATE); }
    /** Se l'ultima apertura ha fatto chiudere l'app, il segno resta salvato. */
    boolean twCrashed() { return prefs().getBoolean("tw_opening", false); }
    boolean twOk() { return prefs().getBoolean("tw_ok", false); }

    Object twOpen(Class<?> c, int[] codes, String tag) throws Exception {
        Object o;
        try { o = c.getConstructor(int.class).newInstance(0); } catch (NoSuchMethodException e) { o = c.getConstructor().newInstance(); }
        short[] s = new short[codes.length]; for (int i = 0; i < codes.length; i++) s[i] = (short) codes[i];
        int r = (Integer) c.getMethod("open", short[].class).invoke(o, (Object) s);
        if (r != 0) { try { c.getMethod("close").invoke(o); } catch (Throwable t) { } throw new IllegalStateException("open = " + r); }
        c.getMethod("start").invoke(o);
        c.getMethod("addHandler", String.class, Handler.class).invoke(o, tag, twH);
        return o;
    }

    /** Avvia o ferma l'ascolto della MCU Topway, sempre su un thread a parte, con protezione dai blocchi. */
    synchronized String deep(final boolean on) {
        if (!on) {
            work.post(new Runnable() { public void run() { twClose(); push("tw", "ascolto MCU Topway fermato", 0); }});
            return "fermata";
        }
        final Class<?> c = findTw();
        if (c == null) { push("tw", "classe Topway non trovata", twWhere); return "classe non trovata"; }
        if (!twConns.isEmpty()) return "già attiva";
        final boolean small = twCrashed();
        if (small && prefs().getBoolean("tw_small_tried", false)) { push("tw", "ascolto MCU Topway disattivato: faceva chiudere l'app anche con pochi codici", 0); return "disattivata"; }
        if (small) { prefs().edit().putBoolean("tw_small_tried", true).commit(); push("tw", "l'ultima volta l'app si è chiusa: riprovo con i soli 10 codici principali", 0); }
        if (twH == null) twH = new Handler(wt.getLooper()) {
            @Override public void handleMessage(Message m) {
                JSONObject v = new JSONObject();
                try { v.put("a1", m.arg1); v.put("a2", m.arg2); if (m.obj != null) v.put("obj", js(m.obj)); } catch (Exception e) { }
                // riassunto per il rapporto: per ogni tipo di messaggio, i valori diversi visti (così si scopre cosa cambia con frecce, freno a mano...)
                try {
                    String sk = "0x" + Integer.toHexString(m.what) + " tipo " + m.arg1 + (m.obj instanceof byte[] && ((byte[]) m.obj).length > 0 ? " sub " + (((byte[]) m.obj)[0] & 0xff) : "");
                    String sv0 = m.arg2 + (m.obj != null ? " · " + js(m.obj) : "");
                    synchronized (summary) {
                        java.util.LinkedHashSet<String> set = summary.get(sk);
                        if (set == null) { set = new java.util.LinkedHashSet<String>(); summary.put(sk, set); }
                        Integer c = sumCount.get(sk); sumCount.put(sk, c == null ? 1 : c + 1);
                        if (set.size() < 16) set.add(sv0);
                    }
                } catch (Throwable t) { }
                String nm = TW_NAMES.get(m.what);
                String k = "0x" + Integer.toHexString(m.what).toUpperCase() + (nm != null ? " (" + nm + ")" : ""), sv = v.toString();
                if (!sv.equals(lastVal.get("tw" + k))) { lastVal.put("tw" + k, sv); push("tw", k, v); }
            }
        };
        work.post(new Runnable() { public void run() {
            prefs().edit().putBoolean("tw_opening", true).commit();
            int[] codes = twCodes(small); int opened = 0; String err = "";
            for (int from = 0; from < codes.length; from += 10) {
                int[] part = java.util.Arrays.copyOfRange(codes, from, Math.min(codes.length, from + 10));
                try { Object cn = twOpen(c, part, "passat" + from); twConns.add(cn); for (int q : part) twByCode.put(q, cn); opened += part.length; }
                catch (Throwable t) { Throwable x = t.getCause() != null ? t.getCause() : t; if (err.isEmpty()) err = String.valueOf(x); }
            }
            prefs().edit().putBoolean("tw_opening", false).putBoolean("tw_ok", opened > 0).commit();
            push("tw", "ascolto MCU Topway: " + opened + " codici aperti" + (err.isEmpty() ? "" : " · " + err), opened);
            if (twConns.isEmpty()) return;
            // chiede luci e temperatura come fa il cruscotto di serie (write con 255 = richiesta)
            final Method w = find(c, "write", int.class, int.class, int.class);
            if (w != null) {
                twAsk = new Runnable() { public void run() {
                    if (twConns.isEmpty()) return;
                    for (int q : new int[]{0x204, 0x508}) { Object cn = twByCode.get(q); if (cn == null) continue; try { w.invoke(cn, q, 0xFF, 0); } catch (Throwable t) { } }
                    work.postDelayed(this, 3000);
                }};
                work.post(twAsk);
            }
        }});
        return "avvio";
    }

    void twClose() {
        if (twAsk != null) work.removeCallbacks(twAsk);
        for (Object o : twConns) {
            try { o.getClass().getMethod("removeHandler", String.class).invoke(o, "passat"); } catch (Throwable t) { }
            for (int i = 0; i < 200; i += 10) { try { o.getClass().getMethod("removeHandler", String.class).invoke(o, "passat" + i); } catch (Throwable t) { } }
            try { o.getClass().getMethod("stop").invoke(o); } catch (Throwable t) { }
            try { o.getClass().getMethod("close").invoke(o); } catch (Throwable t) { }
        }
        twConns.clear(); twByCode.clear();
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
