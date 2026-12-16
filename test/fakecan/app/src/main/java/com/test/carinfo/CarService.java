package com.test.carinfo;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.List;

/** Finto servizio CANBUS per la prova automatica: imita le app dei produttori (interfaccia AIDL con valori e callback). */
public class CarService extends Service {
    final List<ICarCallback> cbs = new ArrayList<ICarCallback>();
    int n = 0;
    final ICarService.Stub stub = new ICarService.Stub() {
        public int getOutsideTemp() { return 7; }
        public String getFuelLevel() { return "41"; }
        public boolean isHandbrake() { return true; }
        public void registerCallback(ICarCallback cb) { synchronized (cbs) { cbs.add(cb); } }
        public void setLight(int on) { }
    };
    @Override public void onCreate() {
        super.onCreate();
        new Thread(new Runnable() { public void run() {
            while (true) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                n++;
                synchronized (cbs) { for (ICarCallback c : cbs) { try { c.onCarData(0x21, "acqua " + (80 + n % 5)); c.onFuel(40 - n / 30, false); } catch (RemoteException e) { } } }
            }
        }}).start();
    }
    @Override public IBinder onBind(Intent i) { return stub; }
}
