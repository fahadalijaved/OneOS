package com.android.server.vibrator;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibratorInfo;
import android.os.vibrator.PrimitiveSegment;
import android.os.vibrator.VibrationEffectSegment;
import android.util.Slog;
import android.util.SparseArray;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import vendor.aac.hardware.richtap.vibrator.IRichtapCallback;

/**
 * ColorOS LinearMotor / O-Haptics + RichTap bridge onto Samsung & standard Android AIDL HAL.
 *
 * Host Samsung Galaxy S24 FE (sec-vibrator-aidl, AW8624x LRA) lacks vendor IOplusVibrator
 * and IRichtapVibrator extensions, so PerformOplusPrebakedStep, PerformRichtapStep,
 * LinearMotorVibratorController, and their Complete/TurnOff steps are routed here:
 * - Short transient clicks/taps/HE transients drive Samsung ISehVibrator AIDL extension
 *   (performPrebakedHapticPattern, tx 14) with un-chopped hardware RAM/RTP waveforms (SEP 14/1/41/2/3/5).
 * - Continuous waves (spin, rise, fall, thud, HE curves) and non-Samsung fallback hosts use
 *   CAP_COMPOSE_EFFECTS (with FF_GAIN pinned to 1.0f) and CAP_AMPLITUDE_CONTROL timed curves.
 */
public final class OneOSLinearHaptics {
    private static final String TAG = "OneOSLinearHaptics";

    private static final long CAP_AMPLITUDE_CONTROL = 4L;
    private static final long CAP_COMPOSE_EFFECTS = 32L;

    // AOSP VibrationEffect.Composition primitive IDs supported by sec-vibrator-aidl.
    private static final int PRIM_CLICK = 1;
    private static final int PRIM_THUD = 2;
    private static final int PRIM_SPIN = 3;
    private static final int PRIM_QUICK_RISE = 4;
    private static final int PRIM_SLOW_RISE = 5;
    private static final int PRIM_QUICK_FALL = 6;
    private static final int PRIM_TICK = 7;
    private static final int PRIM_LOW_TICK = 8;

    // Samsung vendor.samsung.hardware.vibrator.ISehVibrator AIDL extension (via IVibrator/default).
    private static final String SEH_VIBRATOR_SERVICE = "android.hardware.vibrator.IVibrator/default";
    private static final String SEH_DESCRIPTOR = "vendor.samsung.hardware.vibrator.ISehVibrator";
    private static final int SEH_TX_PERFORM_PREBAKED = 14;
    private static final int SEH_MAX_AMPLITUDE = 10000;
    private static final int SEH_MIN_AMPLITUDE = 1200;

    // Verified Samsung SM-S721B AW8624x SEP indices (un-chopped self-timed hardware playback).
    private static final int SEP_CLICK = 1;      // RAM Wave 1 (17.3ms, E=89.2)
    private static final int SEP_SOFT_RTP = 2;   // RTP107 (26.9ms F0-calibrated soft click)
    private static final int SEP_PUNCH_100 = 3;  // RTP1 (100ms F0-calibrated solid punch)
    private static final int SEP_DOUBLE = 5;     // RTP3 (110ms native double click)
    private static final int SEP_HEAVY = 14;     // RAM Wave 4 (28.7ms, rms=81.2, E=189.0)
    private static final int SEP_TICK = 41;      // RAM Wave 2 (5.0ms, E=30.4)

    // Logical transient tiers mapped dynamically to ISehVibrator SEP patterns.
    private static final int TIER_HEAVY = 0;
    private static final int TIER_CLICK = 1;
    private static final int TIER_TICK = 2;
    private static final int TIER_SOFT = 3;
    private static final int TIER_PUNCH_100 = 4;
    private static final int TIER_DOUBLE = 5;

    // RichTap HE binary opcodes & layout constants.
    private static final int HE_CONTINUOUS_EVENT = 4096;
    private static final int HE_TRANSIENT_EVENT = 4097;
    private static final int HE_VERSION_1_0 = 1;
    private static final int HE_VERSION_1_0_V3 = 3;
    private static final int HE_VERSION_2_0 = 2;
    private static final int HE_1_0_ITEM_V1 = 17;
    private static final int HE_1_0_ITEM_V3 = 55;
    private static final int HE_2_0_MAX_POINTS = 16;

    private static final int STYLE_CRISP = 0;
    private static final int STYLE_SOFT = 1;
    private static final int MIN_TOUCH_VMAX = 700;
    private static final int MAX_VMAX = 2400;
    private static final int DEFAULT_VMAX = 2400;
    private static final int MAX_PRIM_DELAY_MS = 1000;
    private static final int MAX_COMPOSE_SIZE = 10;
    private static final String SETTINGS_KEY_TOUCH_INTENSITY = "touch_stepless_vibration_intensity";

    private static final Object LOCK = new Object();
    private static final Object SEH_LOCK = new Object();
    private static final Object SETTINGS_LOCK = new Object();
    private static final AtomicInteger sDefaultVmax = new AtomicInteger(DEFAULT_VMAX);
    private static final AtomicInteger sTouchStyle = new AtomicInteger(STYLE_CRISP);
    private static final AtomicLong sGeneration = new AtomicLong(0L);
    private static final AtomicLong sStepSeq = new AtomicLong(1L);
    private static final AtomicLong sActiveUntilMs = new AtomicLong(0L);

    private static volatile Handler sHandler;
    private static volatile HalVibrator sLastHal;
    private static volatile float sCurrentScale = 1.0f;
    private static volatile float sRichtapAmpScale = 1.0f;
    private static volatile boolean sMultiBeatActive = false;
    private static volatile boolean sNeedsExplicitOff = false;
    private static volatile long sLastOneShotStartMs = 0L;
    private static volatile boolean sInputFfNonConstant = true;

    private static volatile IBinder sSehBinder;
    private static int sSehProbeAttempts = 0;
    private static long sLastSehProbeMs = 0L;
    private static volatile Method sGetServiceMethod;
    private static volatile Method sGetExtensionMethod;
    private static volatile SehPerformer sTestSehPerformer;

    private static boolean sSettingsInit = false;
    private static boolean sSettingsUnavailable = false;
    private static Field sExtContextField;
    private static Method sGetContentResolverMethod;
    private static Method sClearCallingIdentityMethod;
    private static Method sRestoreCallingIdentityMethod;
    private static Method sSettingsGetIntForUserMethod;
    private static Method sSettingsGetIntMethod;

    private static int sHeStreamPid = -1;
    private static int sHeStreamSeq = -1;
    private static long sHeStreamStartMs = 0L;
    private static long sHeStreamGen = -1L;

    /** Test hook allowing JVM harnesses to intercept ISehVibrator prebaked calls. */
    public interface SehPerformer {
        boolean performPrebaked(int sepIndex, int amplitude, boolean repeat);
    }

    /** Installs or clears an optional test override for ISehVibrator transactions. */
    public static void setTestSehPerformer(SehPerformer performer) {
        sTestSehPerformer = performer;
    }

    private static final class Beat {
        final long delayFromStartMs;
        final int[] prims;
        final float[] weights;
        final int[] delays;
        final long fallbackMs;

        Beat(long delayFromStartMs, int[] prims, float[] weights, int[] delays, long fallbackMs) {
            this.delayFromStartMs = delayFromStartMs;
            this.prims = prims;
            this.weights = weights;
            this.delays = delays;
            this.fallbackMs = fallbackMs;
        }
    }

    private static final class BeatTask implements Runnable {
        private final HalVibrator hal;
        private final long generation;
        private final int[] prims;
        private final float[] weights;
        private final int[] delays;
        private final long fallbackMs;
        private final float scale;

        BeatTask(HalVibrator hal, long generation, int[] prims, float[] weights,
                int[] delays, long fallbackMs, float scale) {
            this.hal = hal;
            this.generation = generation;
            this.prims = prims;
            this.weights = weights;
            this.delays = delays;
            this.fallbackMs = fallbackMs;
            this.scale = scale;
        }

        @Override
        public void run() {
            if (sGeneration.get() != generation) {
                return;
            }
            playBeatNow(hal, 0L, prims, weights, delays, fallbackMs, scale);
        }
    }

    private static final class SehTierTask implements Runnable {
        private final HalVibrator hal;
        private final long generation;
        private final int tier;
        private final int fallbackPrim;
        private final float level;

        SehTierTask(HalVibrator hal, long generation, int tier, int fallbackPrim, float level) {
            this.hal = hal;
            this.generation = generation;
            this.tier = tier;
            this.fallbackPrim = fallbackPrim;
            this.level = level;
        }

        @Override
        public void run() {
            if (sGeneration.get() != generation) {
                return;
            }
            if (tryPlaySehTier(tier, level)) {
                return;
            }
            if (hal != null) {
                playComposeSingle(hal, fallbackPrim, level, 32L);
            }
        }
    }

    private static final class ContinuousWaveTask implements Runnable {
        private final HalVibrator hal;
        private final long generation;
        private final long durationMs;
        private final float baseScale;
        private final int frequency;
        private final int[] curveTimes;
        private final int[] curveInts;

        ContinuousWaveTask(HalVibrator hal, long generation, long durationMs, float baseScale,
                int frequency, int[] curveTimes, int[] curveInts) {
            this.hal = hal;
            this.generation = generation;
            this.durationMs = durationMs;
            this.baseScale = baseScale;
            this.frequency = frequency;
            this.curveTimes = curveTimes;
            this.curveInts = curveInts;
        }

        @Override
        public void run() {
            if (sGeneration.get() != generation || hal == null) {
                return;
            }
            playContinuousNow(hal, generation, durationMs, baseScale, frequency, curveTimes, curveInts);
        }
    }

    private static final class AmpTask implements Runnable {
        private final HalVibrator hal;
        private final long generation;
        private final float amp;

        AmpTask(HalVibrator hal, long generation, float amp) {
            this.hal = hal;
            this.generation = generation;
            this.amp = amp;
        }

        @Override
        public void run() {
            if (sGeneration.get() != generation || hal == null) {
                return;
            }
            try {
                VibratorInfo info = hal.getInfo();
                if (info != null && info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                    hal.setAmplitude(clampActiveAmp(amp));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class RhythmicTask implements Runnable {
        private final HalVibrator hal;
        private final long generation;
        private final long deadlineMs;
        private final long periodMs;
        private final int[] prims;
        private final float[] weights;
        private final int[] delays;
        private final long fallbackMs;

        RhythmicTask(HalVibrator hal, long generation, long deadlineMs, long periodMs,
                int[] prims, float[] weights, int[] delays, long fallbackMs) {
            this.hal = hal;
            this.generation = generation;
            this.deadlineMs = deadlineMs;
            this.periodMs = periodMs;
            this.prims = prims;
            this.weights = weights;
            this.delays = delays;
            this.fallbackMs = fallbackMs;
        }

        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (sGeneration.get() != generation || now >= deadlineMs) {
                return;
            }
            playBeatNow(hal, 0L, prims, weights, delays, fallbackMs, sCurrentScale);
            if (SystemClock.elapsedRealtime() + periodMs < deadlineMs) {
                getHandler().postDelayed(this, periodMs);
            }
        }
    }

    private static final class HeEvent {
        final long absStartMs;
        final boolean continuous;
        final int intensity;
        final int frequency;
        final int durationMs;
        final int[] curveTimes;
        final int[] curveInts;

        HeEvent(long absStartMs, boolean continuous, int intensity, int frequency,
                int durationMs, int[] curveTimes, int[] curveInts) {
            this.absStartMs = Math.max(0L, absStartMs);
            this.continuous = continuous;
            this.intensity = intensity;
            this.frequency = frequency;
            this.durationMs = durationMs;
            this.curveTimes = curveTimes;
            this.curveInts = curveInts;
        }
    }

    // Settings > Sound & Vibration > O-Haptics > Haptic Style 6.7s preview (5 transient clusters).
    private static final Beat[] PREVIEW_CRISP_BEATS = new Beat[] {
        new Beat(416L,  new int[] { PRIM_CLICK },                   new float[] { 0.92f },        new int[] { 0 },     32L),
        new Beat(1833L, new int[] { PRIM_CLICK },                   new float[] { 0.98f },        new int[] { 0 },     32L),
        new Beat(4917L, new int[] { PRIM_CLICK, PRIM_CLICK },       new float[] { 0.92f, 1.00f }, new int[] { 0, 55 }, 110L),
        new Beat(5533L, new int[] { PRIM_CLICK },                   new float[] { 0.96f },        new int[] { 0 },     32L),
        new Beat(6167L, new int[] { PRIM_TICK, PRIM_CLICK },        new float[] { 0.90f, 1.00f }, new int[] { 0, 45 }, 100L),
    };

    private static final Beat[] PREVIEW_SOFT_BEATS = new Beat[] {
        new Beat(416L,  new int[] { PRIM_LOW_TICK },                new float[] { 0.88f },        new int[] { 0 },     32L),
        new Beat(1833L, new int[] { PRIM_LOW_TICK },                new float[] { 0.94f },        new int[] { 0 },     32L),
        new Beat(4917L, new int[] { PRIM_QUICK_RISE },              new float[] { 0.88f },        new int[] { 0 },     140L),
        new Beat(5533L, new int[] { PRIM_LOW_TICK, PRIM_LOW_TICK }, new float[] { 0.88f, 0.96f }, new int[] { 0, 55 }, 110L),
        new Beat(6167L, new int[] { PRIM_QUICK_FALL },              new float[] { 0.88f },        new int[] { 0 },     100L),
    };

    private static final Beat[] BREATH_BEATS = new Beat[] {
        new Beat(0L,    new int[] { PRIM_SLOW_RISE },               new float[] { 0.84f },        new int[] { 0 },     480L),
        new Beat(950L,  new int[] { PRIM_QUICK_FALL },              new float[] { 0.76f },        new int[] { 0 },     100L),
        new Beat(1600L, new int[] { PRIM_SLOW_RISE },               new float[] { 0.84f },        new int[] { 0 },     480L),
        new Beat(2550L, new int[] { PRIM_QUICK_FALL },              new float[] { 0.76f },        new int[] { 0 },     100L),
    };

    private OneOSLinearHaptics() {}

    /** Entry point replacing HalVibrator.linearMotorVibratorOn(IIZJ)V. */
    public static void on(HalVibrator hal, int waveformId, int strength, boolean isRTP, long vibId) {
        if (hal == null) {
            return;
        }
        try {
            sLastHal = hal;
            long gen = startFreshLocked();
            if (strength >= MIN_TOUCH_VMAX && strength <= MAX_VMAX
                    && ((!isRTP && (waveformId == 1 || waveformId == 2 || waveformId == 6))
                    || (isRTP && (waveformId == 110 || waveformId == 111 || waveformId == 112)))) {
                sDefaultVmax.set(strength);
            }
            float norm = toNormScale(strength);
            sCurrentScale = norm;

            if (!isRTP) {
                playRamEffect(hal, waveformId, norm);
            } else {
                playRtpEffect(hal, gen, waveformId, norm);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "on failed wf=" + waveformId + " rtp=" + isRTP, t);
        }
    }

    /** Entry point replacing HalVibrator.linearMotorVibratorOff()V (direct stop / cancel). */
    public static void off(HalVibrator hal) {
        stopVibrationInternal(hal);
    }

    /** Entry point replacing PrebakedCompleteEffectVibratorStep -> linearMotorVibratorOff()V. */
    public static void completeOff(HalVibrator hal) {
        completeOffInternal(hal);
    }

    /** Entry point replacing HalVibrator.linearMotorVibratorSetVmax(I)V (live amplitude updates). */
    public static void setVmax(HalVibrator hal, int vmax) {
        try {
            float norm = toNormScale(vmax);
            sCurrentScale = norm;
            applyAmplitudeIfActive(resolveHal(hal), norm);
        } catch (Throwable t) {
            Slog.w(TAG, "setVmax failed vmax=" + vmax, t);
        }
    }

    /** Entry point replacing OplusVibratorHalWrapper.linearMotorVibratorGetStatus()I. */
    public static int getVibratorStatus(OplusVibratorHalWrapper wrapper) {
        try {
            return isCurrentlyActive(resolveHal(null)) ? 1 : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Entry point replacing OplusVibratorHalWrapper.linearMotorVibratorSetVmax(I)V. */
    public static void setVmaxFromWrapper(OplusVibratorHalWrapper wrapper, int vmax) {
        try {
            if (vmax > 0) {
                int clamped = Math.min(MAX_VMAX, Math.max(100, vmax));
                sDefaultVmax.set(clamped);
                float norm = toNormScale(clamped);
                sCurrentScale = norm;
                applyAmplitudeIfActive(resolveHal(null), norm);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "setVmaxFromWrapper failed vmax=" + vmax, t);
        }
    }

    /** Entry point replacing OplusVibratorHalWrapper.linearMotorVibratorGetVibratorTouchStyle()I. */
    public static int getTouchStyle(OplusVibratorHalWrapper wrapper) {
        return sTouchStyle.get();
    }

    /** Entry point replacing OplusVibratorHalWrapper.linearMotorVibratorSetVibratorTouchStyle(I)V. */
    public static void setTouchStyle(OplusVibratorHalWrapper wrapper, int style) {
        sTouchStyle.set(style == STYLE_SOFT ? STYLE_SOFT : STYLE_CRISP);
    }

    /** Entry point replacing OplusVibratorHalWrapper.setPowerOnVibratorSwitch(String)V. */
    public static void setPowerOnSwitch(OplusVibratorHalWrapper wrapper, String value) {
        // Host pmic handles power-on motor; no vendor sysfs node on Galaxy host.
    }

    /** Entry point replacing HalVibrator.richtapPerformHe(IIII[IJJ)V. */
    public static void richtapPerformHe(
            HalVibrator hal, int looper, int interval, int amplitude, int freq,
            int[] patternInfo, long vibId, long stepId) {
        try {
            HalVibrator target = resolveHal(hal);
            if (target == null || patternInfo == null || patternInfo.length < 2) {
                return;
            }
            playHePattern(target, looper, interval, amplitude, freq, patternInfo);
        } catch (Throwable t) {
            Slog.w(TAG, "richtapPerformHe failed", t);
        }
    }

    /** Entry point replacing OplusVibratorHalWrapper.richtapPerformHe(IIII[IL...IRichtapCallback;)V. */
    public static void richtapPerformHeFromWrapper(
            OplusVibratorHalWrapper wrapper, int looper, int interval, int amplitude,
            int freq, int[] patternInfo, IRichtapCallback cb) {
        try {
            HalVibrator target = resolveHal(null);
            if (target == null || patternInfo == null || patternInfo.length < 2) {
                return;
            }
            playHePattern(target, looper, interval, amplitude, freq, patternInfo);
        } catch (Throwable t) {
            Slog.w(TAG, "richtapPerformHeFromWrapper failed", t);
        }
    }

    /** Entry point replacing HalVibrator.richtapPerformEnvelope([IZIJJ)V. */
    public static void richtapPerformEnvelope(
            HalVibrator hal, int[] params, boolean steepMode, int amplitude, long vibId, long stepId) {
        try {
            HalVibrator target = resolveHal(hal);
            if (target == null || params == null || params.length < 3) {
                return;
            }
            long gen = startFreshLocked();
            sRichtapAmpScale = clampAmp((amplitude > 0 ? Math.min(255, amplitude) : 255) / 255f);
            float userScale = toNormScale(0);

            List<Integer> ptTimes = new ArrayList<Integer>();
            List<Integer> ptScales = new ArrayList<Integer>();
            int pointCount = Math.min(4, params.length / 3);
            int maxTime = 0;
            int maxScale = 0;
            for (int i = 0; i < pointCount; i++) {
                int t = Math.max(0, params[i * 3]);
                int sc = Math.max(0, Math.min(100, params[i * 3 + 1]));
                if (i > 0 && t == 0 && sc == 0 && params[i * 3 + 2] == 0) {
                    continue;
                }
                ptTimes.add(Integer.valueOf(t));
                ptScales.add(Integer.valueOf(sc));
                if (t > maxTime) {
                    maxTime = t;
                }
                if (sc > maxScale) {
                    maxScale = sc;
                }
            }
            if (ptTimes.isEmpty()) {
                return;
            }
            long totalDur = Math.max(20L, maxTime);
            float baseGain = sRichtapAmpScale * userScale;
            if (totalDur <= 45L) {
                int prim = steepMode ? PRIM_CLICK : PRIM_QUICK_RISE;
                float weight = clampAmp(Math.max(0.76f, toHeIntensityScale(maxScale > 0 ? maxScale : 80)) * baseGain);
                if (steepMode) {
                    playSingleTier(target, TIER_HEAVY, prim, weight, totalDur, 1.0f);
                } else {
                    playSingleTouch(target, prim, weight, totalDur, 1.0f);
                }
                return;
            }

            int[] curveTimes = new int[ptTimes.size()];
            int[] curveInts = new int[ptScales.size()];
            for (int i = 0; i < ptTimes.size(); i++) {
                curveTimes[i] = ptTimes.get(i).intValue();
                curveInts[i] = ptScales.get(i).intValue();
            }

            synchronized (LOCK) {
                sMultiBeatActive = true;
                sNeedsExplicitOff = true;
                sActiveUntilMs.set(SystemClock.elapsedRealtime() + totalDur + 30L);
            }
            playContinuousNow(target, gen, totalDur, baseGain, 50, curveTimes, curveInts);
        } catch (Throwable t) {
            Slog.w(TAG, "richtapPerformEnvelope failed", t);
        }
    }

    /** Entry point replacing HalVibrator.richtapPerformEffect(IBJJ)I. */
    public static int richtapPerformEffect(HalVibrator hal, int effectId, byte scale, long vibId, long stepId) {
        try {
            HalVibrator target = resolveHal(hal);
            int rawId = (effectId >= 4096 && effectId < 30000) ? (effectId - 4096) : effectId;
            int s = scale & 0xFF;
            float ampNorm = (s <= 0) ? 0.90f : (s <= 100 ? toHeIntensityScale(s) : (s / 255f));
            float gain = clampAmp(ampNorm * toNormScale(0) * sRichtapAmpScale);
            if (target == null) {
                return 35;
            }
            synchronized (LOCK) {
                cancelPendingOnlyLocked();
                resetHeStreamStateLocked();
            }
            boolean soft = (sTouchStyle.get() == STYLE_SOFT);
            int mod = Math.abs(rawId) % 6;
            if (rawId == 10 || rawId == 11 || rawId == 30010 || mod == 4) {
                playComposed(target,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, PRIM_CLICK },
                        new float[] { clampAmp(0.92f * gain), clampAmp(1.00f * gain) },
                        new int[] { 0, 48 }, 110L, 1.0f);
                return 110;
            } else if (mod == 5) {
                playComposed(target,
                        new int[] { PRIM_QUICK_RISE, PRIM_CLICK },
                        new float[] { clampAmp(0.88f * gain), clampAmp(0.98f * gain) },
                        new int[] { 0, 35 }, 140L, 1.0f);
                return 140;
            } else if (soft || mod == 2) {
                playSingleTier(target, TIER_SOFT, PRIM_LOW_TICK, clampAmp(0.92f * gain), 32L, 1.0f);
                return 32;
            } else if (mod == 3) {
                playSingleTier(target, TIER_CLICK, PRIM_TICK, clampAmp(0.90f * gain), 25L, 1.0f);
                return 25;
            } else {
                playSingleTier(target, TIER_HEAVY, PRIM_CLICK, clampAmp(0.98f * gain), 32L, 1.0f);
                return 32;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "richtapPerformEffect failed id=" + effectId, t);
            return 35;
        }
    }

    /** Entry point replacing HalVibrator.richtapSetAmplitude(I)V. */
    public static void richtapSetAmplitude(HalVibrator hal, int amplitude) {
        try {
            float norm = clampAmp((amplitude > 0 ? Math.min(255, amplitude) : 255) / 255f);
            sRichtapAmpScale = norm;
            applyAmplitudeIfActive(resolveHal(hal), norm * toNormScale(0));
        } catch (Throwable t) {
            Slog.w(TAG, "richtapSetAmplitude failed amp=" + amplitude, t);
        }
    }

    /** Entry point replacing HalVibrator.richtapStop()V. */
    public static void richtapStop(HalVibrator hal) {
        stopVibrationInternal(hal);
    }

    /** Entry point replacing RichtapCompleteEffectVibratorStep -> richtapStop()V. */
    public static void richtapCompleteOff(HalVibrator hal) {
        completeOffInternal(hal);
    }

    /** Entry point replacing OplusVibratorHalWrapper.richtapStop(L...IRichtapCallback;)V. */
    public static void richtapStopFromWrapper(OplusVibratorHalWrapper wrapper, IRichtapCallback cb) {
        sRichtapAmpScale = 1.0f;
        stopVibrationInternal(null);
        resetRichtapSenderIdSafe();
    }

    /** Entry point replacing OplusVibratorHalWrapper.richtapPerformHeParam(IIIL...IRichtapCallback;)V. */
    public static void richtapPerformHeParamFromWrapper(
            OplusVibratorHalWrapper wrapper, int interval, int amplitude, int freq, IRichtapCallback cb) {
        try {
            if (interval == 0 && amplitude == 0 && freq == 0) {
                sRichtapAmpScale = 1.0f;
                stopVibrationInternal(null);
                resetRichtapSenderIdSafe();
                return;
            }
            if (amplitude > 0) {
                float norm = clampAmp(Math.min(255, amplitude) / 255f);
                sRichtapAmpScale = norm;
                applyAmplitudeIfActive(resolveHal(null), norm * toNormScale(0));
            }
        } catch (Throwable t) {
            Slog.w(TAG, "richtapPerformHeParamFromWrapper failed", t);
        }
    }

    /** Entry point replacing OplusVibratorHalWrapper.richtapSetHapticParam([IIL...IRichtapCallback;)V. */
    public static void richtapSetHapticParamFromWrapper(
            OplusVibratorHalWrapper wrapper, int[] data, int length, IRichtapCallback cb) {
        // Host sec-vibrator-aidl manages LRA resonance internally; no-op.
    }

    private static void resetRichtapSenderIdSafe() {
        try {
            RichtapVibratorManager mgr = RichtapVibratorManager.getInstance();
            if (mgr != null) {
                mgr.resetCurrentSenderId();
            }
        } catch (Throwable t) {
            Slog.w(TAG, "resetRichtapSenderIdSafe failed", t);
        }
    }

    private static HalVibrator resolveHal(HalVibrator hint) {
        if (hint != null) {
            sLastHal = hint;
            return hint;
        }
        HalVibrator cached = sLastHal;
        if (cached != null) {
            return cached;
        }
        try {
            VibratorManagerServiceExtImpl ext = VibratorManagerServiceExtImpl.getInstance(null);
            if (ext != null) {
                SparseArray vibrators = ext.getVibrators();
                if (vibrators != null && vibrators.size() > 0) {
                    Object v0 = vibrators.valueAt(0);
                    if (v0 instanceof HalVibrator) {
                        HalVibrator h = (HalVibrator) v0;
                        sLastHal = h;
                        return h;
                    }
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "resolveHal failed", t);
        }
        return null;
    }

    private static IBinder resolveSehBinder() {
        IBinder cached = sSehBinder;
        if (cached != null && cached.isBinderAlive()) {
            return cached;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (SEH_LOCK) {
            cached = sSehBinder;
            if (cached != null && cached.isBinderAlive()) {
                return cached;
            }
            if (sSehProbeAttempts >= 6 && (now - sLastSehProbeMs) < 30000L) {
                return null;
            }
            if (sSehProbeAttempts > 0 && (now - sLastSehProbeMs) < 2000L) {
                return null;
            }
            sLastSehProbeMs = now;
            sSehProbeAttempts++;
            try {
                Method getService = sGetServiceMethod;
                if (getService == null) {
                    Class<?> sm = Class.forName("android.os.ServiceManager");
                    getService = sm.getMethod("getService", String.class);
                    sGetServiceMethod = getService;
                }
                IBinder root = (IBinder) getService.invoke(null, SEH_VIBRATOR_SERVICE);
                if (root != null) {
                    Method getExt = sGetExtensionMethod;
                    if (getExt == null) {
                        getExt = IBinder.class.getMethod("getExtension");
                        sGetExtensionMethod = getExt;
                    }
                    IBinder ext = (IBinder) getExt.invoke(root);
                    if (ext != null && ext.isBinderAlive()) {
                        sSehBinder = ext;
                        sSehProbeAttempts = 0;
                        return ext;
                    }
                }
            } catch (Throwable ignored) {
                // Non-Samsung or JVM host; falls back to standard AIDL compose().
            }
            return null;
        }
    }

    private static void invalidateSehBinder() {
        synchronized (SEH_LOCK) {
            sSehBinder = null;
        }
    }

    private static boolean performSehPrebaked(int sepIndex, int amplitude) {
        int amp = (sepIndex == 0)
                ? SEH_MAX_AMPLITUDE
                : Math.max(SEH_MIN_AMPLITUDE, Math.min(SEH_MAX_AMPLITUDE, amplitude));
        SehPerformer test = sTestSehPerformer;
        if (test != null) {
            try {
                boolean ok = test.performPrebaked(sepIndex, amp, false);
                if (ok && sepIndex != 0) {
                    sInputFfNonConstant = true;
                }
                return ok;
            } catch (Throwable ignored) {
                return false;
            }
        }
        IBinder ext = resolveSehBinder();
        if (ext == null) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SEH_DESCRIPTOR);
            data.writeInt(sepIndex);
            data.writeInt(amp);
            data.writeInt(0);
            boolean ok = ext.transact(SEH_TX_PERFORM_PREBAKED, data, reply, 0);
            if (!ok) {
                invalidateSehBinder();
                return false;
            }
            reply.readException();
            if (sepIndex != 0) {
                sInputFfNonConstant = true;
            }
            return true;
        } catch (Throwable t) {
            invalidateSehBinder();
            Slog.w(TAG, "ISehVibrator tx14 failed sep=" + sepIndex, t);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static boolean resetSehToConstantMode() {
        if (performSehPrebaked(0, SEH_MAX_AMPLITUDE)) {
            sInputFfNonConstant = false;
            return true;
        }
        return false;
    }

    /** Entry point hooked at the fall-through return of VibrationStepConductorExtImpl.nextVibrateStep. */
    public static void prepareStandardSegment(
            VibrationEffectSegment segment, HalVibrator hal, int segmentIndex) {
        try {
            if (hal != null) {
                sLastHal = hal;
            }
            if (segmentIndex == 0) {
                synchronized (LOCK) {
                    cancelPendingOnlyLocked();
                    sMultiBeatActive = false;
                    sNeedsExplicitOff = false;
                    sActiveUntilMs.set(0L);
                    resetHeStreamStateLocked();
                }
            }
            String cls = (segment != null) ? segment.getClass().getName() : "";
            if ("android.os.vibrator.StepSegment".equals(cls)
                    || "android.os.vibrator.RampSegment".equals(cls)) {
                if (sInputFfNonConstant) {
                    resetSehToConstantMode();
                }
            } else if ("android.os.vibrator.PrimitiveSegment".equals(cls)) {
                sInputFfNonConstant = true;
                if (segmentIndex == 0 && hal != null) {
                    VibratorInfo info = hal.getInfo();
                    if (info != null && info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                        hal.setAmplitude(1.0f);
                    }
                }
            } else {
                sInputFfNonConstant = true;
            }
        } catch (Throwable t) {
            Slog.w(TAG, "prepareStandardSegment failed", t);
        }
    }

    private static int tierToSepIndex(int tier, float lvl) {
        switch (tier) {
            case TIER_HEAVY:
                return SEP_HEAVY;
            case TIER_CLICK:
                return SEP_CLICK;
            case TIER_TICK:
                return SEP_TICK;
            case TIER_SOFT:
                return SEP_SOFT_RTP;
            case TIER_PUNCH_100:
                return SEP_PUNCH_100;
            case TIER_DOUBLE:
                return SEP_DOUBLE;
            default:
                return SEP_CLICK;
        }
    }

    private static int tierToSehAmplitude(int tier, float lvl) {
        int minAmp;
        int amp = Math.round(lvl * SEH_MAX_AMPLITUDE);
        switch (tier) {
            case TIER_HEAVY:
                minAmp = 1500;
                break;
            case TIER_CLICK:
            case TIER_TICK:
                minAmp = 1200;
                break;
            case TIER_SOFT:
                minAmp = 1500;
                break;
            case TIER_PUNCH_100:
            case TIER_DOUBLE:
                minAmp = 1800;
                break;
            default:
                minAmp = 1400;
                break;
        }
        return Math.max(minAmp, Math.min(SEH_MAX_AMPLITUDE, amp));
    }

    private static long sehDurEstimateMs(int tier, float lvl) {
        int sep = tierToSepIndex(tier, lvl);
        switch (sep) {
            case SEP_HEAVY:
            case SEP_SOFT_RTP:
                return 32L;
            case SEP_CLICK:
                return 20L;
            case SEP_TICK:
                return 10L;
            case SEP_PUNCH_100:
                return 100L;
            case SEP_DOUBLE:
                return 110L;
            default:
                return 24L;
        }
    }

    private static int primToTier(int prim, float lvl) {
        switch (prim) {
            case PRIM_CLICK:
                return TIER_HEAVY;
            case PRIM_TICK:
                return TIER_CLICK;
            case PRIM_LOW_TICK:
                return TIER_SOFT;
            default:
                return -1;
        }
    }

    private static boolean tryPlaySehTier(int tier, float level) {
        float lvl = clampAmp(level);
        int sep = tierToSepIndex(tier, lvl);
        int amp = tierToSehAmplitude(tier, lvl);
        return performSehPrebaked(sep, amp);
    }

    private static void playHePattern(
            HalVibrator hal, int looper, int interval, int amplitude, int freq, int[] patternInfo) {
        int version = patternInfo[0];
        List<HeEvent> parsed = new ArrayList<HeEvent>();
        long now = SystemClock.elapsedRealtime();
        long gen;
        long streamStartMs;

        if (version == HE_VERSION_2_0 && patternInfo.length >= 8) {
            int pid = patternInfo[2];
            int seq = patternInfo[3];
            int firstPatIdx = patternInfo[5];
            synchronized (LOCK) {
                if (pid == sHeStreamPid && seq == sHeStreamSeq && firstPatIdx > 0
                        && sHeStreamGen == sGeneration.get()) {
                    gen = sHeStreamGen;
                    streamStartMs = sHeStreamStartMs;
                } else {
                    gen = startFreshLocked();
                    streamStartMs = now;
                    sHeStreamPid = pid;
                    sHeStreamSeq = seq;
                    sHeStreamStartMs = now;
                    sHeStreamGen = gen;
                }
            }
            parseHe20(patternInfo, parsed);
        } else if (version == HE_VERSION_1_0 || version == HE_VERSION_1_0_V3) {
            gen = startFreshLocked();
            streamStartMs = now;
            int stride = (version == HE_VERSION_1_0) ? HE_1_0_ITEM_V1 : HE_1_0_ITEM_V3;
            parseHe10(patternInfo, stride, parsed);
        } else {
            return;
        }

        if (parsed.isEmpty()) {
            return;
        }

        Collections.sort(parsed, new Comparator<HeEvent>() {
            @Override
            public int compare(HeEvent a, HeEvent b) {
                return Long.compare(a.absStartMs, b.absStartMs);
            }
        });

        long patternDurMs = 0L;
        for (int i = 0; i < parsed.size(); i++) {
            HeEvent ev = parsed.get(i);
            long dur = ev.continuous ? Math.max(20L, ev.durationMs) : 48L;
            long end = ev.absStartMs + dur;
            if (end > patternDurMs) {
                patternDurMs = end;
            }
        }

        int loops = (looper <= 0) ? 1 : Math.min(looper, 16);
        long loopStride = Math.max(50L, patternDurMs + Math.max(0, interval));
        float globalAmp = (amplitude > 0) ? Math.min(255, amplitude) / 255f : 1.0f;
        float userScale = toNormScale(0);
        float baseGain = globalAmp * userScale;

        synchronized (LOCK) {
            if (sGeneration.get() != gen) {
                return;
            }
            sMultiBeatActive = true;
            sNeedsExplicitOff = true;
        }

        Handler h = getHandler();
        long maxEndMs = streamStartMs + patternDurMs;

        for (int lp = 0; lp < loops; lp++) {
            long loopOffset = (long) lp * loopStride;
            long lastTransientMs = Long.MIN_VALUE / 4L;
            int lastTransientIntensity = -1;

            for (int i = 0; i < parsed.size(); i++) {
                HeEvent ev = parsed.get(i);
                long absEventMs = loopOffset + ev.absStartMs;
                long targetMs = streamStartMs + absEventMs;
                long delayMs = targetMs - now;
                if (delayMs < -60L) {
                    continue;
                }
                if (delayMs < 0L) {
                    delayMs = 0L;
                }

                if (!ev.continuous) {
                    // Coalesce back-to-back transients <16ms apart so HAL primitives never drop.
                    if ((absEventMs - lastTransientMs) < 16L && ev.intensity <= lastTransientIntensity) {
                        continue;
                    }
                    lastTransientMs = absEventMs;
                    lastTransientIntensity = ev.intensity;

                    int prim;
                    if (ev.intensity >= 55) {
                        prim = PRIM_CLICK;
                    } else if (ev.intensity >= 30) {
                        prim = (ev.frequency >= 50) ? PRIM_CLICK : PRIM_LOW_TICK;
                    } else {
                        prim = PRIM_TICK;
                    }
                    float amp = clampAmp(toHeIntensityScale(ev.intensity) * baseGain * sRichtapAmpScale);
                    long evEnd = targetMs + 32L;
                    if (evEnd > maxEndMs) {
                        maxEndMs = evEnd;
                    }
                    if (delayMs == 0L) {
                        if (sGeneration.get() == gen) {
                            playBeatNow(hal, 0L, new int[] { prim }, new float[] { amp }, new int[] { 0 }, 32L, 1.0f);
                        }
                    } else {
                        h.postDelayed(new BeatTask(hal, gen, new int[] { prim }, new float[] { amp },
                                new int[] { 0 }, 32L, 1.0f), delayMs);
                    }
                } else {
                    long effectiveDur = Math.max(20L, ev.durationMs);
                    for (int j = i + 1; j < parsed.size(); j++) {
                        long gap = parsed.get(j).absStartMs - ev.absStartMs;
                        if (gap > 16L) {
                            if (effectiveDur > gap - 12L) {
                                effectiveDur = Math.max(20L, gap - 12L);
                            }
                            break;
                        }
                    }
                    long evEnd = targetMs + effectiveDur;
                    if (evEnd > maxEndMs) {
                        maxEndMs = evEnd;
                    }

                    if (effectiveDur <= 45L) {
                        int prim = (ev.frequency >= 65 || ev.intensity >= 55) ? PRIM_CLICK : PRIM_LOW_TICK;
                        float amp = clampAmp(toHeIntensityScale(ev.intensity) * baseGain * sRichtapAmpScale);
                        if (delayMs == 0L) {
                            if (sGeneration.get() == gen) {
                                playBeatNow(hal, 0L, new int[] { prim }, new float[] { amp },
                                        new int[] { 0 }, effectiveDur, 1.0f);
                            }
                        } else {
                            h.postDelayed(new BeatTask(hal, gen, new int[] { prim }, new float[] { amp },
                                    new int[] { 0 }, effectiveDur, 1.0f), delayMs);
                        }
                    } else {
                        float evScale = toHeIntensityScale(ev.intensity) * baseGain * sRichtapAmpScale;
                        if (delayMs == 0L) {
                            if (sGeneration.get() == gen) {
                                playContinuousNow(hal, gen, effectiveDur, evScale, ev.frequency,
                                        ev.curveTimes, ev.curveInts);
                            }
                        } else {
                            h.postDelayed(new ContinuousWaveTask(hal, gen, effectiveDur, evScale,
                                    ev.frequency, ev.curveTimes, ev.curveInts), delayMs);
                        }
                    }
                }
            }
        }

        long prevUntil = sActiveUntilMs.get();
        if (maxEndMs + 30L > prevUntil) {
            sActiveUntilMs.set(maxEndMs + 30L);
        }
    }

    private static void parseHe20(int[] patternInfo, List<HeEvent> out) {
        int len = patternInfo.length;
        int pos = 5;
        while (pos + 3 <= len) {
            int absTime = patternInfo[pos + 1];
            int evCount = patternInfo[pos + 2];
            pos += 3;
            if (evCount < 0 || evCount > 256) {
                break;
            }
            for (int e = 0; e < evCount; e++) {
                if (pos + 7 > len) {
                    return;
                }
                int evType = patternInfo[pos];
                int payloadLen = patternInfo[pos + 1];
                if (payloadLen < 5 || pos + 2 + payloadLen > len) {
                    return;
                }
                int relTime = patternInfo[pos + 3];
                int evIntensity = patternInfo[pos + 4];
                int evFreq = patternInfo[pos + 5];
                int evDur = patternInfo[pos + 6];
                int[] curveTimes = null;
                int[] curveInts = null;
                boolean continuous = (evType == HE_CONTINUOUS_EVENT);
                if (continuous && payloadLen >= 6 && pos + 8 <= len) {
                    int ptCount = Math.min(HE_2_0_MAX_POINTS, Math.max(0, patternInfo[pos + 7]));
                    if (ptCount > 0 && pos + 8 + ptCount * 3 <= len) {
                        curveTimes = new int[ptCount];
                        curveInts = new int[ptCount];
                        for (int p = 0; p < ptCount; p++) {
                            int base = pos + 8 + p * 3;
                            curveTimes[p] = patternInfo[base];
                            curveInts[p] = patternInfo[base + 1];
                        }
                    }
                }
                if (evType == HE_CONTINUOUS_EVENT || evType == HE_TRANSIENT_EVENT) {
                    out.add(new HeEvent((long) absTime + (long) relTime, continuous,
                            evIntensity, evFreq, evDur, curveTimes, curveInts));
                }
                pos += payloadLen + 2;
            }
        }
    }

    private static void parseHe10(int[] patternInfo, int stride, List<HeEvent> out) {
        int len = patternInfo.length;
        int pos = 1;
        int maxPts = (stride == HE_1_0_ITEM_V1) ? 3 : HE_2_0_MAX_POINTS;
        while (pos + stride <= len) {
            int evType = patternInfo[pos];
            int relTime = patternInfo[pos + 1];
            int evIntensity = patternInfo[pos + 2];
            int evFreq = patternInfo[pos + 3];
            int evDur = patternInfo[pos + 4];
            int[] curveTimes = null;
            int[] curveInts = null;
            boolean continuous = (evType == HE_CONTINUOUS_EVENT);
            if (continuous && pos + 6 <= len) {
                int ptCount = Math.min(maxPts, Math.max(0, patternInfo[pos + 5]));
                if (ptCount > 0 && pos + 6 + ptCount * 3 <= pos + stride) {
                    curveTimes = new int[ptCount];
                    curveInts = new int[ptCount];
                    for (int p = 0; p < ptCount; p++) {
                        int base = pos + 6 + p * 3;
                        curveTimes[p] = patternInfo[base];
                        curveInts[p] = patternInfo[base + 1];
                    }
                }
            }
            if (evType == HE_CONTINUOUS_EVENT || evType == HE_TRANSIENT_EVENT) {
                out.add(new HeEvent(relTime, continuous, evIntensity, evFreq, evDur, curveTimes, curveInts));
            }
            pos += stride;
        }
    }

    private static void applyAmplitudeIfActive(HalVibrator hal, float norm) {
        if (hal != null && isCurrentlyActive(hal)) {
            VibratorInfo info = hal.getInfo();
            // Do not lower kernel FF_GAIN on CAP_COMPOSE_EFFECTS hosts (Samsung multiplies compose * FF_GAIN).
            if (info != null && !info.hasCapability(CAP_COMPOSE_EFFECTS)
                    && info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                hal.setAmplitude(clampAmp(norm));
            }
        }
    }

    private static void playRamEffect(HalVibrator hal, int wf, float norm) {
        boolean soft = (sTouchStyle.get() == STYLE_SOFT);
        switch (wf) {
            case 1: // effect_weakest_short_vibrate_once (35ms), Settings slider / UI taps / back / switches
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.94f, 35L, norm);
                } else {
                    playSingleTier(hal, TIER_CLICK, PRIM_CLICK, 1.00f, 22L, norm);
                }
                break;
            case 2: // effect_weak_short_vibrate_once (45ms), buttons / long press
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 1.00f, 40L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 1.00f, 40L, norm);
                }
                break;
            case 3: // effect_moderate_short_vibrate_once (110ms)
                if (soft) {
                    playSingleTier(hal, TIER_HEAVY, PRIM_LOW_TICK, 0.96f, 65L, norm);
                } else {
                    playSingleTier(hal, TIER_PUNCH_100, PRIM_CLICK, 1.00f, 110L, norm);
                }
                break;
            case 4: // effect_customized_three_dimension_touch (80ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        soft ? new float[] { 0.86f, 0.96f } : new float[] { 0.92f, 1.00f },
                        new int[] { 0, soft ? 24 : 22 }, 90L, norm);
                break;
            case 5: // effect_customized_rush_left_to_right (110ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        soft ? new float[] { 0.82f, 0.96f } : new float[] { 0.85f, 1.00f },
                        new int[] { 0, soft ? 22 : 20 }, 95L, norm);
                break;
            case 6: // effect_customized_strong_granular (45ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.96f, 35L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 1.00f, 35L, norm);
                }
                break;
            case 7: // effect_customized_weak_granular (30ms)
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, soft ? 0.84f : 0.90f, 25L, norm);
                break;
            case 8: // effect_razer_clicky_press (14ms)
                playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 1.00f, 30L, norm);
                break;
            case 9: // effect_razer_linear_press (14ms)
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, 0.88f, 22L, norm);
                break;
            case 10: // pressure_key_click_effect (37ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.94f, 35L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 1.00f, 35L, norm);
                }
                break;
            case 11: // pressure_key_slide_effect (29ms)
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, 0.86f, 22L, norm);
                break;
            case 12: // effect_pubg_sniper (50ms)
                playComposed(hal,
                        new int[] { PRIM_CLICK, PRIM_CLICK },
                        new float[] { 1.00f, 0.90f },
                        new int[] { 0, 18 }, 70L, norm);
                break;
            case 13: // effect_other_big_scale (30ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.90f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.96f, 32L, norm);
                }
                break;
            case 14: // effect_other_small_scale (15ms)
                playSingleTier(hal, TIER_TICK, PRIM_LOW_TICK, 0.80f, 16L, norm);
                break;
            default:
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.90f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_CLICK, PRIM_CLICK, 0.94f, 24L, norm);
                }
                break;
        }
    }

    private static void playRtpEffect(HalVibrator hal, long gen, int wf, float norm) {
        boolean soft = (sTouchStyle.get() == STYLE_SOFT);

        // Haptics Style Settings preview & breathing animations (need Handler scheduling >1s gaps).
        if (wf == 181) {
            scheduleSequence(hal, gen, PREVIEW_CRISP_BEATS, norm, 6700L);
            return;
        }
        if (wf == 188) {
            scheduleSequence(hal, gen, PREVIEW_SOFT_BEATS, norm, 6700L);
            return;
        }
        if (wf == 118) {
            scheduleSequence(hal, gen, BREATH_BEATS, norm, 3200L);
            return;
        }

        // Exact RTP non-ringtone / UI / game / keyboard / edge entries from effect_waveform.xml.
        switch (wf) {
            case 2: // effect_notification_instant (RTP, distinct from RAM wf=2)
                playNotificationPattern(hal, norm, 2, 140);
                return;
            case 9: // effect_notification_granules (RTP)
                playNotificationPattern(hal, norm, 4, 160);
                return;
            case 12: // effect_notification_ingenious (RTP)
            case 13: // effect_notification_fun (RTP)
                playNotificationPattern(hal, norm, 3, 180);
                return;
            case 15: // effect_notification_receive
            case 16: // effect_notification_splash
                playNotificationPattern(hal, norm, 3, 280);
                return;
            case 46: // effect_moderate_short_vibrate_twice (480ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.94f, 1.00f },
                        new int[] { 0, 110 }, 200L, norm);
                return;
            case 47: // effect_customized_spread_out (350ms)
                playComposed(hal,
                        new int[] { PRIM_LOW_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK, PRIM_TICK },
                        new float[] { 0.84f, 0.98f, 0.82f },
                        new int[] { 0, 50, 75 }, 220L, norm);
                return;
            case 54: // effect_customized_attach_to_middle (200ms)
                playComposed(hal,
                        new int[] { PRIM_LOW_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.84f, 0.98f },
                        new int[] { 0, 40 }, 130L, norm);
                return;
            case 55: // effect_customized_breathe_spread_out (620ms)
                playComposed(hal,
                        new int[] { PRIM_QUICK_RISE, PRIM_QUICK_FALL },
                        new float[] { 0.90f, 0.84f },
                        new int[] { 0, 70 }, 360L, norm);
                return;
            case 56: // effect_customized_long_vibrate (350ms)
                playTimed(hal, 350L, 0.94f * norm);
                return;
            case 57: // effect_customized_strong_pointfour_sencond (400ms)
                playTimed(hal, 400L, 0.98f * norm);
                return;
            case 58: // effect_customized_strong_one_sencond (1000ms)
                playTimed(hal, 1000L, 1.00f * norm);
                return;
            case 105: // effect_other_stepable_regulate (66ms - sliders)
                playSingleTier(hal, TIER_TICK, PRIM_TICK, soft ? 0.80f : 0.95f, 16L, norm);
                return;
            case 106: // effect_other_voice_level_bar_edge (297ms)
            case 107: // effect_other_strength_level_bar_edge (146ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_TICK },
                        soft ? new float[] { 0.96f, 0.84f } : new float[] { 1.00f, 0.88f },
                        new int[] { 0, soft ? 42 : 38 }, 105L, norm);
                return;
            case 108: // effect_other_charging_simulation (935ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK, PRIM_QUICK_RISE },
                        new float[] { 0.84f, 0.94f, 1.00f },
                        new int[] { 0, 55, 70 }, 380L, norm);
                return;
            case 109: // effect_other_fingerprint_correct_effect (709ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.92f, 1.00f },
                        new int[] { 0, 48 }, 140L, norm);
                return;
            case 110: // effect_other_keyboard_weak (20ms - key release / Gboard 1..12ms)
                playSingleTier(hal, TIER_TICK, PRIM_TICK, soft ? 0.62f : 0.78f, 16L, norm);
                return;
            case 111: // effect_other_keyboard_medium (20ms - Gboard default / 13..52ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.82f, 28L, norm);
                } else {
                    playSingleTier(hal, TIER_CLICK, PRIM_CLICK, 0.96f, 22L, norm);
                }
                return;
            case 112: // effect_other_keyboard_strong (20ms - Gboard 53..100ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 1.00f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 1.00f, 32L, norm);
                }
                return;
            case 122: // effect_other_voice_assistant (151ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_TICK, PRIM_QUICK_RISE },
                        new float[] { 0.86f, 0.98f },
                        new int[] { 0, 35 }, 210L, norm);
                return;
            case 171:
            case 172:
            case 173: // three-finger swipe / screenshot gestures
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.92f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.96f, 32L, norm);
                }
                return;
            case 174:
            case 175:
            case 176:
            case 177:
            case 178:
            case 179:
            case 180: // fold/two-finger/compatible short ticks
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, 0.88f, 22L, norm);
                return;
            case 183: // suspendbutton_bottomout (100ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.94f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.98f, 32L, norm);
                }
                return;
            case 184: // suspendbutton_menu (16ms)
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, 0.88f, 22L, norm);
                return;
            case 185: // effect_other_complete (16ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.90f, 28L, norm);
                } else {
                    playSingleTier(hal, TIER_CLICK, PRIM_CLICK, 0.94f, 22L, norm);
                }
                return;
            case 186: // effect_other_bulb (121ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.84f, 0.98f },
                        new int[] { 0, 32 }, 95L, norm);
                return;
            case 187: // effect_other_elasticity (121ms)
                playComposed(hal,
                        new int[] { PRIM_LOW_TICK, soft ? PRIM_LOW_TICK : PRIM_TICK },
                        new float[] { 0.86f, 0.92f },
                        new int[] { 0, 26 }, 85L, norm);
                return;
            case 302: // effect_emulation_keyboard_down (35ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.88f, 28L, norm);
                } else {
                    playSingleTier(hal, TIER_CLICK, PRIM_CLICK, 1.00f, 22L, norm);
                }
                return;
            case 303: // effect_emulation_keyboard_up (26ms)
                playSingleTier(hal, TIER_TICK, PRIM_TICK, 0.78f, 16L, norm);
                return;
            case 304: // effect_weak_emulation_keyboard_down (35ms)
                playSingleTier(hal, TIER_CLICK, PRIM_TICK, 0.88f, 22L, norm);
                return;
            case 305: // effect_weak_emulation_keyboard_up (26ms)
                playSingleTier(hal, TIER_TICK, PRIM_TICK, 0.78f, 16L, norm);
                return;
            case 308: // effect_alertslider_down (330ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 1.00f, 0.94f },
                        new int[] { 0, 55 }, 130L, norm);
                return;
            case 309: // effect_recent_task_feedback (80ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.94f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.98f, 32L, norm);
                }
                return;
            case 310: // effect_virtual_key_feedback (80ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.92f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.96f, 32L, norm);
                }
                return;
            case 315: // effect_lockacreen_feedback (155ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_TICK },
                        new float[] { 0.96f, 0.84f },
                        new int[] { 0, 35 }, 100L, norm);
                return;
            case 316: // effect_enroll_fingerprint_success (266ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.92f, 1.00f },
                        new int[] { 0, 45 }, 130L, norm);
                return;
            case 318: // effect_screenshot_feedback (187ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.86f, 0.96f },
                        new int[] { 0, 30 }, 95L, norm);
                return;
            case 362: // effect_circle_to_search (650ms)
                playComposed(hal,
                        new int[] { PRIM_QUICK_RISE, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.92f, 1.00f },
                        new int[] { 0, 40 }, 240L, norm);
                return;
            case 363: // one_key_clear_recent_task_feedback (350ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, PRIM_LOW_TICK },
                        new float[] { 0.96f, 0.84f },
                        new int[] { 0, 45 }, 115L, norm);
                return;
            case 364: // clear_notification_feedback (350ms)
                playComposed(hal,
                        new int[] { PRIM_LOW_TICK, soft ? PRIM_LOW_TICK : PRIM_CLICK },
                        new float[] { 0.86f, 0.96f },
                        new int[] { 0, 38 }, 110L, norm);
                return;
            case 365: // effect_id_three_stage_key (260ms)
                playComposed(hal,
                        new int[] { soft ? PRIM_LOW_TICK : PRIM_CLICK, soft ? PRIM_LOW_TICK : PRIM_TICK },
                        new float[] { 0.96f, 0.84f },
                        new int[] { 0, 35 }, 105L, norm);
                return;
            case 540: // effect_rm_sogou_keyboard_turn_on_vibration (50ms)
                if (soft) {
                    playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.92f, 32L, norm);
                } else {
                    playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.96f, 32L, norm);
                }
                return;
            default:
                break;
        }

        // Game kill / combo feedback (sgame/afgame 60..69, 100..104, 411..443).
        if ((wf >= 60 && wf <= 69) || (wf >= 100 && wf <= 104) || (wf >= 411 && wf <= 443)) {
            int pulses = 2 + (wf % 3);
            if (wf >= 417 && wf <= 427) {
                playRhythmicPattern(hal, gen, 6000L, 500L,
                        new int[] { PRIM_CLICK, PRIM_QUICK_RISE, PRIM_CLICK },
                        new float[] { 0.90f, 0.84f, 0.98f },
                        new int[] { 0, 120, 140 }, 420L);
            } else {
                playNotificationPattern(hal, norm, pulses, 80);
            }
            return;
        }

        // Notification waveform IDs.
        if (isNotificationWaveform(wf)) {
            int pulses = 2 + (wf % 2);
            int gap = 110 + (wf % 3) * 45;
            playNotificationPattern(hal, norm, pulses, gap);
            return;
        }

        // Ringtone / Alarm waveform IDs.
        if (isRingtoneOrAlarmWaveform(wf)) {
            playRingtoneWaveform(hal, gen, wf);
            return;
        }

        // Safe fallback for any unrecognized RTP waveform.
        if (soft) {
            playSingleTier(hal, TIER_SOFT, PRIM_LOW_TICK, 0.90f, 32L, norm);
        } else {
            playSingleTier(hal, TIER_HEAVY, PRIM_CLICK, 0.92f, 32L, norm);
        }
    }

    private static boolean isNotificationWaveform(int wf) {
        return (wf >= 80 && wf <= 89)
                || wf == 96 || wf == 97
                || wf == 123 || (wf >= 125 && wf <= 133)
                || wf == 150 || wf == 170 || wf == 199
                || (wf >= 237 && wf <= 260)
                || wf == 300 || wf == 301
                || (wf >= 320 && wf <= 351)
                || (wf >= 366 && wf <= 370)
                || (wf >= 391 && wf <= 410)
                || (wf >= 471 && wf <= 476);
    }

    private static boolean isRingtoneOrAlarmWaveform(int wf) {
        return (wf >= 17 && wf <= 45)
                || wf == 49
                || (wf >= 70 && wf <= 79)
                || (wf >= 90 && wf <= 95)
                || wf == 98 || wf == 99
                || wf == 119 || wf == 121 || wf == 124
                || (wf >= 134 && wf <= 149)
                || (wf >= 151 && wf <= 153)
                || (wf >= 161 && wf <= 163)
                || wf == 198
                || (wf >= 200 && wf <= 236)
                || (wf >= 262 && wf <= 299)
                || (wf >= 352 && wf <= 354)
                || (wf >= 371 && wf <= 390)
                || (wf >= 477 && wf <= 486)
                || (wf >= 500 && wf <= 539);
    }

    private static void playNotificationPattern(HalVibrator hal, float norm, int pulses, int gapMs) {
        int n = Math.min(4, Math.max(2, pulses));
        int[] prims = new int[n];
        float[] weights = new float[n];
        int[] delays = new int[n];
        boolean soft = (sTouchStyle.get() == STYLE_SOFT);
        for (int i = 0; i < n; i++) {
            prims[i] = soft ? PRIM_LOW_TICK : ((i == n - 1) ? PRIM_CLICK : PRIM_TICK);
            weights[i] = (i == n - 1) ? 1.00f : 0.88f;
            delays[i] = (i == 0) ? 0 : gapMs;
        }
        long totalMs = (long) n * (32L + gapMs);
        playComposed(hal, prims, weights, delays, totalMs, norm);
    }

    private static void playRingtoneWaveform(HalVibrator hal, long gen, int wf) {
        switch (wf) {
            case 41: // effect_notification_symphonic
                playRhythmicPattern(hal, gen, 60000L, 1600L,
                        new int[] { PRIM_TICK, PRIM_CLICK, PRIM_QUICK_RISE, PRIM_CLICK },
                        new float[] { 0.72f, 0.88f, 0.95f, 1.00f },
                        new int[] { 0, 140, 140, 220 }, 620L);
                return;
            case 42: // effect_notification_streak
                playRhythmicPattern(hal, gen, 60000L, 1300L,
                        new int[] { PRIM_QUICK_RISE, PRIM_SPIN, PRIM_QUICK_FALL },
                        new float[] { 0.88f, 0.94f, 0.84f },
                        new int[] { 0, 60, 80 }, 460L);
                return;
            case 43: // effect_notification_heartbeat
                playRhythmicPattern(hal, gen, 60000L, 1750L,
                        new int[] { PRIM_CLICK, PRIM_CLICK, PRIM_CLICK, PRIM_CLICK },
                        new float[] { 0.82f, 1.00f, 0.78f, 0.98f },
                        new int[] { 0, 150, 520, 150 }, 950L);
                return;
            case 44: // effect_notification_remind
                playRhythmicPattern(hal, gen, 60000L, 2100L,
                        new int[] { PRIM_LOW_TICK, PRIM_CLICK },
                        new float[] { 0.80f, 0.94f },
                        new int[] { 0, 220 }, 300L);
                return;
            case 45: // effect_notification_rapid
                playRhythmicPattern(hal, gen, 60000L, 1050L,
                        new int[] { PRIM_CLICK, PRIM_TICK, PRIM_CLICK, PRIM_TICK, PRIM_CLICK },
                        new float[] { 0.94f, 0.82f, 0.94f, 0.82f, 1.00f },
                        new int[] { 0, 90, 90, 90, 90 }, 520L);
                return;
            case 135: // effect_ringtone_classic
                playRhythmicPattern(hal, gen, 60000L, 1500L,
                        new int[] { PRIM_SPIN, PRIM_THUD },
                        new float[] { 0.94f, 1.00f },
                        new int[] { 0, 80 }, 560L);
                return;
            default:
                break;
        }
        switch (Math.abs(wf) % 6) {
            case 0:
                playRhythmicPattern(hal, gen, 60000L, 1400L,
                        new int[] { PRIM_LOW_TICK, PRIM_QUICK_RISE, PRIM_CLICK },
                        new float[] { 0.82f, 0.90f, 0.98f },
                        new int[] { 0, 140, 120 }, 520L);
                return;
            case 1:
                playRhythmicPattern(hal, gen, 60000L, 1250L,
                        new int[] { PRIM_CLICK, PRIM_TICK, PRIM_CLICK },
                        new float[] { 0.96f, 0.78f, 0.92f },
                        new int[] { 0, 110, 160 }, 380L);
                return;
            case 2:
                playRhythmicPattern(hal, gen, 60000L, 1850L,
                        new int[] { PRIM_SLOW_RISE, PRIM_THUD },
                        new float[] { 0.86f, 0.96f },
                        new int[] { 0, 90 }, 680L);
                return;
            case 3:
                playRhythmicPattern(hal, gen, 60000L, 1500L,
                        new int[] { PRIM_TICK, PRIM_TICK, PRIM_LOW_TICK, PRIM_CLICK },
                        new float[] { 0.76f, 0.84f, 0.88f, 1.00f },
                        new int[] { 0, 80, 120, 180 }, 480L);
                return;
            case 4:
                playRhythmicPattern(hal, gen, 60000L, 1350L,
                        new int[] { PRIM_QUICK_RISE, PRIM_QUICK_FALL, PRIM_CLICK },
                        new float[] { 0.90f, 0.82f, 0.96f },
                        new int[] { 0, 70, 200 }, 540L);
                return;
            default:
                playRhythmicPattern(hal, gen, 60000L, 1650L,
                        new int[] { PRIM_LOW_TICK, PRIM_LOW_TICK, PRIM_SPIN },
                        new float[] { 0.84f, 0.92f, 0.90f },
                        new int[] { 0, 160, 140 }, 600L);
                return;
        }
    }

    private static void playRhythmicPattern(
            HalVibrator hal, long gen, long totalDurationMs, long periodMs,
            int[] prims, float[] weights, int[] delays, long fallbackMs) {
        long deadlineMs = SystemClock.elapsedRealtime() + totalDurationMs;
        synchronized (LOCK) {
            sMultiBeatActive = true;
            sNeedsExplicitOff = true;
            sActiveUntilMs.set(deadlineMs);
        }
        new RhythmicTask(hal, gen, deadlineMs, periodMs, prims, weights, delays, fallbackMs).run();
    }

    private static void playSingleTouch(
            HalVibrator hal, int prim, float weight, long fallbackMs, float norm) {
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            sMultiBeatActive = false;
            sNeedsExplicitOff = false;
            sLastOneShotStartMs = now;
            sActiveUntilMs.set(now + fallbackMs);
        }
        playBeatNow(hal, 0L, new int[] { prim }, new float[] { weight }, new int[] { 0 }, fallbackMs, norm);
    }

    private static void playSingleTier(
            HalVibrator hal, int tier, int fallbackPrim, float weight, long fallbackMs, float norm) {
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            sMultiBeatActive = false;
            sNeedsExplicitOff = false;
            sLastOneShotStartMs = now;
            sActiveUntilMs.set(now + fallbackMs);
        }
        float lvl = clampAmp(weight * norm);
        if (tryPlaySehTier(tier, lvl)) {
            return;
        }
        playComposeSingle(hal, fallbackPrim, lvl, fallbackMs);
    }

    private static void playComposed(
            HalVibrator hal, int[] prims, float[] weights, int[] delays, long fallbackMs, float norm) {
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            sMultiBeatActive = false;
            sNeedsExplicitOff = (fallbackMs > 120L);
            sLastOneShotStartMs = now;
            sActiveUntilMs.set(now + fallbackMs);
        }
        playBeatNow(hal, 0L, prims, weights, delays, fallbackMs, norm);
    }

    private static void playTimed(HalVibrator hal, long durationMs, float scale) {
        long gen;
        synchronized (LOCK) {
            gen = sGeneration.get();
            sMultiBeatActive = false;
            sNeedsExplicitOff = true;
            sActiveUntilMs.set(SystemClock.elapsedRealtime() + durationMs);
        }
        playContinuousNow(hal, gen, durationMs, scale, 50, null, null);
    }

    private static void playContinuousNow(
            HalVibrator hal, long gen, long durationMs, float baseScale, int frequency,
            int[] curveTimes, int[] curveInts) {
        if (hal == null) {
            return;
        }
        try {
            VibratorInfo info = hal.getInfo();
            if (info != null && info.hasCapability(CAP_COMPOSE_EFFECTS)) {
                int dur = (int) Math.max(20L, Math.min(10000L, durationMs));
                int mid = dur / 2;
                int h1 = sampleCurvePeak(curveTimes, curveInts, 0, mid);
                int h2 = sampleCurvePeak(curveTimes, curveInts, mid, dur);
                int maxPeak = Math.max(h1, h2);

                int[] prims;
                int[] starts;
                int[] ends;

                if (dur <= 45) {
                    prims = new int[] { (frequency >= 65) ? PRIM_CLICK : PRIM_LOW_TICK };
                    starts = new int[] { 0 };
                    ends = new int[] { dur };
                } else if (dur <= 125) {
                    int p = (h2 > h1 * 1.15f && dur >= 90)
                            ? PRIM_QUICK_RISE
                            : (dur >= 95 ? PRIM_SPIN : PRIM_QUICK_FALL);
                    prims = new int[] { p };
                    starts = new int[] { 0 };
                    ends = new int[] { dur };
                } else if (dur <= 200) {
                    int p = (h2 > h1 * 1.20f)
                            ? PRIM_QUICK_RISE
                            : ((h1 > h2 * 1.35f && dur <= 150) ? PRIM_QUICK_FALL : PRIM_SPIN);
                    prims = new int[] { p };
                    starts = new int[] { 0 };
                    ends = new int[] { dur };
                } else if (dur <= 275) {
                    int p2 = (h2 > h1 * 1.25f) ? PRIM_QUICK_RISE : PRIM_QUICK_FALL;
                    prims = new int[] { PRIM_SPIN, p2 };
                    starts = new int[] { 0, mid };
                    ends = new int[] { mid, dur };
                } else if (dur <= 430) {
                    if (dur >= 360 && (h2 >= h1 || maxPeak >= 75)) {
                        prims = new int[] { PRIM_QUICK_RISE, PRIM_THUD };
                        starts = new int[] { 0, 150 };
                        ends = new int[] { 150, dur };
                    } else {
                        prims = new int[] { PRIM_QUICK_RISE, PRIM_SPIN, PRIM_QUICK_FALL };
                        starts = new int[] { 0, 130, 250 };
                        ends = new int[] { 130, 250, dur };
                    }
                } else if (dur <= 650) {
                    if (h2 > h1 * 1.20f) {
                        prims = new int[] { PRIM_SLOW_RISE };
                        starts = new int[] { 0 };
                        ends = new int[] { dur };
                    } else {
                        prims = new int[] { PRIM_QUICK_RISE, PRIM_THUD };
                        starts = new int[] { 0, 150 };
                        ends = new int[] { 150, dur };
                    }
                } else {
                    int[] tmpPrims = new int[MAX_COMPOSE_SIZE];
                    int[] tmpStarts = new int[MAX_COMPOSE_SIZE];
                    int[] tmpEnds = new int[MAX_COMPOSE_SIZE];
                    int count = 0;
                    int cursor = 0;
                    int riseEnd = Math.min(dur, 150);
                    tmpPrims[count] = PRIM_QUICK_RISE;
                    tmpStarts[count] = 0;
                    tmpEnds[count] = riseEnd;
                    count++;
                    cursor = riseEnd;
                    while (count < MAX_COMPOSE_SIZE - 1 && (dur - cursor) >= 360) {
                        int thudEnd = cursor + 300;
                        tmpPrims[count] = PRIM_THUD;
                        tmpStarts[count] = cursor;
                        tmpEnds[count] = thudEnd;
                        count++;
                        cursor = thudEnd;
                    }
                    if (count < MAX_COMPOSE_SIZE - 1 && (dur - cursor) >= 200) {
                        int spinEnd = cursor + 130;
                        tmpPrims[count] = PRIM_SPIN;
                        tmpStarts[count] = cursor;
                        tmpEnds[count] = spinEnd;
                        count++;
                        cursor = spinEnd;
                    }
                    tmpPrims[count] = PRIM_QUICK_FALL;
                    tmpStarts[count] = cursor;
                    tmpEnds[count] = dur;
                    count++;

                    prims = new int[count];
                    starts = new int[count];
                    ends = new int[count];
                    System.arraycopy(tmpPrims, 0, prims, 0, count);
                    System.arraycopy(tmpStarts, 0, starts, 0, count);
                    System.arraycopy(tmpEnds, 0, ends, 0, count);
                }

                float[] weights = new float[prims.length];
                int[] delays = new int[prims.length];
                for (int i = 0; i < prims.length; i++) {
                    int peakPct = sampleCurvePeak(curveTimes, curveInts, starts[i], ends[i]);
                    weights[i] = clampContinuousAmp(baseScale * curvePeakToFactor(peakPct));
                    delays[i] = 0;
                }
                playBeatNow(hal, 0L, prims, weights, delays, durationMs, 1.0f);
                return;
            }

            // Non-compose fallback hosts: timed on() + scheduled AmpTask curve updates.
            int maxCurvePt = 0;
            if (curveInts != null) {
                for (int p = 0; p < curveInts.length; p++) {
                    if (curveInts[p] > maxCurvePt) {
                        maxCurvePt = curveInts[p];
                    }
                }
            }
            float peakFactor = (maxCurvePt > 0)
                    ? Math.max(0.55f, Math.min(1.0f, maxCurvePt / 100f))
                    : 1.0f;
            float startAmp;
            if (curveInts != null && curveInts.length >= 2) {
                int c0 = curveInts[0];
                startAmp = (c0 <= 0)
                        ? clampActiveAmp(Math.max(0.20f, 0.35f * baseScale * peakFactor))
                        : clampActiveAmp(baseScale * Math.max(0.45f, Math.min(1.0f, c0 / 100f)));
            } else {
                startAmp = clampActiveAmp(baseScale);
            }
            playTimedRaw(hal, durationMs, startAmp);

            if (curveTimes != null && curveInts != null && curveTimes.length >= 2) {
                Handler h = getHandler();
                long lastPt = 0L;
                for (int p = 0; p < curveTimes.length; p++) {
                    int pt = curveTimes[p];
                    int pi = curveInts[p];
                    if (pt <= 0 || pt >= durationMs - 15L || (pt - lastPt) < 30L) {
                        continue;
                    }
                    float ptAmp = (pi <= 0)
                            ? 0.14f
                            : clampActiveAmp(baseScale * Math.min(1.0f, Math.max(0.35f, 0.20f + 0.80f * (pi / 100f))));
                    lastPt = pt;
                    h.postDelayed(new AmpTask(hal, gen, ptAmp), pt);
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "playContinuousNow failed", t);
        }
    }

    private static int sampleCurvePeak(int[] curveTimes, int[] curveInts, int startMs, int endMs) {
        if (curveTimes == null || curveInts == null || curveTimes.length == 0 || curveInts.length == 0) {
            return 100;
        }
        int n = Math.min(curveTimes.length, curveInts.length);
        int lo = Math.min(startMs, endMs);
        int hi = Math.max(startMs, endMs);
        int maxVal = Math.max(interpCurveAt(curveTimes, curveInts, n, lo),
                interpCurveAt(curveTimes, curveInts, n, hi));
        for (int i = 0; i < n; i++) {
            int t = curveTimes[i];
            if (t >= lo && t <= hi && curveInts[i] > maxVal) {
                maxVal = curveInts[i];
            }
        }
        return Math.max(0, Math.min(100, maxVal));
    }

    private static int interpCurveAt(int[] curveTimes, int[] curveInts, int n, int targetMs) {
        if (n <= 0) {
            return 100;
        }
        if (targetMs <= curveTimes[0]) {
            return curveInts[0];
        }
        if (targetMs >= curveTimes[n - 1]) {
            return curveInts[n - 1];
        }
        for (int i = 1; i < n; i++) {
            int t1 = curveTimes[i];
            if (targetMs <= t1) {
                int t0 = curveTimes[i - 1];
                int v0 = curveInts[i - 1];
                int v1 = curveInts[i];
                if (t1 <= t0) {
                    return Math.max(v0, v1);
                }
                float frac = (float) (targetMs - t0) / (float) (t1 - t0);
                return Math.round(v0 + (v1 - v0) * frac);
            }
        }
        return curveInts[n - 1];
    }

    private static float curvePeakToFactor(int peakPct) {
        if (peakPct <= 0) {
            return 0.42f;
        }
        double norm = Math.min(100, peakPct) / 100.0d;
        return 0.46f + 0.54f * (float) Math.sqrt(norm);
    }

    private static float clampContinuousAmp(float amp) {
        if (amp <= 0.15f) {
            return 0.15f;
        }
        if (amp >= 1.0f) {
            return 1.0f;
        }
        return amp;
    }

    private static void playTimedRaw(HalVibrator hal, long durationMs, float scale) {
        try {
            if (sInputFfNonConstant) {
                resetSehToConstantMode();
            }
            long stepId = sStepSeq.getAndIncrement();
            long res = hal.on(0L, stepId, durationMs);
            VibratorInfo info = hal.getInfo();
            if (res > 0L && info != null && info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                hal.setAmplitude(clampActiveAmp(scale));
            }
        } catch (Throwable t) {
            Slog.w(TAG, "playTimedRaw failed", t);
        }
    }

    private static void scheduleSequence(
            HalVibrator hal, long gen, Beat[] beats, float norm, long totalDurationMs) {
        synchronized (LOCK) {
            sMultiBeatActive = true;
            sNeedsExplicitOff = true;
            sActiveUntilMs.set(SystemClock.elapsedRealtime() + totalDurationMs);
        }
        Handler h = getHandler();
        for (int i = 0; i < beats.length; i++) {
            Beat b = beats[i];
            if (b.delayFromStartMs <= 0L) {
                playBeatNow(hal, 0L, b.prims, b.weights, b.delays, b.fallbackMs, norm);
            } else {
                h.postDelayed(new BeatTask(hal, gen, b.prims, b.weights, b.delays, b.fallbackMs, norm),
                        b.delayFromStartMs);
            }
        }
    }

    private static void playComposeSingle(HalVibrator hal, int prim, float amp, long fallbackMs) {
        playComposeArray(hal, new int[] { prim }, new float[] { amp }, new int[] { 0 }, 1, fallbackMs, 1.0f);
    }

    private static void playComposeArray(
            HalVibrator hal, int[] prims, float[] weights, int[] delays, int len, long fallbackMs, float scale) {
        try {
            VibratorInfo info = hal.getInfo();
            long stepId = sStepSeq.getAndIncrement();
            if (info != null && info.hasCapability(CAP_COMPOSE_EFFECTS) && len > 0) {
                // Samsung sec-vibrator-aidl multiplies compose() * persistent kernel FF_GAIN;
                // pin FF_GAIN to 100% before every compose() call.
                if (info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                    hal.setAmplitude(1.0f);
                }
                PrimitiveSegment[] segs = new PrimitiveSegment[len];
                for (int i = 0; i < len; i++) {
                    int delay = Math.max(0, Math.min(MAX_PRIM_DELAY_MS, delays[i]));
                    float amp = clampAmp(weights[i] * scale);
                    segs[i] = new PrimitiveSegment(prims[i], amp, delay, 0);
                }
                sInputFfNonConstant = true;
                long res = hal.on(0L, stepId, segs);
                if (res > 0L) {
                    return;
                }
            }
            if (fallbackMs > 0L) {
                if (sInputFfNonConstant) {
                    resetSehToConstantMode();
                }
                long res = hal.on(0L, stepId, fallbackMs);
                if (res > 0L && info != null && info.hasCapability(CAP_AMPLITUDE_CONTROL)) {
                    hal.setAmplitude(clampAmp(scale));
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "playComposeArray failed", t);
        }
    }

    private static void playBeatNow(
            HalVibrator hal, long vibId, int[] prims, float[] weights, int[] delays, long fallbackMs, float scale) {
        try {
            int len = Math.min(prims.length, Math.min(weights.length, Math.min(delays.length, MAX_COMPOSE_SIZE)));
            if (len <= 0) {
                return;
            }
            boolean allTransient = true;
            for (int i = 0; i < len; i++) {
                float lvl = clampAmp(weights[i] * scale);
                if (primToTier(prims[i], lvl) < 0) {
                    allTransient = false;
                    break;
                }
            }
            if (allTransient) {
                float lvl0 = clampAmp(weights[0] * scale);
                int tier0 = primToTier(prims[0], lvl0);
                if (tryPlaySehTier(tier0, lvl0)) {
                    if (len > 1) {
                        long gen = sGeneration.get();
                        long cursorMs = sehDurEstimateMs(tier0, lvl0);
                        Handler h = getHandler();
                        for (int i = 1; i < len; i++) {
                            cursorMs += Math.max(18L, delays[i]);
                            float lvli = clampAmp(weights[i] * scale);
                            int tieri = primToTier(prims[i], lvli);
                            h.postDelayed(new SehTierTask(hal, gen, tieri, prims[i], lvli), cursorMs);
                            cursorMs += sehDurEstimateMs(tieri, lvli);
                        }
                    }
                    return;
                }
            }
            playComposeArray(hal, prims, weights, delays, len, fallbackMs, scale);
        } catch (Throwable t) {
            Slog.w(TAG, "playBeatNow failed", t);
        }
    }

    private static void stopVibrationInternal(HalVibrator hal) {
        try {
            boolean callHalOff;
            synchronized (LOCK) {
                boolean wasMultiOrExplicit = sMultiBeatActive || sNeedsExplicitOff;
                long elapsed = SystemClock.elapsedRealtime() - sLastOneShotStartMs;
                callHalOff = wasMultiOrExplicit || elapsed > 36L;
                cancelPendingOnlyLocked();
                sMultiBeatActive = false;
                sNeedsExplicitOff = false;
                sActiveUntilMs.set(0L);
                resetHeStreamStateLocked();
            }
            HalVibrator target = resolveHal(hal);
            if (target != null && callHalOff) {
                target.off();
            }
        } catch (Throwable t) {
            Slog.w(TAG, "stopVibrationInternal failed", t);
        }
    }

    private static void completeOffInternal(HalVibrator hal) {
        try {
            synchronized (LOCK) {
                if (!sMultiBeatActive && !sNeedsExplicitOff) {
                    return;
                }
                cancelPendingOnlyLocked();
                sMultiBeatActive = false;
                sNeedsExplicitOff = false;
                sActiveUntilMs.set(0L);
                resetHeStreamStateLocked();
            }
            HalVibrator target = resolveHal(hal);
            if (target != null) {
                target.off();
            }
        } catch (Throwable t) {
            Slog.w(TAG, "completeOffInternal failed", t);
        }
    }

    private static long startFreshLocked() {
        synchronized (LOCK) {
            long gen = cancelPendingOnlyLocked();
            boolean stopActive = sMultiBeatActive || sNeedsExplicitOff;
            sMultiBeatActive = false;
            sNeedsExplicitOff = false;
            resetHeStreamStateLocked();
            if (stopActive) {
                HalVibrator hal = sLastHal;
                if (hal != null) {
                    try {
                        hal.off();
                    } catch (Throwable ignored) {
                    }
                }
            }
            return gen;
        }
    }

    private static long cancelPendingOnlyLocked() {
        long gen = sGeneration.incrementAndGet();
        Handler h = sHandler;
        if (h != null) {
            h.removeCallbacksAndMessages(null);
        }
        return gen;
    }

    private static void resetHeStreamStateLocked() {
        sHeStreamPid = -1;
        sHeStreamSeq = -1;
        sHeStreamStartMs = 0L;
        sHeStreamGen = -1L;
    }

    private static boolean isCurrentlyActive(HalVibrator hal) {
        long until = sActiveUntilMs.get();
        if (until > 0L && SystemClock.elapsedRealtime() < until) {
            return true;
        }
        if (hal != null) {
            try {
                return hal.isVibrating();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static int getEffectiveTouchVmax() {
        synchronized (SETTINGS_LOCK) {
            if (sSettingsUnavailable) {
                return sDefaultVmax.get();
            }
            if (!sSettingsInit) {
                sSettingsInit = true;
                try {
                    Field f = VibratorManagerServiceExtImpl.class.getDeclaredField("mContext");
                    f.setAccessible(true);
                    Class<?> ctxCls = Class.forName("android.content.Context");
                    Method getCr = ctxCls.getMethod("getContentResolver");
                    Class<?> crCls = Class.forName("android.content.ContentResolver");
                    Class<?> binderCls = Class.forName("android.os.Binder");
                    Method clearId = binderCls.getMethod("clearCallingIdentity");
                    Method restoreId = binderCls.getMethod("restoreCallingIdentity", long.class);
                    Class<?> sysCls = Class.forName("android.provider.Settings$System");
                    Method getIntForUser = null;
                    try {
                        getIntForUser = sysCls.getMethod(
                                "getIntForUser", crCls, String.class, int.class, int.class);
                    } catch (Throwable ignored) {
                    }
                    Method getInt = sysCls.getMethod("getInt", crCls, String.class, int.class);
                    sExtContextField = f;
                    sGetContentResolverMethod = getCr;
                    sClearCallingIdentityMethod = clearId;
                    sRestoreCallingIdentityMethod = restoreId;
                    sSettingsGetIntForUserMethod = getIntForUser;
                    sSettingsGetIntMethod = getInt;
                } catch (Throwable ignored) {
                    sSettingsUnavailable = true;
                    return sDefaultVmax.get();
                }
            }
        }
        try {
            VibratorManagerServiceExtImpl ext = VibratorManagerServiceExtImpl.getInstance(null);
            if (ext == null || sExtContextField == null) {
                return sDefaultVmax.get();
            }
            Object ctx = sExtContextField.get(ext);
            if (ctx == null) {
                return sDefaultVmax.get();
            }
            Object cr = sGetContentResolverMethod.invoke(ctx);
            if (cr == null) {
                return sDefaultVmax.get();
            }
            long token = ((Long) sClearCallingIdentityMethod.invoke(null)).longValue();
            try {
                int val = -1;
                if (sSettingsGetIntForUserMethod != null) {
                    val = ((Integer) sSettingsGetIntForUserMethod.invoke(
                            null, cr, SETTINGS_KEY_TOUCH_INTENSITY,
                            Integer.valueOf(-1), Integer.valueOf(-2))).intValue();
                    if (val < MIN_TOUCH_VMAX) {
                        val = ((Integer) sSettingsGetIntForUserMethod.invoke(
                                null, cr, SETTINGS_KEY_TOUCH_INTENSITY,
                                Integer.valueOf(-1), Integer.valueOf(0))).intValue();
                    }
                } else if (sSettingsGetIntMethod != null) {
                    val = ((Integer) sSettingsGetIntMethod.invoke(
                            null, cr, SETTINGS_KEY_TOUCH_INTENSITY,
                            Integer.valueOf(-1))).intValue();
                }
                if (val >= MIN_TOUCH_VMAX && val <= MAX_VMAX) {
                    sDefaultVmax.set(val);
                    return val;
                }
            } finally {
                sRestoreCallingIdentityMethod.invoke(null, Long.valueOf(token));
            }
        } catch (Throwable ignored) {
        }
        return sDefaultVmax.get();
    }

    private static float toNormScale(int strength) {
        int s = (strength > 0) ? strength : getEffectiveTouchVmax();
        float x = Math.max(0.04f, Math.min(1.0f, (float) s / (float) MAX_VMAX));
        return clampAmp(0.05f + 0.95f * (float) Math.pow(x, 1.50d));
    }

    private static float toHeIntensityScale(int intensity) {
        if (intensity <= 0) {
            return 0f;
        }
        float x = Math.min(100, intensity) / 100f;
        return 0.38f + 0.62f * (float) Math.sqrt(x);
    }

    private static float clampAmp(float amp) {
        if (amp <= 0.05f) {
            return 0.05f;
        }
        if (amp >= 1.0f) {
            return 1.0f;
        }
        return amp;
    }

    private static float clampActiveAmp(float amp) {
        if (amp <= 0.14f) {
            return 0.14f;
        }
        if (amp >= 1.0f) {
            return 1.0f;
        }
        return amp;
    }

    private static Handler getHandler() {
        Handler h = sHandler;
        if (h == null) {
            synchronized (LOCK) {
                h = sHandler;
                if (h == null) {
                    HandlerThread ht = new HandlerThread(TAG, Process.THREAD_PRIORITY_URGENT_DISPLAY);
                    ht.start();
                    Looper looper = ht.getLooper();
                    h = new Handler(looper);
                    sHandler = h;
                }
            }
        }
        return h;
    }
}
