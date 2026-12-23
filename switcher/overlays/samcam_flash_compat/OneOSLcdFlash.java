package oneos.semcompat;

import android.app.Activity;
import android.app.Application;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Compat shim implementing Samsung's selfie LCD flash and brightness APIs on
 * non-OneUI hosts via DisplayManagerService.setTemporaryBrightness + window fallback.
 */
public final class OneOSLcdFlash {
    private static volatile float sLastBrightness = -1.0f;
    private static float sSavedWindowBrightness = -2.0f;

    private OneOSLcdFlash() { }

    public static void setLcdFlashModeEnabled(PowerManager pm, boolean enabled, IBinder token) {
        try {
            if (enabled) {
                sLastBrightness = 1.0f;
                applyTemporaryBrightness(Display.DEFAULT_DISPLAY, 1.0f);
                applyWindowBrightness(1.0f);
            } else {
                sLastBrightness = -1.0f;
                applyTemporaryBrightness(Display.DEFAULT_DISPLAY, Float.NaN);
                applyWindowBrightness(Float.NaN);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void setAutoBrightnessLimit(PowerManager pm, float lower, float upper) {
        try {
            if (Float.isNaN(lower) || lower <= 0.0f) {
                sLastBrightness = -1.0f;
                applyTemporaryBrightness(Display.DEFAULT_DISPLAY, Float.NaN);
                applyWindowBrightness(Float.NaN);
                return;
            }
            float b = normalizeBrightness(lower);
            sLastBrightness = b;
            applyTemporaryBrightness(Display.DEFAULT_DISPLAY, b);
            applyWindowBrightness(b);
        } catch (Throwable ignored) {
        }
    }

    public static void setBrightness(DisplayManager dm, int displayId, float value) {
        try {
            int did = displayId >= 0 ? displayId : Display.DEFAULT_DISPLAY;
            if (Float.isNaN(value) || value < 0.0f) {
                sLastBrightness = -1.0f;
                applyTemporaryBrightness(did, Float.NaN);
                applyWindowBrightness(Float.NaN);
                return;
            }
            float b = normalizeBrightness(value);
            sLastBrightness = b;
            applyTemporaryBrightness(did, b);
            applyWindowBrightness(b);
        } catch (Throwable ignored) {
        }
    }

    public static float getBrightness(DisplayManager dm, int displayId) {
        float cached = sLastBrightness;
        if (cached >= 0.0f) {
            return cached;
        }
        try {
            Application app = currentApplication();
            if (app != null) {
                int raw = Settings.System.getInt(
                        app.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                if (raw < 0) raw = 0;
                if (raw > 255) raw = 255;
                return raw / 255.0f;
            }
        } catch (Throwable ignored) {
        }
        return 0.5f;
    }

    private static float normalizeBrightness(float value) {
        float b = value > 1.0f ? (value / 255.0f) : value;
        if (b < 0.01f) b = 0.01f;
        if (b > 1.0f) b = 1.0f;
        return b;
    }

    private static void applyTemporaryBrightness(int displayId, float brightness) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "display");
            if (binder == null) {
                return;
            }
            Class<?> stub = Class.forName("android.hardware.display.IDisplayManager$Stub");
            Object idm = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            if (idm == null) {
                return;
            }
            try {
                Method m2 = idm.getClass().getMethod("setTemporaryBrightness", int.class, float.class);
                m2.invoke(idm, displayId, brightness);
                return;
            } catch (NoSuchMethodException ignored) {
            }
            Method m1 = idm.getClass().getMethod("setTemporaryBrightness", float.class);
            m1.invoke(idm, brightness);
        } catch (Throwable ignored) {
        }
    }

    private static void applyWindowBrightness(final float brightness) {
        try {
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    updateForegroundActivityBrightness(brightness);
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
            } else {
                new Handler(Looper.getMainLooper()).post(task);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateForegroundActivityBrightness(float brightness) {
        try {
            Activity act = findTopResumedActivity();
            if (act == null) {
                return;
            }
            Window win = act.getWindow();
            if (win == null) {
                return;
            }
            WindowManager.LayoutParams lp = win.getAttributes();
            if (Float.isNaN(brightness)) {
                float restore = sSavedWindowBrightness >= -1.5f
                        ? sSavedWindowBrightness
                        : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                sSavedWindowBrightness = -2.0f;
                lp.screenBrightness = restore;
            } else {
                if (sSavedWindowBrightness < -1.5f) {
                    sSavedWindowBrightness = lp.screenBrightness;
                }
                lp.screenBrightness = brightness;
            }
            win.setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    private static Application currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            return (Application) at.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Activity findTopResumedActivity() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getMethod("currentActivityThread").invoke(null);
            if (at == null) {
                return null;
            }
            Field fMap = atCls.getDeclaredField("mActivities");
            fMap.setAccessible(true);
            Map<?, ?> activities = (Map<?, ?>) fMap.get(at);
            if (activities == null) {
                return null;
            }
            Activity fallback = null;
            for (Object rec : activities.values()) {
                if (rec == null) {
                    continue;
                }
                Class<?> rc = rec.getClass();
                Field fAct = rc.getDeclaredField("activity");
                fAct.setAccessible(true);
                Activity act = (Activity) fAct.get(rec);
                if (act == null || act.isDestroyed() || act.isFinishing()) {
                    continue;
                }
                fallback = act;
                try {
                    Field fPaused = rc.getDeclaredField("paused");
                    fPaused.setAccessible(true);
                    if (!fPaused.getBoolean(rec)) {
                        return act;
                    }
                } catch (Throwable ignored) {
                }
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }
}
