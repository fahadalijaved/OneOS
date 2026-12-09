import android.os.IBinder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;

/**
 * OneOS: One UI's heat control (SIOP) for a guest on a Galaxy (HyperOS 4 Global on the S26 Ultra, 2026-12-07;
 * owner: "make the heat management 1:1 as One UI. shouldn't overheat").
 *
 * In a guest session Samsung's thermal HAL keeps running and computes the SKIN temperature, but the policy that acts
 * on it is gone: SDHMS (com.sec.android.sdhms) runs SIOP from an encrypted XML policy and applies it through One UI
 * framework services. Nothing in a guest throttles between 36 and 78 C skin except OneOS's own coarse heat cap.
 * This helper runs that policy, with the numbers of this model's decrypted policy (siop_model.xml layered over
 * siop_default.xml, docs/hyperos.md), on the knobs a root process can reach:
 *
 * Input: SKIN from the guest's thermal service (IThermalService.getCurrentTemperaturesWithType(TYPE_SKIN)), which is
 * Samsung's HAL value, the one `dumpsys thermalservice` prints and the one SIOP steers by (every limiter of the model
 * policy has tempType SKIN). In tenths of a degree, as SDHMS works.
 *
 * CPUFreqMax and GPUFreqMax: SDHMS's multistage PID limiter (k5/k4, PID o5/p0), read from its code:
 * - Stages are the limiter's temp list (38, 40, 42, 45 C). The stage is the highest one whose temperature is at or
 *   under SKIN, the first one at least (k4.h1). A stage sets the PID's setpoint to its own temperature (k4.U ->
 *   d1 -> p0.n: the error history is shifted by the setpoint change, the PID is not reset) and the floor of the cap
 *   to its own minimum (min_high / min).
 * - The PID is incremental (p0.b): error e = setpoint - SKIN, history of the last three errors; P = p x (e0 - e1),
 *   scaled by p_ratio (0.25 for the CPU) while SKIN is above the setpoint and falling, or more than 4 C (field f =
 *   40) under it and rising (p0.i); I = i x e0 x dt; D = d x ((e0 - e1) - (e1 - e2)) / dt; dt in whole seconds of
 *   (now - last - 300 ms), 10 on the first sample, at most 60 (and then the history restarts).
 * - Each sample the cap moves by round(output x unit) (unit 1300 kHz for the CPU, 0.4 MHz for the GPU; k4.n: l0 +=
 *   round(out x T)), is held at the stage floor and the hardware range, and is then snapped to a supported frequency
 *   (k4.R); a cap at or over the top is "no limit" (-1).
 * - Below the first stage the same PID keeps running with the first setpoint, so the cap climbs back to the top by
 *   itself and is released, as SDHMS does.
 * - A sample every 2 s, as SDHMS's SIOP cycle (its "SIOP::" log line).
 * - The CPU gains are fitted to One UI itself, not the policy's p50 i1 d30 with p_ratio 0.25: on the S26 Ultra
 *   (12-07, 8 cores busy, charging, screen on) One UI's caps, replayed against its own SKIN trace (a cap depends on
 *   nothing else), are matched within 180 MHz on average by p100 i2 d0 with no p_ratio and within 420 MHz by the
 *   policy's values. With those this helper held 1555 MHz all through a cooling in which One UI went from 1632 to
 *   3974 MHz in 60 s (SKIN 44.6 -> 41.7 C). The GPU's policy values already match (130 MHz on average).
 * The floor is min_high (2438400, 2112000, 1862400, 1632000) while the CPUs are not saturated and min (the lower
 * list) from a 75 % busy share of all CPUs: SDHMS picks between them from its load tracking (load_gap, not read
 * further); One UI went down to min with every core busy. UI work stays on min_high. The GPU's has a single list.
 * CPUFreqMax values are virtual frequencies of Samsung's cpufreq_limit kernel driver (its cpufreq_table; every
 * value of the policy is one), the node One UI's DVFS chain (SemDvfsManager -> CFMS -> HyPer) ends at. Its vtable
 * splits a virtual frequency into a max per cluster (2112000: prime 2112000, perf 2112000; 1267200: prime 1267200,
 * perf 1228800). This helper writes that split into each policy's scaling_max_freq itself and leaves the driver's
 * cpufreq_max_limit alone. Without the driver: the big cluster's frequencies, the same cap clamped per cluster.
 *
 * Charging (the battery's status Charging): CHG+DISPLAY, with the screen on from 36 C SDHMS writes siop_level 80
 * (2 C hysteresis); with the screen off (CHG) no limit, 100. Not charging: 100. The screen state is the guest's
 * PowerManager (isInteractive), the panel backlight's brightness if that cannot be asked.
 *
 * sys.siop.level: the SKIN level -3..8 (30, 32 ... 52 C) as SDHMS publishes it for apps.
 *
 * Not reproduced: the brightness step limiter (40 / 42 / 45 / 47 C -> 214 / 172 / 125 / 100 of 255): SDHMS sets it
 * through One UI's DisplayManager (setMasterBrightnessLimit), which HyperOS does not have, and the panel's backlight
 * cooling device (panel0-backlight) works in the panel's 12750 levels behind HyperOS's own brightness curve, so its
 * 214 would not be One UI's 214. Also not: the boost scenarios (AppStart, SIPStart, OverLimit lift the cap briefly),
 * the low heat mode, the modem and Wi-Fi limiters (Samsung's telephony/Wi-Fi managers), refresh rate (off at 53 C),
 * multi-window, camera fps (Samsung's camera reads sys.siop.level itself), the overheat warnings.
 *
 * Every limit is released when the guest's system_server is gone or the flag file (second argument) is removed, and
 * by return_to_oneui.sh if this process died first ($STAGE/data/oneos_thermal.active). Run as root in the guest:
 * app_process ... OneOSThermal <guest system_server pid> [flag file]; logs a line per change.
 */
public final class OneOSThermal {
    private static final int[] STAGES = {380, 400, 420, 450};
    private static final int[] CPU_FLOOR = {2112000, 1747200, 1497600, 1267200};   // min (kHz)
    private static final int[] CPU_FLOOR_HIGH = {2438400, 2112000, 1862400, 1632000}; // min_high (kHz)
    // Busy share of all CPUs (percent) from which the lower floors apply. One UI on the S26 Ultra (12-07): with
    // every core busy its CPU cap went down to min (1497.6 / 1267.2 MHz); the light loads of UI use keep min_high.
    private static final int HEAVY_LOAD = 75;
    private static final int[] GPU_FLOOR = {578, 578, 500, 160};                     // MHz
    private static final int GAP = 20;
    private static final int CHARGE_T = 360;
    private static final long PERIOD_MS = 2000;

    private static final String CPUFREQ = "/sys/devices/system/cpu/cpufreq";
    private static final String KGSL = "/sys/class/kgsl/kgsl-3d0";
    private static final String SIOP = "/sys/class/power_supply/battery/siop_level";

    private static final String STATUS = "/sys/class/power_supply/battery/status";

    private static final String CFL = "/sys/devices/system/cpu/cpufreq_limit";

    private static Object sPower;
    private static java.util.HashMap<Integer, int[]> sVtable;
    private static int sVtableTop;
    private static String[] sPolicies = new String[0];
    private static volatile boolean sReleased;

    private OneOSThermal() {
    }

    /** SDHMS's incremental PID (o5/p0). Temperatures in tenths of a degree. */
    static final class Pid {
        final double p, i, d, ratio;
        double set;
        final LinkedList<Double> h = new LinkedList<>();
        long last;

        Pid(double p, double i, double d, double ratio, double set) {
            this.p = p;
            this.i = i;
            this.d = d;
            this.ratio = ratio;
            this.set = set;
        }

        /** p0.n: a new setpoint shifts the error history. */
        void setpoint(double s) {
            double delta = s - set;
            for (int k = 0; k < h.size(); k++) {
                h.set(k, h.get(k) + delta);
            }
            set = s;
        }

        double out(double temp, long now) {
            long dt;
            if (last == 0) {
                h.clear();
                dt = 10;
            } else {
                dt = Math.round((now - last - 300) / 1000.0);
                if (dt <= 0) {
                    return 0;
                }
                if (dt > 60) {
                    h.clear();
                    dt = 60;
                }
            }
            h.addFirst(set - temp);
            if (h.size() > 3) {
                h.removeLast();
            }
            last = now;
            double pt = 0;
            if (h.size() >= 2) {
                double de = h.get(0) - h.get(1);
                double scale = 1.0;
                if (ratio < 1.0) {
                    if (de > 0) {
                        if (!(h.get(0) > 0)) {
                            scale = ratio;
                        }
                    } else if (h.get(0) > 40) {
                        scale = ratio;
                    }
                }
                pt = p * de * scale;
            }
            double it = i * h.get(0) * dt;
            double dd = 0;
            if (h.size() == 3) {
                dd = d * ((h.get(0) - h.get(1)) - (h.get(1) - h.get(2))) / dt;
            }
            return pt + it + dd;
        }
    }

    /** SDHMS's multistage limiter (k5/k4) over one frequency table (descending). */
    static final class Limiter {
        final String name;
        final int[] table;     // supported values, highest first
        final int[] floors;
        int[] floorsHigh;      // min_high, used while the CPUs are not saturated (null: none)
        boolean heavy = true;
        final double unit;
        final Pid pid;
        int stage;
        int cap;               // current cap value (the PID's state), table[0] = none

        Limiter(String name, int[] table, int[] floors, double p, double i, double d, double unit, double ratio) {
            this.name = name;
            this.table = table;
            this.floors = floors;
            this.unit = unit;
            this.pid = new Pid(p, i, d, ratio, STAGES[0]);
            this.cap = table[0];
        }

        /** The cap to apply, or -1 for none. */
        int step(int skin, long now) {
            int s = stage;
            while (s < STAGES.length - 1 && STAGES[s + 1] <= skin) {
                s++;
            }
            while (s > 0 && STAGES[s] > skin) {
                s--;
            }
            if (s != stage) {
                stage = s;
                pid.setpoint(STAGES[s]);
            }
            double o = pid.out(skin, now);
            if (skin < STAGES[0] && o < 0) {
                o = 0;
            }
            int c = cap + (int) Math.round(o * unit);
            int floor = floorsHigh != null && !heavy ? floorsHigh[stage] : floors[stage];
            if (c < floor) {
                c = floor;
            }
            if (c > table[0]) {
                c = table[0];
            }
            if (c < table[table.length - 1]) {
                c = table[table.length - 1];
            }
            cap = c;
            return snap(c);
        }

        /** k4.R: the nearest supported value; at or over the top: no limit. */
        int snap(int v) {
            if (v >= table[0]) {
                return -1;
            }
            int best = table[0];
            for (int t : table) {
                if (Math.abs(t - v) < Math.abs(best - v)) {
                    best = t;
                }
            }
            return best >= table[0] ? -1 : best;
        }
    }

    public static void main(String[] args) throws Exception {
        final int guest = Integer.parseInt(args[0]);
        Object thermal = thermalService();
        if (thermal == null || !new File(SIOP).exists()) {
            System.out.println("OneOSThermal: no thermal service or no siop_level: off");
            System.exit(0);
        }
        ArrayList<String> pol = new ArrayList<>();
        File[] ps = new File(CPUFREQ).listFiles();
        if (ps != null) {
            Arrays.sort(ps);
            for (File f : ps) {
                if (f.getName().startsWith("policy")) {
                    pol.add(f.getPath());
                }
            }
        }
        sPolicies = pol.toArray(new String[0]);
        int[] cpuTable = cpuTable();
        int[] gpuTable = ints(read(KGSL + "/freq_table_mhz"));
        sPower = service("power", "android.os.IPowerManager$Stub");
        Limiter cpu = cpuTable.length > 1 ? new Limiter("CPU", cpuTable, CPU_FLOOR, 100, 2, 0, 1300, 1.0) : null;
        if (cpu != null) {
            cpu.floorsHigh = CPU_FLOOR_HIGH;
        }
        Limiter gpu = gpuTable.length > 1 ? new Limiter("GPU", gpuTable, GPU_FLOOR, 80, 1, 30, 0.4, 1.0) : null;
        Runtime.getRuntime().addShutdownHook(new Thread(OneOSThermal::release));
        System.out.println("OneOSThermal: Samsung's SIOP on SKIN; CPU top " + (cpu == null ? "-" : cpu.table[0])
                + " kHz, GPU top " + (gpu == null ? "-" : gpu.table[0]) + " MHz, policies "
                + sPolicies.length + ", screen from " + (sPower == null ? "the backlight" : "PowerManager"));

        int lastCpu = -2, lastGpu = -2, lastSiop = -2, lastLevel = -99;
        boolean charging80 = false;
        final File flag = args.length > 1 ? new File(args[1]) : null;
        // Test only: ONEOS_THERMAL_TEST_OFFSET (tenths of a degree) is added to SKIN, to see the stages on a cool phone.
        final int offset = Math.max(0, num(System.getenv("ONEOS_THERMAL_TEST_OFFSET") == null ? "0"
                : System.getenv("ONEOS_THERMAL_TEST_OFFSET")));
        if (offset > 0) {
            System.out.println("OneOSThermal: TEST, SKIN + " + (offset / 10.0) + " C");
        }
        while (new File("/proc/" + guest).exists() && (flag == null || flag.exists())) {
            try {
                Float t = skin(thermal);
                if (t != null) {
                    int skin = Math.round(t * 10) + offset;
                    long now = System.nanoTime() / 1000000L;
                    int busy = busyPercent();
                    if (cpu != null && busy >= 0) {
                        cpu.heavy = busy >= HEAVY_LOAD;
                    }
                    int c = cpu == null ? -1 : cpu.step(skin, now);
                    int g = gpu == null ? -1 : gpu.step(skin, now);
                    boolean on = screenOn();
                    boolean charging = "Charging".equals(read(STATUS));
                    if (charging && on && skin >= CHARGE_T) {
                        charging80 = true;
                    } else if (!charging || !on || skin < CHARGE_T - GAP) {
                        charging80 = false;
                    }
                    int siop = charging80 ? 80 : 100;
                    int level = -3;
                    for (int lv = -3, tt = 300; lv <= 8; lv++, tt += 20) {
                        if (skin >= tt) {
                            level = lv;
                        }
                    }
                    StringBuilder ch = new StringBuilder();
                    if (c != lastCpu) {
                        applyCpu(c);
                        ch.append(" cpu ").append(c < 0 ? "full" : c + " kHz");
                        lastCpu = c;
                    }
                    if (g != lastGpu) {
                        applyGpu(g, gpu == null ? 0 : gpu.table[0]);
                        ch.append(" gpu ").append(g < 0 ? "full" : g + " MHz");
                        lastGpu = g;
                    }
                    if (siop != lastSiop) {
                        write(SIOP, Integer.toString(siop));
                        ch.append(" siop_level ").append(siop);
                        lastSiop = siop;
                    }
                    if (level != lastLevel) {
                        setprop("sys.siop.level", Integer.toString(level));
                        ch.append(" sys.siop.level ").append(level);
                        lastLevel = level;
                    }
                    if (ch.length() > 0) {
                        System.out.println(now() + " skin " + (skin / 10.0) + " C (stage " + (cpu == null ? 0 : cpu.stage)
                                + ", screen " + (on ? "on" : "off") + (charging ? ", charging" : "") + "):" + ch);
                    }
                }
                Thread.sleep(PERIOD_MS);
            } catch (Throwable e) {
                System.out.println(now() + " " + e);
                Thread.sleep(PERIOD_MS);
            }
        }
        release();
        System.out.println(now() + (flag != null && !flag.exists() ? " " + flag + " removed"
                : " guest system_server " + guest + " is gone") + ": limits released");
        System.exit(0);
    }

    private static long sBusy, sTotal;

    /** Busy share of all CPUs since the last call (percent, -1 on the first call or without /proc/stat). */
    static int busyPercent() {
        String l = read("/proc/stat");
        if (l == null || !l.startsWith("cpu ")) {
            return -1;
        }
        int nl = l.indexOf('\n');
        String[] f = (nl > 0 ? l.substring(0, nl) : l).trim().split("\\s+");
        long total = 0, idle = 0;
        for (int k = 1; k < f.length && k <= 8; k++) {
            long v = Long.parseLong(f[k]);
            total += v;
            if (k == 4 || k == 5) {
                idle += v;   // idle, iowait
            }
        }
        long busy = total - idle;
        int pct = sTotal == 0 || total <= sTotal ? -1 : (int) (100 * (busy - sBusy) / (total - sTotal));
        sBusy = busy;
        sTotal = total;
        return pct;
    }

    static synchronized void release() {
        if (sReleased) {
            return;
        }
        sReleased = true;
        applyCpu(-1);
        int[] gt = ints(read(KGSL + "/freq_table_mhz"));
        applyGpu(-1, gt.length > 0 ? gt[0] : 0);
        write(SIOP, "100");
    }

    static void applyCpu(int cap) {
        int[] row = cap > 0 && sVtable != null ? sVtable.get(cap) : null;
        for (String p : sPolicies) {
            int hw = num(read(p + "/cpuinfo_max_freq"));
            if (hw <= 0) {
                continue;
            }
            int v = hw;
            int col = row == null ? -1 : vcolumn(hw);
            if (col >= 0) {
                // Samsung's own split of the virtual frequency between the clusters.
                v = row[col];
            } else if (cap > 0) {
                // The nearest supported frequency of this cluster at or under the cap.
                int best = -1;
                for (int f : ints(read(p + "/scaling_available_frequencies"))) {
                    if (f <= cap && f > best) {
                        best = f;
                    }
                }
                v = best > 0 ? best : num(read(p + "/cpuinfo_min_freq"));
            }
            write(p + "/scaling_max_freq", Integer.toString(v));
        }
    }

    static void applyGpu(int cap, int top) {
        if (top <= 0) {
            return;
        }
        write(KGSL + "/max_clock_mhz", Integer.toString(cap > 0 ? cap : top));
    }

    /** The max columns of a vtable row whose top values are the clusters' tops: the column of a cluster. */
    static int vcolumn(int hw) {
        int[] top = sVtable.get(sVtableTop);
        if (top == null) {
            return -1;
        }
        for (int k = 0; k < top.length; k++) {
            if (top[k] == hw) {
                return k;
            }
        }
        return -1;
    }

    /**
     * Samsung's cpufreq_limit driver's vtable: per virtual frequency (the values of cpufreq_table, the ones SIOP's
     * CPU tables are written in) the max of each cluster. Rows: "virt | min... | max...".
     */
    static void readVtable() {
        String t = read(CFL + "/vtable");
        java.util.HashMap<Integer, int[]> m = new java.util.HashMap<>();
        int top = 0;
        for (String line : t.split("\n")) {
            String[] parts = line.split("\\|");
            if (parts.length != 3) {
                continue;
            }
            int v = num(parts[0]);
            String[] mx = parts[2].trim().split("[ \\t]+");
            if (v <= 0 || mx.length == 0) {
                continue;
            }
            int[] r = new int[mx.length];
            boolean ok = true;
            for (int k = 0; k < mx.length; k++) {
                r[k] = num(mx[k]);
                ok &= r[k] > 0;
            }
            if (ok) {
                m.put(v, r);
                top = Math.max(top, v);
            }
        }
        if (!m.isEmpty()) {
            sVtable = m;
            sVtableTop = top;
        }
    }

    /**
     * The CPU's frequency list, highest first: Samsung's cpufreq_limit table if the kernel has it (the virtual
     * frequencies SIOP's values are), else the big cluster's frequencies plus its top (cpuinfo_max_freq).
     */
    static int[] cpuTable() {
        int[] cfl = ints(read(CFL + "/cpufreq_table"));
        if (cfl.length > 1) {
            readVtable();
            return cfl;
        }
        String best = null;
        int bestMax = 0;
        for (String p : sPolicies) {
            int m = num(read(p + "/cpuinfo_max_freq"));
            if (m > bestMax) {
                bestMax = m;
                best = p;
            }
        }
        if (best == null) {
            return new int[0];
        }
        int[] f = ints(read(best + "/scaling_available_frequencies"));
        int[] all = Arrays.copyOf(f, f.length + 1);
        all[f.length] = bestMax;
        Arrays.sort(all);
        ArrayList<Integer> out = new ArrayList<>();
        for (int k = all.length - 1; k >= 0; k--) {
            if (out.isEmpty() || out.get(out.size() - 1) != all[k]) {
                out.add(all[k]);
            }
        }
        int[] r = new int[out.size()];
        for (int k = 0; k < r.length; k++) {
            r[k] = out.get(k);
        }
        return r;
    }

    static boolean screenOn() {
        if (sPower != null) {
            try {
                return (Boolean) sPower.getClass().getMethod("isInteractive").invoke(sPower);
            } catch (Throwable t) {
                // the backlight below
            }
        }
        for (String b : new String[] {"/sys/class/backlight/panel/brightness",
                "/sys/class/backlight/panel0-backlight/brightness"}) {
            if (num(read(b)) > 0) {
                return true;
            }
        }
        return false;
    }

    static Object thermalService() {
        return service("thermalservice", "android.os.IThermalService$Stub");
    }

    static Object service(String name, String stub) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                    .invoke(null, name);
            if (b == null) {
                return null;
            }
            return Class.forName(stub).getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The HAL's SKIN temperature in C (the highest SKIN sensor if there are several), or null. */
    static Float skin(Object thermal) throws Exception {
        Object[] ts = (Object[]) thermal.getClass().getMethod("getCurrentTemperaturesWithType", int.class)
                .invoke(thermal, 3);
        Float best = null;
        if (ts != null) {
            for (Object t : ts) {
                float v = (Float) t.getClass().getMethod("getValue").invoke(t);
                if (!Float.isNaN(v) && (best == null || v > best)) {
                    best = v;
                }
            }
        }
        return best;
    }

    static void setprop(String k, String v) {
        try {
            Class.forName("android.os.SystemProperties").getMethod("set", String.class, String.class).invoke(null, k, v);
        } catch (Throwable t) {
            // apps lose the level, nothing else
        }
    }

    static String read(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] b = new byte[4096];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.US_ASCII).trim() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    static void write(String path, String v) {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(v.getBytes(StandardCharsets.US_ASCII));
        } catch (Throwable t) {
            // a node this phone does not have
        }
    }

    static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return -1;
        }
    }

    static int[] ints(String s) {
        if (s == null || s.trim().isEmpty()) {
            return new int[0];
        }
        String[] p = s.trim().split("[ \\t\\n]+");
        ArrayList<Integer> out = new ArrayList<>();
        for (String x : p) {
            int v = num(x);
            if (v > 0) {
                out.add(v);
            }
        }
        // Highest first.
        out.sort((a, b) -> b - a);
        int[] r = new int[out.size()];
        for (int k = 0; k < r.length; k++) {
            r[k] = out.get(k);
        }
        return r;
    }

    private static String now() {
        return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
    }
}
