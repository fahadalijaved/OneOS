package oneos.sysui;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/**
 * Double tap to sleep, as One UI has it (owner, 0.4.59): a double tap on an empty spot of the lock
 * screen (NotificationShadeWindowView.dispatchTouchEvent, no clickable view under the finger, so a
 * notification's "tap again to open" stays), and on an empty spot of the home screen: Pixel
 * Launcher (oneos.launcher.OneOSDt2s) asks for it with a broadcast this checks by the sender's
 * identity, which the system gives (only that launcher). SystemUI holds DEVICE_POWER.
 */
public final class OneOSDt2s {
    public static final String ACTION = "oneos.intent.action.DOUBLE_TAP_SLEEP";
    private static final String LAUNCHER = "com.google.android.apps.nexuslauncher";
    private static final String TAG = "OneOSDt2s";
    private static boolean registered;
    private static long downTime, lastUpTime;
    private static float downX, downY, lastUpX, lastUpY;
    private static boolean moved, lastTapOk, onEmpty, dozing;
    private static String blocker;

    private OneOSDt2s() {}

    /** NotificationShadeWindowView.onAttachedToWindow: the launcher's requests from now on. */
    public static void register(View v) {
        if (registered) return;
        final Context c = v.getContext().getApplicationContext();
        try {
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    String from = getSentFromPackage();
                    if (!LAUNCHER.equals(from)) {
                        Log.w(TAG, "double tap to sleep asked by " + from + ": ignored");
                        return;
                    }
                    sleep(c, "home screen");
                }
            }, new IntentFilter(ACTION), Context.RECEIVER_EXPORTED);
            registered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "no receiver for the home screen's double tap", e);
        }
    }

    /** NotificationShadeWindowView.dispatchTouchEvent: the lock screen. */
    public static void shadeTouch(View root, MotionEvent e) {
        try {
            KeyguardManager km = root.getContext().getSystemService(KeyguardManager.class);
            if (km == null || !km.isKeyguardLocked()) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP && lastTapOk && e.getEventTime() - lastUpTime < 400) {
                    Log.d(TAG, "lock screen double tap: keyguard not locked, ignored");
                }
                lastTapOk = false;
                return;
            }
            int slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downTime = e.getEventTime();
                    downX = e.getRawX();
                    downY = e.getRawY();
                    moved = false;
                    blocker = null;
                    // AOD (test build 9): the guest is asleep and the touches still reach the
                    // shade; a double tap there wakes it, as on a Pixel, whatever is drawn.
                    PowerManager pm = root.getContext().getSystemService(PowerManager.class);
                    dozing = pm != null && !pm.isInteractive();
                    onEmpty = dozing || !clickableAt(root, (int) downX, (int) downY, (long) root.getWidth() * root.getHeight() / 2);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - downX) > slop || Math.abs(e.getRawY() - downY) > slop) moved = true;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    moved = true;
                    lastTapOk = false;
                    break;
                case MotionEvent.ACTION_UP:
                    long now = e.getEventTime();
                    boolean tap = !moved && onEmpty && now - downTime < 250;
                    if (tap && lastTapOk && downTime - lastUpTime < 400
                            && Math.abs(downX - lastUpX) < slop * 6 && Math.abs(downY - lastUpY) < slop * 6) {
                        lastTapOk = false;
                        if (dozing) {
                            wake(root.getContext(), "always-on display");
                        } else {
                            sleep(root.getContext(), "lock screen");
                        }
                        return;
                    }
                    if (!onEmpty && downTime - lastUpTime < 400) {
                        Log.d(TAG, "lock screen double tap on " + blocker + ": ignored (a control is there)");
                    }
                    lastTapOk = tap;
                    lastUpTime = now;
                    lastUpX = e.getRawX();
                    lastUpY = e.getRawY();
                    break;
                default:
                    break;
            }
        } catch (RuntimeException ex) {
            Log.w(TAG, "lock screen double tap", ex);
        }
    }

    /**
     * A clickable view under the point smaller than half the window (a notification, a shortcut, a
     * button), the root left out. Long-press-only views and the full-screen containers (the lock
     * screen's own view is clickable and long-clickable for its editor; test build 8: no lock screen
     * double tap at all) do not count.
     */
    private static boolean clickableAt(View v, int x, int y, long half) {
        if (!(v instanceof ViewGroup)) return false;
        ViewGroup g = (ViewGroup) v;
        Rect r = new Rect();
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View c = g.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE || c.getAlpha() == 0f) continue;
            if (!c.getGlobalVisibleRect(r) || !r.contains(x, y)) continue;
            if (c.isClickable() && (long) r.width() * r.height() < half) {
                blocker = c.getClass().getSimpleName();
                return true;
            }
            if (clickableAt(c, x, y, half)) return true;
        }
        return false;
    }

    /**
     * Now Playing's song line (AmbientIndicationContainer.onAttachedToWindow, Pixel 18): Google's
     * lock screen puts it right under the fingerprint icon, where a Pixel's high sensor leaves
     * room; under the A36's low circle it ran off the bottom of the screen (owner, 12-06). Once
     * laid out it is moved up when needed, to just above the lock screen text line, which OneOS
     * keeps above the sensor circle (keyguard_indication_margin_bottom, OneOSIndicationBottom). The lift is
     * added to the line's own translation (ambientY): Google's binder writes its burn-in offset there
     * (KeyguardAmbientIndicationAreaViewBinder), and a plain setTranslationY was undone by it (test14).
     */
    public static void fitAmbient(View v) {
        v.removeOnLayoutChangeListener(AMBIENT_FIT);
        v.addOnLayoutChangeListener(AMBIENT_FIT);
    }

    /** Per song line view (Google's lock screen has more than one): {Google's offset, OneOS's lift}. */
    private static final java.util.WeakHashMap<View, float[]> AMBIENT = new java.util.WeakHashMap<>();

    private static float[] ambient(View v) {
        float[] s = AMBIENT.get(v);
        if (s == null) AMBIENT.put(v, s = new float[2]);
        return s;
    }

    /**
     * AmbientIndicationContainer.setTranslationY (added by build-systemui-bar.py): Google's offset (its
     * AOD burn-in shift) is kept, and the lift fitAmbient worked out is added to it.
     */
    public static float ambientY(View v, float y) {
        float[] s = ambient(v);
        s[0] = y;
        return y + lift(v, s);
    }

    /**
     * AmbientIndicationContainer.onDozingChanged (build-systemui-bar.py): AOD and lock screen lift differ. (The lock
     * screen window drawn at 0.65 alpha on AOD, 12-06, made locking slow and AOD no dimmer to the owner: gone.)
     */
    public static void ambientDoze(View v, boolean dozing) {
        float[] s = AMBIENT.get(v);
        if (s != null) v.setTranslationY(s[0]);
    }

    /**
     * On AOD Google's clock and date sit lower than on the lock screen (A36: about 110 px), and the lock screen's
     * lift put the song under the date and weather (owner, 12-06): there it is lifted 20dp less, between the date
     * and the battery line (47dp less ran into the battery line).
     */
    private static float lift(View v, float[] s) {
        if (s[1] >= 0f) return s[1];
        PowerManager pm = v.getContext().getSystemService(PowerManager.class);
        boolean aod = pm != null && !pm.isInteractive();
        return aod ? Math.min(0f, s[1] + 20 * v.getResources().getDisplayMetrics().density) : s[1];
    }

    private static final View.OnLayoutChangeListener AMBIENT_FIT = new View.OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
            try {
                Resources res = v.getResources();
                int id = res.getIdentifier("keyguard_indication_margin_bottom", "dimen", v.getContext().getPackageName());
                int h = v.getRootView().getHeight();
                if (id == 0 || h <= 0 || v.getHeight() <= 0) return;
                int[] loc = new int[2];
                v.getLocationInWindow(loc);
                float top = loc[1] - v.getTranslationY();
                float target = h - res.getDimensionPixelSize(id) - 32 * res.getDisplayMetrics().density;
                float lift = top > h / 2f ? Math.min(0f, target - (top + v.getHeight())) : 0f;
                float[] s = ambient(v);
                if (Math.abs(s[1] - lift) > 0.5f) {
                    s[1] = lift;
                    v.setTranslationY(s[0]);
                    Log.d(TAG, "Now Playing line " + Integer.toHexString(System.identityHashCode(v)) + " moved up " + (int) -lift
                            + " px (window " + h + ", top " + (int) top + ", height " + v.getHeight() + ")");
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Now Playing line", e);
            }
        }
    };

    /** PowerManager.wakeUp(time, WAKE_REASON_TAP, details), hidden, by reflection (SystemUI may). */
    static void wake(Context c, String where) {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            int reason = 4; // WAKE_REASON_GESTURE where WAKE_REASON_TAP is missing
            try {
                reason = PowerManager.class.getField("WAKE_REASON_TAP").getInt(null);
            } catch (ReflectiveOperationException ignored) {
            }
            PowerManager.class.getMethod("wakeUp", long.class, int.class, String.class)
                    .invoke(pm, SystemClock.uptimeMillis(), reason, "oneos:double-tap");
            Log.i(TAG, "double tap on the " + where + ": wake");
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "double tap on the " + where + ": wakeUp failed", e);
        }
    }

    /**
     * PowerManager.goToSleep, hidden, by reflection. On Android 18 (it has
     * GO_TO_SLEEP_REASON_DOUBLE_TAP) the plain call's "application" reason waits for the
     * lock-after-timeout delay (owner, Pixel 18 on the A36: locked only after 5 s), so the
     * power key's reason is used: it locks at once when "Power button instantly locks" is on.
     * Not DOUBLE_TAP itself: its sleep animation starts from the lock screen's own last double
     * tap position, which the home screen's never sets (black lock screen afterwards, 12-06).
     * Older images keep the plain call.
     */
    static void sleep(Context c, String where) {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            int reason = -1;
            try {
                PowerManager.class.getField("GO_TO_SLEEP_REASON_DOUBLE_TAP");
                reason = PowerManager.class.getField("GO_TO_SLEEP_REASON_POWER_BUTTON").getInt(null);
            } catch (ReflectiveOperationException ignored) {
            }
            if (reason >= 0) {
                PowerManager.class.getMethod("goToSleep", long.class, int.class, int.class)
                        .invoke(pm, SystemClock.uptimeMillis(), reason, 0);
            } else {
                PowerManager.class.getMethod("goToSleep", long.class).invoke(pm, SystemClock.uptimeMillis());
            }
            Log.i(TAG, "double tap on the " + where + ": sleep");
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "double tap on the " + where + ": goToSleep failed", e);
        }
    }
}
