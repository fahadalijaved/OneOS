import android.os.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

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
    private static final int RES_UCLAMP_MIN_BOOST = 0x12004001;
    private static final int RES_TID_LOW_LATENCY = 0x12004003;
    private static final int RES_EMSTUNE_LEVEL = 0x60003001;
    private static final int RES_KERNEL_APP_START_NOTIFY_ZRAM = 0x60030000;
    private static final int RES_TIMEOUT = -0x1000000;
    private static final int RES_UID = -0xf00000;
    private static final int RES_TID = -0xe00000;
    private static final int HINT_NONE = -999;
    private static final int HINT_GESTURE_HRR = 23;

    // OPPO UAH / URCC direct resource IDs (from UAHResourceConstants)
    private static final int UAH_RES_CPU_MIN_SILVER = 0x1010010;
    private static final int UAH_RES_CPU_MIN_GOLD = 0x1010020;
    private static final int UAH_RES_CPU_MIN_PRIME = 0x1010030;
    private static final int UAH_RES_GPU_MIN_MHZ = 0x10200c0;
    static final int UAH_RES_GPU_BUSY_PERCENTAGE = 0x01020220;
    static final int UAH_RES_GPU_MEASURE_LOADING = 0x01020240;
    static final int URCC_PARCEL_TYPE_GET_PM_STATUS = 13;       // 0x0d: liboplus-uah-client UahGetPMStatus(mode)
    static final int URCC_PARCEL_TYPE_GET_FEATURE_STATUS = 17;  // 0x11: liboplus-uah-client UahGetFeatureStatus(featureId)
    private static final String[] GPU_BUSY_PATHS = {
        "/sys/kernel/gpu/gpu_busy",
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/class/misc/mali0/device/utilization"
    };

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

    private static final int TOKEN_BASE = 7100; // Tokens 7101..7104 for tiers 1..4, 7105 for HRR hint, 7106 for screenrec, 7107 for TID boost
    private static final int TOKEN_HRR = 7105;
    private static final int TOKEN_SCREENREC = 7106;
    private static final int TOKEN_TID_BOOST = 7107;
    private static final int MAX_ACTIVE_HANDLES = 512;

    // 0.5.62 (owner, A36 ColorOS: unlock and app open/close janky with blur on): the GPU shares below were
    // sized for Exynos' Xclipse/Mali. On an Adreno (A36: Adreno 710, 1010 MHz max) 58 % is 600 MHz, where
    // ColorOS's blurred keyguard/launch frames took 15-17 ms of GPU time (SystemUI gfxinfo 12-07), twice the
    // 8.3 ms a 120 Hz frame has. Qualcomm hosts ask for the upper steps instead, only while a boost lasts.
    private static final boolean ADRENO = new File("/sys/class/kgsl/kgsl-3d0").exists();
    private static final int TEMP_CPU_CUTOFF_DECIC = 445;   // Drop sustained CPU min-freq boost >= 44.5 C battery
    private static final int TEMP_PAUSE_CUTOFF_DECIC = 465; // Pause all HyPer boosts >= 46.5 C battery
    private static final int TEMP_ANIM_THROTTLE_DECIC = 435; // Step down anim CPU/GPU/bus headroom >= 43.5 C battery
    private static final int TEMP_SCREENREC_CPU_CUTOFF_DECIC = 440; // Keep light CPU floor during recording < 44.0 C
    private static final int SKIN_THROTTLE_DECIC = 430;     // 43.0 C skin
    private static final int SKIN_CPU_CUTOFF_DECIC = 450;   // 45.0 C skin
    private static final int SKIN_PAUSE_DECIC = 470;        // 47.0 C skin (Samsung SKIN CRITICAL threshold)
    private static final int SOC_THROTTLE_DECIC = 680;      // 68.0 C BIG/G3D die
    private static final int SOC_CPU_CUTOFF_DECIC = 750;    // 75.0 C BIG/G3D die
    private static final int SOC_PAUSE_DECIC = 850;         // 85.0 C BIG/G3D die
    static final String THERMAL_OPT_SETTING_KEY = "oplus_customize_thermal_control_optimization_number";
    static final long THERMAL_OPT_COOLDOWN_MS = 300_000L;
    private static final int DISPLAY_TYPE_VIRTUAL = 5;
    private static final String LHBM_SYSFS_PATH = "/sys/class/lcd/panel/local_hbm";
    private static final String EMS_FG_UCLAMP_PATH = "/sys/kernel/ems/taskgroup/foreground/uclamp_min";
    private static final String CPUCTL_FG_LATENCY_PATH = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";

    private final int myPid = android.os.Process.myPid();
    // Nanosecond lock guarding only in-memory bookkeeping; never held across Binder IPC or file I/O.
    private final Object handleLock = new Object();
    // Dedicated lock guarding cached Samsung battery sysfs snapshot for ICharger/default.
    private final Object chargerLock = new Object();
    // Dedicated lock guarding cached GPU busy sysfs sampling for TX_RES_STATE_REQUEST.
    private final Object gpuStateLock = new Object();
    // Dedicated lock guarding throttled settings update for Intelligent temperature optimizations.
    private final Object thermalOptLock = new Object();
    private long lastThermalOptMs = 0L;
    private boolean thermalOptInFlight = false;
    private boolean touchMode = false;
    private boolean gpuBusyProbed = false;
    private String gpuBusyPath = null;
    private long lastGpuBusyReadMs = 0L;
    private int cachedGpuBusyPct = -1;

    // Dispatcher & lock-free runtime flags
    private volatile Handler workerHandler;
    private volatile Runnable housekeepingTask;
    private volatile boolean screenOn = true;
    private volatile boolean powerSave = false;
    private volatile boolean sysPowerSave = false;
    private volatile int currentPowerMode = 0;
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
    private SamsungChargeInfo cachedChargeInfo = SamsungChargeInfo.NONE;
    private long chargerCallCount = 0L;

    // Worker-only state (accessed strictly before addService and on workerHandler)
    private IBinder hyper;
    private int[] cpuTable;
    private int[] gpuTable;
    private int[] busTable;
    private boolean hasLpm;
    private boolean hasTaBoost;
    private int taBoostScale = 1;
    private boolean hasEmsLevel = false;
    private boolean hasFgUclamp = false;
    private String fgUclampBaseline = "0";
    private int activeFgUclampVal = 0;
    private long fgUclampDeadlineMs = 0L;
    private Runnable fgUclampResetTask = null;
    private boolean hasFgLatencySensitive = false;
    private String fgLatencyBaseline = "0";
    private boolean activeFgLatencySensitive = false;
    private volatile boolean hasZramAppLaunch = false;
    private volatile boolean hasTidLowLatency = false;
    private volatile boolean hasTidUclampMin = false;
    private int boostedLauncherPid = -1;
    private int[] cachedLauncherTids = null;
    private int launcherTaskRescanCount = 0;
    private long lastLauncherScanMs = 0L;
    private int cachedSystemUiPid = -1;
    private int[] cachedSystemUiTids = null;
    private int systemUiTaskRescanCount = 0;
    private long lastSystemUiScanMs = 0L;
    private int cachedSfPid = -1;
    private int[] cachedSfUniRenderTids = null;
    private int sfTaskRescanCount = 0;
    private long lastSfScanMs = 0L;
    private boolean hasHintHrr;
    private final long[] tierDeadlines = new long[7]; // indexed 1..6 (5=HRR, 6=TID boost)
    private long directCpuMinKhz = 0L;
    private long directGpuMinKhz = 0L;
    private long lastScreenReadMs = 0L;
    private boolean cachedBacklightOn = true;
    private long lastTempReadMs = 0L;
    private int cachedTempDeciC = 300;
    private boolean thermalZonesProbed = false;
    private File[] skinTempFiles = null;
    private File[] socTempFiles = null;
    private int cachedRawBattTempDeciC = 300;
    private int cachedSkinTempDeciC = -1;
    private int cachedSocTempDeciC = -1;
    private long lastPowerSaveReadMs = 0L;
    private File powerSaveFlagFile;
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
    private Field fDisplayInfoName;
    private Field fDisplayInfoOwnerPkg;

    private static final class HandleEntry {
        final int tier;
        final long expiresAtMs;

        HandleEntry(int tier, long expiresAtMs) {
            this.tier = tier;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static final class SamsungChargeInfo {
        static final SamsungChargeInfo NONE = new SamsungChargeInfo(0, 0, 0, 0, 0, 0, 0);
        final int uiIconType;
        final int uiPower;
        final int cpaPower;
        final int fastCharge;
        final int ppsCharging;
        final int ppsChargePower;
        final int isSupportSpeedCharge;

        SamsungChargeInfo(int uiIconType, int uiPower, int cpaPower, int fastCharge,
                int ppsCharging, int ppsChargePower, int isSupportSpeedCharge) {
            this.uiIconType = uiIconType;
            this.uiPower = uiPower;
            this.cpaPower = cpaPower;
            this.fastCharge = fastCharge;
            this.ppsCharging = ppsCharging;
            this.ppsChargePower = ppsChargePower;
            this.isSupportSpeedCharge = isSupportSpeedCharge;
        }
    }

    static final class ParsedRequest {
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
        if (!stopFlag.isEmpty()) {
            File parent = new File(stopFlag).getParentFile();
            if (parent != null) {
                bridge.powerSaveFlagFile = new File(parent, "oneos_power_save");
            }
        }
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
                + " ta=" + bridge.hasTaBoost + " taScale=" + bridge.taBoostScale
                + " emsLvl=" + bridge.hasEmsLevel + " fgUclamp=" + bridge.hasFgUclamp
                + " hrr=" + bridge.hasHintHrr
                + " zramAppLaunch=" + bridge.hasZramAppLaunch
                + " tidLat=" + bridge.hasTidLowLatency
                + " tidUclamp=" + bridge.hasTidUclampMin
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
        bridge.touchMode = true;
        if (!stopFlag.isEmpty()) {
            File parent = new File(stopFlag).getParentFile();
            if (parent != null) {
                bridge.powerSaveFlagFile = new File(parent, "oneos_power_save");
            }
        }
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

    private boolean isPowerSaveActive() {
        return powerSave || sysPowerSave;
    }

    private void postTouchBoost(int tier, int durationMs) {
        if (isPowerSaveActive() || thermalDisabled || !screenOn || backlightOff) {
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
                    case TX_RES_STATE_REQUEST: {
                        data.enforceInterface(DESCRIPTOR);
                        StateRequest sreq = readStateRequest(data);
                        if (reply != null) {
                            reply.writeNoException();
                            writeResStateReply(reply, sreq);
                        }
                        return true;
                    }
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
                    SamsungChargeInfo ci = SamsungChargeInfo.NONE;
                    synchronized (chargerLock) {
                        chargerCallCount++;
                        if (type == 30 || type == 0 || type == 1 || type == 2 || type == 4 || type == 6) {
                            refreshChargerSnapshotLocked(now);
                            fcc = cachedBattFccMah > 0 ? cachedBattFccMah : 4700;
                            rm = (fcc * cachedBattLevel) / 100;
                            ci = cachedChargeInfo;
                        }
                    }
                    String res = handleChargerGetChgConfig(type, sub, caller, rm, fcc, ci);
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
        return handleChargerGetChgConfig(type, sub, caller, battRmMah, battFccMah, SamsungChargeInfo.NONE);
    }

    static String handleChargerGetChgConfig(int type, String sub, int caller, int battRmMah, int battFccMah,
            SamsungChargeInfo chargeInfo) {
        SamsungChargeInfo ci = chargeInfo != null ? chargeInfo : SamsungChargeInfo.NONE;
        switch (type) {
            case 31:
                // OplusBatteryService.<init>: "0" enables single-IPC JSON updates (getDataFromHalByUpdate).
                return "0";
            case 30:
                // OplusBatteryService.getDataFromHalByUpdate(): single JSON payload replacing ~20 IPCs.
                return "{\"Update\":{\"notifyCode\":0,\"batteryRm\":" + battRmMah
                        + ",\"shortCHwStatus\":1,\"shortIcOtpStatus\":0,\"otgOnline\":0,\"usbStatus\":0"
                        + ",\"batteryFcc\":" + battFccMah
                        + ",\"ppsCharging\":" + ci.ppsCharging
                        + ",\"ppsChargePower\":" + ci.ppsChargePower
                        + ",\"fastCharge\":" + ci.fastCharge
                        + ",\"enableTx\":\"disable\",\"wlsAdapterPower\":0,\"bmsStatus\":0"
                        + ",\"uiIconType\":" + ci.uiIconType
                        + ",\"uiPower\":" + ci.uiPower
                        + ",\"cpaPower\":" + ci.cpaPower
                        + ",\"isSupportSpeedCharge\":" + ci.isSupportSpeedCharge
                        + ",\"bypassChgStatus\":0"
                        + ",\"powerbankStatus\":0,\"wlsPowerbankStatus\":0}}";
            case 21:
                // ChargeHelper.isSiliconBattery(): "0" = standard graphite battery.
                return "0";
            case 0:
                return Integer.toString(ci.uiIconType);
            case 1:
                return Integer.toString(ci.uiPower);
            case 2:
                // ChargeUtil.getPsyChargeTechWattage(): parsed via Integer.valueOf() (checked >= 80 for SuperVOOC).
                return Integer.toString(ci.uiPower);
            case 4:
                return Integer.toString(ci.cpaPower);
            case 6:
                return Integer.toString(ci.isSupportSpeedCharge);
            case 24:
                // OplusBatteryService.getDataFromHalByOldInterface(): parsed via Integer.parseInt().
                return "0";
            default:
                return "";
        }
    }

    static SamsungChargeInfo detectSamsungCharge(
            boolean enabled, boolean plugged, String status,
            String chargingType, String chargeType,
            int directStatus, int hvStatus, int pdMaxPowerMw,
            int voltMv, int currMa, SamsungChargeInfo latched) {
        if (!enabled || !plugged) {
            return SamsungChargeInfo.NONE;
        }
        if (status != null) {
            String st = status.trim();
            if ("Discharging".equalsIgnoreCase(st) || "Not charging".equalsIgnoreCase(st)) {
                return SamsungChargeInfo.NONE;
            }
        }
        int pMw = pdMaxPowerMw;
        if (pMw > 100000) {
            pMw /= 1000;
        } else if (pMw > 0 && pMw <= 200) {
            pMw *= 1000;
        }
        int pdW = pMw / 1000;
        int absMa = currMa < 0 ? -currMa : currMa;
        int measW = (voltMv > 0 && absMa > 0) ? (int) (((long) voltMv * (long) absMa) / 1000000L) : 0;
        String ct = chargingType == null ? "" : chargingType.trim().toUpperCase(java.util.Locale.ROOT);
        String ctp = chargeType == null ? "" : chargeType.trim();

        final SamsungChargeInfo cur;
        boolean isDirect = directStatus > 0
                || ct.contains("APDO") || ct.contains("DIRECT") || ct.contains("SFC")
                || pdW >= 20 || measW >= 18;
        if (isDirect) {
            if (pdW >= 35 || measW >= 30) {
                cur = new SamsungChargeInfo(3, 45, 45, 1, 1, 45, 1);
            } else {
                cur = new SamsungChargeInfo(2, 25, 25, 1, 1, 25, 1);
            }
        } else if (hvStatus > 0 || "Fast".equalsIgnoreCase(ctp)
                || ct.contains("AFC") || ct.contains("QC") || ct.contains("HV") || ct.contains("PDIC")) {
            cur = new SamsungChargeInfo(1, 15, 15, 1, 0, 0, 0);
        } else {
            cur = SamsungChargeInfo.NONE;
        }

        if (latched != null && (latched.uiIconType > cur.uiIconType
                || (latched.uiIconType == cur.uiIconType && latched.uiPower > cur.uiPower))) {
            return latched;
        }
        return cur;
    }

    private static boolean isChargerVoocEnabled() {
        String env = System.getenv("ONEOS_GUEST_CHARGER_VOOC");
        if (env != null && !env.isEmpty()) {
            return !"0".equals(env) && !"false".equalsIgnoreCase(env);
        }
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            for (String key : new String[] { "persist.oneos.charger_vooc", "ro.oneos.charger_vooc" }) {
                String v = (String) get.invoke(null, key, "");
                if (v != null && !v.isEmpty()) {
                    return !"0".equals(v) && !"false".equalsIgnoreCase(v);
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static int readFirstIntFile(String[] paths, int defVal) {
        for (String p : paths) {
            int v = readIntFile(new File(p), Integer.MIN_VALUE);
            if (v != Integer.MIN_VALUE) {
                return v;
            }
        }
        return defVal;
    }

    private static String readFirstStringFile(String[] paths, String defVal) {
        for (String p : paths) {
            String v = readStringFile(new File(p), null);
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return defVal;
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
        boolean plugged = (cachedAcOnline | cachedUsbOnline | cachedWlsOnline) > 0;
        String chgType = readFirstStringFile(new String[] {
            "/sys/class/power_supply/battery/charging_type"
        }, "");
        String chargeType = readFirstStringFile(new String[] {
            "/sys/class/power_supply/battery/charge_type"
        }, "");
        int directStatus = readFirstIntFile(new String[] {
            "/sys/class/power_supply/battery/direct_charging_status",
            "/sys/class/power_supply/sec-direct-charger/online"
        }, 0);
        int hvStatus = readFirstIntFile(new String[] {
            "/sys/class/power_supply/battery/hv_charger_status"
        }, 0);
        int pdMaxPower = readFirstIntFile(new String[] {
            "/sys/class/power_supply/battery/pd_max_charge_power",
            "/sys/class/power_supply/battery/max_charger_power",
            "/sys/class/power_supply/sec-direct-charger/power_max"
        }, 0);
        cachedChargeInfo = detectSamsungCharge(
                isChargerVoocEnabled(), plugged, cachedBattStatus,
                chgType, chargeType, directStatus, hvStatus, pdMaxPower,
                cachedBattVoltMv, cachedBattCurrMa, cachedChargeInfo);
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
            currentPowerMode = type > 0 ? (src == RULE_SUPERPOWERSAVE_MODE ? 4 : 1) : 0;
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
                currentPowerMode = type;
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
        if (isPowerSaveActive() || thermalDisabled) return;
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
                                if (now - lastLhbmBoostMs >= 140L && !isPowerSaveActive() && !thermalDisabled) {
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
            case 31:  // 0x1f ColorOS 17: OsenseCpuFrequencySetter short UI burst
            case 42:  // UAH_EVENT_ANIMATION
            case 50:  // ColorOS 17: ScreenshotSenseManager / screenshot transition
            case 64:  // 0x40 ColorOS 17: OSENSE_ACTION_VFX_BOOST (blur/wave/island VFX; clamped to 850ms)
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
            case 403: // 0x193 ColorOS 17: animation transition (seen on A56)
            case 407: // 0x197 ColorOS 17: animation transition (seen on S24 FE & A56)
            case 408: // 0x198 ColorOS 17: OplusLauncher workspace/all-apps animation & requestEventInInfiniti
            case 409: // 0x199 ColorOS 17: FlexibleWindowUtils.cpuBoostForFlexibleWindow
            case 411: // 0x19b ColorOS 17: OplusWorkspace.onScrollStateChanged (released on idle)
            case 446: // 0x1be ColorOS 17: OplusScreenRecorder floatwindow/stopRecord boost
            case 448: // 0x1c0 ColorOS 17: SystemUI requestQsScrollBoost
            case 477: // 0x1dd ColorOS 17: Gallery/transition animation (seen on S24 FE)
            case 491: // 0x1eb ColorOS 17: SystemUI requestQsDialogAnimBoost
                return TIER_ANIM;

            // Tier 3: IME, icon edit, and lightweight launcher/edge pre-warm (no generic 6/7/37/68 touch spam)
            case 39:  // UAH_EVENT_INPUT_METHOD_BOOST
            case 137: // UAH_EVENT_LAUNCHER_ICON_EDIT
            case 426: // 0x1aa ColorOS 17: OplusLauncher onMotionEvent 200ms pre-warm
            case 486: // 0x1e6 ColorOS 17: SystemUI requestSystemUIEdegSwipeDetect / ripple
                return TIER_SCROLL;

            // Deliberately unboosted (TIER_NONE) to avoid thermal throttling and power waste:
            // 6/7/37/68 (OplusUAwareInputHelper touch/drag/scroll/fling),
            // 65/69/74/81/105/111/112/113/150/194/303 (scroll end / misc),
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

        if (isPowerSaveActive() || thermalDisabled
                || (!req.screenoffSupport && !req.isWakeEvent && (!screenOn || backlightOff))) {
            incSkipped();
            return oneway ? req.clientHandle : allocHandle(TIER_NONE, 0L, 0);
        }

        final int timeoutMs = clampTimeoutForRequest(req.tier, req.eventId, req.durationMs);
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

    static int clampTimeout(int tier, long reqDurationMs) {
        return clampTimeoutForRequest(tier, -1, reqDurationMs);
    }

    static int clampTimeoutForRequest(int tier, int eventId, long reqDurationMs) {
        int d = reqDurationMs > 0L ? (int) Math.min(reqDurationMs, 10000L) : 0;
        switch (tier) {
            case TIER_LAUNCH:
                if (d == 0) d = 420;
                int maxMs = (eventId == 1 || eventId == 85) ? 950 : 750;
                return Math.max(220, Math.min(d, maxMs));
            case TIER_ANIM:
                if (d == 0) d = 420;
                return Math.max(180, Math.min(d, 850));
            case TIER_SCROLL:
                if (d == 0) d = 200;
                return Math.max(120, Math.min(d, 320));
            case TIER_DIRECT:
                if (d == 0) d = 300;
                return Math.max(120, Math.min(d, 600));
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
        if (isPowerSaveActive()) return;
        if (!req.screenoffSupport && !req.isWakeEvent) {
            boolean blOn = isBacklightOn(now);
            backlightOff = !blOn;
            if (!screenOn || !blOn) return;
        }

        int temp = readBatteryTempDeciC(now);
        thermalDisabled = (temp >= TEMP_PAUSE_CUTOFF_DECIC);
        if (temp >= TEMP_PAUSE_CUTOFF_DECIC) {
            resetFgUclampOnWorker();
            incSkipped();
            maybeRecordThermalOptimization(now, req.tier, temp);
            return;
        }

        if (req.tier == TIER_LAUNCH || req.tier == TIER_ANIM) {
            maybeBoostLauncherThreadsOnWorker(now);
            maybeBoostSystemUiThreadsOnWorker(now);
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
            int effRemMs = isDirect ? (int) Math.min(600L, Math.max(80L, targetDeadline - now)) : remMs;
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
            int[] list = buildHyPerListFor(req.tier, effRemMs, effReq, temp, cpuTable, gpuTable, busTable, hasTaBoost,
                    taBoostScale, hasEmsLevel, hasZramAppLaunch);
            if (isThermalMitigationActive(req.tier, temp)) {
                maybeRecordThermalOptimization(now, req.tier, temp);
            }
            if (list != null && acquireHyPer(TOKEN_BASE + req.tier, HINT_NONE, list)) {
                tierDeadlines[req.tier] = targetDeadline;
                if (isDirect) {
                    directCpuMinKhz = Math.max(directCpuMinKhz, effReq.cpuMinKhz);
                    directGpuMinKhz = Math.max(directGpuMinKhz, effReq.gpuMinKhz);
                }
                boolean coolFg = (req.tier == TIER_LAUNCH)
                        ? (temp < TEMP_CPU_CUTOFF_DECIC
                                || ((req.isWakeEvent || req.isFodBoost) && temp < TEMP_PAUSE_CUTOFF_DECIC))
                        : (temp < TEMP_ANIM_THROTTLE_DECIC);
                int fgVal = fgUclampForTier(req.tier, coolFg, taBoostScale);
                if (fgVal > 0) {
                    applyFgUclampOnWorker(fgVal, targetDeadline, now);
                }
            }
        }
        if ((req.tier == TIER_LAUNCH || req.tier == TIER_ANIM) && (hasTidLowLatency || hasTidUclampMin)) {
            maybeFindSfUniRenderTidsOnWorker(now);
            boolean coolTid = (req.tier == TIER_LAUNCH)
                    ? (temp < TEMP_CPU_CUTOFF_DECIC)
                    : (temp < TEMP_ANIM_THROTTLE_DECIC);
            if (coolTid && expiresAtMs > tierDeadlines[6] + 40L) {
                int[] sfTids = cachedSfUniRenderTids;
                int sLen = (sfTids != null) ? sfTids.length : 0;
                int[] lTids = cachedLauncherTids;
                int lLen = (lTids != null) ? lTids.length : 0;
                int[] uiTids = cachedSystemUiTids;
                int uLen = (uiTids != null) ? uiTids.length : 0;
                int total = sLen + lLen + uLen;
                if (total > 0) {
                    int[] combined = new int[total];
                    int pos = 0;
                    if (sLen > 0) { System.arraycopy(sfTids, 0, combined, pos, sLen); pos += sLen; }
                    if (lLen > 0) { System.arraycopy(lTids, 0, combined, pos, lLen); pos += lLen; }
                    if (uLen > 0) { System.arraycopy(uiTids, 0, combined, pos, uLen); }
                    int[] tidList = buildTidBoostList(combined, remMs, hasTidLowLatency, hasTidUclampMin,
                            req.tier == TIER_LAUNCH ? 250 : 200);
                    if (tidList != null && acquireHyPer(TOKEN_TID_BOOST, HINT_NONE, tidList)) {
                        tierDeadlines[6] = expiresAtMs;
                    }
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
                    + " activeHandles=" + active + " battTemp=" + cachedRawBattTempDeciC
                    + " effTemp=" + temp + " socTemp=" + cachedSocTempDeciC);
        }
    }

    static int detectTaBoostScale(String emsUclampMax) {
        if (emsUclampMax == null) return 1;
        String s = emsUclampMax.trim();
        if ("100".equals(s) || "max".equals(s)) return 100;
        if ("1024".equals(s)) return 1024;
        return 1;
    }

    static int taValueForTier(int tier, boolean cool, int taBoostScale) {
        if (taBoostScale <= 1) {
            return (tier == TIER_LAUNCH || tier == TIER_ANIM) ? 1 : 0;
        }
        final int pct;
        if (tier == TIER_LAUNCH) {
            pct = cool ? 45 : 35;
        } else if (tier == TIER_ANIM) {
            pct = cool ? 25 : 15;
        } else if (tier == TIER_SCROLL) {
            pct = 0;
        } else {
            pct = 0;
        }
        return pct > 0 ? Math.max(1, (pct * taBoostScale + 50) / 100) : 0;
    }

    static int fgUclampForTier(int tier, boolean cool, int taBoostScale) {
        if (taBoostScale <= 1) {
            return 0;
        }
        final int pct;
        if (tier == TIER_LAUNCH) {
            pct = 45;
        } else if (tier == TIER_ANIM) {
            pct = cool ? 35 : 18;
        } else if (tier == TIER_SCROLL) {
            pct = 0;
        } else {
            pct = 0;
        }
        return pct > 0 ? Math.max(1, (pct * taBoostScale + 50) / 100) : 0;
    }

    static int[] buildHyPerListFor(
            int tier,
            int timeoutMs,
            ParsedRequest req,
            int tempDeciC,
            int[] cpuTable,
            int[] gpuTable,
            int[] busTable,
            boolean hasTaBoost) {
        return buildHyPerListFor(tier, timeoutMs, req, tempDeciC, cpuTable, gpuTable, busTable, hasTaBoost, 1, false);
    }

    static int[] buildHyPerListFor(
            int tier,
            int timeoutMs,
            ParsedRequest req,
            int tempDeciC,
            int[] cpuTable,
            int[] gpuTable,
            int[] busTable,
            boolean hasTaBoost,
            int taBoostScale,
            boolean hasEmsLevel) {
        return buildHyPerListFor(tier, timeoutMs, req, tempDeciC, cpuTable, gpuTable, busTable, hasTaBoost,
                taBoostScale, hasEmsLevel, false);
    }

    static int[] buildHyPerListFor(
            int tier,
            int timeoutMs,
            ParsedRequest req,
            int tempDeciC,
            int[] cpuTable,
            int[] gpuTable,
            int[] busTable,
            boolean hasTaBoost,
            int taBoostScale,
            boolean hasEmsLevel,
            boolean hasZramAppLaunch) {
        int[] buf = new int[16];
        int n = 0;

        int cpuFreq = 0;
        int gpuFreq = 0;
        int busFreq = 0;
        int taVal = 0;
        int emsLvl = 0;
        boolean zramAppLaunch = false;
        boolean isWakeOrFod = (req != null && (req.isWakeEvent || req.isFodBoost));
        boolean coolForCpu = (tempDeciC < TEMP_CPU_CUTOFF_DECIC) || (isWakeOrFod && tempDeciC < TEMP_PAUSE_CUTOFF_DECIC);

        if (tier == TIER_LAUNCH) {
            boolean fod = (req != null && req.isFodBoost);
            boolean coldOrOpen = (req != null && (req.eventId == 1 || req.eventId == 85));
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? (coolForCpu ? 85 : 75) : (coolForCpu ? 72 : 60));
            if (coolForCpu) {
                cpuFreq = pickFreqPct(cpuTable, fod ? (ADRENO ? 72 : 78) : (ADRENO ? 66 : (coldOrOpen ? 76 : 72)));
                busFreq = pickFreqPct(busTable, fod ? 65 : (ADRENO ? 58 : 60));
            }
            taVal = taValueForTier(TIER_LAUNCH, coolForCpu, taBoostScale);
            emsLvl = (!ADRENO && hasEmsLevel) ? (coolForCpu ? 2 : 1) : 0;
            zramAppLaunch = (hasZramAppLaunch && coolForCpu && !fod);
        } else if (tier == TIER_ANIM) {
            boolean coolAnim = (tempDeciC < TEMP_ANIM_THROTTLE_DECIC);
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? (coolAnim ? 80 : 70) : (coolAnim ? 68 : 55));
            if (coolAnim) {
                cpuFreq = pickFreqPct(cpuTable, ADRENO ? 55 : 64);
                busFreq = pickFreqPct(busTable, ADRENO ? 55 : 58);
            }
            taVal = taValueForTier(TIER_ANIM, coolAnim, taBoostScale);
            emsLvl = (!ADRENO && hasEmsLevel) ? (coolAnim ? 2 : (coolForCpu ? 1 : 0)) : 0;
        } else if (tier == TIER_SCROLL) {
            gpuFreq = pickFreqPct(gpuTable, ADRENO ? 60 : 48);
            taVal = 0;
            emsLvl = 0;
        } else if (tier == TIER_DIRECT) {
            if (coolForCpu && req.cpuMinKhz > 0) cpuFreq = snapFreqCap(cpuTable, req.cpuMinKhz, 72);
            if (req.gpuMinKhz > 0) gpuFreq = snapFreqCap(gpuTable, req.gpuMinKhz, ADRENO ? 85 : 82);
            if (cpuFreq == 0 && gpuFreq == 0) return null;
        }

        if (cpuFreq > 0) { buf[n++] = RES_CPU_MIN; buf[n++] = cpuFreq; }
        if (gpuFreq > 0) { buf[n++] = RES_GPU_MIN; buf[n++] = gpuFreq; }
        if (busFreq > 0) { buf[n++] = RES_BUS_MIN; buf[n++] = busFreq; }
        if (hasTaBoost && taVal > 0) { buf[n++] = RES_TA_BOOST; buf[n++] = taVal; }
        if (emsLvl > 0) { buf[n++] = RES_EMSTUNE_LEVEL; buf[n++] = emsLvl; }
        if (zramAppLaunch) { buf[n++] = RES_KERNEL_APP_START_NOTIFY_ZRAM; buf[n++] = 1; }
        if (n == 0) return null;

        buf[n++] = RES_TIMEOUT; buf[n++] = timeoutMs;
        buf[n++] = RES_UID; buf[n++] = 1000;

        int[] out = new int[n];
        System.arraycopy(buf, 0, out, 0, n);
        return out;
    }

    static int[] buildTidBoostList(
            int[] tids,
            int timeoutMs,
            boolean hasTidLowLatency,
            boolean hasTidUclampMin,
            int uclampMinVal) {
        if (tids == null || tids.length == 0 || timeoutMs <= 0
                || (!hasTidLowLatency && (!hasTidUclampMin || uclampMinVal <= 0))) {
            return null;
        }
        int[] unique = new int[12];
        int count = 0;
        for (int i = 0; i < tids.length && count < unique.length; i++) {
            int tid = tids[i];
            if (tid <= 0) continue;
            boolean dup = false;
            for (int j = 0; j < count; j++) {
                if (unique[j] == tid) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                unique[count++] = tid;
            }
        }
        if (count == 0) return null;
        int[] buf = new int[4 + (count * 2) + 4];
        int n = 0;
        if (hasTidLowLatency) {
            buf[n++] = RES_TID_LOW_LATENCY;
            buf[n++] = 1;
        }
        if (hasTidUclampMin && uclampMinVal > 0) {
            buf[n++] = RES_UCLAMP_MIN_BOOST;
            buf[n++] = uclampMinVal;
        }
        for (int i = 0; i < count; i++) {
            buf[n++] = RES_TID;
            buf[n++] = unique[i];
        }
        buf[n++] = RES_TIMEOUT;
        buf[n++] = timeoutMs;
        buf[n++] = RES_UID;
        buf[n++] = 1000;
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
        boolean anyBoostTierLeft = false;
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
                if (e.tier == TIER_LAUNCH || e.tier == TIER_ANIM || e.tier == TIER_SCROLL) anyBoostTierLeft = true;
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
        if ((tier == TIER_LAUNCH || tier == TIER_ANIM) && !hrrTierLeft && tierDeadlines[6] > now) {
            tierDeadlines[6] = 0L;
            releaseHyPer(TOKEN_TID_BOOST);
        }
        if (!anyBoostTierLeft) {
            resetFgUclampOnWorker();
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
        resetFgUclampOnWorker();
        screenRecActive = false;
        directCpuMinKhz = 0L;
        directGpuMinKhz = 0L;
        for (int i = 1; i < tierDeadlines.length; i++) tierDeadlines[i] = 0L;
        for (int t = TOKEN_BASE + 1; t <= TOKEN_TID_BOOST; t++) {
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
        resetFgUclampOnWorker();
        releaseAllHyPerOnWorker();
    }

    private void applyFgUclampOnWorker(int val, long deadlineMs, long now) {
        if ((!hasFgUclamp && !hasFgLatencySensitive) || val <= 0 || deadlineMs <= now) return;
        if (val > activeFgUclampVal || deadlineMs > fgUclampDeadlineMs + 40L) {
            if (hasFgUclamp && (val > activeFgUclampVal || activeFgUclampVal == 0)) {
                if (!writeSysfsString(EMS_FG_UCLAMP_PATH, Integer.toString(val))) {
                    hasFgUclamp = false;
                    activeFgUclampVal = 0;
                    fgUclampDeadlineMs = 0L;
                } else {
                    activeFgUclampVal = Math.max(activeFgUclampVal, val);
                }
            }
            if (hasFgLatencySensitive && !activeFgLatencySensitive
                    && val >= Math.max(1, (25 * taBoostScale + 50) / 100)) {
                if (writeSysfsString(CPUCTL_FG_LATENCY_PATH, "1")) {
                    activeFgLatencySensitive = true;
                } else {
                    hasFgLatencySensitive = false;
                }
            }
            if (activeFgUclampVal > 0 || activeFgLatencySensitive) {
                if (deadlineMs > fgUclampDeadlineMs) {
                    fgUclampDeadlineMs = deadlineMs;
                }
                Handler wh = workerHandler;
                if (wh != null) {
                    if (fgUclampResetTask == null) {
                        fgUclampResetTask = new Runnable() {
                            @Override
                            public void run() {
                                maybeExpireFgUclampOnWorker();
                            }
                        };
                    }
                    wh.removeCallbacks(fgUclampResetTask);
                    wh.postDelayed(fgUclampResetTask, Math.max(50L, fgUclampDeadlineMs - now + 20L));
                }
            }
        }
    }

    private void maybeExpireFgUclampOnWorker() {
        if (!hasFgUclamp && !hasFgLatencySensitive) return;
        if (activeFgUclampVal <= 0 && !activeFgLatencySensitive) return;
        long now = SystemClock.uptimeMillis();
        if (now >= fgUclampDeadlineMs) {
            resetFgUclampOnWorker();
        } else {
            Handler wh = workerHandler;
            Runnable task = fgUclampResetTask;
            if (wh != null && task != null) {
                wh.removeCallbacks(task);
                wh.postDelayed(task, Math.max(20L, fgUclampDeadlineMs - now + 10L));
            }
        }
    }

    private void resetFgUclampOnWorker() {
        Handler wh = workerHandler;
        if (wh != null && fgUclampResetTask != null) {
            wh.removeCallbacks(fgUclampResetTask);
        }
        if (hasFgUclamp && activeFgUclampVal > 0) {
            writeSysfsString(EMS_FG_UCLAMP_PATH, fgUclampBaseline);
        }
        if (hasFgLatencySensitive && activeFgLatencySensitive) {
            writeSysfsString(CPUCTL_FG_LATENCY_PATH, fgLatencyBaseline);
        }
        activeFgUclampVal = 0;
        activeFgLatencySensitive = false;
        fgUclampDeadlineMs = 0L;
    }

    private static void refreshTidsNiceOnWorker(int[] tids) {
        if (tids == null) return;
        for (int i = 0; i < tids.length; i++) {
            int tid = tids[i];
            if (tid <= 0) continue;
            try {
                if (android.os.Process.getThreadPriority(tid) > -10) {
                    android.os.Process.setThreadPriority(tid, -10);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean areTidsAlive(int pid, int[] tids) {
        if (tids == null || tids.length == 0) return false;
        for (int i = 0; i < tids.length; i++) {
            if (!new File("/proc/" + pid + "/task/" + tids[i]).exists()) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameTidSet(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static int[] scanLauncherTidsAndBoost(int pid) {
        int[] tidsBuf = new int[6];
        int tidCount = 0;
        File taskDir = new File("/proc/" + pid + "/task");
        File[] tasks = taskDir.listFiles();
        if (tasks != null) {
            for (int i = 0; i < tasks.length; i++) {
                int tid;
                try {
                    tid = Integer.parseInt(tasks[i].getName());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                boolean target = (tid == pid);
                if (!target) {
                    String comm = readStringFile(new File(tasks[i], "comm"), "");
                    target = "RenderThread".equals(comm)
                            || "hwuiTask0".equals(comm)
                            || "hwuiTask1".equals(comm);
                }
                if (!target) continue;
                if (tidCount < tidsBuf.length) {
                    tidsBuf[tidCount++] = tid;
                }
                try {
                    android.os.Process.setThreadPriority(tid, -10);
                } catch (Throwable ignored) {
                }
            }
        }
        if (tidCount == 0) return null;
        int[] saved = new int[tidCount];
        System.arraycopy(tidsBuf, 0, saved, 0, tidCount);
        return saved;
    }

    private void maybeBoostLauncherThreadsOnWorker(long now) {
        if (boostedLauncherPid > 0) {
            if (new File("/proc/" + boostedLauncherPid).exists()) {
                int[] cur = cachedLauncherTids;
                boolean allAlive = areTidsAlive(boostedLauncherPid, cur);
                if (allAlive) {
                    refreshTidsNiceOnWorker(cur);
                }
                if (allAlive && (cur.length >= 4 || launcherTaskRescanCount >= 4 || (now - lastLauncherScanMs) < 15000L)) {
                    return;
                }
                if (lastLauncherScanMs > 0L && (now - lastLauncherScanMs) < 15000L) {
                    if (!allAlive) cachedLauncherTids = null;
                    return;
                }
                lastLauncherScanMs = now;
                launcherTaskRescanCount++;
                int[] found = scanLauncherTidsAndBoost(boostedLauncherPid);
                if (found != null) {
                    boolean changed = !sameTidSet(cur, found);
                    cachedLauncherTids = found;
                    if (changed) {
                        log("launcher VIP priority applied pid=" + boostedLauncherPid + " tids=" + found.length + " (nice=-10)");
                    }
                } else if (!allAlive) {
                    cachedLauncherTids = null;
                }
                return;
            }
            boostedLauncherPid = -1;
            cachedLauncherTids = null;
            launcherTaskRescanCount = 0;
        }
        if (lastLauncherScanMs > 0L && (now - lastLauncherScanMs) < 15000L) {
            return;
        }
        lastLauncherScanMs = now;
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return;
        int foundPid = -1;
        for (int i = 0; i < entries.length; i++) {
            String name = entries[i].getName();
            if (name.isEmpty()) continue;
            boolean allDigits = true;
            for (int j = 0; j < name.length(); j++) {
                char ch = name.charAt(j);
                if (ch < '0' || ch > '9') {
                    allDigits = false;
                    break;
                }
            }
            if (!allDigits) continue;
            String cmd = readProcCmdlineName(new File(entries[i], "cmdline"));
            if ("com.android.launcher".equals(cmd)) {
                try {
                    foundPid = Integer.parseInt(name);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                break;
            }
        }
        if (foundPid <= 0) return;
        int[] saved = scanLauncherTidsAndBoost(foundPid);
        cachedLauncherTids = saved;
        boostedLauncherPid = foundPid;
        launcherTaskRescanCount = 0;
        log("launcher VIP priority applied pid=" + foundPid + " tids=" + (saved != null ? saved.length : 0) + " (nice=-10)");
    }

    static boolean isSystemUiAnimThread(String comm) {
        return "wmshell.main".equals(comm)
                || "wmshell.anim".equals(comm)
                || "RenderThread".equals(comm);
    }

    private static int[] scanSystemUiTidsAndBoost(int pid) {
        int[] tidsBuf = new int[5];
        int tidCount = 0;
        File taskDir = new File("/proc/" + pid + "/task");
        File[] tasks = taskDir.listFiles();
        if (tasks != null) {
            for (int i = 0; i < tasks.length; i++) {
                String comm = readStringFile(new File(tasks[i], "comm"), "");
                if (!isSystemUiAnimThread(comm)) continue;
                int tid;
                try {
                    tid = Integer.parseInt(tasks[i].getName());
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (tid <= 0) continue;
                if (tidCount < tidsBuf.length) {
                    tidsBuf[tidCount++] = tid;
                }
                try {
                    android.os.Process.setThreadPriority(tid, -10);
                } catch (Throwable ignored) {
                }
            }
        }
        if (tidCount == 0) return null;
        int[] saved = new int[tidCount];
        System.arraycopy(tidsBuf, 0, saved, 0, tidCount);
        return saved;
    }

    private void maybeBoostSystemUiThreadsOnWorker(long now) {
        if (cachedSystemUiPid > 0) {
            if (new File("/proc/" + cachedSystemUiPid).exists()) {
                int[] cur = cachedSystemUiTids;
                boolean allAlive = areTidsAlive(cachedSystemUiPid, cur);
                if (allAlive) {
                    refreshTidsNiceOnWorker(cur);
                }
                if (allAlive && (cur.length >= 4 || systemUiTaskRescanCount >= 5 || (now - lastSystemUiScanMs) < 15000L)) {
                    return;
                }
                if (lastSystemUiScanMs > 0L && (now - lastSystemUiScanMs) < 15000L) {
                    if (!allAlive) cachedSystemUiTids = null;
                    return;
                }
                lastSystemUiScanMs = now;
                systemUiTaskRescanCount++;
                int[] found = scanSystemUiTidsAndBoost(cachedSystemUiPid);
                if (found != null) {
                    boolean changed = !sameTidSet(cur, found);
                    cachedSystemUiTids = found;
                    if (changed) {
                        log("systemui anim VIP priority applied pid=" + cachedSystemUiPid + " tids=" + found.length + " (nice=-10)");
                    }
                } else if (!allAlive) {
                    cachedSystemUiTids = null;
                }
                return;
            }
            cachedSystemUiPid = -1;
            cachedSystemUiTids = null;
            systemUiTaskRescanCount = 0;
        }
        if (lastSystemUiScanMs > 0L && (now - lastSystemUiScanMs) < 15000L) {
            return;
        }
        lastSystemUiScanMs = now;
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return;
        int foundPid = -1;
        for (int i = 0; i < entries.length; i++) {
            String name = entries[i].getName();
            if (name.isEmpty()) continue;
            boolean allDigits = true;
            for (int j = 0; j < name.length(); j++) {
                char ch = name.charAt(j);
                if (ch < '0' || ch > '9') {
                    allDigits = false;
                    break;
                }
            }
            if (!allDigits) continue;
            String cmd = readProcCmdlineName(new File(entries[i], "cmdline"));
            if (!"com.android.systemui".equals(cmd)) continue;
            // Strictly guest SystemUI (never host One UI SystemUI).
            if (!new File("/proc/" + name + "/root/data/oneos_genv.sh").exists()) continue;
            try {
                foundPid = Integer.parseInt(name);
            } catch (NumberFormatException ignored) {
                continue;
            }
            break;
        }
        if (foundPid <= 0) return;
        int[] saved = scanSystemUiTidsAndBoost(foundPid);
        cachedSystemUiTids = saved;
        cachedSystemUiPid = foundPid;
        systemUiTaskRescanCount = 0;
        log("systemui anim VIP priority applied pid=" + foundPid + " tids=" + (saved != null ? saved.length : 0) + " (nice=-10)");
    }

    static boolean isSurfaceFlingerCmdline(String cmd) {
        if (cmd == null || cmd.isEmpty()) return false;
        return "surfaceflinger".equals(cmd) || cmd.endsWith("/surfaceflinger");
    }

    static boolean isSfUniRenderThread(String comm) {
        return "UniRenderEngine".equals(comm) || "UniRenderThread".equals(comm);
    }

    private void maybeFindSfUniRenderTidsOnWorker(long now) {
        if (cachedSfPid > 0) {
            if (!new File("/proc/" + cachedSfPid).exists()) {
                cachedSfPid = -1;
                cachedSfUniRenderTids = null;
                sfTaskRescanCount = 0;
            } else {
                int[] cur = cachedSfUniRenderTids;
                boolean allAlive = areTidsAlive(cachedSfPid, cur);
                if (allAlive) {
                    refreshTidsNiceOnWorker(cur);
                }
                long rescanInterval = allAlive ? 30000L : 15000L;
                if (allAlive && (cur.length >= 2 || sfTaskRescanCount >= 6 || (now - lastSfScanMs) < rescanInterval)) {
                    return;
                }
                if (!allAlive && cur == null && (sfTaskRescanCount >= 6 || (now - lastSfScanMs) < rescanInterval)) {
                    return;
                }
                if (lastSfScanMs > 0L && (now - lastSfScanMs) < rescanInterval) {
                    if (!allAlive) cachedSfUniRenderTids = null;
                    return;
                }
                lastSfScanMs = now;
                sfTaskRescanCount++;
                int[] found = scanSfUniRenderTids(cachedSfPid);
                if (found != null) {
                    boolean changed = !sameTidSet(cur, found);
                    cachedSfUniRenderTids = found;
                    refreshTidsNiceOnWorker(found);
                    if (changed) {
                        log("SF UniRender cached pid=" + cachedSfPid + " tids=" + formatTidList(found));
                    }
                } else if (!allAlive) {
                    cachedSfUniRenderTids = null;
                }
                return;
            }
        }
        if (lastSfScanMs > 0L && (now - lastSfScanMs) < 15000L) {
            return;
        }
        lastSfScanMs = now;
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return;
        for (int i = 0; i < entries.length; i++) {
            String name = entries[i].getName();
            if (name.isEmpty()) continue;
            boolean allDigits = true;
            for (int j = 0; j < name.length(); j++) {
                char ch = name.charAt(j);
                if (ch < '0' || ch > '9') {
                    allDigits = false;
                    break;
                }
            }
            if (!allDigits) continue;
            String cmd = readProcCmdlineName(new File(entries[i], "cmdline"));
            if (!isSurfaceFlingerCmdline(cmd)) continue;
            // Strictly guest SurfaceFlinger (never host One UI SF).
            if (!new File("/proc/" + name + "/root/data/oneos_genv.sh").exists()) continue;
            int sfPid;
            try {
                sfPid = Integer.parseInt(name);
            } catch (NumberFormatException ignored) {
                continue;
            }
            cachedSfPid = sfPid;
            sfTaskRescanCount = 0;
            int[] found = scanSfUniRenderTids(sfPid);
            cachedSfUniRenderTids = found;
            if (found != null) {
                refreshTidsNiceOnWorker(found);
                log("SF UniRender cached pid=" + sfPid + " tids=" + formatTidList(found));
            }
            return;
        }
    }

    private static int[] scanSfUniRenderTids(int sfPid) {
        File taskDir = new File("/proc/" + sfPid + "/task");
        File[] tasks = taskDir.listFiles();
        if (tasks == null) return null;
        int[] buf = new int[4];
        int count = 0;
        for (int k = 0; k < tasks.length && count < buf.length; k++) {
            String comm = readStringFile(new File(tasks[k], "comm"), "");
            if (!isSfUniRenderThread(comm)) continue;
            try {
                int tid = Integer.parseInt(tasks[k].getName());
                if (tid > 0) buf[count++] = tid;
            } catch (NumberFormatException ignored) {
            }
        }
        if (count == 0) return null;
        int[] out = new int[count];
        System.arraycopy(buf, 0, out, 0, count);
        return out;
    }

    private static String formatTidList(int[] tids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tids.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(tids[i]);
        }
        return sb.toString();
    }

    private static String readProcCmdlineName(File f) {
        if (f == null || !f.isFile()) return "";
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[128];
            int n = fis.read(buf);
            if (n <= 0) return "";
            int end = n;
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) {
                    end = i;
                    break;
                }
            }
            return new String(buf, 0, end, StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean writeSysfsString(String path, String val) {
        try (FileOutputStream fos = new FileOutputStream(path)) {
            fos.write(val.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void refreshHostFlagsOnWorker(long now) {
        int temp = readBatteryTempDeciC(now);
        thermalDisabled = (temp >= TEMP_PAUSE_CUTOFF_DECIC);
        backlightOff = !isBacklightOn(now);
        if (lastPowerSaveReadMs == 0L || (now - lastPowerSaveReadMs >= 5000L)) {
            lastPowerSaveReadMs = now;
            boolean prev = sysPowerSave;
            boolean cur = readPowerSaveFlagFile(powerSaveFlagFile);
            sysPowerSave = cur;
            if (!prev && cur) {
                releaseAllHyPerOnWorker();
                log("system powerSave enabled: released HyPer boosts");
            }
        }
    }

    static boolean readPowerSaveFlagFile(File f) {
        return f != null && f.isFile() && readIntFile(f, 0) != 0;
    }

    static boolean isScreenRecordingVirtualDisplay(int type, String name, String ownerPkg) {
        if (type != DISPLAY_TYPE_VIRTUAL) return false;
        if (name != null) {
            String nl = name.toLowerCase(java.util.Locale.US);
            if (nl.startsWith("scrcpy")) return false;
        }
        if (ownerPkg != null && ("com.android.shell".equals(ownerPkg)
                || "com.genymobile.scrcpy".equals(ownerPkg))) {
            return false;
        }
        return true;
    }

    /**
     * While ColorOS Screen Recorder (or another VirtualDisplay caster) is active, SurfaceFlinger GPU-composites
     * both the primary panel and the VirtualDisplay (plus a GLES20 RenderGLTask pass in 60 fps mode).
     * Exynos's conservative GPU governor idles down to ~252 MHz between VSync bursts, causing jank during
     * Dynamic FPS and 60 fps recording. Hold a modest GPU + BUS (+ light CPU) HyPer floor while a
     * Display.TYPE_VIRTUAL display exists and release it immediately when recording stops.
     */
    private void pollScreenRecordingOnWorker(long now) {
        if (!screenOn || backlightOff || isPowerSaveActive() || thermalDisabled) {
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
            if (hasTaBoost) {
                buf[n++] = RES_TA_BOOST;
                buf[n++] = taBoostScale > 1 ? Math.max(1, (15 * taBoostScale + 50) / 100) : 1;
            }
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
                Field fName = null;
                try { fName = diClass.getField("name"); } catch (Throwable ignored) {}
                Field fOwner = null;
                try { fOwner = diClass.getField("ownerPackageName"); } catch (Throwable ignored) {}
                cachedDisplayBinder = b;
                cachedDisplayMgr = dm;
                mGetDisplayIdsBool = getIdsBool;
                mGetDisplayIdsNoArg = getIdsNoArg;
                mGetDisplayInfo = getInfo;
                fDisplayInfoType = fType;
                fDisplayInfoName = fName;
                fDisplayInfoOwnerPkg = fOwner;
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
                if (info == null) continue;
                int dtype = fDisplayInfoType.getInt(info);
                String name = null;
                String owner = null;
                if (fDisplayInfoName != null) {
                    Object no = fDisplayInfoName.get(info);
                    if (no instanceof String) name = (String) no;
                }
                if (fDisplayInfoOwnerPkg != null) {
                    Object oo = fDisplayInfoOwnerPkg.get(info);
                    if (oo instanceof String) owner = (String) oo;
                }
                if (isScreenRecordingVirtualDisplay(dtype, name, owner)) {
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
            boolean emsLvl = queryBool(b, HYPER_TX_CHECK_RES, RES_EMSTUNE_LEVEL);
            boolean zramLaunch = queryBool(b, HYPER_TX_CHECK_RES, RES_KERNEL_APP_START_NOTIFY_ZRAM);
            boolean tidLat = queryBool(b, HYPER_TX_CHECK_RES, RES_TID_LOW_LATENCY);
            boolean tidUclamp = queryBool(b, HYPER_TX_CHECK_RES, RES_UCLAMP_MIN_BOOST);
            boolean hrr = queryBool(b, HYPER_TX_CHECK_HINT, HINT_GESTURE_HRR);
            int scale = new File("/sys/kernel/ems/taskgroup/top-app/uclamp_min").exists()
                    ? detectTaBoostScale(readStringFile(new File("/sys/kernel/ems/taskgroup/top-app/uclamp_max"), ""))
                    : 1;
            File fgFile = new File(EMS_FG_UCLAMP_PATH);
            boolean fgOk = !ADRENO && scale > 1 && fgFile.isFile() && fgFile.canWrite();
            String fgBase = "0";
            if (fgOk) {
                String rawBase = readStringFile(fgFile, "0");
                if (rawBase == null || rawBase.isEmpty() || "0.00".equals(rawBase)) {
                    fgBase = "0";
                } else {
                    try {
                        double d = Double.parseDouble(rawBase);
                        fgBase = d <= 0.0 ? "0" : Integer.toString((int) Math.round(d));
                    } catch (NumberFormatException ignored) {
                        fgBase = "0";
                    }
                }
            }
            // Samsung Exynos EMS routes processes via /sys/kernel/ems/taskgroup (leaving /dev/cpuctl/foreground empty).
            File fgLatFile = new File(CPUCTL_FG_LATENCY_PATH);
            boolean hasEmsTaskgroup = new File("/sys/kernel/ems/taskgroup").isDirectory();
            boolean fgLatOk = !ADRENO && scale > 1 && !hasEmsTaskgroup && fgLatFile.isFile() && fgLatFile.canWrite();
            String fgLatBase = "0";
            if (fgLatOk) {
                String rawLat = readStringFile(fgLatFile, "0");
                fgLatBase = "1".equals(rawLat) ? "1" : "0";
            }
            hyper = b;
            cpuTable = cpu;
            gpuTable = gpu;
            busTable = bus;
            hasLpm = lpm;
            hasTaBoost = ta;
            taBoostScale = scale;
            hasEmsLevel = emsLvl;
            hasZramAppLaunch = zramLaunch;
            hasTidLowLatency = tidLat;
            hasTidUclampMin = tidUclamp;
            hasFgUclamp = fgOk;
            fgUclampBaseline = fgBase;
            hasFgLatencySensitive = fgLatOk;
            fgLatencyBaseline = fgLatBase;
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

    static int parseThermalZoneDeciC(int raw) {
        if (raw <= 0 || raw > 120000) return -1;
        if (raw >= 1000) return raw / 100;
        if (raw >= 100) return raw;
        return raw * 10;
    }

    static int classifyThermalZoneType(String type) {
        if (type == null) return 0;
        String t = type.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.isEmpty() || t.contains("battery") || t.contains("usb") || t.contains("chg")
                || t.contains("subbat") || t.contains("midl") || t.contains("little")) {
            return 0;
        }
        if (t.contains("skin") || t.contains("quiet") || t.contains("ap_therm") || t.contains("xo_therm")) {
            return 1;
        }
        if ("big".equals(t) || "midh".equals(t) || "mid".equals(t)
                || "g3d".equals(t) || "gpu".equals(t) || "ap".equals(t)
                || t.startsWith("cpu-0-0") || t.startsWith("gpuss-0") || t.startsWith("gpu-")) {
            return 2;
        }
        return 0;
    }

    static int effectiveThermalDeciC(int battDeciC, int skinDeciC, int socDeciC) {
        int eff = battDeciC;
        if (skinDeciC >= SKIN_PAUSE_DECIC || socDeciC >= SOC_PAUSE_DECIC) {
            eff = Math.max(eff, TEMP_PAUSE_CUTOFF_DECIC);
        } else if (skinDeciC >= SKIN_CPU_CUTOFF_DECIC || socDeciC >= SOC_CPU_CUTOFF_DECIC) {
            eff = Math.max(eff, TEMP_CPU_CUTOFF_DECIC);
        } else if (skinDeciC >= SKIN_THROTTLE_DECIC || socDeciC >= SOC_THROTTLE_DECIC) {
            eff = Math.max(eff, TEMP_ANIM_THROTTLE_DECIC);
        }
        return eff;
    }

    private void probeThermalZonesOnce() {
        if (thermalZonesProbed) return;
        thermalZonesProbed = true;
        File dir = new File("/sys/class/thermal");
        File[] entries = dir.listFiles();
        if (entries == null) return;
        File[] skinBuf = new File[4];
        File[] socBuf = new File[6];
        int skinCount = 0;
        int socCount = 0;
        for (int i = 0; i < entries.length; i++) {
            File z = entries[i];
            if (!z.getName().startsWith("thermal_zone")) continue;
            File tf = new File(z, "temp");
            if (!tf.canRead()) continue;
            int cls = classifyThermalZoneType(readStringFile(new File(z, "type"), ""));
            if (cls == 1 && skinCount < skinBuf.length) {
                skinBuf[skinCount++] = tf;
            } else if (cls == 2 && socCount < socBuf.length) {
                socBuf[socCount++] = tf;
            }
        }
        if (skinCount > 0) {
            skinTempFiles = new File[skinCount];
            System.arraycopy(skinBuf, 0, skinTempFiles, 0, skinCount);
        }
        if (socCount > 0) {
            socTempFiles = new File[socCount];
            System.arraycopy(socBuf, 0, socTempFiles, 0, socCount);
        }
    }

    private static int readMaxThermalZoneDeciC(File[] files) {
        if (files == null) return -1;
        int max = -1;
        for (int i = 0; i < files.length; i++) {
            int val = parseThermalZoneDeciC(readIntFile(files[i], -1));
            if (val > max) max = val;
        }
        return max;
    }

    private int readBatteryTempDeciC(long now) {
        if (now - lastTempReadMs < 5000L) return cachedTempDeciC;
        lastTempReadMs = now;
        int batt = readIntFile(new File("/sys/class/power_supply/battery/temp"), 300);
        if (batt < -200 || batt > 900) batt = 300;
        probeThermalZonesOnce();
        int maxSkin = readMaxThermalZoneDeciC(skinTempFiles);
        int maxSoc = readMaxThermalZoneDeciC(socTempFiles);
        cachedRawBattTempDeciC = batt;
        cachedSkinTempDeciC = maxSkin;
        cachedSocTempDeciC = maxSoc;
        int eff = effectiveThermalDeciC(batt, maxSkin, maxSoc);
        cachedTempDeciC = eff;
        return eff;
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

    static int parseGpuBusyText(String raw) {
        if (raw == null) return -1;
        int n = raw.length();
        int i = 0;
        while (i < n) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') break;
            i++;
        }
        if (i >= n) return -1;
        int start = i;
        while (i < n) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') break;
            i++;
        }
        try {
            long val = Long.parseLong(raw.substring(start, i));
            if (val < 0L) return 0;
            if (val > 100L) return 100;
            return (int) val;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int readGpuBusyPercent() {
        synchronized (gpuStateLock) {
            long now = SystemClock.uptimeMillis();
            if (cachedGpuBusyPct >= 0 && (now - lastGpuBusyReadMs) < 200L) {
                return cachedGpuBusyPct;
            }
            if (!gpuBusyProbed) {
                gpuBusyProbed = true;
                for (int i = 0; i < GPU_BUSY_PATHS.length; i++) {
                    String p = GPU_BUSY_PATHS[i];
                    if (new File(p).canRead()) {
                        gpuBusyPath = p;
                        break;
                    }
                }
            }
            if (gpuBusyPath == null) return -1;
            int parsed = -1;
            try (BufferedReader r = new BufferedReader(new FileReader(gpuBusyPath))) {
                parsed = parseGpuBusyText(r.readLine());
            } catch (Throwable ignored) {
            }
            if (parsed >= 0) {
                cachedGpuBusyPct = parsed;
                lastGpuBusyReadMs = now;
                return parsed;
            }
            return cachedGpuBusyPct;
        }
    }

    static final class StateRequest {
        final int parcelType;
        final int[] reqIds;

        StateRequest(int parcelType, int[] reqIds) {
            this.parcelType = parcelType;
            this.reqIds = reqIds;
        }
    }

    static int[] readStateRequestIds(Parcel data) {
        return readStateRequest(data).reqIds;
    }

    static StateRequest readStateRequest(Parcel data) {
        int[] empty = new int[0];
        StateRequest emptyReq = new StateRequest(0, empty);
        if (data == null || data.dataAvail() < 4 || data.readInt() == 0) {
            return emptyReq;
        }
        if (data.dataAvail() < 4) {
            data.setDataPosition(data.dataSize());
            return emptyReq;
        }
        int start = data.dataPosition();
        int size = data.readInt();
        if (size < 4) {
            return emptyReq;
        }
        int dataSize = data.dataSize();
        long endL = (long) start + (long) size;
        int end = (endL >= (long) dataSize) ? dataSize : (int) endL;
        if (end < start) end = dataSize;
        try {
            if (data.dataPosition() + 8 > end) return emptyReq;
            int parcelType = data.readInt();
            int count = data.readInt();
            if (count <= 0) return new StateRequest(parcelType, empty);
            if (count > 64) count = 64;
            int[] ids = new int[count];
            int n = 0;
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
                    if (data.dataPosition() + 4 <= dEnd) {
                        ids[n++] = data.readInt();
                    }
                } finally {
                    data.setDataPosition(dEnd);
                }
            }
            if (n == count) return new StateRequest(parcelType, ids);
            int[] trimmed = new int[n];
            System.arraycopy(ids, 0, trimmed, 0, n);
            return new StateRequest(parcelType, trimmed);
        } catch (Throwable ignored) {
            return emptyReq;
        } finally {
            data.setDataPosition(end);
        }
    }

    static String resolveStateReplyValue(int parcelType, int resId, int curPowerMode, int gpuBusyPct) {
        if (parcelType == URCC_PARCEL_TYPE_GET_PM_STATUS) {
            return (resId == curPowerMode) ? "1" : "0";
        }
        if (parcelType == URCC_PARCEL_TYPE_GET_FEATURE_STATUS) {
            return "0";
        }
        if ((resId == UAH_RES_GPU_BUSY_PERCENTAGE || resId == UAH_RES_GPU_MEASURE_LOADING) && gpuBusyPct >= 0) {
            return String.valueOf(gpuBusyPct);
        }
        return null;
    }

    private void writeResStateReply(Parcel reply, StateRequest sreq) {
        if (sreq == null || sreq.reqIds.length == 0) {
            reply.writeInt(0);
            return;
        }
        int parcelType = sreq.parcelType;
        int[] reqIds = sreq.reqIds;
        int gpuPct = -1;
        if (parcelType != URCC_PARCEL_TYPE_GET_PM_STATUS && parcelType != URCC_PARCEL_TYPE_GET_FEATURE_STATUS) {
            for (int i = 0; i < reqIds.length; i++) {
                int id = reqIds[i];
                if (id == UAH_RES_GPU_BUSY_PERCENTAGE || id == UAH_RES_GPU_MEASURE_LOADING) {
                    gpuPct = readGpuBusyPercent();
                    break;
                }
            }
        }
        int curMode = currentPowerMode;
        String[] vals = new String[reqIds.length];
        int matchedCount = 0;
        for (int i = 0; i < reqIds.length; i++) {
            String val = resolveStateReplyValue(parcelType, reqIds[i], curMode, gpuPct);
            if (val != null) {
                vals[i] = val;
                matchedCount++;
            }
        }
        if (matchedCount == 0) {
            reply.writeInt(0);
            return;
        }
        reply.writeInt(matchedCount);
        for (int i = 0; i < reqIds.length; i++) {
            String valStr = vals[i];
            if (valStr == null) {
                continue;
            }
            reply.writeInt(1);
            int start = reply.dataPosition();
            reply.writeInt(0);
            reply.writeInt(reqIds[i]);
            reply.writeInt(0);
            reply.writeString(valStr);
            reply.writeString("");
            reply.writeString("");
            int end = reply.dataPosition();
            reply.setDataPosition(start);
            reply.writeInt(end - start);
            reply.setDataPosition(end);
        }
    }

    static boolean isThermalMitigationActive(int tier, int tempDeciC) {
        if (tempDeciC >= TEMP_PAUSE_CUTOFF_DECIC) {
            return true;
        }
        if ((tier == TIER_LAUNCH || tier == TIER_DIRECT) && tempDeciC >= TEMP_CPU_CUTOFF_DECIC) {
            return true;
        }
        return tier == TIER_ANIM && tempDeciC >= TEMP_ANIM_THROTTLE_DECIC;
    }

    static boolean shouldIncrementThermalCounter(long nowMs, long lastMs, long cooldownMs) {
        return lastMs == 0L || (nowMs - lastMs) >= cooldownMs;
    }

    static int parseThermalCounter(String raw) {
        if (raw == null) return 0;
        String s = raw.trim();
        if (s.isEmpty() || "null".equals(s)) return 0;
        try {
            int val = Integer.parseInt(s);
            return Math.max(val, 0);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void maybeRecordThermalOptimization(final long nowMs, final int tier, final int tempDeciC) {
        if (touchMode || !isThermalMitigationActive(tier, tempDeciC)) return;
        synchronized (thermalOptLock) {
            if (thermalOptInFlight || !shouldIncrementThermalCounter(nowMs, lastThermalOptMs, THERMAL_OPT_COOLDOWN_MS)) {
                return;
            }
            lastThermalOptMs = nowMs;
            thermalOptInFlight = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String curRaw = runSettingsCmd("get", THERMAL_OPT_SETTING_KEY, null);
                    int next = parseThermalCounter(curRaw) + 1;
                    if (runSettingsCmd("put", THERMAL_OPT_SETTING_KEY, Integer.toString(next)) != null) {
                        log("thermal opt counter -> " + next + " (tier=" + tier + " battTemp=" + tempDeciC + ")");
                    }
                } catch (Throwable ignored) {
                } finally {
                    synchronized (thermalOptLock) {
                        thermalOptInFlight = false;
                    }
                }
            }
        }, "oneos-thermal-opt");
        t.setDaemon(true);
        t.start();
    }

    private static String runSettingsCmd(String op, String key, String val) {
        java.lang.Process p = null;
        try {
            String[] cmd = val == null
                    ? new String[] { "/system/bin/settings", op, "system", key }
                    : new String[] { "/system/bin/settings", op, "system", key, val };
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String firstLine = "";
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String ln = r.readLine();
                if (ln != null) firstLine = ln;
            }
            if (!p.waitFor(5L, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? firstLine : null;
        } catch (Throwable t) {
            if (p != null) p.destroyForcibly();
            return null;
        }
    }

    private static void log(String msg) {
        System.out.println(msg);
        System.out.flush();
    }
}
