import android.os.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * OneOS (ColorOS): Bridges OPPO's vendor.oplus.hardware.urcc.IUrcc/default (UAH/URCC)
 * to Samsung's vendor.samsung.hardware.hyper.ISehHyPer/default DVFS/EMS HAL on Exynos hosts.
 *
 * All ISehHyPer IPC and sysfs thermal/backlight checks execute asynchronously on a dedicated
 * single-threaded workerHandler so synchronous URCC callers (Launcher, SystemUI, WM) never block.
 * Boosts focus on GPU/TA headroom for blur transitions without disabling CPU LPM or spamming touch events.
 */
public final class OneOSUrccBridge {
    private static final String SERVICE_NAME = "vendor.oplus.hardware.urcc.IUrcc/default";
    private static final String DESCRIPTOR = "vendor.oplus.hardware.urcc.IUrcc";
    private static final int INTERFACE_VERSION = 1;
    private static final String INTERFACE_HASH = "cae43655eaf0af39cbb6d273c5e2206eebe33a10";

    private static final int TX_URCC_INIT = Binder.FIRST_CALL_TRANSACTION; // 1
    private static final int TX_RES_CTL_REQUEST = Binder.FIRST_CALL_TRANSACTION + 1; // 2
    private static final int TX_RES_CTL_RELEASE = Binder.FIRST_CALL_TRANSACTION + 2; // 3
    private static final int TX_RES_STATE_REQUEST = Binder.FIRST_CALL_TRANSACTION + 3; // 4
    private static final int TX_RES_LISTENING_REGISTER = Binder.FIRST_CALL_TRANSACTION + 4; // 5
    private static final int TX_RES_LISTENING_UNREGISTER = Binder.FIRST_CALL_TRANSACTION + 5; // 6
    private static final int TX_PROPERTY_GET = Binder.FIRST_CALL_TRANSACTION + 6; // 7
    private static final int TX_PROPERTY_SET = Binder.FIRST_CALL_TRANSACTION + 7; // 8
    private static final int TX_THERMAL_LISTENING_REGISTER = Binder.FIRST_CALL_TRANSACTION + 8; // 9
    private static final int TX_THERMAL_LISTENING_UNREGISTER = Binder.FIRST_CALL_TRANSACTION + 9; // 10
    private static final int TX_UAH_NOTIFY_EXT = Binder.FIRST_CALL_TRANSACTION + 10; // 11
    private static final int TX_SET_RELATED_SYS_INFO = Binder.FIRST_CALL_TRANSACTION + 11; // 12
    private static final int TX_URCC_RULE_CTL = Binder.FIRST_CALL_TRANSACTION + 12; // 13
    private static final int TX_UAH_RES_CTL_REQUEST_BYPASS = Binder.FIRST_CALL_TRANSACTION + 13; // 14 (oneway)
    private static final int TX_GET_INTERFACE_HASH = Binder.FIRST_CALL_TRANSACTION + 16777213; // 16777214
    private static final int TX_GET_INTERFACE_VERSION = Binder.FIRST_CALL_TRANSACTION + 16777214; // 16777215

    // OPPO vendor.oplus.hardware.charger.ICharger V12 (exact ABI from ColorOS 17 oplus-services/services)
    static final String CHARGER_SERVICE_NAME = "vendor.oplus.hardware.charger.ICharger/default";
    static final String CHARGER_DESCRIPTOR = "vendor.oplus.hardware.charger.ICharger";
    static final int CHARGER_INTERFACE_VERSION = 12;
    static final String CHARGER_INTERFACE_HASH = "868f0bbef40e886a9d0f2c16520c828858cc2980";
    static final int CHARGER_TX_MAX = 134;
    static final int CH_TX_GET_BATT_AUTH = 5;
    static final int CH_TX_GET_BATT_SHORT_IC_OTP = 9;
    static final int CH_TX_GET_VOLTAGE_NOW = 12;
    static final int CH_TX_GET_AC_ONLINE = 26;
    static final int CH_TX_GET_CURRENT_NOW = 28;
    static final int CH_TX_GET_BATTERY_FCC = 29;
    static final int CH_TX_GET_BATTERY_HMAC = 30;
    static final int CH_TX_GET_BATTERY_LEVEL = 31;
    static final int CH_TX_GET_BATTERY_NOTIFY = 32;
    static final int CH_TX_GET_BATTERY_RM = 35;
    static final int CH_TX_GET_BATTERY_SHORT_STATUS = 37;
    static final int CH_TX_GET_BATTERY_STATUS = 38;
    static final int CH_TX_GET_BATTERY_TEMP = 39;
    static final int CH_TX_GET_USB_ONLINE = 48;
    static final int CH_TX_GET_UISOH = 58;
    static final int CH_TX_GET_WIRELESS_ONLINE = 68;
    static final int CH_TX_GET_WIRELESS_TX_ENABLE = 73;
    static final int CH_TX_TEST_KIT_FEATURE_TEST = 108;
    static final int CH_TX_GET_CHG_CONFIG = 128;

    // Samsung vendor.samsung.hardware.hyper.ISehHyPer V2
    private static final String HYPER_SERVICE = "vendor.samsung.hardware.hyper.ISehHyPer/default";
    private static final String HYPER_DESC = "vendor.samsung.hardware.hyper.ISehHyPer";
    private static final int HYPER_TX_RELEASE = 2;
    private static final int HYPER_TX_GET_SUPP_FREQ = 3;
    private static final int HYPER_TX_CHECK_HINT = 7;
    private static final int HYPER_TX_CHECK_RES = 8;
    private static final int HYPER_TX_ACQUIRE_WITH_PROC = 9;

    // Samsung SemDvfsManager resource IDs and constants
    private static final int RES_CPU_MIN = 0x12001001;
    private static final int RES_GPU_MIN = 0x20001001;
    private static final int RES_BUS_MIN = 0x30001001;
    private static final int RES_LPM_DISABLE = 0x10003000; // Kept only for probe logging; never acquired
    private static final int RES_TA_BOOST = 0x41001003;
    private static final int RES_TIMEOUT = -0x1000000;
    private static final int RES_UID = -0xf00000;
    private static final int HINT_NONE = -999;
    private static final int HINT_GESTURE_HRR = 23;

    // OPPO UAH / URCC direct resource IDs (from UAHResourceConstants)
    private static final int UAH_RES_CPU_MIN_SILVER = 0x1010010;
    private static final int UAH_RES_CPU_MIN_GOLD = 0x1010020;
    private static final int UAH_RES_CPU_MIN_PRIME = 0x1010030;
    private static final int UAH_RES_GPU_MIN_MHZ = 0x10200c0;

    // OPPO RULE_CTRL sources (from UAHPerfConstants / UAHAdaptHelper)
    private static final int RULE_SCREEN_STATUS = 1;
    private static final int RULE_POWERSAVE_MODE = 3;
    private static final int RULE_SUPERPOWERSAVE_MODE = 6;
    private static final int RULE_POWER_MODE = 200;

    private static final int TIER_NONE = 0;
    private static final int TIER_LAUNCH = 1;
    private static final int TIER_ANIM = 2;
    private static final int TIER_SCROLL = 3;
    private static final int TIER_DIRECT = 4;

    private static final int TOKEN_BASE = 7100; // Tokens 7101..7104 for tiers 1..4, 7105 for HRR hint, 7106 for screenrec
    private static final int TOKEN_HRR = 7105;
    private static final int TOKEN_SCREENREC = 7106;
    private static final int MAX_ACTIVE_HANDLES = 512;

    // 0.5.62 (owner, A36 ColorOS: unlock and app open/close janky with blur on): the GPU shares below were
    // sized for Exynos' Xclipse/Mali. On an Adreno (A36: Adreno 710, 1010 MHz max) 58 % is 600 MHz, where
    // ColorOS's blurred keyguard/launch frames took 15-17 ms of GPU time (SystemUI gfxinfo 12-07), twice the
    // 8.3 ms a 120 Hz frame has. Qualcomm hosts ask for the upper steps instead, only while a boost lasts.
    private static final boolean ADRENO = new File("/sys/class/kgsl/kgsl-3d0").exists();
    private static final int TEMP_CPU_CUTOFF_DECIC = 395;   // Drop sustained CPU min-freq boost >= 39.5 C battery
    private static final int TEMP_PAUSE_CUTOFF_DECIC = 430; // Pause all HyPer boosts >= 43.0 C battery
    private static final int TEMP_SCREENREC_CPU_CUTOFF_DECIC = 405; // Keep light CPU floor during recording < 40.5 C
    private static final int DISPLAY_TYPE_VIRTUAL = 5;
    private static final String LHBM_SYSFS_PATH = "/sys/class/lcd/panel/local_hbm";

    private final int myPid = android.os.Process.myPid();
    // Nanosecond lock guarding only in-memory bookkeeping; never held across Binder IPC or file I/O.
    private final Object handleLock = new Object();
    // Dedicated lock guarding cached Samsung battery sysfs snapshot for ICharger/default.
    private final Object chargerLock = new Object();

    // Dispatcher & lock-free runtime flags
    private volatile Handler workerHandler;
    private volatile Runnable housekeepingTask;
    private volatile boolean screenOn = true;
    private volatile boolean powerSave = false;
    private volatile boolean thermalDisabled = false;
    private volatile boolean backlightOff = false;
    private volatile int seenEventsSize = 0;
    private volatile int seenResourcesSize = 0;

    // Bookkeeping state (guarded strictly by handleLock)
    private int nextHandle = 1;
    private final Map<Integer, HandleEntry> activeHandles = new HashMap<>();
    private long boostedCount = 0L;
    private long skippedCount = 0L;
    private long releasedCount = 0L;
    private final Set<Integer> seenEvents = new HashSet<>();
    private final Set<Integer> seenResources = new HashSet<>();

    // Cached Samsung power_supply readings for ICharger/default (guarded strictly by chargerLock)
    private long lastChargerSnapMs = 0L;
    private int cachedBattLevel = 50;
    private int cachedBattVoltMv = 4000;
    private int cachedBattCurrMa = 0;
    private int cachedBattTempDeciC = 300;
    private int cachedBattFccMah = 0;
    private int cachedUiSoh = 0;
    private int cachedAcOnline = 0;
    private int cachedUsbOnline = 0;
    private int cachedWlsOnline = 0;
    private String cachedBattStatus = "Discharging";
    private long chargerCallCount = 0L;

    // Worker-only state (accessed strictly before addService and on workerHandler)
    private IBinder hyper;
    private int[] cpuTable;
    private int[] gpuTable;
    private int[] busTable;
    private boolean hasLpm;
    private boolean hasTaBoost;
    private boolean hasHintHrr;
    private final long[] tierDeadlines = new long[6]; // indexed 1..5
    private long directCpuMinKhz = 0L;
    private long directGpuMinKhz = 0L;
    private long lastScreenReadMs = 0L;
    private boolean cachedBacklightOn = true;
    private long lastTempReadMs = 0L;
    private int cachedTempDeciC = 300;
    private int acquireErrCount = 0;
    private FileObserver lhbmObserver;
    private volatile boolean lhbmCheckPending = false;
    private long lastLhbmBoostMs = 0L;
    private int lastLhbmVal = 0;
    private boolean screenRecActive = false;
    private long lastScreenRecLogMs = 0L;
    private long lastDisplayPollMs = 0L;
    private volatile long lastRecorderEventMs = 0L;
    private IBinder cachedDisplayBinder;
    private Object cachedDisplayMgr;
    private Method mGetDisplayIdsBool;
    private Method mGetDisplayIdsNoArg;
    private Method mGetDisplayInfo;
    private Field fDisplayInfoType;

    private static final class HandleEntry {
        final int tier;
        final long expiresAtMs;

        HandleEntry(int tier, long expiresAtMs) {
            this.tier = tier;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class ParsedRequest {
        int tier = TIER_NONE;
        int eventId = -1;
        int directResId = 0;
        int clientHandle = 0;
        int parcelType = 0;
        long cpuMinKhz = 0;
        long gpuMinKhz = 0;
        long durationMs = 0;
        boolean screenoffSupport = false;
        boolean isWakeEvent = false;
        boolean isFodBoost = false;
        String pkgName = null;
        String identity = null;
        final int[] rawEvents = new int[8];
        int rawEventCount = 0;
        final int[] rawResources = new int[8];
        int rawResCount = 0;

        void addRawEvent(int id) {
            if (rawEventCount < rawEvents.length) {
                rawEvents[rawEventCount++] = id;
            }
        }

        void addRawRes(int id) {
            if (rawResCount < rawResources.length) {
                rawResources[rawResCount++] = id;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "--touch".equals(args[0])) {
            touchMain(args.length > 1 ? args[1] : "");
            return;
        }
        final String stopFlag = args.length > 0 ? args[0] : "";
        final OneOSUrccBridge bridge = new OneOSUrccBridge();
        bridge.probeHyper();
        bridge.refreshHostFlagsOnWorker(SystemClock.uptimeMillis());

        Looper.prepareMainLooper();
        final Handler h = new Handler(Looper.myLooper());
        bridge.workerHandler = h;
        bridge.startLhbmObserver();

        final Binder serviceBinder = bridge.newUrccBinder();
        markVintfStability(serviceBinder);

        final Class<?> sm = Class.forName("android.os.ServiceManager");
        final Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
        final Method check = sm.getMethod("checkService", String.class);

        add.invoke(null, SERVICE_NAME, serviceBinder, Boolean.FALSE, Integer.valueOf(1));
        if (check.invoke(null, SERVICE_NAME) == null) {
            throw new IllegalStateException("addService " + SERVICE_NAME + " did not take");
        }

        log("READY " + SERVICE_NAME + " uid=" + android.os.Process.myUid() + " pid=" + bridge.myPid
                + " cpuMax=" + maxOf(bridge.cpuTable) + " gpuMax=" + maxOf(bridge.gpuTable)
                + " busMax=" + maxOf(bridge.busTable) + " lpm=" + bridge.hasLpm
                + " ta=" + bridge.hasTaBoost + " hrr=" + bridge.hasHintHrr
                + " battTemp=" + bridge.cachedTempDeciC);

        // Co-host vendor.oplus.hardware.charger.ICharger/default inside the same daemon (zero extra JVM)
        // so ColorOS OplusBatteryService / ChargeHelper / BatteryMessageHelper / GuardElf / UsbDevice
        // stop hammering ServiceManager with failed ICharger lookups every few seconds.
        final boolean enableCharger = !"0".equals(System.getenv("ONEOS_GUEST_CHARGER_BRIDGE"));
        Binder chgBinderTmp = null;
        if (enableCharger) {
            try {
                if (check.invoke(null, CHARGER_SERVICE_NAME) == null) {
                    Binder cb = bridge.newChargerBinder();
                    markVintfStability(cb);
                    add.invoke(null, CHARGER_SERVICE_NAME, cb, Boolean.FALSE, Integer.valueOf(1));
                    if (check.invoke(null, CHARGER_SERVICE_NAME) != null) {
                        chgBinderTmp = cb;
                        bridge.warmChargerStaticInfo();
                        log("CHARGER_READY " + CHARGER_SERVICE_NAME + " soh=" + bridge.cachedUiSoh
                                + " fcc=" + bridge.cachedBattFccMah + " temp=" + bridge.cachedTempDeciC);
                    } else {
                        log("CHARGER_SKIP " + CHARGER_SERVICE_NAME + " addService did not take");
                    }
                } else {
                    log("CHARGER_SKIP " + CHARGER_SERVICE_NAME + " already registered by vendor");
                }
            } catch (Throwable t) {
                log("CHARGER_SKIP " + CHARGER_SERVICE_NAME + " err=" + t);
            }
        }
        final Binder chargerBinder = chgBinderTmp;

        final Runnable housekeeping = new Runnable() {
            private int tick = 0;

            @Override
            public void run() {
                if (!stopFlag.isEmpty() && new File(stopFlag).exists()) {
                    bridge.shutdownOnWorker();
                    long b, r, s, c;
                    synchronized (bridge.handleLock) {
                        b = bridge.boostedCount;
                        r = bridge.releasedCount;
                        s = bridge.skippedCount;
                    }
                    synchronized (bridge.chargerLock) {
                        c = bridge.chargerCallCount;
                    }
                    log("EXIT stop flag " + stopFlag + " boosted=" + b + " released=" + r
                            + " skipped=" + s + " chargerCalls=" + c);
                    System.exit(0);
                }
                tick++;
                bridge.cleanupExpiredHandles();
                long now = SystemClock.uptimeMillis();
                bridge.refreshHostFlagsOnWorker(now);
                bridge.pollScreenRecordingOnWorker(now);
                boolean activeHandlesNonEmpty = !bridge.isActiveHandlesEmpty();
                boolean recentRecorder = bridge.lastRecorderEventMs > 0L && (now - bridge.lastRecorderEventMs <= 12000L);
                boolean asleepIdle = (!bridge.screenOn || bridge.backlightOff)
                        && !bridge.screenRecActive && !activeHandlesNonEmpty;
                if (asleepIdle || (tick % 5 == 0)) {
                    try {
                        if (check.invoke(null, SERVICE_NAME) == null) {
                            add.invoke(null, SERVICE_NAME, serviceBinder, Boolean.FALSE, Integer.valueOf(1));
                            log("REREGISTERED " + SERVICE_NAME);
                        }
                        if (chargerBinder != null && check.invoke(null, CHARGER_SERVICE_NAME) == null) {
                            add.invoke(null, CHARGER_SERVICE_NAME, chargerBinder, Boolean.FALSE, Integer.valueOf(1));
                            log("REREGISTERED " + CHARGER_SERVICE_NAME);
                        }
                    } catch (Throwable t) {
                        log("recheck failed: " + t);
                    }
                }
                long nextDelayMs = asleepIdle
                        ? 30000L
                        : ((bridge.screenRecActive || activeHandlesNonEmpty || recentRecorder) ? 2000L : 5000L);
                h.postDelayed(this, nextDelayMs);
            }
        };
        bridge.housekeepingTask = housekeeping;
        h.postDelayed(housekeeping, 2000L);
        Looper.loop();
    }

    // 0.5.77 (owner, A36 OriginOS: "we need the cpu or touch booster ColorOS has, for vivo too"): OriginOS asks
    // vivo's own HAL (vendor.vivo.hardware.vperf@1.0::IVPerf) and MediaTek's power HAL for its touch, scroll and
    // launch boosts; a Galaxy has neither, so it never got one. Touch mode serves no service: it reads the host's
    // touchscreen (evdev, read only, no grab) and asks Samsung's HyPer for the same tiers ColorOS's URCC gets:
    // a finger down = animation tier (taps open apps), moving = scroll tier renewed while it moves, lift = animation
    // tier (the fling or the closing animation). The thermal, power-save and screen-off rules of applyBoostOnWorker hold.
    private static void touchMain(final String stopFlag) throws Exception {
        final OneOSUrccBridge bridge = new OneOSUrccBridge();
        bridge.probeHyper();
        bridge.refreshHostFlagsOnWorker(SystemClock.uptimeMillis());
        Looper.prepareMainLooper();
        final Handler h = new Handler(Looper.myLooper());
        bridge.workerHandler = h;
        final String dev = findTouchscreen();
        log("TOUCH_READY dev=" + dev + " cpuMax=" + maxOf(bridge.cpuTable) + " gpuMax=" + maxOf(bridge.gpuTable)
                + " battTemp=" + bridge.cachedTempDeciC);
        if (dev == null) {
            log("TOUCH_EXIT no touchscreen with multitouch positions");
            return;
        }
        final Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                bridge.readTouch(dev);
            }
        }, "OneOSTouchBoost");
        reader.setDaemon(true);
        reader.start();
        final Runnable housekeeping = new Runnable() {
            @Override
            public void run() {
                if (!stopFlag.isEmpty() && new File(stopFlag).exists()) {
                    bridge.shutdownOnWorker();
                    long b, s;
                    synchronized (bridge.handleLock) {
                        b = bridge.boostedCount;
                        s = bridge.skippedCount;
                    }
                    log("TOUCH_EXIT stop flag " + stopFlag + " boosted=" + b + " skipped=" + s);
                    System.exit(0);
                }
                bridge.cleanupExpiredHandles();
                bridge.refreshHostFlagsOnWorker(SystemClock.uptimeMillis());
                h.postDelayed(this, (!bridge.screenOn || bridge.backlightOff) ? 15000L : 3000L);
            }
        };
        bridge.housekeepingTask = housekeeping;
        h.postDelayed(housekeeping, 2000L);
        Looper.loop();
    }

    // The input device whose abs capabilities have ABS_MT_POSITION_X (0x35), touchscreen by name first.
    static String findTouchscreen() {
        File[] evs = new File("/sys/class/input").listFiles();
        if (evs == null) return null;
        String fallback = null;
        for (File e : evs) {
            String n = e.getName();
            if (!n.startsWith("event")) continue;
            String caps = readStringFile(new File(e, "device/capabilities/abs"), "").trim();
            if (caps.isEmpty()) continue;
            String[] words = caps.split("\\s+");
            long low;
            try {
                low = Long.parseUnsignedLong(words[words.length - 1], 16);
            } catch (NumberFormatException x) {
                continue;
            }
            if ((low & (1L << 0x35)) == 0) continue;
            String name = readStringFile(new File(e, "device/name"), "").toLowerCase(java.util.Locale.ROOT);
            if (name.contains("touch")) return "/dev/input/" + n;
            if (fallback == null) fallback = "/dev/input/" + n;
        }
        return fallback;
    }

    private void readTouch(String dev) {
        final byte[] ev = new byte[24]; // struct input_event on arm64: timeval 16, type 2, code 2, value 4
        boolean down = false;
        long lastMoveBoostMs = 0L;
        try (java.io.FileInputStream in = new java.io.FileInputStream(dev)) {
            while (true) {
                int off = 0;
                while (off < ev.length) {
                    int r = in.read(ev, off, ev.length - off);
                    if (r < 0) {
                        log("TOUCH_EXIT end of " + dev);
                        return;
                    }
                    off += r;
                }
                int type = (ev[16] & 0xff) | ((ev[17] & 0xff) << 8);
                int code = (ev[18] & 0xff) | ((ev[19] & 0xff) << 8);
                int value = (ev[20] & 0xff) | ((ev[21] & 0xff) << 8) | ((ev[22] & 0xff) << 16) | (ev[23] << 24);
                if (type == 1 && code == 0x14a) { // EV_KEY BTN_TOUCH
                    if (value == 1 && !down) {
                        down = true;
                        lastMoveBoostMs = SystemClock.uptimeMillis();
                        postTouchBoost(TIER_ANIM, 450);
                    } else if (value == 0 && down) {
                        down = false;
                        postTouchBoost(TIER_ANIM, 450);
                    }
                } else if (type == 3 && (code == 0x35 || code == 0x36) && down) { // ABS_MT_POSITION_X/Y
                    long now = SystemClock.uptimeMillis();
                    if (now - lastMoveBoostMs >= 150L) {
                        lastMoveBoostMs = now;
                        postTouchBoost(TIER_SCROLL, 250);
                    }
                }
            }
        } catch (Throwable t) {
            log("TOUCH_EXIT " + dev + " err=" + t);
        }
    }

    private void postTouchBoost(int tier, int durationMs) {
        if (powerSave || thermalDisabled || !screenOn || backlightOff) {
            incSkipped();
            return;
        }
        final Handler wh = workerHandler;
        if (wh == null) return;
        final ParsedRequest req = new ParsedRequest();
        req.tier = tier;
        req.durationMs = durationMs;
        final int timeoutMs = clampTimeout(tier, durationMs);
        final long expiresAtMs = SystemClock.uptimeMillis() + timeoutMs;
        allocHandle(tier, expiresAtMs, 0);
        final long curBoosted = incBoosted();
        wh.post(new Runnable() {
            @Override
            public void run() {
                applyBoostOnWorker(req, timeoutMs, expiresAtMs, curBoosted);
            }
        });
    }

    private Binder newUrccBinder() {
        return new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code == INTERFACE_TRANSACTION) {
                    if (reply != null) reply.writeString(DESCRIPTOR);
                    return true;
                }
                switch (code) {
                    case TX_URCC_INIT:
                        data.enforceInterface(DESCRIPTOR);
                        if (reply != null) reply.writeNoException();
                        return true;
                    case TX_RES_CTL_REQUEST: {
                        data.enforceInterface(DESCRIPTOR);
                        ParsedRequest req = readRequestParcel(data);
                        int h = handleRequest(req, false);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(h);
                        }
                        return true;
                    }
                    case TX_RES_CTL_RELEASE: {
                        data.enforceInterface(DESCRIPTOR);
                        int handle = data.readInt();
                        releaseHandle(handle);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    }
                    case TX_RES_STATE_REQUEST:
                        data.enforceInterface(DESCRIPTOR);
                        skipTypedObject(data);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0); // empty UrccRequestData[]
                        }
                        return true;
                    case TX_RES_LISTENING_REGISTER:
                        data.enforceInterface(DESCRIPTOR);
                        skipTypedObject(data);
                        data.readStrongBinder();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(allocHandle(TIER_NONE, 0L, 0));
                        }
                        return true;
                    case TX_RES_LISTENING_UNREGISTER:
                    case TX_THERMAL_LISTENING_UNREGISTER:
                        data.enforceInterface(DESCRIPTOR);
                        data.readInt();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    case TX_PROPERTY_GET:
                        data.enforceInterface(DESCRIPTOR);
                        data.readString();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeString("");
                        }
                        return true;
                    case TX_PROPERTY_SET:
                        data.enforceInterface(DESCRIPTOR);
                        data.readString();
                        data.readString();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    case TX_THERMAL_LISTENING_REGISTER:
                        data.enforceInterface(DESCRIPTOR);
                        data.createIntArray();
                        data.readStrongBinder();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(allocHandle(TIER_NONE, 0L, 0));
                        }
                        return true;
                    case TX_UAH_NOTIFY_EXT: {
                        data.enforceInterface(DESCRIPTOR);
                        int src = data.readInt();
                        int type = data.readInt();
                        data.createIntArray();
                        onRuleOrNotify(src, type);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    }
                    case TX_SET_RELATED_SYS_INFO:
                        data.enforceInterface(DESCRIPTOR);
                        data.readInt();
                        data.createByteArray();
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    case TX_URCC_RULE_CTL: {
                        data.enforceInterface(DESCRIPTOR);
                        int src = data.readInt();
                        int type = data.readInt();
                        skipTypedArray(data);
                        onRuleOrNotify(src, type);
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(0);
                        }
                        return true;
                    }
                    case TX_UAH_RES_CTL_REQUEST_BYPASS: {
                        data.enforceInterface(DESCRIPTOR);
                        ParsedRequest req = readRequestParcel(data);
                        handleRequest(req, true);
                        return true;
                    }
                    case TX_GET_INTERFACE_VERSION:
                        if (data != null && data.dataAvail() > 0) {
                            data.enforceInterface(DESCRIPTOR);
                        }
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeInt(INTERFACE_VERSION);
                        }
                        return true;
                    case TX_GET_INTERFACE_HASH:
                        if (data != null && data.dataAvail() > 0) {
                            data.enforceInterface(DESCRIPTOR);
                        }
                        if (reply != null) {
                            reply.writeNoException();
                            reply.writeString(INTERFACE_HASH);
                        }
                        return true;
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            }
        };
    }

    private Binder newChargerBinder() {
        return new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code == INTERFACE_TRANSACTION) {
                    if (reply != null) reply.writeString(CHARGER_DESCRIPTOR);
                    return true;
                }
                if (code == TX_GET_INTERFACE_VERSION) {
                    if (data != null && data.dataAvail() > 0) {
                        data.enforceInterface(CHARGER_DESCRIPTOR);
                    }
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeInt(CHARGER_INTERFACE_VERSION);
                    }
                    return true;
                }
                if (code == TX_GET_INTERFACE_HASH) {
                    if (data != null && data.dataAvail() > 0) {
                        data.enforceInterface(CHARGER_DESCRIPTOR);
                    }
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeString(CHARGER_INTERFACE_HASH);
                    }
                    return true;
                }
                if (code < 1 || code > CHARGER_TX_MAX) {
                    return super.onTransact(code, data, reply, flags);
                }
                data.enforceInterface(CHARGER_DESCRIPTOR);
                long now = SystemClock.uptimeMillis();
                if (code == CH_TX_TEST_KIT_FEATURE_TEST) {
                    incChargerCalls();
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeInt(0); // null testKitFeatureTestResult
                    }
                    return true;
                }
                if (code == CH_TX_GET_CHG_CONFIG) {
                    int type = data.readInt();
                    String sub = data.readString();
                    int caller = data.readInt();
                    int rm = 2350;
                    int fcc = 4700;
                    synchronized (chargerLock) {
                        chargerCallCount++;
                        if (type == 30) {
                            refreshChargerSnapshotLocked(now);
                            fcc = cachedBattFccMah > 0 ? cachedBattFccMah : 4700;
                            rm = (fcc * cachedBattLevel) / 100;
                        }
                    }
                    String res = handleChargerGetChgConfig(type, sub, caller, rm, fcc);
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeString(res);
                    }
                    return true;
                }
                if (isChargerStringTx(code)) {
                    String res = "";
                    if (code == CH_TX_GET_BATTERY_STATUS) {
                        synchronized (chargerLock) {
                            chargerCallCount++;
                            refreshChargerSnapshotLocked(now);
                            res = cachedBattStatus;
                        }
                    } else {
                        incChargerCalls();
                        if (code == CH_TX_GET_WIRELESS_TX_ENABLE) {
                            res = "disable";
                        }
                    }
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeString(res);
                    }
                    return true;
                }
                int res = handleChargerIntTx(code, now);
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(res);
                }
                return true;
            }
        };
    }

    static boolean isChargerStringTx(int code) {
        switch (code) {
            case 8:   // getBattParamNoplug
            case 13:  // getBccCsvData
            case 15:  // getBmsHeatingRunningStatus
            case 17:  // getChargerControl
            case 23:  // getDevinfoFastchg
            case 38:  // getPsyBatteryStatus
            case 50:  // getPsyWirelessRX
            case 51:  // getPsyWirelessRxVersion
            case 52:  // getPsyWirelessTX
            case 53:  // getPsyWirelessTxVersion
            case 55:  // getQuickModeGain
            case 56:  // getReserveSocDebug
            case 59:  // getUisohDebugParameterInfo
            case 67:  // getWirelessDeviated
            case 73:  // getWirelessTXEnable
            case 76:  // healthd_update_ui_soc_decimal
            case 79:  // queryChargeInfo
            case 109: // testKitGetFeatureList
            case 110: // testKitGetFeatureName
            case 113: // queryWlsPencilInfo
            case 114: // getChgOlcConfig
            case 125: // getPsyBatterySN
            case 126: // getBattGaugeInfo
            case 128: // getChgConfig
            case 130: // getUsbCurrentEyeDiagram
            case 131: // queryRgcpHboostInfo
            case 132: // setCV
            case 133: // getDeepSleepClustersSleepWake
            case 134: // getPowerbankInfo
                return true;
            default:
                return false;
        }
    }

    static String handleChargerGetChgConfig(int type, String sub, int caller, int battRmMah, int battFccMah) {
        switch (type) {
            case 31:
                // OplusBatteryService.<init>: "0" enables single-IPC JSON updates (getDataFromHalByUpdate).
                return "0";
            case 30:
                // OplusBatteryService.getDataFromHalByUpdate(): single JSON payload replacing ~20 IPCs.
                return "{\"Update\":{\"notifyCode\":0,\"batteryRm\":" + battRmMah
                        + ",\"shortCHwStatus\":1,\"shortIcOtpStatus\":0,\"otgOnline\":0,\"usbStatus\":0"
                        + ",\"batteryFcc\":" + battFccMah
                        + ",\"ppsCharging\":0,\"ppsChargePower\":0,\"fastCharge\":0"
                        + ",\"enableTx\":\"disable\",\"wlsAdapterPower\":0,\"bmsStatus\":0"
                        + ",\"uiIconType\":0,\"uiPower\":0,\"cpaPower\":0"
                        + ",\"isSupportSpeedCharge\":0,\"bypassChgStatus\":0"
                        + ",\"powerbankStatus\":0,\"wlsPowerbankStatus\":0}}";
            case 21:
                // ChargeHelper.isSiliconBattery(): "0" = standard graphite battery.
                return "0";
            case 0:
            case 1:
            case 4:
            case 6:
            case 24:
                // OplusBatteryService.getDataFromHalByOldInterface(): parsed via Integer.parseInt().
                return "0";
            default:
                return "";
        }
    }

    private void incChargerCalls() {
        synchronized (chargerLock) {
            chargerCallCount++;
        }
    }

    private int handleChargerIntTx(int code, long now) {
        synchronized (chargerLock) {
            chargerCallCount++;
            switch (code) {
                case CH_TX_GET_BATT_AUTH:
                case CH_TX_GET_BATTERY_HMAC:
                case CH_TX_GET_BATTERY_SHORT_STATUS:
                    return 1;
                case CH_TX_GET_BATTERY_NOTIFY:
                case CH_TX_GET_BATT_SHORT_IC_OTP:
                    return 0;
                case CH_TX_GET_UISOH:
                    if (cachedUiSoh <= 0) cachedUiSoh = readSamsungSoh();
                    return cachedUiSoh;
                case CH_TX_GET_BATTERY_FCC:
                    if (cachedBattFccMah <= 0) cachedBattFccMah = readBatteryFccMah();
                    return cachedBattFccMah;
                case CH_TX_GET_BATTERY_TEMP:
                    refreshChargerSnapshotLocked(now);
                    return cachedBattTempDeciC;
                case CH_TX_GET_BATTERY_LEVEL:
                    refreshChargerSnapshotLocked(now);
                    return cachedBattLevel;
                case CH_TX_GET_VOLTAGE_NOW:
                    refreshChargerSnapshotLocked(now);
                    return cachedBattVoltMv;
                case CH_TX_GET_CURRENT_NOW:
                    refreshChargerSnapshotLocked(now);
                    return cachedBattCurrMa;
                case CH_TX_GET_BATTERY_RM:
                    refreshChargerSnapshotLocked(now);
                    return (cachedBattFccMah * cachedBattLevel) / 100;
                case CH_TX_GET_AC_ONLINE:
                    refreshChargerSnapshotLocked(now);
                    return cachedAcOnline;
                case CH_TX_GET_USB_ONLINE:
                    refreshChargerSnapshotLocked(now);
                    return cachedUsbOnline;
                case CH_TX_GET_WIRELESS_ONLINE:
                    refreshChargerSnapshotLocked(now);
                    return cachedWlsOnline;
                default:
                    return 0;
            }
        }
    }

    private void warmChargerStaticInfo() {
        synchronized (chargerLock) {
            cachedUiSoh = readSamsungSoh();
            cachedBattFccMah = readBatteryFccMah();
            refreshChargerSnapshotLocked(SystemClock.uptimeMillis());
        }
    }

    private void refreshChargerSnapshotLocked(long now) {
        if (cachedBattFccMah <= 0) cachedBattFccMah = readBatteryFccMah();
        if (cachedUiSoh <= 0) cachedUiSoh = readSamsungSoh();
        if (lastChargerSnapMs != 0L && (now - lastChargerSnapMs < 2000L)) return;
        lastChargerSnapMs = now;
        int lvl = readIntFile(new File("/sys/class/power_supply/battery/capacity"), cachedBattLevel);
        if (lvl >= 0 && lvl <= 100) cachedBattLevel = lvl;
        int t = readIntFile(new File("/sys/class/power_supply/battery/temp"), cachedBattTempDeciC);
        if (t >= -200 && t <= 900) cachedBattTempDeciC = t;
        int v = readIntFile(new File("/sys/class/power_supply/battery/voltage_now"), -1);
        if (v > 100000) v /= 1000;
        if (v >= 2500 && v <= 6000) cachedBattVoltMv = v;
        int cur = readIntFile(new File("/sys/class/power_supply/battery/current_now"), 0);
        if (cur > 20000 || cur < -20000) cur /= 1000;
        cachedBattCurrMa = cur;
        cachedBattStatus = readStringFile(new File("/sys/class/power_supply/battery/status"), cachedBattStatus);
        cachedAcOnline = readIntFile(new File("/sys/class/power_supply/ac/online"), 0) > 0 ? 1 : 0;
        cachedUsbOnline = readIntFile(new File("/sys/class/power_supply/usb/online"), 0) > 0 ? 1 : 0;
        cachedWlsOnline = readIntFile(new File("/sys/class/power_supply/wireless/online"), 0) > 0 ? 1 : 0;
    }

    private static int readSamsungSoh() {
        String[] paths = new String[] {
            "/data/local/tmp/oneos/data/oneos_battery_soh",
            "/efs/FactoryApp/bsoh",
            "/sys/class/power_supply/battery/fg_asoc"
        };
        for (String p : paths) {
            int v = readIntFile(new File(p), -1);
            if (v >= 50 && v <= 100) return v;
            if (v > 100 && v < 999) return 100;
        }
        return 100;
    }

    private static int readBatteryFccMah() {
        String[] paths = new String[] {
            "/sys/class/power_supply/battery/charge_full_design",
            "/sys/class/power_supply/battery/charge_full"
        };
        for (String p : paths) {
            int v = readIntFile(new File(p), -1);
            if (v > 100000) v /= 1000;
            if (v >= 1000 && v <= 15000) return v;
        }
        return 4700;
    }

    private static String readStringFile(File f, String defVal) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String s = r.readLine();
            if (s == null) return defVal;
            String trimmed = s.trim();
            return trimmed.isEmpty() ? defVal : trimmed;
        } catch (Throwable t) {
            return defVal;
        }
    }

    private boolean isActiveHandlesEmpty() {
        synchronized (handleLock) {
            return activeHandles.isEmpty();
        }
    }

    private void nudgeHousekeepingOnWake() {
        Handler wh = workerHandler;
        Runnable hk = housekeepingTask;
        if (wh != null && hk != null) {
            wh.removeCallbacks(hk);
            wh.postDelayed(hk, 2000L);
        }
    }

    private void onRuleOrNotify(int src, int type) {
        if (src == RULE_SCREEN_STATUS) {
            boolean on = type != 0;
            boolean wasOn = screenOn;
            screenOn = on;
            if (on) {
                backlightOff = false;
                if (!wasOn) {
                    triggerSyntheticWakeBoost(false, 420);
                    nudgeHousekeepingOnWake();
                } else {
                    postRefreshFlags();
                }
            } else {
                clearHandlesAndPostReleaseAll();
            }
        } else if (src == RULE_POWERSAVE_MODE || src == RULE_SUPERPOWERSAVE_MODE) {
            powerSave = type > 0;
            if (powerSave) {
                clearHandlesAndPostReleaseAll();
            }
        } else if (src == RULE_POWER_MODE) {
            // UAHAdaptHelper$POWERMODE: 0=NORMAL, 1=POWER_SAVE, 2=HIGH_PERF, 3=BENCHMARK,
            // 4=SUPER_POWER_SAVE, 5=SCREEN_OFF, 6=GEEKBENCH
            if (type == 5) {
                screenOn = false;
                clearHandlesAndPostReleaseAll();
            } else {
                if (type == 0 || type == 2 || type == 3 || type == 6) {
                    boolean wasOn = screenOn;
                    screenOn = true;
                    backlightOff = false;
                    if (!wasOn) {
                        triggerSyntheticWakeBoost(false, 420);
                        nudgeHousekeepingOnWake();
                    } else {
                        postRefreshFlags();
                    }
                }
                boolean ps = (type == 1 || type == 4);
                powerSave = ps;
                if (ps) {
                    clearHandlesAndPostReleaseAll();
                }
            }
        }
    }

    private void triggerSyntheticWakeBoost(final boolean fodBoost, final int durationMs) {
        if (powerSave || thermalDisabled) return;
        final Handler wh = workerHandler;
        if (wh == null) return;
        final ParsedRequest req = new ParsedRequest();
        req.tier = TIER_LAUNCH;
        req.durationMs = durationMs;
        req.isWakeEvent = true;
        req.screenoffSupport = true;
        req.isFodBoost = fodBoost;
        final long now = SystemClock.uptimeMillis();
        final long expiresAtMs = now + durationMs;
        allocHandle(TIER_LAUNCH, expiresAtMs, 0);
        final long curBoosted = incBoosted();
        wh.post(new Runnable() {
            @Override
            public void run() {
                lastScreenReadMs = 0L;
                applyBoostOnWorker(req, durationMs, expiresAtMs, curBoosted);
            }
        });
    }

    private void startLhbmObserver() {
        try {
            final File lhbmFile = new File(LHBM_SYSFS_PATH);
            if (!lhbmFile.isFile()) return;
            lastLhbmVal = Math.max(0, readIntFile(lhbmFile, 0));
            FileObserver obs = new FileObserver(lhbmFile, FileObserver.MODIFY | FileObserver.CLOSE_WRITE) {
                @Override
                public void onEvent(int event, String path) {
                    if (lhbmCheckPending) return;
                    final Handler wh = workerHandler;
                    if (wh == null) return;
                    lhbmCheckPending = true;
                    wh.post(new Runnable() {
                        @Override
                        public void run() {
                            lhbmCheckPending = false;
                            int v = readIntFile(lhbmFile, 0);
                            int prev = lastLhbmVal;
                            lastLhbmVal = v;
                            if (v > 0 && prev <= 0) {
                                long now = SystemClock.uptimeMillis();
                                if (now - lastLhbmBoostMs >= 140L && !powerSave && !thermalDisabled) {
                                    lastLhbmBoostMs = now;
                                    ParsedRequest req = new ParsedRequest();
                                    req.tier = TIER_LAUNCH;
                                    req.durationMs = 480;
                                    req.isWakeEvent = true;
                                    req.screenoffSupport = true;
                                    req.isFodBoost = true;
                                    long expires = now + 480L;
                                    allocHandle(TIER_LAUNCH, expires, 0);
                                    long cur = incBoosted();
                                    applyBoostOnWorker(req, 480, expires, cur);
                                }
                            }
                        }
                    });
                }
            };
            obs.startWatching();
            lhbmObserver = obs;
            log("LHBM observer active on " + LHBM_SYSFS_PATH);
        } catch (Throwable t) {
            log("startLhbmObserver skipped: " + t);
        }
    }

    private void postRefreshFlags() {
        Handler wh = workerHandler;
        if (wh != null) {
            wh.post(new Runnable() {
                @Override
                public void run() {
                    lastScreenReadMs = 0L;
                    refreshHostFlagsOnWorker(SystemClock.uptimeMillis());
                }
            });
        }
    }

    private void clearHandlesAndPostReleaseAll() {
        synchronized (handleLock) {
            activeHandles.clear();
        }
        Handler wh = workerHandler;
        if (wh != null) {
            wh.post(new Runnable() {
                @Override
                public void run() {
                    releaseAllHyPerOnWorker();
                }
            });
        }
    }

    private ParsedRequest readRequestParcel(Parcel data) {
        ParsedRequest out = new ParsedRequest();
        if (data.dataAvail() < 4 || data.readInt() == 0) {
            return out;
        }
        if (data.dataAvail() < 4) {
            data.setDataPosition(data.dataSize());
            return out;
        }
        int start = data.dataPosition();
        int size = data.readInt();
        if (size < 4) {
            return out;
        }
        int dataSize = data.dataSize();
        long endL = (long) start + (long) size;
        int end = (endL >= (long) dataSize) ? dataSize : (int) endL;
        if (end < start) end = dataSize;
        try {
            out.parcelType = data.readInt();
            int count = data.readInt();
            if (count > 0 && count <= 256) {
                for (int i = 0; i < count; i++) {
                    if (data.dataPosition() + 4 > end) break;
                    if (data.readInt() == 0) continue;
                    if (data.dataPosition() + 4 > end) break;
                    int dStart = data.dataPosition();
                    int dSize = data.readInt();
                    if (dSize < 4) break;
                    long dEndL = (long) dStart + (long) dSize;
                    int dEnd = (dEndL >= (long) end) ? end : (int) dEndL;
                    if (dEnd < dStart) dEnd = end;
                    try {
                        int resId = data.readInt();
                        int eventId = data.readInt();
                        String resValue = data.readString();
                        data.readString(); // res_Path
                        data.readString(); // desc
                        classifyItem(out, resId, eventId, resValue);
                    } finally {
                        data.setDataPosition(dEnd);
                    }
                }
            }
            if (data.dataPosition() + 24 <= end) {
                out.screenoffSupport = data.readInt() != 0;
                data.readInt(); // prio
                data.readInt(); // callingPID
                data.readInt(); // callingUID
                out.durationMs = data.readLong();
                if (data.dataPosition() + 4 <= end) {
                    data.createStringArray(); // mParams
                    if (data.dataPosition() + 4 <= end) {
                        out.clientHandle = data.readInt();
                        try {
                            if (data.dataPosition() < end) {
                                data.readStrongBinder(); // urccCallback
                            }
                            if (data.dataPosition() < end) {
                                out.pkgName = data.readString();
                            }
                            if (data.dataPosition() < end) {
                                out.identity = data.readString();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Keep partial classification if an unexpected trailing field occurs
        } finally {
            data.setDataPosition(end);
        }
        return out;
    }

    private void skipTypedObject(Parcel data) {
        if (data.dataAvail() < 4) {
            data.setDataPosition(data.dataSize());
            return;
        }
        if (data.readInt() == 0) return;
        if (data.dataAvail() < 4) {
            data.setDataPosition(data.dataSize());
            return;
        }
        int start = data.dataPosition();
        int size = data.readInt();
        if (size >= 4) {
            int dataSize = data.dataSize();
            long endL = (long) start + (long) size;
            int end = (endL >= (long) dataSize) ? dataSize : (int) endL;
            if (end < start) end = dataSize;
            data.setDataPosition(end);
        }
    }

    private void skipTypedArray(Parcel data) {
        int count = data.readInt();
        if (count <= 0 || count > 256) return;
        for (int i = 0; i < count; i++) {
            skipTypedObject(data);
        }
    }

    private static void classifyItem(ParsedRequest req, int resId, int eventId, String resValue) {
        int mappedTier = TIER_NONE;
        int effectiveEventId = -1;
        if (eventId > 0) {
            effectiveEventId = eventId;
        } else if (resId > 0 && resId < 0x10000) {
            effectiveEventId = resId;
        } else if (eventId == 0 && (resId == 0 || resId == -1)) {
            effectiveEventId = 0;
        }

        if (effectiveEventId >= 0) {
            mappedTier = mapEventToTier(effectiveEventId);
            req.addRawEvent(effectiveEventId);
            if (isWakeEventId(effectiveEventId)) {
                req.isWakeEvent = true;
            }
        } else if (resId >= 0x10000) {
            req.addRawRes(resId);
            if (resId == UAH_RES_CPU_MIN_PRIME || resId == UAH_RES_CPU_MIN_GOLD || resId == UAH_RES_CPU_MIN_SILVER) {
                long khz = parseFreqKhz(resValue);
                if (khz > req.cpuMinKhz) req.cpuMinKhz = khz;
                mappedTier = TIER_DIRECT;
            } else if (resId == UAH_RES_GPU_MIN_MHZ) {
                long khz = parseFreqKhz(resValue);
                if (khz > req.gpuMinKhz) req.gpuMinKhz = khz;
                mappedTier = TIER_DIRECT;
            }
        }

        if (mappedTier != TIER_NONE && (req.tier == TIER_NONE || mappedTier < req.tier)) {
            req.tier = mappedTier;
            if (effectiveEventId >= 0) req.eventId = effectiveEventId;
            if (resId >= 0x10000) req.directResId = resId;
        }
    }

    static boolean shouldIgnoreRequest(ParsedRequest req) {
        // Event 71 (0x47) is shared between UAH_EVENT_LAUNCHER_GPU_BOOST and UAH_EVENT_SIM_INIT.
        if (req.eventId == 71 && req.identity != null && req.identity.contains("Uicc")) {
            return true;
        }
        // Event 225 is boosted strictly for SystemUI biometric/keyguard ripple ("systemui_ripple").
        // ColorOS 17's OsenseHelperImpl passes pkgName="systemui_ripple" and identity="OsenseHelperImpl".
        if (req.eventId == 225) {
            boolean hasPkg = req.pkgName != null && !req.pkgName.isEmpty();
            boolean hasId = req.identity != null && !req.identity.isEmpty();
            boolean isRipple = (hasPkg && req.pkgName.contains("ripple"))
                    || (hasId && req.identity.contains("ripple"));
            if ((hasPkg || hasId) && !isRipple) {
                return true;
            }
        }
        return false;
    }

    static boolean isWakeEventId(int id) {
        return id == 38 || id == 41 || id == 56 || id == 225 || id == 432 || id == 445 || id == 460 || id == 512;
    }

    static int mapEventToTier(int eventId) {
        switch (eventId) {
            // Tier 1: App Launch / Open-Close Transitions / Unlock & Lockscreen Clock Wake / Biometric Ripple
            case 0:   // UAH_EVENT_LAUNCH
            case 1:   // UAH_EVENT_COLD_LAUNCH
            case 2:   // UAH_EVENT_ACTIVITY_START
            case 3:   // UAH_EVENT_ACTIVITY_RESUME
            case 38:  // UAH_EVENT_SCREEN_ON_BOOST
            case 41:  // UAH_EVENT_UNLOCK_BOOST
            case 56:  // UAH_EVENT_FACE_UNLOCK
            case 85:  // UAH_EVENT_LAUNCHER_OPEN_APP_ANIMATION
            case 86:  // UAH_EVENT_LAUNCHER_CLOSE_APP_ANIMATION
            case 225: // 0xe1 ColorOS 17: SystemUI requestRippleBoost (keyguard/FOD unlock ripple)
            case 432: // 0x1b0 ColorOS 17: SystemUI requestUnlockAnimBoost
            case 445: // 0x1bd ColorOS 17: SystemUI requestAODSmoothTransitionAnimBoost / requestClockAnimBoost
            case 460: // 0x1cc ColorOS 17: OplusKeyguardViewMediatorExImpl.onStartedWakingUp wake boost
            case 490: // 0x1ea ColorOS 17: WM Shell SchedUtil.setStartWindowUAH
            case 501: // 0x1f5 ColorOS 17: OplusLauncher Launcher.onStart
            case 512: // 0x200 ColorOS 17: UserControllerExtImpl.acquireUserUnlockBoost
                return TIER_LAUNCH;

            // Tier 2: Launcher / SystemUI / WM Animations & Live Blur (no generic in-app 6/7 swipe)
            case 4:   // UAH_EVENT_ACTIVITY_FINISH
            case 5:   // UAH_EVENT_WINDOW_ROTATION
            case 42:  // UAH_EVENT_ANIMATION
            case 50:  // ColorOS 17: ScreenshotSenseManager / screenshot transition
            case 71:  // UAH_EVENT_LAUNCHER_GPU_BOOST (OplusUiccManagerImpl filtered via shouldIgnoreRequest)
            case 75:  // ColorOS 17: OplusLauncher transition animation
            case 80:  // UAH_EVENT_SWIPE_RECENT
            case 84:  // UAH_EVENT_GESTURE_ANIMATION
            case 97:  // UAH_EVENT_SYSTEM_UI_SWIPE
            case 110: // UAH_EVENT_ROTATION_LATENCY_BOOST
            case 117: // UAH_EVENT_SIDEBAR_SLIDEOUT_BOOST
            case 156: // UAH_EVENT_ROUND_CORNER_ANIMATION
            case 165: // UAH_EVENT_HINT_ANIMATION
            case 196: // UAH_EVENT_GAME_ASSISTANT_SLIDE
            case 220: // 0xdc ColorOS 17: PhoneWindowManagerExtImpl.setSceneAction
            case 221: // 0xdd ColorOS 17: SystemUI OneHandedAnimationUtil
            case 408: // 0x198 ColorOS 17: OplusLauncher workspace/all-apps animation & requestEventInInfiniti
            case 409: // 0x199 ColorOS 17: FlexibleWindowUtils.cpuBoostForFlexibleWindow
            case 411: // 0x19b ColorOS 17: OplusWorkspace.onScrollStateChanged (released on idle)
            case 446: // 0x1be ColorOS 17: OplusScreenRecorder floatwindow/stopRecord boost
            case 448: // 0x1c0 ColorOS 17: SystemUI requestQsScrollBoost
            case 491: // 0x1eb ColorOS 17: SystemUI requestQsDialogAnimBoost
                return TIER_ANIM;

            // Tier 3: Lightweight GPU pre-warm only (no TA_BOOST / HRR hint on key taps or edge-swipe probes)
            case 39:  // UAH_EVENT_INPUT_METHOD_BOOST
            case 137: // UAH_EVENT_LAUNCHER_ICON_EDIT
            case 426: // 0x1aa ColorOS 17: OplusLauncher onMotionEvent 200ms pre-warm
            case 486: // 0x1e6 ColorOS 17: SystemUI requestSystemUIEdegSwipeDetect / ripple
                return TIER_SCROLL;

            // Deliberately unboosted (TIER_NONE) to avoid thermal throttling and power waste:
            // 6/7/37/65/68/69/74/81/105/111/112/113/150/194/303 (in-app touch/scroll),
            // 413 (3600000ms panel penetrate rate limit).
            default:
                return TIER_NONE;
        }
    }

    private int handleRequest(final ParsedRequest req, final boolean oneway) {
        if (req.eventId == 446) {
            lastRecorderEventMs = SystemClock.uptimeMillis();
        }
        final Handler wh = workerHandler;
        if ((req.rawEventCount > 0 || req.rawResCount > 0)
                && (seenEventsSize < 40 || seenResourcesSize < 20)
                && wh != null) {
            wh.post(new Runnable() {
                @Override
                public void run() {
                    recordSeenFromRequest(req, oneway);
                }
            });
        }
        if (shouldIgnoreRequest(req)) {
            req.tier = TIER_NONE;
        }
        if (req.tier == TIER_NONE) {
            return oneway ? req.clientHandle : allocHandle(TIER_NONE, 0L, 0);
        }

        if (req.isWakeEvent) {
            screenOn = true;
            backlightOff = false;
        }

        if (powerSave || thermalDisabled
                || (!req.screenoffSupport && !req.isWakeEvent && (!screenOn || backlightOff))) {
            incSkipped();
            return oneway ? req.clientHandle : allocHandle(TIER_NONE, 0L, 0);
        }

        final int timeoutMs = clampTimeout(req.tier, req.durationMs);
        final long now = SystemClock.uptimeMillis();
        final long expiresAtMs = now + timeoutMs;
        final int handle = allocHandle(req.tier, expiresAtMs, oneway ? req.clientHandle : 0);
        final long curBoosted = incBoosted();

        if (wh != null) {
            wh.post(new Runnable() {
                @Override
                public void run() {
                    applyBoostOnWorker(req, timeoutMs, expiresAtMs, curBoosted);
                }
            });
        }
        return handle;
    }

    private static int clampTimeout(int tier, long reqDurationMs) {
        int d = reqDurationMs > 0L ? (int) Math.min(reqDurationMs, 10000L) : 0;
        switch (tier) {
            case TIER_LAUNCH:
                if (d == 0) d = 380;
                return Math.max(200, Math.min(d, 550));
            case TIER_ANIM:
                if (d == 0) d = 350;
                return Math.max(150, Math.min(d, 500));
            case TIER_SCROLL:
                if (d == 0) d = 180;
                return Math.max(120, Math.min(d, 280));
            case TIER_DIRECT:
                if (d == 0) d = 260;
                return Math.max(120, Math.min(d, 480));
            default:
                return 200;
        }
    }

    private void applyBoostOnWorker(ParsedRequest req, int timeoutMs, long expiresAtMs, long curBoosted) {
        long now = SystemClock.uptimeMillis();
        if (now >= expiresAtMs) return;

        if (req.isWakeEvent) {
            screenOn = true;
            lastScreenReadMs = 0L;
        }
        if (powerSave) return;
        if (!req.screenoffSupport && !req.isWakeEvent) {
            boolean blOn = isBacklightOn(now);
            backlightOff = !blOn;
            if (!screenOn || !blOn) return;
        }

        int temp = readBatteryTempDeciC(now);
        thermalDisabled = (temp >= TEMP_PAUSE_CUTOFF_DECIC);
        if (temp >= TEMP_PAUSE_CUTOFF_DECIC) {
            incSkipped();
            return;
        }

        int remMs = (int) Math.min(timeoutMs, Math.max(80L, expiresAtMs - now));
        boolean isDirect = (req.tier == TIER_DIRECT);
        if (isDirect && tierDeadlines[TIER_DIRECT] <= now) {
            directCpuMinKhz = 0L;
            directGpuMinKhz = 0L;
        }
        boolean higherDirectFloor = isDirect && (req.cpuMinKhz > directCpuMinKhz || req.gpuMinKhz > directGpuMinKhz);
        if (higherDirectFloor || expiresAtMs > tierDeadlines[req.tier] + 40L) {
            long targetDeadline = Math.max(expiresAtMs, tierDeadlines[req.tier]);
            int effRemMs = isDirect ? (int) Math.min(480L, Math.max(80L, targetDeadline - now)) : remMs;
            ParsedRequest effReq = req;
            if (isDirect && (req.cpuMinKhz < directCpuMinKhz || req.gpuMinKhz < directGpuMinKhz)) {
                ParsedRequest merged = new ParsedRequest();
                merged.tier = req.tier;
                merged.cpuMinKhz = Math.max(req.cpuMinKhz, directCpuMinKhz);
                merged.gpuMinKhz = Math.max(req.gpuMinKhz, directGpuMinKhz);
                merged.isWakeEvent = req.isWakeEvent;
                merged.isFodBoost = req.isFodBoost;
                effReq = merged;
            }
            int[] list = buildHyPerListFor(req.tier, effRemMs, effReq, temp, cpuTable, gpuTable, busTable, hasTaBoost);
            if (list != null && acquireHyPer(TOKEN_BASE + req.tier, HINT_NONE, list)) {
                tierDeadlines[req.tier] = targetDeadline;
                if (isDirect) {
                    directCpuMinKhz = Math.max(directCpuMinKhz, effReq.cpuMinKhz);
                    directGpuMinKhz = Math.max(directGpuMinKhz, effReq.gpuMinKhz);
                }
            }
        }
        if ((req.tier == TIER_LAUNCH || req.tier == TIER_ANIM) && hasHintHrr) {
            if (expiresAtMs > tierDeadlines[5] + 40L) {
                int[] hrrList = new int[] { RES_TIMEOUT, remMs, RES_UID, 1000 };
                if (acquireHyPer(TOKEN_HRR, HINT_GESTURE_HRR, hrrList)) {
                    tierDeadlines[5] = expiresAtMs;
                }
            }
        }

        if (curBoosted == 50L || curBoosted == 200L || curBoosted % 500L == 0L) {
            long rel;
            long skip;
            int active;
            synchronized (handleLock) {
                rel = releasedCount;
                skip = skippedCount;
                active = activeHandles.size();
            }
            log("stats: boosted=" + curBoosted + " released=" + rel + " skipped=" + skip
                    + " activeHandles=" + active + " battTemp=" + temp);
        }
    }

    private static int[] buildHyPerListFor(
            int tier,
            int timeoutMs,
            ParsedRequest req,
            int tempDeciC,
            int[] cpuTable,
            int[] gpuTable,
            int[] busTable,
            boolean hasTaBoost) {
        int[] buf = new int[12];
        int n = 0;

        int cpuFreq = 0;
        int gpuFreq = 0;
        int busFreq = 0;
        boolean wantTa = false;
        boolean isWakeOrFod = (req != null && (req.isWakeEvent || req.isFodBoost));
        boolean coolForCpu = (tempDeciC < TEMP_CPU_CUTOFF_DECIC) || (isWakeOrFod && tempDeciC < TEMP_PAUSE_CUTOFF_DECIC);

        if (tier == TIER_LAUNCH) {
            boolean fod = (req != null && req.isFodBoost);
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? (coolForCpu ? 85 : 75) : (coolForCpu ? 58 : 52));
            if (coolForCpu) {
                cpuFreq = pickFreqPct(cpuTable, fod ? 68 : 62);
                busFreq = pickFreqPct(busTable, fod ? 58 : 55);
            }
            wantTa = true;
        } else if (tier == TIER_ANIM) {
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? (tempDeciC < 385 ? 80 : 70) : (tempDeciC < 385 ? 54 : 50));
            if (tempDeciC < 385) {
                busFreq = pickFreqPct(busTable, 50);
            }
            wantTa = true;
        } else if (tier == TIER_SCROLL) {
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? 60 : 41);
        } else if (tier == TIER_DIRECT) {
            if (coolForCpu && req.cpuMinKhz > 0) cpuFreq = snapFreqCap(cpuTable, req.cpuMinKhz, 72);
            if (req.gpuMinKhz > 0) gpuFreq = snapFreqCap(gpuTable, req.gpuMinKhz, ADRENO ? 85 : 62);
            if (cpuFreq == 0 && gpuFreq == 0) return null;
        }

        if (cpuFreq > 0) { buf[n++] = RES_CPU_MIN; buf[n++] = cpuFreq; }
        if (gpuFreq > 0) { buf[n++] = RES_GPU_MIN; buf[n++] = gpuFreq; }
        if (busFreq > 0) { buf[n++] = RES_BUS_MIN; buf[n++] = busFreq; }
        if (wantTa && hasTaBoost) { buf[n++] = RES_TA_BOOST; buf[n++] = 1; }
        if (n == 0) return null;

        buf[n++] = RES_TIMEOUT; buf[n++] = timeoutMs;
        buf[n++] = RES_UID; buf[n++] = 1000;

        int[] out = new int[n];
        System.arraycopy(buf, 0, out, 0, n);
        return out;
    }

    private int allocHandle(int tier, long expiresAtMs, int preferredHandle) {
        synchronized (handleLock) {
            int h = preferredHandle;
            if (h == 0) {
                for (int tries = 0; tries < 64; tries++) {
                    int candidate = nextHandle++;
                    if (nextHandle <= 0 || nextHandle > 0x70000000) nextHandle = 1;
                    h = candidate;
                    if (!activeHandles.containsKey(candidate)) {
                        break;
                    }
                }
            }
            if (tier != TIER_NONE) {
                if (activeHandles.size() >= MAX_ACTIVE_HANDLES) {
                    cleanupExpiredHandlesLocked(SystemClock.uptimeMillis());
                }
                if (activeHandles.size() < MAX_ACTIVE_HANDLES || activeHandles.containsKey(h)) {
                    activeHandles.put(h, new HandleEntry(tier, expiresAtMs));
                }
            }
            return h;
        }
    }

    private long incBoosted() {
        synchronized (handleLock) {
            return ++boostedCount;
        }
    }

    private void incSkipped() {
        synchronized (handleLock) {
            skippedCount++;
        }
    }

    private void releaseHandle(int handle) {
        final int tier;
        final boolean needReleaseTier;
        final boolean needReleaseHrr;
        synchronized (handleLock) {
            HandleEntry removed = activeHandles.remove(handle);
            if (removed == null || removed.tier == TIER_NONE) return;
            releasedCount++;
            tier = removed.tier;
            long now = SystemClock.uptimeMillis();
            boolean sameTierLeft = false;
            boolean hrrTierLeft = false;
            Iterator<HandleEntry> it = activeHandles.values().iterator();
            while (it.hasNext()) {
                HandleEntry e = it.next();
                if (e.expiresAtMs <= now) {
                    it.remove();
                    continue;
                }
                if (e.tier == tier) sameTierLeft = true;
                if (e.tier == TIER_LAUNCH || e.tier == TIER_ANIM) hrrTierLeft = true;
            }
            needReleaseTier = !sameTierLeft;
            needReleaseHrr = (tier == TIER_LAUNCH || tier == TIER_ANIM) && !hrrTierLeft;
        }
        if (!needReleaseTier && !needReleaseHrr) return;
        Handler wh = workerHandler;
        if (wh != null) {
            wh.post(new Runnable() {
                @Override
                public void run() {
                    releaseTierOnWorker(tier);
                }
            });
        }
    }

    private void releaseTierOnWorker(int tier) {
        long now = SystemClock.uptimeMillis();
        boolean sameTierLeft = false;
        boolean hrrTierLeft = false;
        synchronized (handleLock) {
            Iterator<HandleEntry> it = activeHandles.values().iterator();
            while (it.hasNext()) {
                HandleEntry e = it.next();
                if (e.expiresAtMs <= now) {
                    it.remove();
                    continue;
                }
                if (e.tier == tier) sameTierLeft = true;
                if (e.tier == TIER_LAUNCH || e.tier == TIER_ANIM) hrrTierLeft = true;
            }
        }
        if (!sameTierLeft && tierDeadlines[tier] > now) {
            tierDeadlines[tier] = 0L;
            if (tier == TIER_DIRECT) {
                directCpuMinKhz = 0L;
                directGpuMinKhz = 0L;
            }
            releaseHyPer(TOKEN_BASE + tier);
        }
        if ((tier == TIER_LAUNCH || tier == TIER_ANIM) && !hrrTierLeft && tierDeadlines[5] > now) {
            tierDeadlines[5] = 0L;
            releaseHyPer(TOKEN_HRR);
        }
    }

    private void cleanupExpiredHandles() {
        synchronized (handleLock) {
            cleanupExpiredHandlesLocked(SystemClock.uptimeMillis());
        }
    }

    private void cleanupExpiredHandlesLocked(long now) {
        Iterator<HandleEntry> it = activeHandles.values().iterator();
        while (it.hasNext()) {
            if (it.next().expiresAtMs <= now) it.remove();
        }
    }

    private void releaseAllHyPerOnWorker() {
        synchronized (handleLock) {
            activeHandles.clear();
        }
        screenRecActive = false;
        directCpuMinKhz = 0L;
        directGpuMinKhz = 0L;
        for (int i = 1; i < tierDeadlines.length; i++) tierDeadlines[i] = 0L;
        for (int t = TOKEN_BASE + 1; t <= TOKEN_SCREENREC; t++) {
            releaseHyPer(t);
        }
    }

    private void shutdownOnWorker() {
        if (lhbmObserver != null) {
            try {
                lhbmObserver.stopWatching();
            } catch (Throwable ignored) {
            }
            lhbmObserver = null;
        }
        releaseAllHyPerOnWorker();
    }

    private void refreshHostFlagsOnWorker(long now) {
        int temp = readBatteryTempDeciC(now);
        thermalDisabled = (temp >= TEMP_PAUSE_CUTOFF_DECIC);
        backlightOff = !isBacklightOn(now);
    }

    /**
     * While ColorOS Screen Recorder (or another VirtualDisplay caster) is active, SurfaceFlinger GPU-composites
     * both the primary panel and the VirtualDisplay (plus a GLES20 RenderGLTask pass in 60 fps mode).
     * Exynos's conservative GPU governor idles down to ~252 MHz between VSync bursts, causing jank during
     * Dynamic FPS and 60 fps recording. Hold a modest GPU + BUS (+ light CPU) HyPer floor while a
     * Display.TYPE_VIRTUAL display exists and release it immediately when recording stops.
     */
    private void pollScreenRecordingOnWorker(long now) {
        if (!screenOn || backlightOff || powerSave || thermalDisabled) {
            if (screenRecActive) {
                screenRecActive = false;
                releaseHyPer(TOKEN_SCREENREC);
                log("screenrec VirtualDisplay floor released (idle/screenOff/thermal)");
            }
            return;
        }
        boolean recentRecorder = lastRecorderEventMs > 0L && (now - lastRecorderEventMs <= 12000L);
        if (!screenRecActive && !recentRecorder && lastDisplayPollMs != 0L && (now - lastDisplayPollMs < 6000L)) {
            return;
        }
        lastDisplayPollMs = now;
        boolean active = hasActiveVirtualDisplay();
        if (active) {
            int temp = cachedTempDeciC;
            int gpuFreq = pickFreqPct(gpuTable, 50);
            int busFreq = pickFreqPct(busTable, 52);
            int cpuFreq = (temp < TEMP_SCREENREC_CPU_CUTOFF_DECIC) ? pickFreqPct(cpuTable, 38) : 0;
            int[] buf = new int[12];
            int n = 0;
            if (cpuFreq > 0) { buf[n++] = RES_CPU_MIN; buf[n++] = cpuFreq; }
            if (gpuFreq > 0) { buf[n++] = RES_GPU_MIN; buf[n++] = gpuFreq; }
            if (busFreq > 0) { buf[n++] = RES_BUS_MIN; buf[n++] = busFreq; }
            if (hasTaBoost) { buf[n++] = RES_TA_BOOST; buf[n++] = 1; }
            if (n > 0) {
                buf[n++] = RES_TIMEOUT; buf[n++] = 3200;
                buf[n++] = RES_UID; buf[n++] = 1000;
                int[] list = new int[n];
                System.arraycopy(buf, 0, list, 0, n);
                if (acquireHyPer(TOKEN_SCREENREC, HINT_NONE, list)) {
                    if (!screenRecActive || (now - lastScreenRecLogMs >= 60000L)) {
                        lastScreenRecLogMs = now;
                        log("screenrec VirtualDisplay active: HyPer floor gpu=" + gpuFreq
                                + " bus=" + busFreq + " cpu=" + cpuFreq + " battTemp=" + temp);
                    }
                    screenRecActive = true;
                }
            }
        } else if (screenRecActive) {
            screenRecActive = false;
            releaseHyPer(TOKEN_SCREENREC);
            log("screenrec VirtualDisplay stopped: released HyPer floor");
        }
    }

    private boolean hasActiveVirtualDisplay() {
        try {
            IBinder b = cachedDisplayBinder;
            Object dm = cachedDisplayMgr;
            if (b == null || !b.isBinderAlive() || dm == null) {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                b = (IBinder) sm.getMethod("checkService", String.class).invoke(null, "display");
                if (b == null || !b.isBinderAlive()) {
                    cachedDisplayBinder = null;
                    cachedDisplayMgr = null;
                    return false;
                }
                Class<?> stub = Class.forName("android.hardware.display.IDisplayManager$Stub");
                dm = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
                if (dm == null) return false;
                Method getIdsBool = null;
                Method getIdsNoArg = null;
                try {
                    getIdsBool = dm.getClass().getMethod("getDisplayIds", boolean.class);
                } catch (NoSuchMethodException ignored) {
                    getIdsNoArg = dm.getClass().getMethod("getDisplayIds");
                }
                Method getInfo = dm.getClass().getMethod("getDisplayInfo", int.class);
                Class<?> diClass = Class.forName("android.view.DisplayInfo");
                Field fType = diClass.getField("type");
                cachedDisplayBinder = b;
                cachedDisplayMgr = dm;
                mGetDisplayIdsBool = getIdsBool;
                mGetDisplayIdsNoArg = getIdsNoArg;
                mGetDisplayInfo = getInfo;
                fDisplayInfoType = fType;
            }
            int[] ids = (mGetDisplayIdsBool != null)
                    ? (int[]) mGetDisplayIdsBool.invoke(dm, Boolean.FALSE)
                    : (int[]) mGetDisplayIdsNoArg.invoke(dm);
            if (ids == null || ids.length <= 1) {
                return false;
            }
            for (int id : ids) {
                if (id == 0) continue;
                Object info = mGetDisplayInfo.invoke(dm, Integer.valueOf(id));
                if (info != null && fDisplayInfoType.getInt(info) == DISPLAY_TYPE_VIRTUAL) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            cachedDisplayBinder = null;
            cachedDisplayMgr = null;
            return false;
        }
    }

    private IBinder getHyperBinder() {
        if (hyper != null && hyper.isBinderAlive()) return hyper;
        probeHyper();
        return hyper;
    }

    private void probeHyper() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("checkService", String.class).invoke(null, HYPER_SERVICE);
            if (b == null || !b.isBinderAlive()) {
                hyper = null;
                return;
            }
            int[] cpu = querySuppFreq(b, RES_CPU_MIN);
            int[] gpu = querySuppFreq(b, RES_GPU_MIN);
            int[] bus = querySuppFreq(b, RES_BUS_MIN);
            boolean lpm = queryBool(b, HYPER_TX_CHECK_RES, RES_LPM_DISABLE);
            boolean ta = queryBool(b, HYPER_TX_CHECK_RES, RES_TA_BOOST);
            boolean hrr = queryBool(b, HYPER_TX_CHECK_HINT, HINT_GESTURE_HRR);
            hyper = b;
            cpuTable = cpu;
            gpuTable = gpu;
            busTable = bus;
            hasLpm = lpm;
            hasTaBoost = ta;
            hasHintHrr = hrr;
        } catch (Throwable t) {
            log("probeHyper failed: " + t);
        }
    }

    private boolean acquireHyPer(int token, int hint, int[] list) {
        IBinder h = getHyperBinder();
        if (h == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HYPER_DESC);
            data.writeInt(myPid);
            data.writeInt(token);
            data.writeString("android");
            data.writeInt(hint);
            data.writeIntArray(list);
            h.transact(HYPER_TX_ACQUIRE_WITH_PROC, data, reply, 0);
            reply.readException();
            return true;
        } catch (DeadObjectException e) {
            hyper = null;
            return false;
        } catch (Throwable t) {
            if (acquireErrCount++ < 10) {
                log("acquireHyPer err token=" + token + " hint=" + hint + ": " + t);
            }
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void releaseHyPer(int token) {
        IBinder h = getHyperBinder();
        if (h == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HYPER_DESC);
            data.writeInt(myPid);
            data.writeInt(token);
            h.transact(HYPER_TX_RELEASE, data, reply, 0);
            reply.readException();
        } catch (DeadObjectException e) {
            hyper = null;
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int[] querySuppFreq(IBinder b, int type) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HYPER_DESC);
            data.writeInt(type);
            data.writeInt(0);
            b.transact(HYPER_TX_GET_SUPP_FREQ, data, reply, 0);
            reply.readException();
            return reply.createIntArray();
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean queryBool(IBinder b, int tx, int id) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HYPER_DESC);
            data.writeInt(id);
            b.transact(tx, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int maxOf(int[] table) {
        if (table == null || table.length == 0) return 0;
        int m = 0;
        for (int f : table) {
            if (f > m) m = f;
        }
        return m;
    }

    private static int pickFreqPct(int[] table, int pct) {
        int max = maxOf(table);
        if (max <= 0) return 0;
        long target = ((long) max * pct) / 100L;
        int best = max;
        for (int f : table) {
            if (f >= target && f < best) best = f;
        }
        return best;
    }

    private static int snapFreqCap(int[] table, long desiredKhz, int maxPct) {
        int max = maxOf(table);
        if (max <= 0 || desiredKhz <= 0L) return 0;
        long cap = ((long) max * maxPct) / 100L;
        long target = Math.min(desiredKhz, cap);
        int above = 0;
        int below = 0;
        for (int f : table) {
            if (f >= target && (above == 0 || f < above)) above = f;
            if (f <= target && f > below) below = f;
        }
        if (above > 0 && above <= cap) return above;
        if (below > 0) return below;
        return (int) Math.min(cap, max);
    }

    private static long parseFreqKhz(String s) {
        if (s == null || s.isEmpty()) return 0L;
        long v = 0L;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                if (v > 0L) break;
                continue;
            }
            v = v * 10L + (c - '0');
            if (v > 100_000_000L) break;
        }
        if (v <= 0L) return 0L;
        return v < 10_000L ? v * 1000L : v;
    }

    private boolean isBacklightOn(long now) {
        long ttl = cachedBacklightOn ? 1000L : 100L;
        if (now - lastScreenReadMs < ttl) return cachedBacklightOn;
        lastScreenReadMs = now;
        boolean on = false;
        File dir = new File("/sys/class/backlight");
        File[] panels = dir.listFiles();
        if (panels != null && panels.length > 0) {
            for (File panel : panels) {
                int v = readIntFile(new File(panel, "brightness"), -1);
                if (v > 0) {
                    on = true;
                    break;
                }
            }
        } else {
            on = true;
        }
        cachedBacklightOn = on;
        return on;
    }

    private int readBatteryTempDeciC(long now) {
        if (now - lastTempReadMs < 5000L) return cachedTempDeciC;
        lastTempReadMs = now;
        int t = readIntFile(new File("/sys/class/power_supply/battery/temp"), 300);
        if (t < -200 || t > 900) t = 300;
        cachedTempDeciC = t;
        return t;
    }

    private static int readIntFile(File f, int defVal) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String s = r.readLine();
            if (s == null) return defVal;
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return defVal;
        }
    }

    private void recordSeenFromRequest(ParsedRequest req, boolean oneway) {
        String[] pendingLogs = null;
        int nLogs = 0;
        synchronized (handleLock) {
            int max = req.rawEventCount + req.rawResCount;
            for (int i = 0; i < req.rawEventCount; i++) {
                int eid = req.rawEvents[i];
                if (seenEvents.size() < 40 && seenEvents.add(eid)) {
                    seenEventsSize = seenEvents.size();
                    if (pendingLogs == null) pendingLogs = new String[max];
                    int tier = shouldIgnoreRequest(req) ? TIER_NONE : mapEventToTier(eid);
                    pendingLogs[nLogs++] = "seen event=0x" + Integer.toHexString(eid) + "(" + eid + ")"
                            + " tier=" + tier
                            + " dur=" + req.durationMs + "ms"
                            + " oneway=" + oneway
                            + " h=" + req.clientHandle
                            + " pkg=" + req.pkgName
                            + " id=" + req.identity;
                }
            }
            for (int i = 0; i < req.rawResCount; i++) {
                int rid = req.rawResources[i];
                if (seenResources.size() < 20 && seenResources.add(rid)) {
                    seenResourcesSize = seenResources.size();
                    if (pendingLogs == null) pendingLogs = new String[max];
                    pendingLogs[nLogs++] = "seen res=0x" + Integer.toHexString(rid)
                            + " tier=" + req.tier
                            + " dur=" + req.durationMs + "ms"
                            + " oneway=" + oneway
                            + " pkg=" + req.pkgName;
                }
            }
        }
        if (pendingLogs != null) {
            for (int i = 0; i < nLogs; i++) {
                log(pendingLogs[i]);
            }
        }
    }

    private static void markVintfStability(Binder b) {
        try {
            Method m;
            try {
                m = Binder.class.getMethod("markVintfStability");
            } catch (NoSuchMethodException ignored) {
                m = Binder.class.getDeclaredMethod("markVintfStability");
                m.setAccessible(true);
            }
            m.invoke(b);
        } catch (Throwable t) {
            log("markVintfStability skipped: " + t);
        }
    }

    private static void log(String msg) {
        System.out.println(msg);
        System.out.flush();
    }
}
