import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

/**
 * OneOS: a stand-in for Xiaomi's performance HAL, vendor.xiaomi.hardware.uniperf.IUniperf/default, for HyperOS on a
 * Galaxy (HyperOS 4 Global on the S26 Ultra, 2026-12-07; owner: "make sure HyperOS's animations run natively smooth
 * like the original").
 *
 * HyperOS's system_server (miui-services: PerfBoostPolicy, ThirdPartyFreqController, through UniperfClient) asks this
 * HAL for its CPU boosts: app launches (hint 0x1081, hot launch 0x1082), scroll and fling (0x1080), drag (0x1087),
 * touch up (0x1085 / 0x1086), scene boosts (perfLockAcquire), frequency levels (perfSetFreqlevel). Samsung's vendor has
 * no such service: "Failed to get Uniperf service in servicemanager" over a hundred times a session and
 * "PerfBoostPolicy: mUniperfEnable = false", so every animation ran without the boost a Xiaomi phone gives it.
 * PerfBoostPolicy asks once, in its constructor: this binder has to be registered before the guest's system_server
 * starts (guest_start.sh, just before zygote).
 *
 * A plain Binder with its own onTransact (the generated Stub marks itself VINTF-stable, which servicemanager would
 * refuse for an undeclared name). The parcel layout and codes are IUniperf V1 (hash 922848bd...) as miui-services'
 * Proxy writes them. A boost raises the CPU clusters' scaling_min_freq (and the GPU's min clock for launches) for its
 * duration, never their max: the heat control's caps (OneOSThermal, scaling_max_freq) still win, the kernel keeps
 * min under max. Every boost ends with its duration or its release, at 3 s at most for a held one, and all of them
 * when this process ends. The levels are fractions of each cluster's top, Xiaomi's own tables being in its vendor.
 *
 * Run as root in the guest: app_process ... OneOSUniperf [flag file]; ends when the flag file is removed or when the
 * guest's system_server, once seen, is gone. Logs a summary line a minute while boosting.
 */
public final class OneOSUniperf {
    static final String NAME = "vendor.xiaomi.hardware.uniperf.IUniperf/default";
    static final String DESCRIPTOR = "vendor.xiaomi.hardware.uniperf.IUniperf";
    static final String HASH = "922848bd0e763afabb4f81545353f9b828e2f36e";

    static final int HINT_SCROLL = 0x1080, HINT_LAUNCH = 0x1081, HINT_HOT_LAUNCH = 0x1082, HINT_TOUCH = 0x1085,
            HINT_TOUCH2 = 0x1086, HINT_DRAG = 0x1087;

    // Boost levels: share of each CPU cluster's top frequency as its floor; GPU floor in MHz (0: none).
    static final int NONE = 0, LIGHT = 1, MEDIUM = 2, HIGH = 3;
    static final int[] CPU_SHARE = {0, 40, 55, 75};
    static final int[] GPU_MIN = {0, 0, 0, 500};
    static final int HELD_MAX_MS = 3000;

    static final String CPUFREQ = "/sys/devices/system/cpu/cpufreq";
    static final String KGSL = "/sys/class/kgsl/kgsl-3d0";

    static final class Boost {
        final int level;
        final long until;

        Boost(int level, long until) {
            this.level = level;
            this.until = until;
        }
    }

    static final HashMap<Long, Boost> sBoosts = new HashMap<>();
    static String[] sPolicies = new String[0];
    static int[] sOrigMin, sTop;
    static int[][] sAvail;
    static String sOrigGpuMin;
    static int sApplied = -1;
    static long sCount, sBoostMs, sLastApply;
    static final HashMap<String, Integer> sByKind = new HashMap<>();

    private OneOSUniperf() {
    }

    public static void main(String[] args) throws Exception {
        final File flag = args.length > 0 ? new File(args[0]) : null;
        readCpus();
        sOrigGpuMin = read(KGSL + "/min_clock_mhz");
        Runtime.getRuntime().addShutdownHook(new Thread(OneOSUniperf::restore));
        Binder b = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                return handle(code, data, reply);
            }
        };
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
        Method check = sm.getMethod("checkService", String.class);
        add.invoke(null, NAME, b, Boolean.FALSE, Integer.valueOf(1));
        if (check.invoke(null, NAME) == null) {
            throw new IllegalStateException("addService " + NAME + " did not take");
        }
        StringBuilder top = new StringBuilder();
        for (int k = 0; k < sPolicies.length; k++) {
            top.append(k == 0 ? "" : ", ").append(new File(sPolicies[k]).getName()).append(' ').append(sTop[k] / 1000)
                    .append(" MHz");
        }
        System.out.println("READY " + NAME + " uid=" + android.os.Process.myUid() + "; " + top);
        System.out.flush();

        String myNs = ns("self");
        int guest = -1;
        long lastLog = System.currentTimeMillis();
        while (flag == null || flag.exists()) {
            long now = System.currentTimeMillis();
            apply(now);
            if (guest < 0) {
                guest = systemServer(myNs);
            } else if (!new File("/proc/" + guest).exists()) {
                System.out.println(now() + " guest system_server " + guest + " is gone");
                break;
            }
            if (now - lastLog >= 60000) {
                synchronized (sBoosts) {
                    if (sCount > 0) {
                        System.out.println(now() + " " + sCount + " boosts, " + (sBoostMs / 1000) + " s boosted " + sByKind);
                        sCount = 0;
                        sBoostMs = 0;
                        sByKind.clear();
                    }
                }
                lastLog = now;
            }
            Thread.sleep(50);
        }
        restore();
        System.exit(0);
    }

    // ---- binder ----

    static boolean handle(int code, Parcel data, Parcel reply) {
        if (code == IBinder.INTERFACE_TRANSACTION) {
            if (reply != null) {
                reply.writeString(DESCRIPTOR);
            }
            return true;
        }
        if (code == 0xffffff || code == 0xfffffe) {
            data.enforceInterface(DESCRIPTOR);
            reply.writeNoException();
            if (code == 0xffffff) {
                reply.writeInt(1);
            } else {
                reply.writeString(HASH);
            }
            return true;
        }
        if (code < 1 || code > 18) {
            return false;
        }
        data.enforceInterface(DESCRIPTOR);
        long now = System.currentTimeMillis();
        switch (code) {
            case 1: { // perfLockAcquireAsync(long h, int duration, int[] list, int[] reserved)
                long h = data.readLong();
                int d = data.readInt();
                int[] list = data.createIntArray();
                data.createIntArray();
                boost(h, MEDIUM, d <= 0 ? HELD_MAX_MS : d, now, "lock");
                return true;
            }
            case 2: { // perfLockAcquireUpdate(long old, long h, int duration, int[] list, int[] reserved)
                long old = data.readLong();
                long h = data.readLong();
                int d = data.readInt();
                data.createIntArray();
                data.createIntArray();
                release(old);
                boost(h, MEDIUM, d <= 0 ? HELD_MAX_MS : d, now, "lock");
                return true;
            }
            case 3: { // perfHintAsync(long h, int hint, int type, int duration, String user, int[] reserved)
                long h = data.readLong();
                int hint = data.readInt();
                int type = data.readInt();
                int d = data.readInt();
                data.readString();
                data.createIntArray();
                hint(h, hint, type, d, now);
                return true;
            }
            case 4: { // perfHintUpdate(long old, long h, int hint, int type, int duration, String user, int[] reserved)
                long old = data.readLong();
                long h = data.readLong();
                int hint = data.readInt();
                int type = data.readInt();
                int d = data.readInt();
                data.readString();
                data.createIntArray();
                release(old);
                hint(h, hint, type, d, now);
                return true;
            }
            case 5: { // perfReleaseAsync(long h, int[] reserved)
                long h = data.readLong();
                data.createIntArray();
                release(h);
                return true;
            }
            case 6: // perfSetTidQos(int tid, int level, boolean rtg)
                data.readInt();
                data.readInt();
                data.readBoolean();
                reply.writeNoException();
                reply.writeBoolean(false);
                return true;
            case 7: // perfSetTidQosLevel(int tid, int level, int type)
                data.readInt();
                data.readInt();
                data.readInt();
                reply.writeNoException();
                reply.writeBoolean(false);
                return true;
            case 8: // perfGetPidQos(int pid)
            case 9: // perfGetTidQos(int tid)
                data.readInt();
                reply.writeNoException();
                reply.writeInt(0);
                return true;
            case 10: // perfSetTaskRtg(int tid, int grp)
                data.readInt();
                data.readInt();
                reply.writeNoException();
                reply.writeBoolean(false);
                return true;
            case 11: // perfResetTaskRtg(int tid)
            case 12: // perfEnableAsyncBinderFlag(int tid)
                data.readInt();
                reply.writeNoException();
                reply.writeBoolean(false);
                return true;
            case 13: // perfSetMiSchedRelaxed(int) oneway
            case 14: // perfSetMiSchedSync(int) oneway
                data.readInt();
                return true;
            case 15: { // perfSetFreqlevel(long h, int duration, int[] levels, int[] reserved)
                long h = data.readLong();
                int d = data.readInt();
                int[] levels = data.createIntArray();
                data.createIntArray();
                freqLevel(h, d, levels, now);
                return true;
            }
            case 16: { // perfSetFreqlevelUpdate(long old, long h, int duration, int[] levels, int[] reserved)
                long old = data.readLong();
                long h = data.readLong();
                int d = data.readInt();
                int[] levels = data.createIntArray();
                data.createIntArray();
                release(old);
                freqLevel(h, d, levels, now);
                return true;
            }
            case 17: // perfGetFeedback(int req, String pkg, int n, int[] list): -1 = "ask MiWLC" for the game check
                data.readInt();
                data.readString();
                data.readInt();
                data.createIntArray();
                reply.writeNoException();
                reply.writeInt(-1);
                return true;
            case 18: { // perfGetProp(String name, String def)
                String name = data.readString();
                String def = data.readString();
                reply.writeNoException();
                // The scroll and fling boosts are switched on by the vendor's own property on Xiaomi phones.
                reply.writeString("vendor.perf.gestureflingboost.enable".equals(name) ? "true" : (def == null ? "" : def));
                return true;
            }
            default:
                return false;
        }
    }

    static void hint(long h, int hint, int type, int d, long now) {
        int level;
        int def;
        String kind;
        if (type == 0x3f2 || type == 0x3f4) {
            return; // HyperOS's own "no boost" launches (battery hot or low)
        }
        switch (hint) {
            case HINT_LAUNCH:
                if (type == 0x67) {
                    d = 0; // attach: the duration slot carries a pid
                }
                level = HIGH;
                def = type == 0xa || type == 0x6b ? 1000 : 2000;
                kind = "launch";
                break;
            case HINT_HOT_LAUNCH:
                level = HIGH;
                def = 800;
                kind = "hot_launch";
                break;
            case HINT_SCROLL:
                level = MEDIUM;
                def = 1500;
                kind = "scroll";
                break;
            case HINT_DRAG:
                level = MEDIUM;
                def = HELD_MAX_MS;
                kind = "drag";
                break;
            case HINT_TOUCH:
            case HINT_TOUCH2:
                level = LIGHT;
                def = 500;
                kind = "touch";
                break;
            default:
                level = MEDIUM;
                def = 1000;
                kind = "hint_" + Integer.toHexString(hint);
                break;
        }
        boost(h, level, d > 0 ? Math.min(d, 5000) : def, now, kind);
    }

    /** perfSetFreqlevel: pairs (type, level), CPU 1, GPU 2, DDR 3, levels 1..3 (3 the highest). */
    static void freqLevel(long h, int d, int[] list, long now) {
        int level = NONE;
        if (list != null) {
            for (int k = 0; k + 1 < list.length; k += 2) {
                if (list[k] == 1 || list[k] == 2) {
                    level = Math.max(level, Math.max(NONE, Math.min(HIGH, list[k + 1])));
                }
            }
        }
        if (level > NONE) {
            boost(h, level, d <= 0 ? HELD_MAX_MS : Math.min(d, 10000), now, "freqlevel");
        }
    }

    static void boost(long h, int level, int ms, long now, String kind) {
        synchronized (sBoosts) {
            sBoosts.put(h, new Boost(level, now + Math.min(ms, 10000)));
            sCount++;
            sByKind.put(kind, sByKind.getOrDefault(kind, 0) + 1);
        }
        apply(now);
    }

    static void release(long h) {
        if (h <= 0) {
            return;
        }
        synchronized (sBoosts) {
            sBoosts.remove(h);
        }
        apply(System.currentTimeMillis());
    }

    // ---- actuators ----

    static void apply(long now) {
        int level = NONE;
        synchronized (sBoosts) {
            java.util.Iterator<Boost> it = sBoosts.values().iterator();
            while (it.hasNext()) {
                Boost b = it.next();
                if (b.until <= now) {
                    it.remove();
                } else {
                    level = Math.max(level, b.level);
                }
            }
            if (sApplied > NONE && sLastApply > 0) {
                sBoostMs += now - sLastApply;
            }
            sLastApply = level > NONE ? now : 0;
        }
        synchronized (OneOSUniperf.class) {
            if (level == sApplied) {
                return;
            }
            for (int k = 0; k < sPolicies.length; k++) {
                int v = level == NONE ? sOrigMin[k] : floorFreq(k, (int) ((long) sTop[k] * CPU_SHARE[level] / 100));
                write(sPolicies[k] + "/scaling_min_freq", Integer.toString(Math.max(v, sOrigMin[k])));
            }
            if (GPU_MIN[level] > 0 || sApplied >= 0 && GPU_MIN[sApplied] > 0) {
                write(KGSL + "/min_clock_mhz", GPU_MIN[level] > 0 ? Integer.toString(GPU_MIN[level])
                        : (sOrigGpuMin.isEmpty() ? "0" : sOrigGpuMin));
            }
            sApplied = level;
        }
    }

    static synchronized void restore() {
        if (sOrigMin == null) {
            return;
        }
        for (int k = 0; k < sPolicies.length; k++) {
            write(sPolicies[k] + "/scaling_min_freq", Integer.toString(sOrigMin[k]));
        }
        if (!sOrigGpuMin.isEmpty()) {
            write(KGSL + "/min_clock_mhz", sOrigGpuMin);
        }
        sApplied = NONE;
    }

    /** The lowest supported frequency of cluster k at or over v. */
    static int floorFreq(int k, int v) {
        int best = sTop[k];
        for (int f : sAvail[k]) {
            if (f >= v && f < best) {
                best = f;
            }
        }
        return best;
    }

    static void readCpus() {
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
        sOrigMin = new int[sPolicies.length];
        sTop = new int[sPolicies.length];
        sAvail = new int[sPolicies.length][];
        for (int k = 0; k < sPolicies.length; k++) {
            sOrigMin[k] = num(read(sPolicies[k] + "/scaling_min_freq"));
            if (sOrigMin[k] <= 0) {
                sOrigMin[k] = num(read(sPolicies[k] + "/cpuinfo_min_freq"));
            }
            sTop[k] = num(read(sPolicies[k] + "/cpuinfo_max_freq"));
            sAvail[k] = ints(read(sPolicies[k] + "/scaling_available_frequencies"));
            if (sAvail[k].length == 0) {
                sAvail[k] = new int[] {sTop[k]};
            }
        }
    }

    // ---- helpers ----

    /** The system_server in this mount namespace (the guest's), or -1. */
    static int systemServer(String myNs) {
        File[] procs = new File("/proc").listFiles();
        if (procs == null) {
            return -1;
        }
        for (File p : procs) {
            String n = p.getName();
            if (n.isEmpty() || !Character.isDigit(n.charAt(0))) {
                continue;
            }
            if ("system_server".equals(read(p.getPath() + "/comm")) && myNs != null && myNs.equals(ns(n))) {
                return Integer.parseInt(n);
            }
        }
        return -1;
    }

    static String ns(String pid) {
        try {
            return Files.readSymbolicLink(Paths.get("/proc/" + pid + "/ns/mnt")).toString();
        } catch (Throwable t) {
            return null;
        }
    }

    static String now() {
        return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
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
            return 0;
        }
    }

    static int[] ints(String s) {
        if (s == null || s.trim().isEmpty()) {
            return new int[0];
        }
        String[] p = s.trim().split("\\s+");
        int[] out = new int[p.length];
        for (int k = 0; k < p.length; k++) {
            out[k] = num(p[k]);
        }
        return out;
    }
}
