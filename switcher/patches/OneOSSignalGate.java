package com.android.internal.telephony;

import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.SignalStrength;
import android.util.Log;
import java.util.WeakHashMap;

/**
 * Fewer signal strength updates in the guest (guest_signal_gate.py).
 *
 * Samsung's RIL pushes the signal strength of each SIM about every 1.3 s, screen on or off, with no change
 * filter (A34 HyperOS c11d22df: 94 updates a minute for 45 minutes, each one running about ten handlers: MIUI's
 * signal code, satellite config lookups, power insight, IMS). One UI turns that down through Samsung's own radio
 * service, which a guest does not have. Here SignalStrengthController.onSignalStrengthResult skips an update
 * whose signal level is the same as the last one it took, until 10 s (screen on) or 60 s (screen off) have
 * passed; a new level or the first value always goes through, and an error from the RIL never comes here.
 */
public final class OneOSSignalGate {
    private static final String TAG = "OneOSSignalGate";
    private static final long ON_MS = 10_000L;
    private static final long OFF_MS = 60_000L;
    private static final long STATS_MS = 600_000L;
    private static final WeakHashMap<Object, long[]> STATE = new WeakHashMap<>();
    private static PowerManager sPower;
    private static boolean sPowerTried;
    private static long sPassed;
    private static long sDropped;
    private static long sStats;

    private OneOSSignalGate() {
    }

    /** Called for a successful result only (an error never reaches here). */
    public static synchronized boolean drop(Object controller, SignalStrength strength) {
        try {
            if (strength == null) {
                return false;
            }
            long key = strength.getLevel() + 16L * strength.getCellSignalStrengths().size();
            long now = SystemClock.elapsedRealtime();
            long[] last = STATE.get(controller);
            boolean drop = last != null && last[0] == key && now - last[1] < (interactive() ? ON_MS : OFF_MS);
            if (drop) {
                sDropped++;
            } else {
                STATE.put(controller, new long[] {key, now});
                sPassed++;
            }
            if (now - sStats >= STATS_MS) {
                sStats = now;
                Log.i(TAG, "signal strength updates: passed " + sPassed + ", skipped " + sDropped);
            }
            return drop;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean interactive() {
        if (!sPowerTried) {
            sPowerTried = true;
            try {
                Object app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
                if (app instanceof android.content.Context) {
                    sPower = ((android.content.Context) app).getSystemService(PowerManager.class);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                sPower = null;
            }
        }
        return sPower == null || sPower.isInteractive();
    }
}
