package android.view;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import java.util.WeakHashMap;

/**
 * "A privacy layer is on the screen" for HyperOS's gaze alert, on Samsung's privacy panel
 * (patches/hyperos_shield_info_bridge.py).
 *
 * HyperOS's Security app starts its gaze detection from SurfaceControlPrivacyShieldInfoListener: Xiaomi's
 * SurfaceFlinger tells it when a privacy mask is on the screen. On Samsung's panel OneOS keeps that mask off
 * (privacy type 0, OneOSPrivacyPanel.shieldType), so SurfaceFlinger never reports one and the detection never
 * began. The guest's system_server knows the same thing from the window side (a chosen app or page visible,
 * DisplayPrivacyImpl.onActivityVisibleChange) and publishes it as Settings.Global "oneos_privacy_layer"
 * (OneOSPrivacyPanel). A listener that starts listening in the Security app's processes gets that value as
 * onPrivacyShieldInfoChanged(value != 0, value), now and at every change; SurfaceFlinger's own reports still
 * arrive as before (there are none with the mask off).
 *
 * Only in processes named com.miui.securitycenter*: system_server's own listener (DisplayPrivacyImpl) raises
 * the brightness for Xiaomi's mask when told a mask is shown, which must not happen here. Never throws.
 */
public final class OneOSShieldInfo {
    private static final String TAG = "OneOSShieldInfo";
    private static final String KEY = "oneos_privacy_layer";
    private static final WeakHashMap<Object, ContentObserver> OBSERVERS = new WeakHashMap<>();

    private OneOSShieldInfo() {
    }

    public static void start(final SurfaceControlPrivacyShieldInfoListener listener) {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            String process = (String) at.getMethod("currentProcessName").invoke(null);
            if (process == null || !process.startsWith("com.miui.securitycenter")) {
                return;
            }
            final Context app = (Context) at.getMethod("currentApplication").invoke(null);
            if (app == null) {
                return;
            }
            final ContentResolver cr = app.getContentResolver();
            final Handler handler = new Handler(Looper.getMainLooper());
            ContentObserver observer = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange) {
                    deliver(cr, listener);
                }
            };
            synchronized (OBSERVERS) {
                if (OBSERVERS.containsKey(listener)) {
                    return;
                }
                OBSERVERS.put(listener, observer);
            }
            cr.registerContentObserver(Settings.Global.getUriFor(KEY), false, observer);
            handler.post(new Runnable() {
                @Override
                public void run() {
                    deliver(cr, listener);
                }
            });
            Log.i(TAG, "listener in " + process + " follows " + KEY);
        } catch (Throwable t) {
            Log.w(TAG, "start: " + t);
        }
    }

    public static void stop(SurfaceControlPrivacyShieldInfoListener listener) {
        try {
            ContentObserver observer;
            synchronized (OBSERVERS) {
                observer = OBSERVERS.remove(listener);
            }
            if (observer == null) {
                return;
            }
            Context app = (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (app != null) {
                app.getContentResolver().unregisterContentObserver(observer);
            }
        } catch (Throwable t) {
            Log.w(TAG, "stop: " + t);
        }
    }

    private static void deliver(ContentResolver cr, SurfaceControlPrivacyShieldInfoListener listener) {
        try {
            int v = Settings.Global.getInt(cr, KEY, 0);
            Log.i(TAG, KEY + " " + v);
            listener.onPrivacyShieldInfoChanged(v != 0, v);
        } catch (Throwable t) {
            Log.w(TAG, "deliver: " + t);
        }
    }
}
