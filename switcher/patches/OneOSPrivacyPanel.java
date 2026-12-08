package com.android.server.wm;

import android.util.Log;

import java.io.FileOutputStream;

/**
 * HyperOS's Privacy Display on the Galaxy S26 Ultra's privacy panel (patches/hyperos_privacy_panel.py).
 *
 * HyperOS (DisplayPrivacyImpl, miui-services.jar) asks Xiaomi's displayfeature HAL to put the panel in its
 * privacy mode, and draws a pixel mask made for Xiaomi's panel. A Galaxy has neither: the panel never
 * changed. One UI's own SurfaceFlinger turns the whole panel's privacy on by writing "on level" to
 * /sys/class/lcd/panel/screen_mode ("1 0" default, "1 1" max, "0 0" off; measured on the S26 Ultra, One UI
 * 9.5), and Samsung's composer follows that node (mDNIe SET_PRIVACY_MODE, panel features).
 *
 * HyperOS's whole-screen privacy (accessibility_global_privacy_enabled, under the master switch
 * accessibility_display_privacy_enabled) becomes the panel's full privacy here: "1 0", or "1 1" with
 * HyperOS's enhanced effect (peep_protection_enhanced_effect, "deep" privacy). Everything else is "0 0".
 * Privacy for chosen apps and pages turns it on while such an app is on the screen full-size (appVisible). Notification
 * privacy covers only parts of the screen and is not turned into full-panel privacy here.
 *
 * Only on a phone that has the node. Writes only when the value changes. Never throws.
 */
public final class OneOSPrivacyPanel implements Runnable {
    private static final String TAG = "OneOSPrivacyPanel";
    private static final String NODE = "/sys/class/lcd/panel/screen_mode";
    private static final java.util.HashSet<Integer> APPS = new java.util.HashSet<>();
    private static String sLast;
    private static Boolean sHasNode;
    private static boolean sEnabled;
    private static boolean sGlobal;
    private static boolean sDeep;
    private static int sLayer = -1;

    /** The value run() publishes as Settings.Global oneos_privacy_layer. */
    private final int mLayer;

    private OneOSPrivacyPanel(int layer) {
        mLayer = layer;
    }

    /**
     * A chosen app or page is on the screen (not whole-screen mode): Settings.Global "oneos_privacy_layer",
     * which HyperOS's gaze alert starts from (OneOSShieldInfo, in framework.jar). Written off the caller's
     * thread: the callers hold window manager locks.
     */
    @Override
    public void run() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            android.content.Context ctx = (android.content.Context) at.getMethod("getSystemContext").invoke(thread);
            android.provider.Settings.Global.putInt(ctx.getContentResolver(), "oneos_privacy_layer", mLayer);
            Log.i(TAG, "oneos_privacy_layer " + mLayer);
        } catch (Throwable t) {
            Log.w(TAG, "oneos_privacy_layer " + mLayer + " not written: " + t);
        }
    }

    /**
     * The privacy type DisplayPrivacyImpl sends to Xiaomi's SurfaceFlinger (0 off, 1 whole screen, 2 and 4 windows).
     * Any type but 0 makes it draw Xiaomi's pixel mask, made for Xiaomi's panel: on Samsung's it only dims and
     * dithers the picture on top of the panel's real privacy mode (S26 Ultra, 2026-11-28: "buggy" until the type
     * was 0). 0 on a phone with Samsung's node; the type as it is anywhere else.
     */
    public static int shieldType(int type) {
        try {
            return new java.io.File(NODE).exists() ? 0 : type;
        } catch (Throwable t) {
            return type;
        }
    }

    /** The panel's full privacy for HyperOS's master switch, whole-screen privacy and enhanced effect. */
    public static void update(boolean enabled, boolean global, boolean deep) {
        synchronized (OneOSPrivacyPanel.class) {
            sEnabled = enabled;
            sGlobal = global;
            sDeep = deep;
            if (!enabled) {
                APPS.clear();
            }
            apply();
        }
    }

    /**
     * A chosen app or page (HyperOS: privacy for selected apps) became visible or hidden. While one is on the
     * screen and not in a split or floating window, the panel's full privacy is on, as One UI does for its own
     * chosen apps (its PrivacyDisplayController: full for a full-screen app, regions only in multi-window).
     * key: the activity (identity hash).
     */
    public static void appVisible(boolean privacy, boolean visible, int key, boolean multiWindow) {
        synchronized (OneOSPrivacyPanel.class) {
            boolean changed = privacy && visible && !multiWindow ? APPS.add(key) : APPS.remove(key);
            if (changed) {
                apply();
            }
        }
    }

    private static void apply() {
        int layer = sEnabled && !sGlobal && !APPS.isEmpty() ? 1 : 0;
        if (layer != sLayer) {
            sLayer = layer;
            new Thread(new OneOSPrivacyPanel(layer), "OneOSPrivacyLayer").start();
        }
        boolean on = sEnabled && (sGlobal || !APPS.isEmpty());
        String value = on ? (sDeep ? "1 1" : "1 0") : "0 0";
        if (value.equals(sLast)) {
            return;
        }
        if (sHasNode == null) {
            sHasNode = new java.io.File(NODE).exists();
            if (!sHasNode) {
                Log.i(TAG, "no " + NODE + ": HyperOS's privacy display left to HyperOS");
            }
        }
        if (!sHasNode) {
            sLast = value;
            return;
        }
        try (FileOutputStream out = new FileOutputStream(NODE)) {
            out.write((value + "\n").getBytes());
            sLast = value;
            Log.i(TAG, "screen_mode " + value + " (enabled " + sEnabled + ", global " + sGlobal + ", deep " + sDeep
                    + ", apps " + APPS.size() + ")");
        } catch (Throwable t) {
            Log.w(TAG, "screen_mode " + value + " not written: " + t);
        }
    }
}
