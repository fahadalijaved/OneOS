package com.android.server.biometrics.sensors.fingerprint.aidl;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * OneOS (0.5.18): a Galaxy's optical in-display fingerprint sensor for the guest, as One UI drives it.
 *
 * The guest's SystemUI sends the phone's fingerprint HAL the standard onPointerDown/onPointerUp, and the HAL captured
 * on them, but every image failed ("CAPTURE_FAILED", secure app error 39; owner's A36, Nothing OS): One UI's
 * fingerprint service (SemFpLocalHbmOpticalController.handleTouchEventInLhbm, in-house local HBM) first lights the
 * panel's local HBM spot (/sys/class/lcd/panel/local_hbm 2) and tells the HAL through Samsung's extension
 * (ISehFingerprint.sehRequest(sensor, 43, brightness frozen 1, {2 down | 1 up})). With both the A36 matched One UI's
 * enrolment ("IDENTIFY_SUCCESS"); without them never. One UI also holds the panel at a high brightness while the
 * spot is on (setFreezeBrightnessMode, 500 nits): at the owner's usual brightness every capture was BAD_QUALITY,
 * with the slider at its top every one matched. So the display is set to full brightness for the touch, the way
 * the brightness slider sets it while dragged (DisplayManager.setTemporaryBrightness), and given back after.
 * FingerprintProvider.onPointerDown and onPointerUp call down() and up() first (patches/guest_seh_touch.py).
 *
 * Only on a phone where guest_prepare.sh wrote /data/system/oneos_fp_lhbm (an optical sensor with local HBM, from
 * One UI's floating features); everywhere else both return at once. Any failure is logged and the touch goes on as
 * before.
 */
public final class OneOSSehTouch implements Runnable {
    private static final String TAG = "OneOSSehTouch";
    private static final String HAL = "android.hardware.biometrics.fingerprint.IFingerprint/default";
    private static final String DESC = "vendor.samsung.hardware.biometrics.fingerprint.ISehFingerprint";
    private static final String LHBM = "/sys/class/lcd/panel/local_hbm";
    private static final int REQUEST_FINGER_DOWN_UP = 43;

    private static int sOn = -1;
    private static IBinder sExt;
    /**
     * When down() and up() last ran (SystemClock.uptimeMillis). OneOSFpTouch reads them: on ColorOS, OPPO's
     * touch-down it sends already reaches onPointerDown (FingerprintServiceProviderExtImpl, "dispatch to Auth"), so its
     * own call after it was a second finger down that restarted the capture (A36 ColorOS 12-02).
     */
    public static volatile long sDownAt;
    public static volatile long sUpAt;
    private static final Object RECHECK_LOCK = new Object();
    private static boolean sRecheckActive;
    private static int sRecheckRemaining;
    /** The fingerprint overlay is up (arm() .. disarm()). */
    public static volatile boolean sArmed;

    /** down() set a temporary screen brightness that up() gives back. */
    private static volatile boolean sBright;

    private OneOSSehTouch() {}

    public static void down() {
        sDownAt = android.os.SystemClock.uptimeMillis();
        if (!on()) return;
        float lv = level();
        sBright = lv > 0f;
        if (sBright) brightness(lv);
        // The panel takes local HBM one step at a time (0 <-> 1 <-> 2): a 2 straight after 0 is ignored, and the first
        // capture then ran in the dark (A36 ColorOS 12-02: BAD_QUALITY, matched only on the third). Through 1 first.
        if ("0".equals(read(LHBM))) {
            write(LHBM, "1");
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        write(LHBM, "2");
        try {
            Thread.sleep(40);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        seh(2);
    }

    public static void up() {
        sUpAt = android.os.SystemClock.uptimeMillis();
        if (!on()) return;
        seh(1);
        // Back to armed (1), not off: One UI keeps local HBM at 1 while the fingerprint overlay is up, so the
        // next touch lights the spot at once (0.5.56, A36 Evolution X: from 0 the spot fired too late and
        // ~30% of enrolment captures were BAD_QUALITY). Only while the overlay is up (0.5.57): the lift often
        // comes after SensorOverlays.hide ("onPointerUp received during client: null"), and a 1 written then
        // left local HBM armed and Samsung's HBM icon on screen in every app (owner, A36 LineageOS, after a
        // fingerprint unlock: "why after call the HBM icon appears").
        write(LHBM, sArmed ? "1" : "0");
        if (sBright) brightness(Float.NaN);
        sBright = false;
    }

    /**
     * The fingerprint overlay is shown (SensorOverlays.show, patches/guest_seh_arm.py): arm the panel's local HBM
     * (1), as One UI does from the moment its fingerprint icon is up, so a touch's 2 lights the spot without the
     * cold start that left the sensor capturing in the dark.
     */
    public static void arm() {
        synchronized (RECHECK_LOCK) {
            sArmed = true;
            sRecheckRemaining = 0;
        }
        if (!on()) return;
        state(true);
        write(LHBM, "1");
    }

    /** The fingerprint overlay is hidden (SensorOverlays.hide): local HBM off. */
    public static void disarm() {
        sArmed = false;
        if (!on()) return;
        state(false);
        write(LHBM, "0");
        // 0.5.57: Samsung's panel driver refuses local HBM writes while the panel is off or powering on ("Panel is
        // not ready. Panel State(0)") and applies its last accepted value at the next power-on. A wake from doze
        // cancels the screen-off fingerprint listening 10 ms into the wake, so the 0 was refused and the armed 1
        // came back (A36 LineageOS: a white spot over Settings until the next unlock). Tried again every 0.5 s for
        // 10 s while the overlay stays down; oneos_switch.sh's local HBM keeper also clears it from the state file.
        // One class (no lambda: the patched jars take this file alone): this class is the Runnable.
        synchronized (RECHECK_LOCK) {
            sRecheckRemaining = 20;
            if (!sRecheckActive) {
                sRecheckActive = true;
                Thread t = new Thread(new OneOSSehTouch(), "OneOSLhbmOff");
                t.setDaemon(true);
                t.start();
            }
        }
    }

    @Override
    public void run() {
        recheck();
    }

    private static void recheck() {
        while (true) {
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                synchronized (RECHECK_LOCK) {
                    sRecheckActive = false;
                }
                return;
            }
            synchronized (RECHECK_LOCK) {
                if (sArmed || sRecheckRemaining <= 0) {
                    sRecheckActive = false;
                    return;
                }
                sRecheckRemaining--;
            }
            String v = read(LHBM);
            if (v != null && !"0".equals(v.trim())) {
                Log.i(TAG, "local HBM " + v.trim() + " with the overlay down: off again");
                write(LHBM, "0");
            }
        }
    }

    /**
     * The screen brightness for a touch on the spot: none by default, only the spot's own local HBM lights up, as in
     * One UI (owner 12-04: "in One UI the UI doesn't brighten up, only the HBM icon is lit"; A56 ColorOS 003a2832:
     * "the whole screen lights up"). persist.oneos.fp_bright 0.1 to 1 sets one again (full was 11-16's answer to
     * BAD_QUALITY captures, before local HBM was stepped 0 -> 1 -> 2).
     */
    private static float level() {
        try {
            String v = (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class)
                    .invoke(null, "persist.oneos.fp_bright", "");
            if (v != null && !v.isEmpty()) {
                float f = Float.parseFloat(v);
                if (f >= 0.1f && f <= 1f) return f;
            }
        } catch (Throwable t) {
            Log.w(TAG, "persist.oneos.fp_bright not read", t);
        }
        return 0f;
    }

    /** The default display at [value] (0..1), or back to its own brightness for NaN. */
    private static void brightness(float value) {
        try {
            Object thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
            Object ctx = thread.getClass().getMethod("getSystemContext").invoke(thread);
            Object dm = ctx.getClass().getMethod("getSystemService", String.class).invoke(ctx, "display");
            dm.getClass().getMethod("setTemporaryBrightness", int.class, float.class).invoke(dm, 0, value);
        } catch (Throwable t) {
            Log.w(TAG, "temporary brightness " + value + " failed", t);
        }
    }

    private static synchronized boolean on() {
        if (sOn < 0) sOn = new File("/data/system/oneos_fp_lhbm").exists() ? 1 : 0;
        return sOn == 1;
    }

    private static synchronized void seh(int state) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            if (sExt == null || !sExt.isBinderAlive()) {
                Method get = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
                IBinder hal = (IBinder) get.invoke(null, HAL);
                sExt = hal == null ? null : (IBinder) IBinder.class.getMethod("getExtension").invoke(hal);
            }
            if (sExt == null) {
                Log.w(TAG, "no Samsung fingerprint extension");
                return;
            }
            d.writeInterfaceToken(DESC);
            d.writeInt(0);
            d.writeInt(REQUEST_FINGER_DOWN_UP);
            d.writeInt(1);
            d.writeByteArray(new byte[] {(byte) state});
            sExt.transact(1, d, r, 0);
            r.readException();
        } catch (Throwable t) {
            sExt = null;
            Log.w(TAG, "finger " + (state == 2 ? "down" : "up") + " request failed", t);
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    private static String read(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            String v = r.readLine();
            return v == null ? null : v.trim();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The arm state for oneos_switch.sh's local HBM keeper: "1 <pid>" while the overlay is up, "0 <pid>" after, with
     * this system_server's pid so a record left by an earlier guest boot counts as not armed.
     */
    private static void state(boolean armed) {
        write("/data/system/oneos_lhbm_state", (armed ? "1 " : "0 ") + android.os.Process.myPid() + "\n");
    }

    private static void write(String path, String value) {
        try (FileOutputStream o = new FileOutputStream(path)) {
            o.write(value.getBytes());
        } catch (Throwable t) {
            Log.w(TAG, path + ": " + t);
        }
    }
}
