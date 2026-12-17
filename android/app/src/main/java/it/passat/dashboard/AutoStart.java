package it.passat.dashboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Avvio automatico: quando lo stereo si accende (avvio completo o ritorno dalla sospensione) l'app si apre da sola.
 * Si può spegnere dalla pagina (Impostazioni auto). Su Android 10 l'app può aprirsi da sola solo con il permesso
 * "mostra sopra le altre app", che la pagina aiuta a concedere.
 */
public class AutoStart extends BroadcastReceiver {
    static boolean on(Context c) { return c.getSharedPreferences("app", 0).getBoolean("autostart", true); }
    static long last = 0;

    static void launch(Context c, String why) {
        if (!on(c) || MainActivity.fg || MainActivity.askingNow) return; // già aperta, o Android sta chiedendo un permesso
        long now = System.currentTimeMillis();
        if (now - last < 5000) return;
        last = now;
        try {
            Intent i = new Intent(c, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            i.putExtra("autostart", why);
            c.startActivity(i);
            c.getSharedPreferences("app", 0).edit().putString("lastAuto", new java.text.SimpleDateFormat("dd/MM HH:mm:ss").format(new java.util.Date()) + " " + why).apply();
        } catch (Exception e) {
            c.getSharedPreferences("app", 0).edit().putString("lastAuto", "non riuscito (" + why + "): " + e.getClass().getSimpleName()).apply();
        }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i == null || i.getAction() == null ? "" : i.getAction();
        if (a.endsWith("MY_PACKAGE_REPLACED")) return; // dopo un aggiornamento non si apre da sola
        launch(c, a.substring(a.lastIndexOf('.') + 1));
    }
}
