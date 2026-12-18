package com.android.server.vibrator;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * vivo OriginOS haptics on a Galaxy's vibrator, the way O-Haptics (OneOSLinearHaptics) plays ColorOS's.
 *
 * vivo sends its own effect ids (ExtPrebakedSegment: 108 page swipe, 112 index-bar scroll, 113 switch and
 * seek-bar ticks, 119 slider level, 129 drag, 130 menu, 133/134 taps, 138/139 navigation gestures,
 * 141-150 keyboard, 255 mechanical keyboard, 9152 shake, ...) with a stepless strength 10-255, and RichTap
 * HE patterns (RichTapVibrationEffect$PatternHe) for its long and textured effects. A Galaxy's HAL knows
 * none of the ids and has no RichTap extension, so vivo_haptics_map.py squeezed every id into one
 * CLICK/TICK/HEAVY_CLICK at three strengths, and every HE pattern was silent.
 *
 * This class plays them on Samsung's ISehVibrator extension (performPrebakedHapticPattern, tx 14) with the
 * same RAM/RTP waveforms O-Haptics uses (SEP 41 tick, 1 click, 14 heavy, 2 soft, 3 punch, 5 double), the
 * amplitude stepless from vivo's strength, several pulses per effect where vivo's effect has them, and
 * scroll/swipe ids (and any touch id repeated faster than 150 ms) as a crisp, strong tick texture.
 * patches/vivo_ohaptics_wire.py calls it from services.jar's VintfHalVibrator$DefaultHalVibrator:
 *   on(JJ ExtPrebakedSegment) -> playEffect(id, touch-style offset, strength): a duration in ms when it played
 *                                (DefaultHalVibrator then posts its own completion callback), else -1 and
 *                                vivo_haptics_map.py's CLICK/TICK/HEAVY_CLICK mapping plays as before;
 *   on(JJ PatternHe Z)       -> playHe(amplitude, freq, pattern) when vivo's RichTap call returned nothing;
 *   off()                    -> cancel(): pending pulses dropped;
 *   on(JJJ) / on(primitives) -> prepareOneShot() / needsGainReset(): Samsung's FF input back in constant
 *                                mode and gain 1.0 after a prebaked pattern (as OneOSLinearHaptics does).
 * persist.oneos.vivo_haptics_rich=0 turns it off (the mapping alone again); persist.oneos.vivo_haptics_log=1
 * logs every id it gets (tag OneOSVivoHaptics) to learn the ids of a screen. scripts/build-vivo-ohaptics-smali.sh
 * compiles it to switcher/patches/vivohaptics/.
 */
public final class OneOSVivoLinearHaptics {
    private static final String TAG = "OneOSVivoHaptics";

    // Samsung vendor.samsung.hardware.vibrator.ISehVibrator, the extension of IVibrator/default.
    private static final String SEH_VIBRATOR_SERVICE = "android.hardware.vibrator.IVibrator/default";
    private static final String SEH_DESCRIPTOR = "vendor.samsung.hardware.vibrator.ISehVibrator";
    private static final int SEH_TX_PERFORM_PREBAKED = 14;
    private static final int SEH_MAX_AMPLITUDE = 10000;

    // SEP indices as OneOSLinearHaptics plays them (verified there on AW8624x; the same names on the A36's HAL).
    private static final int SEP_CLICK = 1;   // RAM click, ~17 ms
    private static final int SEP_SOFT = 2;    // RTP soft click, ~27 ms
    private static final int SEP_PUNCH = 3;   // RTP punch, ~100 ms
    private static final int SEP_DOUBLE = 5;  // RTP double click, ~110 ms
    private static final int SEP_HEAVY = 14;  // RAM heavy click, ~29 ms
    private static final int SEP_TICK = 41;   // RAM tick, ~5 ms

    // Pulse kinds.
    static final int TICK = 0;
    static final int CLICK = 1;
    static final int HEAVY = 2;
    static final int SOFT = 3;
    static final int PUNCH = 4;
    static final int DOUBLE = 5;

    private static final int[] KIND_SEP = { SEP_TICK, SEP_CLICK, SEP_HEAVY, SEP_SOFT, SEP_PUNCH, SEP_DOUBLE };
    private static final int[] KIND_MS = { 10, 20, 32, 32, 100, 110 };
    // Lowest amplitude per kind: a 5 ms tick under ~3500 is not felt on a Galaxy's motor.
    private static final int[] KIND_MIN_AMP = { 3500, 2400, 2200, 2400, 2000, 2000 };

    private static final long REPEAT_TEXTURE_MS = 150L;
    private static final long HE_MAX_MS = 10000L;
    private static final int HE_MAX_PULSES = 400;

    private static final AtomicLong sGeneration = new AtomicLong();
    private static final Object SEH_LOCK = new Object();
    private static volatile IBinder sSeh;
    private static int sSehMisses;
    private static long sSehLastProbe;
    private static volatile boolean sNonConstant;
    private static volatile boolean sGainDirty;
    private static volatile Handler sHandler;
    private static Method sGetInt;
    private static Method sGetService;
    private static Method sGetExtension;
    private static int sLastBase = -1;
    private static long sLastMs;
    private static int sHePid = -1;
    private static int sHeSeq = -1;
    private static long sHeStart;
    private static long sHeGen = -1L;

    private OneOSVivoLinearHaptics() {}

    // ---------------------------------------------------------------------------------------------
    // Entry points (patches/vivo_ohaptics_wire.py)

    /** vivo's ExtPrebakedSegment: returns the pattern's length in ms, or -1 to leave it to the HAL mapping. */
    public static int playEffect(int effectId, int offset, int strength) {
        try {
            if (!enabled()) {
                return -1;
            }
            int full = effectId + offset;
            if (full >= 0 && full <= 21) {
                return -1; // Android's own effects: the Galaxy's HAL plays those itself.
            }
            boolean soft = full >= 10000;
            int base = soft ? full % 10000 : full;
            float level = level(strength);
            long now = SystemClock.uptimeMillis();
            boolean repeat;
            synchronized (SEH_LOCK) {
                repeat = base == sLastBase && now - sLastMs < REPEAT_TEXTURE_MS;
                sLastBase = base;
                sLastMs = now;
            }
            int[] p = pattern(base, repeat, soft);
            if (prop("persist.oneos.vivo_haptics_log", 0) == 1) {
                Log.d(TAG, "effect " + effectId + "+" + offset + " strength " + strength + " -> base " + base
                        + (repeat ? " (repeat)" : "") + " level " + level + " pulses " + (p.length / 3));
            }
            return play(p, level);
        } catch (Throwable t) {
            Log.w(TAG, "playEffect " + effectId, t);
            return -1;
        }
    }

    /** vivo's RichTap HE pattern, when vivo's own RichTap call played nothing: length in ms, or -1. */
    public static int playHe(int amplitude, int freq, int[] pattern) {
        try {
            if (!enabled() || pattern == null || pattern.length < 2) {
                return -1;
            }
            return playHePattern(amplitude, pattern);
        } catch (Throwable t) {
            Log.w(TAG, "playHe", t);
            return -1;
        }
    }

    /** DefaultHalVibrator.off(): drop the pulses still to come. */
    public static void cancel() {
        sGeneration.incrementAndGet();
    }

    /** Before an on(ms) one-shot: Samsung's FF input back to constant mode after a prebaked pattern. */
    public static void prepareOneShot() {
        try {
            if (sNonConstant && sehPerform(0, SEH_MAX_AMPLITUDE)) {
                sNonConstant = false;
            }
        } catch (Throwable ignored) {
        }
    }

    /** Before composed primitives: true once after a prebaked pattern (the wire then sets amplitude 1.0). */
    public static boolean needsGainReset() {
        boolean dirty = sGainDirty;
        sGainDirty = false;
        return dirty;
    }

    // ---------------------------------------------------------------------------------------------
    // vivo's effect ids -> pulses {delay ms, kind, weight %}

    static int[] pattern(int id, boolean repeat, boolean soft) {
        int[] p;
        switch (id) {
            case 108: // OriginUI page indicator: a page swiped (launcher, settings pages)
                p = new int[] { 0, TICK, 70, 14, HEAVY, 100 };
                break;
            case 112: // index bar scrolled to the next letter
                p = new int[] { 0, TICK, 100 };
                break;
            case 113: // switch toggled, seek-bar / gear seek-bar detent
                p = repeat ? new int[] { 0, TICK, 100 } : new int[] { 0, HEAVY, 92 };
                break;
            case 119: // slider level / search indicator
                p = repeat ? new int[] { 0, TICK, 100 } : new int[] { 0, CLICK, 100 };
                break;
            case 96:  // popup menu
                p = new int[] { 0, SOFT, 100 };
                break;
            case 129: // drag mode: icon picked up
                p = new int[] { 0, HEAVY, 100, 45, TICK, 60 };
                break;
            case 130: // menu mode
                p = new int[] { 0, HEAVY, 100, 60, CLICK, 70 };
                break;
            case 133: // launcher long press
                p = new int[] { 0, HEAVY, 100 };
                break;
            case 138: // navigation gesture: back
            case 139: // navigation gesture: home / recents threshold
                p = new int[] { 0, TICK, 60, 12, HEAVY, 100 };
                break;
            case 171:
                p = new int[] { 0, CLICK, 100 };
                break;
            case 255: // mechanical-keyboard key
                p = new int[] { 0, HEAVY, 100, 14, TICK, 55 };
                break;
            case 9152: // launcher shake
                p = new int[] { 0, PUNCH, 100, 140, PUNCH, 90 };
                break;
            default:
                p = byRange(id, repeat);
                break;
        }
        if (soft) {
            p = p.clone();
            for (int i = 1; i < p.length; i += 3) {
                if (p[i] == CLICK || p[i] == HEAVY) {
                    p[i] = SOFT;
                }
            }
        }
        return p;
    }

    private static int[] byRange(int id, boolean repeat) {
        if (id >= 141 && id <= 150) { // keyboard key, 141 lightest .. 150 strongest
            return new int[] { 0, id >= 147 ? HEAVY : CLICK, 70 + (id - 141) * 10 / 3 };
        }
        if (id >= 1 && id <= 300 || id >= 9101 && id <= 9400) { // touch, physical emulation, hardware feedback
            if (repeat) {
                return new int[] { 0, TICK, 100 }; // scroll / swipe texture
            }
            if (id >= 9201) {
                return new int[] { 0, HEAVY, 100 };
            }
            return new int[] { 0, CLICK, 100 };
        }
        if (id >= 301 && id <= 400 || id >= 501 && id <= 600) { // ringtone, alarm: one cycle (repeated by vivo)
            return new int[] { 0, PUNCH, 100, 160, PUNCH, 100, 420, DOUBLE, 90, 1200, TICK, 0 };
        }
        if (id >= 401 && id <= 500) { // notification
            return new int[] { 0, HEAVY, 100, 130, HEAVY, 90 };
        }
        if (id >= 9001 && id <= 9100) { // communication request
            return new int[] { 0, DOUBLE, 100 };
        }
        return new int[] { 0, CLICK, 100 };
    }

    /** vivo's strength: LIGHT/MEDIUM/STRONG (0-2) or stepless 10-255; anything else medium. */
    static float level(int strength) {
        if (strength == 0) {
            return 0.55f;
        }
        if (strength == 1) {
            return 0.8f;
        }
        if (strength == 2) {
            return 1.0f;
        }
        if (strength >= 10 && strength <= 255) {
            // sqrt: the lower half of vivo's slider stays felt on a Galaxy (vivo's default 123 -> ~0.78).
            return Math.min(1.0f, 0.30f + 0.70f * (float) Math.sqrt((strength - 10) / 245.0));
        }
        return 0.8f;
    }

    static int amplitude(int kind, int weight, float level) {
        int amp = Math.round(level * weight / 100f * SEH_MAX_AMPLITUDE);
        return Math.max(KIND_MIN_AMP[kind], Math.min(SEH_MAX_AMPLITUDE, amp));
    }

    // ---------------------------------------------------------------------------------------------
    // Playback

    private static int play(int[] p, float level) {
        long gen = sGeneration.incrementAndGet();
        if (p[2] > 0 && !sehPerform(KIND_SEP[p[1]], amplitude(p[1], p[2], level))) {
            return -1;
        }
        int end = KIND_MS[p[1]];
        Handler h = null;
        for (int i = 3; i + 2 < p.length; i += 3) {
            int delay = p[i];
            int kind = p[i + 1];
            if (p[i + 2] > 0) { // weight 0: a silent end marker (ringtone cycle length)
                if (h == null) {
                    h = handler();
                }
                h.postDelayed(new Pulse(gen, KIND_SEP[kind], amplitude(kind, p[i + 2], level)), delay);
            }
            end = Math.max(end, delay + (p[i + 2] > 0 ? KIND_MS[kind] : 0));
        }
        return end;
    }

    private static final class Pulse implements Runnable {
        private final long gen;
        private final int sep;
        private final int amp;

        Pulse(long gen, int sep, int amp) {
            this.gen = gen;
            this.sep = sep;
            this.amp = amp;
        }

        @Override
        public void run() {
            if (sGeneration.get() == gen) {
                sehPerform(sep, amp);
            }
        }
    }

    // RichTap HE 1.0 (17- or 55-int events) and 2.0 (streamed) as AAC's SDK encodes them; the same format
    // OneOSLinearHaptics parses for ColorOS. Transients become one pulse, continuous events a train of
    // punches (or one click when short), the intensity of each from the event's curve.
    private static final int HE_CONTINUOUS = 4096;
    private static final int HE_TRANSIENT = 4097;

    private static final class HeEvent {
        final long start;
        final boolean continuous;
        final int intensity;
        final int freq;
        final int dur;
        final int[] curveT;
        final int[] curveI;

        HeEvent(long start, boolean continuous, int intensity, int freq, int dur, int[] curveT, int[] curveI) {
            this.start = Math.max(0L, start);
            this.continuous = continuous;
            this.intensity = intensity;
            this.freq = freq;
            this.dur = dur;
            this.curveT = curveT;
            this.curveI = curveI;
        }
    }

    private static int playHePattern(int amplitude, int[] info) {
        int version = info[0];
        List<HeEvent> events = new ArrayList<HeEvent>();
        long now = SystemClock.uptimeMillis();
        long gen;
        long streamStart = now;
        if (version == 2 && info.length >= 8) {
            int pid = info[2];
            int seq = info[3];
            int firstIdx = info[5];
            synchronized (SEH_LOCK) {
                if (pid == sHePid && seq == sHeSeq && firstIdx > 0 && sHeGen == sGeneration.get()) {
                    gen = sHeGen;
                    streamStart = sHeStart;
                } else {
                    gen = sGeneration.incrementAndGet();
                    sHePid = pid;
                    sHeSeq = seq;
                    sHeStart = now;
                    sHeGen = gen;
                }
            }
            parseHe20(info, events);
        } else if (version == 1 || version == 3) {
            gen = sGeneration.incrementAndGet();
            parseHe10(info, version == 1 ? 17 : 55, events);
        } else {
            return -1;
        }
        if (events.isEmpty()) {
            return -1;
        }
        Collections.sort(events, new Comparator<HeEvent>() {
            @Override
            public int compare(HeEvent a, HeEvent b) {
                return Long.compare(a.start, b.start);
            }
        });
        float gain = amplitude > 0 ? Math.min(255, amplitude) / 255f : 1.0f;
        float level = 0.3f + 0.7f * gain;
        Handler h = handler();
        long end = now;
        int pulses = 0;
        long lastTransient = Long.MIN_VALUE / 4;
        boolean first = true;
        for (int i = 0; i < events.size() && pulses < HE_MAX_PULSES; i++) {
            HeEvent ev = events.get(i);
            if (ev.start > HE_MAX_MS) {
                break;
            }
            long at = streamStart + ev.start;
            if (at < now - 60L) {
                continue;
            }
            if (!ev.continuous) {
                if (ev.start - lastTransient < 16L) {
                    continue;
                }
                lastTransient = ev.start;
                int kind = ev.intensity >= 70 ? HEAVY : ev.intensity >= 35 ? (ev.freq >= 50 ? CLICK : SOFT) : TICK;
                int amp = amplitude(kind, heWeight(ev.intensity), level);
                if (first && at <= now) {
                    if (!sehPerform(KIND_SEP[kind], amp)) {
                        return -1;
                    }
                } else {
                    h.postAtTime(new Pulse(gen, KIND_SEP[kind], amp), Math.max(now, at));
                }
                first = false;
                pulses++;
                end = Math.max(end, Math.max(now, at) + KIND_MS[kind]);
                continue;
            }
            long dur = Math.max(20L, ev.dur);
            if (i + 1 < events.size()) { // never run into the next event
                long gap = events.get(i + 1).start - ev.start;
                if (gap > 16L && dur > gap - 12L) {
                    dur = Math.max(20L, gap - 12L);
                }
            }
            if (dur <= 60L) {
                int kind = ev.freq >= 60 || ev.intensity >= 55 ? CLICK : SOFT;
                int amp = amplitude(kind, heWeight(ev.intensity), level);
                if (first && at <= now) {
                    if (!sehPerform(KIND_SEP[kind], amp)) {
                        return -1;
                    }
                } else {
                    h.postAtTime(new Pulse(gen, KIND_SEP[kind], amp), Math.max(now, at));
                }
                first = false;
                pulses++;
                end = Math.max(end, Math.max(now, at) + Math.max(dur, KIND_MS[kind]));
                continue;
            }
            for (long t = 0; t + 40L <= dur && pulses < HE_MAX_PULSES; t += 100L) {
                int pct = curveAt(ev, (int) t);
                int amp = amplitude(PUNCH, heWeight(ev.intensity * pct / 100), level);
                long when = Math.max(now, at + t);
                if (first && when <= now) {
                    if (!sehPerform(SEP_PUNCH, amp)) {
                        return -1;
                    }
                } else {
                    h.postAtTime(new Pulse(gen, SEP_PUNCH, amp), when);
                }
                first = false;
                pulses++;
            }
            end = Math.max(end, Math.max(now, at) + dur);
        }
        if (pulses == 0) {
            return -1;
        }
        if (first) {
            // Nothing played yet: check the extension is there before saying yes.
            if (resolveSeh() == null) {
                sGeneration.incrementAndGet();
                return -1;
            }
        }
        return (int) Math.max(20L, end - now);
    }

    private static int heWeight(int intensity) {
        return Math.max(30, Math.min(100, intensity));
    }

    /** The continuous event's curve at t ms, in percent (100 without a curve). */
    private static int curveAt(HeEvent ev, int t) {
        if (ev.curveT == null || ev.curveT.length == 0) {
            return 100;
        }
        int n = ev.curveT.length;
        if (t <= ev.curveT[0]) {
            return clampPct(ev.curveI[0]);
        }
        for (int i = 1; i < n; i++) {
            if (t <= ev.curveT[i]) {
                int t0 = ev.curveT[i - 1];
                int t1 = ev.curveT[i];
                int v0 = ev.curveI[i - 1];
                int v1 = ev.curveI[i];
                if (t1 <= t0) {
                    return clampPct(v1);
                }
                return clampPct(v0 + (v1 - v0) * (t - t0) / (t1 - t0));
            }
        }
        return clampPct(ev.curveI[n - 1]);
    }

    private static int clampPct(int v) {
        // HE curve intensities are 0-100 (2.0) or 0.0-1.0 scaled by 100 (1.0); both end up in 0-100 here.
        return Math.max(0, Math.min(100, v));
    }

    private static void parseHe20(int[] info, List<HeEvent> out) {
        int len = info.length;
        int pos = 5;
        while (pos + 3 <= len) {
            int absTime = info[pos + 1];
            int count = info[pos + 2];
            pos += 3;
            if (count < 0 || count > 256) {
                return;
            }
            for (int e = 0; e < count; e++) {
                if (pos + 7 > len) {
                    return;
                }
                int type = info[pos];
                int payload = info[pos + 1];
                if (payload < 5 || pos + 2 + payload > len) {
                    return;
                }
                int[][] curve = null;
                if (type == HE_CONTINUOUS && payload >= 6 && pos + 8 <= len) {
                    curve = curve(info, pos + 8, Math.min(16, Math.max(0, info[pos + 7])), len);
                }
                if (type == HE_CONTINUOUS || type == HE_TRANSIENT) {
                    out.add(new HeEvent((long) absTime + info[pos + 3], type == HE_CONTINUOUS, info[pos + 4],
                            info[pos + 5], info[pos + 6], curve == null ? null : curve[0],
                            curve == null ? null : curve[1]));
                }
                pos += payload + 2;
            }
        }
    }

    private static void parseHe10(int[] info, int stride, List<HeEvent> out) {
        int len = info.length;
        int pos = 1;
        int maxPts = stride == 17 ? 3 : 16;
        while (pos + stride <= len) {
            int type = info[pos];
            int[][] curve = null;
            if (type == HE_CONTINUOUS && pos + 6 <= len) {
                int pts = Math.min(maxPts, Math.max(0, info[pos + 5]));
                if (pos + 6 + pts * 3 <= pos + stride) {
                    curve = curve(info, pos + 6, pts, len);
                }
            }
            if (type == HE_CONTINUOUS || type == HE_TRANSIENT) {
                out.add(new HeEvent(info[pos + 1], type == HE_CONTINUOUS, info[pos + 2], info[pos + 3],
                        info[pos + 4], curve == null ? null : curve[0], curve == null ? null : curve[1]));
            }
            pos += stride;
        }
    }

    private static int[][] curve(int[] info, int at, int pts, int len) {
        if (pts <= 0 || at + pts * 3 > len) {
            return null;
        }
        int[] t = new int[pts];
        int[] v = new int[pts];
        for (int p = 0; p < pts; p++) {
            t[p] = info[at + p * 3];
            v[p] = info[at + p * 3 + 1];
        }
        return new int[][] { t, v };
    }

    // ---------------------------------------------------------------------------------------------
    // Samsung's ISehVibrator and the rest

    // 0.5.77 (owner's A36 12-15: "no haptic now"): the A36's HAL has ISehVibrator but refuses every prebaked
    // pattern (SecVibrator-HAL-AIDL-EXT "performPrebakedHapticPattern pattern write fail", IllegalStateException;
    // its IVibrator: AMPLITUDE_CONTROL only, no compose). Then, as OneOSLinearHaptics' fallback on ColorOS, a one-shot
    // of the pattern's length at the pattern's strength through IVibrator/default itself (on, then setAmplitude).
    private static volatile boolean sSehRefused;
    private static volatile IBinder sVib;
    private static final String VIB_DESCRIPTOR = "android.hardware.vibrator.IVibrator";
    private static final int VIB_TX_ON = 3;
    private static final int VIB_TX_SET_AMPLITUDE = 6;

    private static int sepMs(int sep) {
        switch (sep) {
            case SEP_TICK: return 8;
            case SEP_CLICK: return 14;
            case SEP_HEAVY: return 24;
            case SEP_SOFT: return 18;
            case SEP_PUNCH: return 40;
            case SEP_DOUBLE: return 30;
            default: return 14;
        }
    }

    private static boolean oneShot(int sep, int amp) {
        if (sep == 0) {
            return false;
        }
        IBinder v = sVib;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            if (v == null || !v.isBinderAlive()) {
                if (sGetService == null) {
                    sGetService = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
                }
                v = (IBinder) sGetService.invoke(null, SEH_VIBRATOR_SERVICE);
                sVib = v;
                if (v == null) {
                    return false;
                }
            }
            data.writeInterfaceToken(VIB_DESCRIPTOR);
            data.writeInt(sepMs(sep));
            data.writeStrongBinder(null);
            if (!v.transact(VIB_TX_ON, data, reply, 0)) {
                sVib = null;
                return false;
            }
            reply.readException();
            data.recycle();
            reply.recycle();
            data = Parcel.obtain();
            reply = Parcel.obtain();
            data.writeInterfaceToken(VIB_DESCRIPTOR);
            data.writeFloat(Math.max(0.05f, Math.min(1.0f, amp / (float) SEH_MAX_AMPLITUDE)));
            v.transact(VIB_TX_SET_AMPLITUDE, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            sVib = null;
            Log.w(TAG, "IVibrator one-shot sep=" + sep, t);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static boolean sehPerform(int sep, int amp) {
        if (sSehRefused) {
            return oneShot(sep, amp);
        }
        IBinder seh = resolveSeh();
        if (seh == null) {
            return oneShot(sep, amp);
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SEH_DESCRIPTOR);
            data.writeInt(sep);
            data.writeInt(sep == 0 ? SEH_MAX_AMPLITUDE : amp);
            data.writeInt(0);
            if (!seh.transact(SEH_TX_PERFORM_PREBAKED, data, reply, 0)) {
                sSeh = null;
                return false;
            }
            reply.readException();
            if (sep != 0) {
                sNonConstant = true;
                sGainDirty = true;
            }
            return true;
        } catch (IllegalStateException | UnsupportedOperationException t) {
            // The HAL is there but cannot play prebaked patterns: one-shots from now on.
            if (!sSehRefused) {
                Log.w(TAG, "ISehVibrator refuses prebaked patterns (sep=" + sep + ": " + t.getMessage()
                        + "); one-shots through IVibrator from now on");
            }
            sSehRefused = true;
            return oneShot(sep, amp);
        } catch (Throwable t) {
            sSeh = null;
            Log.w(TAG, "ISehVibrator tx14 sep=" + sep, t);
            return oneShot(sep, amp);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static IBinder resolveSeh() {
        IBinder b = sSeh;
        if (b != null && b.isBinderAlive()) {
            return b;
        }
        long now = SystemClock.uptimeMillis();
        synchronized (SEH_LOCK) {
            b = sSeh;
            if (b != null && b.isBinderAlive()) {
                return b;
            }
            // Not a Samsung HAL (or not up yet): ask again at most every 2 s, every 30 s after six misses.
            if (sSehMisses > 0 && now - sSehLastProbe < (sSehMisses >= 6 ? 30000L : 2000L)) {
                return null;
            }
            sSehLastProbe = now;
            try {
                if (sGetService == null) {
                    sGetService = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
                }
                IBinder root = (IBinder) sGetService.invoke(null, SEH_VIBRATOR_SERVICE);
                if (sGetExtension == null) {
                    sGetExtension = IBinder.class.getMethod("getExtension"); // hidden API: system_server may call it
                }
                IBinder ext = root == null ? null : (IBinder) sGetExtension.invoke(root);
                if (ext != null && SEH_DESCRIPTOR.equals(ext.getInterfaceDescriptor())) {
                    sSeh = ext;
                    sSehMisses = 0;
                    return ext;
                }
            } catch (Throwable ignored) {
            }
            sSehMisses++;
            return null;
        }
    }

    private static Handler handler() {
        Handler h = sHandler;
        if (h == null) {
            synchronized (OneOSVivoLinearHaptics.class) {
                h = sHandler;
                if (h == null) {
                    HandlerThread t = new HandlerThread(TAG, Process.THREAD_PRIORITY_URGENT_DISPLAY);
                    t.start();
                    h = new Handler(t.getLooper());
                    sHandler = h;
                }
            }
        }
        return h;
    }

    private static boolean enabled() {
        return prop("persist.oneos.vivo_haptics_rich", 1) != 0 && prop("persist.oneos.vivo_haptics", 1) != 0;
    }

    private static int prop(String key, int def) {
        try {
            if (sGetInt == null) {
                sGetInt = Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class);
            }
            return (Integer) sGetInt.invoke(null, key, def);
        } catch (Throwable t) {
            return def;
        }
    }
}
