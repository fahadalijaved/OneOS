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
    /**
     * 0.5.73: Samsung panels with a self mask and no local HBM (Galaxy S23 FE on One UI 8, R3096: enrolment never
     * advanced, the HAL waited for a finger at every touch; every local_hbm write EINVAL). One UI lights the sensor
     * there with the panel's own light circle: FingerprintService.semBioSysUiRequest writes 1 / 0 to this node when
     * SEC_FLOATING_FEATURE_LCD_CONFIG_SELFMASK_VERSION >= 1 (FP_FEATURE_HW_LIGHT_SOURCE, S711B services.jar). ColorOS's
     * SystemUI never sends that request. guest_prepare.sh writes /data/system/oneos_fp_green on such a phone.
     */
    private static final String GREEN = "/sys/class/lcd/panel/fp_green_circle";
    private static int sGreenOn = -1;
    private static volatile boolean sGreenLit;
    private static final int REQUEST_FINGER_DOWN_UP = 43;
    /**
     * 0.5.70: Samsung's HIDL fingerprint HAL (Galaxy S23 FE on One UI 8, R2850: Egis optical, no AIDL IFingerprint, so
     * no extension: every touch logged "no Samsung fingerprint extension" and the HAL waited for the finger forever).
     * One UI's SemHidlToAidlSehFingerprintAdapter (S23 FE S711B services.jar) sends the same request there unchanged:
     * ISehBiometricsFingerprint (HIDL 3.0) sehRequest(cmd, inParam, vec<int8>) is HIDL transaction 11 (its generated Proxy).
     * 0.5.71: that HAL knows requests 0..40 only (S711B libbauthserver.so BAuthService::request, cmp 0x28), so 43 came
     * back "request() not defined status : 43" (R2962) and nothing scanned. Its finger comes from the touch IC (FOD,
     * armed by OneOSScreenWatch); what One UI adds while a sensor client runs is the screen state, request 36
     * (SemFpScreenStatusNotifier.notifyScreenStatus: Display.STATE_ON 2 / OFF 1 -> FPBAuthService::set_display_status).
     * A guest never sent it, so the finger down now sends 36 with 2 there.
     */
    private static final String HIDL_DESC = "vendor.samsung.hardware.biometrics.fingerprint@3.0::ISehBiometricsFingerprint";
    private static final int HIDL_SEH_REQUEST = 11;
    private static final int HIDL_REQUEST_SCREEN_STATUS = 36;
    private static final int HIDL_SCREEN_ON = 2;
    /**
     * 0.5.75: the finger itself (S23 FE R3293, F55 R3309: the HAL took 36 and started the capture, then waited for the
     * finger, "check_opcode ... opcode = 4, timeout = -1", and never scanned). One UI 8's S711B services.jar sends it as
     * request 22 with 2 at the down and 1 at the up: FingerprintProvider.onPointerDown/onPointerUp on a phone without
     * local HBM, SemFpLocalHbmOpticalController.handleTouchEventInLhbm on one whose panel is not the in-house kind; the
     * HIDL adapter (SemHidlToAidlSehFingerprintAdapter.sehRequest) passes it on unchanged. 43 is the in-house LHBM form,
     * which this HAL does not know.
     */
    private static final int HIDL_REQUEST_FINGER = 22;
    private static Object sHidl;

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

    /**
     * 0.5.79 test 16: the touch's brightness held between touches and given back HOLD_MS after the last lift (or at once
     * when the fingerprint overlay goes). S23 FE ColorOS (Zeydush R3877, test 15): enrolment failed on every capture
     * since test 5 made the level-back work; on 0.5.78 the level-back threw on ColorOS's scale, the panel stayed at full
     * from the first touch, and enrolment worked. From the user's level the panel does not reach full in the 40 ms
     * before the HAL is told of the finger. Only where a touch sets a brightness (no local HBM: S23 FE, A34, F55, or
     * persist.oneos.fp_bright); persist.oneos.fp_hold_ms=0: given back at each lift as before.
     */
    private static final long HOLD_MS = 2500;
    private static final int MODE_RELEASE = 3;
    private static final Object BRIGHT_LOCK = new Object();
    private static boolean sHeld;
    private static android.os.Handler sBrightHandler;

    /**
     * 0.5.73: the white circle under the finger. On a Samsung panel with neither local HBM nor a light circle the
     * guest has nothing to light the sensor: One UI draws a bright white circle there (Galaxy A34, R3120: "in One UI
     * pressing the icon shows a bright white circle, in ColorOS there's none"; ColorOS leaves that spot to OPPO's
     * display hardware and hides its own icon on the touch). Drawn here, in a secure system overlay at the sensor's
     * place, while the finger is down, at full brightness. persist.oneos.fp_circle=0: off.
     */
    private static final int MODE_RECHECK = 0;
    private static final int MODE_SHOW = 1;
    private static final int MODE_HIDE = 2;
    private static android.os.Handler sCircleHandler;
    private static android.view.View sCircle;
    private static int[] sSpot;
    private static volatile java.util.concurrent.CountDownLatch sShown;
    private final int mMode;

    private OneOSSehTouch() {
        this(MODE_RECHECK);
    }

    private OneOSSehTouch(int mode) {
        mMode = mode;
    }

    public static void down() {
        sDownAt = android.os.SystemClock.uptimeMillis();
        if (!on()) return;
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
        boolean lit = !green() && write(LHBM, "2");
        if (green()) {
            sGreenLit = write(GREEN, "1");
            lit = sGreenLit;
        }
        // No local HBM spot lit: the white circle (with the panel's light circle too, where there is one).
        if (!lit || sGreenLit) circle(true);
        // No spot to light (Galaxy A34, S23 FE: no local HBM, or none this process may write): the screen is the
        // sensor's only light, so full brightness unless persist.oneos.fp_bright says otherwise (0.5.70, A34 ColorOS
        // 47ff7743: with 12-04's "no brightness by default" every enrolment capture was INSUFFICIENT in the dark).
        float lv = level(lit ? 0f : 1f);
        synchronized (BRIGHT_LOCK) {
            if (sBrightHandler != null) sBrightHandler.removeCallbacksAndMessages(null);
            boolean held = sHeld;
            sHeld = false;
            sBright = lv > 0f;
            if (sBright && !held) brightness(lv);
            else if (!sBright && held) brightness(Float.NaN);
        }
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
        circle(false);
        if (sGreenLit) {
            write(GREEN, "0");
            sGreenLit = false;
            if (sBright) releaseLater();
            sBright = false;
            return;
        }
        // Back to armed (1), not off: One UI keeps local HBM at 1 while the fingerprint overlay is up, so the
        // next touch lights the spot at once (0.5.56, A36 Evolution X: from 0 the spot fired too late and
        // ~30% of enrolment captures were BAD_QUALITY). Only while the overlay is up (0.5.57): the lift often
        // comes after SensorOverlays.hide ("onPointerUp received during client: null"), and a 1 written then
        // left local HBM armed and Samsung's HBM icon on screen in every app (owner, A36 LineageOS, after a
        // fingerprint unlock: "why after call the HBM icon appears").
        write(LHBM, sArmed ? "1" : "0");
        if (sBright) releaseLater();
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
        if (!green()) write(LHBM, "1");
    }

    /** The fingerprint overlay is hidden (SensorOverlays.hide): local HBM off. */
    public static void disarm() {
        sArmed = false;
        if (!on()) return;
        releaseNow();
        state(false);
        circle(false);
        if (green()) {
            write(GREEN, "0");
            sGreenLit = false;
            return;
        }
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

    /** up(): the touch's brightness stays for HOLD_MS (the next touch takes it over), then goes back. */
    private static void releaseLater() {
        long ms = HOLD_MS;
        try {
            ms = Long.parseLong(prop("persist.oneos.fp_hold_ms", Long.toString(HOLD_MS)));
        } catch (NumberFormatException e) {
            ms = HOLD_MS;
        }
        synchronized (BRIGHT_LOCK) {
            if (ms <= 0) {
                brightness(Float.NaN);
                return;
            }
            if (sBrightHandler == null) {
                android.os.HandlerThread t = new android.os.HandlerThread("OneOSFpBright");
                t.start();
                sBrightHandler = new android.os.Handler(t.getLooper());
            }
            sBrightHandler.removeCallbacksAndMessages(null);
            sHeld = true;
            sBrightHandler.postDelayed(new OneOSSehTouch(MODE_RELEASE), ms);
        }
    }

    /** A held brightness back now (its delay is over, or the fingerprint overlay went). */
    private static void releaseNow() {
        synchronized (BRIGHT_LOCK) {
            if (sBrightHandler != null) sBrightHandler.removeCallbacksAndMessages(null);
            if (!sHeld) return;
            sHeld = false;
            brightness(Float.NaN);
        }
    }

    @Override
    public void run() {
        if (mMode == MODE_RELEASE) {
            releaseNow();
            return;
        }
        if (mMode == MODE_SHOW) {
            showCircle();
        } else if (mMode == MODE_HIDE) {
            hideCircle();
        } else {
            recheck();
        }
    }

    /** Show (and wait up to 120 ms for it) or hide the white circle, on its own looper thread. */
    private static void circle(boolean show) {
        if (show && level(1f) <= 0f) return;
        if (show && !"1".equals(prop("persist.oneos.fp_circle", "1"))) return;
        android.os.Handler h;
        synchronized (OneOSSehTouch.class) {
            if (sCircleHandler == null) {
                if (!show) return;
                android.os.HandlerThread t = new android.os.HandlerThread("OneOSFpCircle");
                t.start();
                sCircleHandler = new android.os.Handler(t.getLooper());
            }
            h = sCircleHandler;
        }
        if (!show) {
            h.post(new OneOSSehTouch(MODE_HIDE));
            return;
        }
        java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        sShown = l;
        h.post(new OneOSSehTouch(MODE_SHOW));
        try {
            l.await(120, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void showCircle() {
        try {
            if (sCircle != null) return;
            Object thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
            android.content.Context ctx = (android.content.Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
            android.view.WindowManager wm = ctx.getSystemService(android.view.WindowManager.class);
            android.view.Display d = ctx.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d.getRotation() != android.view.Surface.ROTATION_0) return;
            if (sSpot == null) sSpot = spot(ctx);
            if (sSpot == null) return;
            // The sensor's place is given at the display's largest mode; the screen may run a smaller one.
            int max = 0;
            for (android.view.Display.Mode m : d.getSupportedModes()) max = Math.max(max, m.getPhysicalWidth());
            float k = max > 0 ? (float) d.getMode().getPhysicalWidth() / max : 1f;
            int r = Math.round(sSpot[2] * k * 1.1f);
            int size = 2 * r;
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            g.setColor(0xffffffff);
            android.view.View v = new android.view.View(ctx);
            v.setBackground(g);
            android.view.WindowManager.LayoutParams p = new android.view.WindowManager.LayoutParams(size, size,
                    2015 /* TYPE_SECURE_SYSTEM_OVERLAY */,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    android.graphics.PixelFormat.TRANSLUCENT);
            p.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            p.x = Math.round(sSpot[0] * k) - r;
            p.y = Math.round(sSpot[1] * k) - r;
            p.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            p.setFitInsetsTypes(0);
            p.setTitle("OneOSFingerprintCircle");
            wm.addView(v, p);
            sCircle = v;
            Log.i(TAG, "white circle at " + p.x + "," + p.y + " size " + size);
        } catch (Throwable t) {
            Log.w(TAG, "white circle not shown", t);
        } finally {
            java.util.concurrent.CountDownLatch l = sShown;
            if (l != null) l.countDown();
        }
    }

    private static void hideCircle() {
        android.view.View v = sCircle;
        if (v == null) return;
        sCircle = null;
        try {
            v.getContext().getSystemService(android.view.WindowManager.class).removeViewImmediate(v);
        } catch (Throwable t) {
            Log.w(TAG, "white circle not removed", t);
        }
    }

    /**
     * The sensor's centre x, y and radius: the place guest_prepare.sh measured from Samsung's sysfs
     * (/data/system/oneos_udfps, native pixels), else the guest's fingerprint sensor properties. 0.5.75 (S23 FE ColorOS
     * R3285): the first sensor ColorOS listed still had the Find X9 Ultra's place (540,1636 r130 for 540,2082 r118), so
     * the circle lit the middle of the screen while ColorOS's own icon sat over the sensor.
     */
    private static int[] spot(android.content.Context ctx) {
        try {
            java.io.File f = new java.io.File("/data/system/oneos_udfps");
            if (f.isFile() && f.length() <= 64) {
                String line;
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) { line = r.readLine(); }
                String[] p = line == null ? new String[0] : line.trim().split(" +");
                if (p.length == 3) {
                    int x = Integer.parseInt(p[0]), y = Integer.parseInt(p[1]), r = Integer.parseInt(p[2]);
                    if (x > 0 && y > 0 && r > 0 && x <= 10000 && y <= 10000 && r <= 1000) {
                        Log.i(TAG, "sensor at " + x + "," + y + " radius " + r + " (oneos_udfps)");
                        return new int[] {x, y, r};
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "oneos_udfps not read", t);
        }
        try {
            Object fm = ctx.getSystemService("fingerprint");
            java.util.List<?> props = (java.util.List<?>) fm.getClass().getMethod("getSensorPropertiesInternal").invoke(fm);
            for (Object p : props) {
                Object loc = p;
                try {
                    loc = p.getClass().getMethod("getLocation").invoke(p);
                } catch (NoSuchMethodException e) {
                    // Android 12: the place is on the properties themselves.
                }
                int x = loc.getClass().getField("sensorLocationX").getInt(loc);
                int y = loc.getClass().getField("sensorLocationY").getInt(loc);
                int r = loc.getClass().getField("sensorRadius").getInt(loc);
                if (r > 0 && (x > 0 || y > 0)) {
                    Log.i(TAG, "sensor at " + x + "," + y + " radius " + r);
                    return new int[] {x, y, r};
                }
            }
            Log.w(TAG, "no in-display sensor location among " + props.size() + " sensors");
        } catch (Throwable t) {
            Log.w(TAG, "sensor location not read", t);
        }
        return null;
    }

    private static String prop(String key, String dflt) {
        try {
            String v = (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class)
                    .invoke(null, key, dflt);
            return v == null || v.isEmpty() ? dflt : v;
        } catch (Throwable t) {
            return dflt;
        }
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
     * The screen brightness for a touch on the spot: none by default on a panel with local HBM, only the spot's own local HBM lights up, as in
     * One UI (owner 12-04: "in One UI the UI doesn't brighten up, only the HBM icon is lit"; A56 ColorOS 003a2832:
     * "the whole screen lights up"). persist.oneos.fp_bright 0.1 to 1 sets one again (full was 11-16's answer to
     * BAD_QUALITY captures, before local HBM was stepped 0 -> 1 -> 2).
     */
    private static float level(float dflt) {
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
        return dflt;
    }

    /**
     * 0.5.71: the flag the brightness bridge (guest_start.sh, /data/oneos_bl_bridge.sh) drives the panel by where the
     * composer refuses brightness (Galaxy A34: "setBrightness() failed"). The bridge copies the brightness setting,
     * which a temporary brightness never reaches, so the screen stayed dark under the finger and every optical
     * capture was too poor (R2934). Present while the finger holds the screen bright, gone after.
     */
    private static final File FP_BRIGHT = new File("/data/system/oneos_fp_bright");

    /** The default display at [value] (0..1), or back to its own brightness for NaN. */
    private static void brightness(float value) {
        try {
            if (Float.isNaN(value)) {
                FP_BRIGHT.delete();
            } else {
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(FP_BRIGHT)) {
                    o.write(Float.toString(value).getBytes());
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "fingerprint brightness flag " + value + " not written", t);
        }
        try {
            Object thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
            Object ctx = thread.getClass().getMethod("getSystemContext").invoke(thread);
            Object dm = ctx.getClass().getMethod("getSystemService", String.class).invoke(ctx, "display");
            dm.getClass().getMethod("setTemporaryBrightness", int.class, float.class).invoke(dm, 0, value);
            composer(dm, value);
        } catch (Throwable t) {
            Log.w(TAG, "temporary brightness " + value + " failed", t);
        }
    }

    /** composer() raised the panel through the composer; up() puts the system's own level back the same way. */
    private static volatile boolean sComposer;

    /**
     * 0.5.77: the panel's brightness straight through the composer, the path the guest's own slider takes. ColorOS
     * keeps its own brightness and does not act on setTemporaryBrightness, and a Snapdragon panel driven by the
     * composer (Galaxy F55, panel0-backlight, no /sys/class/lcd/panel: neither local HBM nor a mask brightness) does
     * not act on the sysfs write of the fingerprint boost either (Harsh 12-14, R3347: 2457 -> 4095 written on every
     * touch, the screen stayed as it was; read only with the slider at its top). Phones with one built-in display only
     * (every in-display sensor is on a bar phone); a composer that refuses brightness (A34, MediaTek) changes nothing.
     */
    private static void composer(Object dm, float value) {
        if (Float.isNaN(value) && !sComposer) return;
        // 0.5.79 test 5: not where the guest's brightness does not go through the composer (persist.oneos.bl_hwc_auto=1,
        // MediaTek Galaxies). The A34 (Axryed R3688) and A16 4G took 1.0 at the touch, the level back failed (below), and
        // the panel stayed on the composer's value, at its lowest, whatever the slider said, from the first unlock on.
        if (!Float.isNaN(value) && "1".equals(prop("persist.oneos.bl_hwc_auto", ""))) return;
        try {
            Class<?> dc = Class.forName("com.android.server.display.DisplayControl");
            long[] ids = (long[]) dc.getMethod("getPhysicalDisplayIds").invoke(null);
            if (ids == null || ids.length != 1) return;
            IBinder token = (IBinder) dc.getMethod("getPhysicalDisplayToken", long.class).invoke(null, ids[0]);
            if (token == null) return;
            float v = value;
            if (Float.isNaN(v)) {
                // Back to the level the system has now (it may have changed while the finger was down).
                v = (Float) dm.getClass().getMethod("getBrightness", int.class).invoke(dm, 0);
                // ColorOS answers on its own scale (A34 R3688: 7971.0, "displayBrightness must be a number between 0.0f
                // and 1.0f"): the setDisplayBrightness then threw and the touch's value stayed. The display's own 0..1
                // level instead; failing that, ColorOS's 8191 steps (its "Brightness [8191.0]" at the slider's top).
                if (v > 1f) {
                    float b = Float.NaN;
                    try {
                        Object d = dm.getClass().getMethod("getDisplay", int.class).invoke(dm, 0);
                        Object bi = d.getClass().getMethod("getBrightnessInfo").invoke(d);
                        b = bi.getClass().getField("brightness").getFloat(bi);
                    } catch (Throwable ignored) {
                    }
                    v = (!Float.isNaN(b) && b >= 0f && b <= 1f) ? b : Math.min(1f, v / 8191f);
                }
                if (Float.isNaN(v) || v < 0f) return;
            }
            Object ok = Class.forName("android.view.SurfaceControl").getMethod("setDisplayBrightness", IBinder.class, float.class)
                    .invoke(null, token, v);
            sComposer = !Float.isNaN(value) && Boolean.TRUE.equals(ok);
            if (!Float.isNaN(value)) Log.i(TAG, "composer brightness " + v + (Boolean.TRUE.equals(ok) ? "" : " refused"));
        } catch (Throwable t) {
            sComposer = false;
            Log.w(TAG, "composer brightness " + value + " failed", t);
        }
    }

    private static synchronized boolean green() {
        if (sGreenOn < 0) sGreenOn = new File("/data/system/oneos_fp_green").exists() ? 1 : 0;
        return sGreenOn == 1;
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
                if (!hidl(state)) Log.w(TAG, "no Samsung fingerprint extension");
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

    /** The finger down (2) / up (1) through Samsung's HIDL HAL: "screen on" and the finger at the down, the finger at the up; false when there is none. */
    private static boolean hidl(int state) {
        if (state == 2 && !hidlRequest(HIDL_REQUEST_SCREEN_STATUS, HIDL_SCREEN_ON)) return false;
        return hidlRequest(HIDL_REQUEST_FINGER, state);
    }

    private static boolean hidlRequest(int cmd, int param) {
        Object req = null;
        Object reply = null;
        try {
            Class<?> parcel = Class.forName("android.os.HwParcel");
            if (sHidl == null) {
                sHidl = Class.forName("android.os.HwBinder").getMethod("getService", String.class, String.class)
                        .invoke(null, HIDL_DESC, "default");
                if (sHidl == null) return false;
                Log.i(TAG, "Samsung fingerprint HAL over HIDL");
            }
            req = parcel.getConstructor().newInstance();
            parcel.getMethod("writeInterfaceToken", String.class).invoke(req, HIDL_DESC);
            Method i32 = parcel.getMethod("writeInt32", int.class);
            i32.invoke(req, cmd);
            i32.invoke(req, param);
            parcel.getMethod("writeInt8Vector", java.util.ArrayList.class).invoke(req, new java.util.ArrayList<Byte>());
            reply = parcel.getConstructor().newInstance();
            Class.forName("android.os.IHwBinder").getMethod("transact", int.class, parcel, parcel, int.class)
                    .invoke(sHidl, HIDL_SEH_REQUEST, req, reply, 0);
            parcel.getMethod("verifySuccess").invoke(reply);
            parcel.getMethod("releaseTemporaryStorage").invoke(req);
            return true;
        } catch (Throwable t) {
            boolean had = sHidl != null;
            sHidl = null;
            if (had) Log.w(TAG, "request " + cmd + " over HIDL failed", t);
            return had;
        } finally {
            try {
                if (reply != null) reply.getClass().getMethod("release").invoke(reply);
            } catch (Throwable ignored) {
            }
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

    private static boolean write(String path, String value) {
        try (FileOutputStream o = new FileOutputStream(path)) {
            o.write(value.getBytes());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, path + ": " + t);
            return false;
        }
    }
}
