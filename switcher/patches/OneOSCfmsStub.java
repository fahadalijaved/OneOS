import android.os.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OneOS (0.5.17): stands in for One UI's "CustomFrequencyManagerService" (CFMS) while the guest runs, like
 * OneOSEdmStub for Knox. One UI's libgui in the shared cameraserver asks for CFMS on every camera Surface it
 * creates; only One UI's system_server registers it, so on the Galaxy S26 Exynos each lookup waited libbinder's
 * full 5 s ("Service CustomFrequencyManagerService didn't start. Returning NULL", "Failed to get CFMS service"):
 * 23 waits in one ColorOS session, stream configuration 5102 ms, Samsung Camera timed out waiting for frames
 * (report 7f0b2f5e and every S942B report since 0.5.11). CFMS only asks for CPU/GPU frequency boosts, which are
 * optional; every call is answered "no exception, nothing" (int32 0), so the lookup is immediate and no boost is
 * ever taken. Re-registers if the name goes; exits with the guest. ONEOS_GUEST_CFMS_STUB=0: off.
 * Run in the guest: app_process ... OneOSCfmsStub <guest system_server pid> [<service name> <interface>].
 *
 * 0.5.49: the same stand-in under another name. ColorOS's media codecs and audioserver ask for OPPO's
 * vendor.oplus.hardware.performance.IPerformance/default (a boost service a Samsung vendor lacks) on every
 * codec and track start and waited 2 x 5 s each time: notification sounds and ringtones started 10 s late and
 * ColorOS's notification player gave up after 5 s (Fold5 3e146336, S23 fb94d2c9: no notification, ringtone or
 * alarm sound). Registered under that name it answers with descriptor-aware AIDL default parcels immediately.
 * Also supports "cotaservice" (android.cotaservice.ICotaService) and "oplusnetd" (android.net.IOplusNetd)
 * both standalone and inside OneOSEdmStub --multi.
 */
public final class OneOSCfmsStub {
 public static final String NAME_CFMS = "CustomFrequencyManagerService";
 public static final String DESC_CFMS = "android.os.ICustomFrequencyManager";
 public static final String NAME_PERF = "vendor.oplus.hardware.performance.IPerformance/default";
 public static final String DESC_PERF = "vendor.oplus.hardware.performance.IPerformance";
 public static final String NAME_COTA = "cotaservice";
 public static final String DESC_COTA = "android.cotaservice.ICotaService";
 public static final String NAME_OPLUSNETD = "oplusnetd";
 public static final String DESC_OPLUSNETD = "android.net.IOplusNetd";

 private static final int TX_GET_INTERFACE_HASH = Binder.FIRST_CALL_TRANSACTION + 16777213;
 private static final int TX_GET_INTERFACE_VERSION = Binder.FIRST_CALL_TRANSACTION + 16777214;
 private static final int INTERFACE_VERSION = 1;
 private static final String INTERFACE_HASH = "notfrozen";

 static final int RET_INT = 0;
 static final int RET_STRING = 1;
 static final int RET_LONG = 2;
 static final int RET_VOID = 3;
 static final int RET_PROC_REQ_HAL = 4;
 static final int RET_PROC_MEM_STAT = 5;
 static final int RET_OSVELTE_VER = 6;
 static final int RET_NULL_OBJ = 7;
 static final int RET_HI_CPU_LOADING = 8;

 private static final int PERF_FALLBACK_VERSION = 5;
 private static final String PERF_FALLBACK_HASH = "ae5dbae1f1d35dcb2c795c46ea9d9950f813e739";
 private static final int FALLBACK_TX_READ_MEM_UIDS = 96;
 private static final int MAX_PROC_MEM_RESULTS = 256;

 private static final Object CPU_LOCK = new Object();
 private static long prevCpuTotal = 0L;
 private static long prevCpuIdle = 0L;
 private static long lastCpuSampleMs = 0L;
 private static int lastCpuPct = -1;

 static final class ProcMemStatData {
  String comm = "";
  boolean is32bit;
  int oomScoreAdj;
  int nrFds;
  int uid;
  int pid;
  int ppid;
  int anon;
  int file;
  int shmem;
  int swap;
  int vss;
  int pss;
  int swapRss;
  int javaheap;
  int nativeheap;
  int ashmem;
  int dmabuf;
  int gpu;
 }

 static final class PerfAbi {
  final int version;
  final String hash;
  private final Map<Integer, Integer> codeKinds;
  private final int txReadMemByUids;

  PerfAbi(int version, String hash, Map<Integer, Integer> codeKinds) {
   this(version, hash, codeKinds, FALLBACK_TX_READ_MEM_UIDS);
  }

  PerfAbi(int version, String hash, Map<Integer, Integer> codeKinds, int txReadMemByUids) {
   this.version = version;
   this.hash = hash;
   this.codeKinds = codeKinds;
   this.txReadMemByUids = txReadMemByUids;
  }

  int kindFor(int code) {
   if (codeKinds != null) {
    Integer k = codeKinds.get(code);
    if (k != null) {
     return k.intValue();
    }
    return RET_INT;
   }
   return staticFallbackKind(code);
  }

  boolean isReadMemByUids(int code) {
   return code == txReadMemByUids;
  }
 }

 public static void main(String[] args) throws Exception {
  final int guest = Integer.parseInt(args[0]);
  final String name = args.length >= 3 ? args[1] : NAME_CFMS;
  final String descriptor = args.length >= 3 ? args[2] : DESC_CFMS;
  Looper.prepareMainLooper();
  final Binder b = createBinder(descriptor);
  final Class<?> sm = Class.forName("android.os.ServiceManager");
  final Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
  final Method check = sm.getMethod("checkService", String.class);
  if (check.invoke(null, name) != null) {
   System.out.println(name + " already registered; nothing to do");
   return;
  }
  add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
  if (check.invoke(null, name) == null) throw new IllegalStateException("addService " + name + " did not take");
  System.out.println("READY " + name + " uid=" + android.os.Process.myUid() + " guest=" + guest);
  System.out.flush();
  final Handler h = new Handler(Looper.myLooper());
  h.postDelayed(new Runnable() {
   int ticks = 0;
   public void run() {
    if (!new File("/proc/" + guest).exists()) {
     System.out.println("EXIT guest " + guest + " gone");
     System.out.flush();
     System.exit(0);
    }
    try {
     if (check.invoke(null, name) == null) {
      add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
      System.out.println("REREGISTERED " + name);
      System.out.flush();
     }
    } catch (Throwable t) {
     System.out.println("recheck failed: " + t);
     System.out.flush();
    }
    h.postDelayed(this, ticks++ < 45 ? 2000L : 15000L);
   }
  }, 2000);
  Looper.loop();
 }

 private static void markVintfStability(Binder b) {
  try {
   Binder.class.getMethod("markVintfStability").invoke(b);
  } catch (Throwable ignored) {
  }
 }

 public static Binder createBinder(final String descriptor) {
  final PerfAbi perfAbi = DESC_PERF.equals(descriptor) ? resolvePerfAbi() : null;
  if (perfAbi != null) {
   seedCpuStatBaseline();
  }
  final Binder b = new Binder() {
   @Override
   protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
    if (code == INTERFACE_TRANSACTION) {
     if (reply != null) reply.writeString(descriptor);
     return true;
    }
    if (code < Binder.FIRST_CALL_TRANSACTION || code > Binder.LAST_CALL_TRANSACTION) {
     return super.onTransact(code, data, reply, flags);
    }
    if (!DESC_CFMS.equals(descriptor) && data != null && data.dataAvail() > 0) {
     try {
      data.enforceInterface(descriptor);
     } catch (SecurityException ignored) {
     }
    }
    if (code == TX_GET_INTERFACE_VERSION) {
     if (reply != null) {
      reply.writeNoException();
      reply.writeInt(perfAbi != null ? perfAbi.version : INTERFACE_VERSION);
     }
     return true;
    }
    if (code == TX_GET_INTERFACE_HASH) {
     if (reply != null) {
      reply.writeNoException();
      reply.writeString(perfAbi != null ? perfAbi.hash : INTERFACE_HASH);
     }
     return true;
    }
    if (perfAbi != null) {
     return handlePerf(perfAbi, code, data, reply, flags);
    }
    if (DESC_COTA.equals(descriptor)) {
     return handleCota(code, reply);
    }
    if (DESC_OPLUSNETD.equals(descriptor)) {
     return handleOplusNetd(code, reply);
    }
    if (reply != null) {
     reply.writeNoException();
     reply.writeInt(0);
    }
    return true;
   }
  };
  b.attachInterface(new IInterface() {
   @Override public IBinder asBinder() { return b; }
  }, descriptor);
  return b;
 }

 private static Class<?> loadClass(ClassLoader cl, String name) throws ClassNotFoundException {
  return cl != null ? Class.forName(name, true, cl) : Class.forName(name);
 }

 static PerfAbi resolvePerfAbi() {
  return resolvePerfAbi(null);
 }

 static PerfAbi resolvePerfAbi(ClassLoader cl) {
  try {
   Class<?> iface = loadClass(cl, DESC_PERF);
   Class<?> stub = loadClass(cl, DESC_PERF + "$Stub");
   Map<String, Class<?>> retTypes = new HashMap<>();
   for (Method m : iface.getDeclaredMethods()) {
    if (!m.isBridge() && !m.isSynthetic()) {
     retTypes.put(m.getName(), m.getReturnType());
    }
   }
   int version = INTERFACE_VERSION;
   try {
    Field vf = iface.getDeclaredField("VERSION");
    vf.setAccessible(true);
    version = vf.getInt(null);
   } catch (Throwable ignored) {
   }
   String hash = INTERFACE_HASH;
   try {
    Field hf = iface.getDeclaredField("HASH");
    hf.setAccessible(true);
    Object hObj = hf.get(null);
    if (hObj instanceof String) {
     hash = (String) hObj;
    }
   } catch (Throwable ignored) {
   }
   Map<Integer, Integer> map = new HashMap<>();
   int txReadMemUids = FALLBACK_TX_READ_MEM_UIDS;
   for (Field f : stub.getDeclaredFields()) {
    String fn = f.getName();
    if (!fn.startsWith("TRANSACTION_") || f.getType() != int.class) {
     continue;
    }
    try {
     f.setAccessible(true);
     int txCode = f.getInt(null);
     String mName = fn.substring("TRANSACTION_".length());
     map.put(txCode, classifyPerfReturn(mName, retTypes.get(mName)));
     if ("readMemoryByUids".equals(mName)) {
      txReadMemUids = txCode;
     }
    } catch (Throwable ignored) {
    }
   }
   if (!map.isEmpty()) {
    return new PerfAbi(version, hash, map, txReadMemUids);
   }
  } catch (Throwable ignored) {
  }
  return new PerfAbi(PERF_FALLBACK_VERSION, PERF_FALLBACK_HASH, null, FALLBACK_TX_READ_MEM_UIDS);
 }

 private static int classifyPerfReturn(String methodName, Class<?> rt) {
  if ("getHICpuLoading".equals(methodName)) return RET_HI_CPU_LOADING;
  if (rt == null) return RET_INT;
  if (rt == String.class) return RET_STRING;
  if (rt == long.class) return RET_LONG;
  if (rt == void.class) return RET_VOID;
  if (rt == int.class || rt == boolean.class) return RET_INT;
  String rn = rt.getName();
  if (rn.endsWith(".ProcReqHal") || rn.endsWith("$ProcReqHal")) return RET_PROC_REQ_HAL;
  if (rn.endsWith(".ProcMemStatRet") || rn.endsWith("$ProcMemStatRet")) return RET_PROC_MEM_STAT;
  if (rn.endsWith(".OsvelteVersionRet") || rn.endsWith("$OsvelteVersionRet")) return RET_OSVELTE_VER;
  return RET_NULL_OBJ;
 }

 private static int staticFallbackKind(int code) {
  if (code == 36) return RET_HI_CPU_LOADING;
  if (isPerfProcReqHal(code)) return RET_PROC_REQ_HAL;
  if (code == 95 || code == 96) return RET_PROC_MEM_STAT;
  if (code == 101) return RET_OSVELTE_VER;
  if (code == 171) return RET_NULL_OBJ;
  if (code == 24 || code == 26) return RET_LONG;
  if (isPerfOneway(code)) return RET_VOID;
  if (isPerfString(code)) return RET_STRING;
  return RET_INT;
 }

 static long[] parseProcStatCpuLine(String line) {
  if (line == null) return null;
  String s = line.trim();
  if (!s.startsWith("cpu ") && !s.startsWith("cpu\t")) {
   return null;
  }
  int n = s.length();
  int i = 3;
  long total = 0L;
  long idle = 0L;
  int col = 0;
  while (i < n) {
   while (i < n && s.charAt(i) <= ' ') i++;
   if (i >= n) break;
   int start = i;
   while (i < n && s.charAt(i) > ' ') i++;
   long val;
   try {
    val = Long.parseLong(s.substring(start, i));
   } catch (NumberFormatException e) {
    return null;
   }
   if (val < 0L) return null;
   total += val;
   if (col == 3 || col == 4) {
    idle += val;
   }
   col++;
  }
  if (col < 4) return null;
  return new long[] { total, idle };
 }

 static int computeCpuPercent(long prevTotal, long prevIdle, long curTotal, long curIdle) {
  long dTotal = curTotal - prevTotal;
  if (dTotal <= 0L) return -1;
  long dIdle = curIdle - prevIdle;
  if (dIdle < 0L) dIdle = 0L;
  if (dIdle > dTotal) dIdle = dTotal;
  int pct = (int) Math.round(((dTotal - dIdle) * 100.0) / (double) dTotal);
  if (pct < 0) return 0;
  if (pct > 100) return 100;
  return pct;
 }

 static String formatHiCpuLoading(int pct) {
  return "cur_cpuloading: " + pct + "\n";
 }

 private static long[] readProcStatCpuSnapshot() {
  try (BufferedReader r = new BufferedReader(new FileReader("/proc/stat"))) {
   return parseProcStatCpuLine(r.readLine());
  } catch (Throwable ignored) {
   return null;
  }
 }

 private static void seedCpuStatBaseline() {
  synchronized (CPU_LOCK) {
   if (prevCpuTotal != 0L) return;
   long[] snap = readProcStatCpuSnapshot();
   if (snap != null) {
    prevCpuTotal = snap[0];
    prevCpuIdle = snap[1];
   }
  }
 }

 private static String readHiCpuLoading() {
  synchronized (CPU_LOCK) {
   long now = SystemClock.uptimeMillis();
   if (lastCpuPct >= 0 && (now - lastCpuSampleMs) < 200L) {
    return formatHiCpuLoading(lastCpuPct);
   }
   if (prevCpuTotal == 0L) {
    long[] base = readProcStatCpuSnapshot();
    if (base == null) return "";
    prevCpuTotal = base[0];
    prevCpuIdle = base[1];
    SystemClock.sleep(100L);
   }
   long[] cur = readProcStatCpuSnapshot();
   if (cur == null) return lastCpuPct >= 0 ? formatHiCpuLoading(lastCpuPct) : "";
   int pct = computeCpuPercent(prevCpuTotal, prevCpuIdle, cur[0], cur[1]);
   prevCpuTotal = cur[0];
   prevCpuIdle = cur[1];
   if (pct >= 0) {
    lastCpuPct = pct;
    lastCpuSampleMs = SystemClock.uptimeMillis();
   }
   return lastCpuPct >= 0 ? formatHiCpuLoading(lastCpuPct) : "";
  }
 }

 private static int parseFirstIntValue(String s, int startIdx, int fallback) {
  if (s == null) return fallback;
  int n = s.length();
  int i = Math.max(0, startIdx);
  while (i < n) {
   char c = s.charAt(i);
   if ((c >= '0' && c <= '9') || c == '-') break;
   i++;
  }
  if (i >= n) return fallback;
  int start = i;
  if (s.charAt(i) == '-') i++;
  while (i < n) {
   char c = s.charAt(i);
   if (c < '0' || c > '9') break;
   i++;
  }
  if (i == start || (i == start + 1 && s.charAt(start) == '-')) return fallback;
  try {
   long v = Long.parseLong(s.substring(start, i));
   if (v > Integer.MAX_VALUE) return Integer.MAX_VALUE;
   if (v < Integer.MIN_VALUE) return Integer.MIN_VALUE;
   return (int) v;
  } catch (NumberFormatException e) {
   return fallback;
  }
 }

 static ProcMemStatData readProcMemStat(File procRoot, int pid) {
  if (procRoot == null || pid <= 0) return null;
  File pidDir = new File(procRoot, Integer.toString(pid));
  File statusFile = new File(pidDir, "status");
  if (!statusFile.isFile()) return null;

  ProcMemStatData stat = new ProcMemStatData();
  stat.pid = pid;
  int fdSize = 0;
  try (BufferedReader r = new BufferedReader(new FileReader(statusFile))) {
   String line;
   while ((line = r.readLine()) != null) {
    int colon = line.indexOf(':');
    if (colon <= 0) continue;
    String key = line.substring(0, colon);
    int valOff = colon + 1;
    if ("Name".equals(key)) {
     stat.comm = line.substring(valOff).trim();
    } else if ("PPid".equals(key)) {
     stat.ppid = parseFirstIntValue(line, valOff, 0);
    } else if ("Uid".equals(key)) {
     stat.uid = parseFirstIntValue(line, valOff, 0);
    } else if ("FDSize".equals(key)) {
     fdSize = parseFirstIntValue(line, valOff, 0);
    } else if ("VmSize".equals(key)) {
     stat.vss = parseFirstIntValue(line, valOff, 0);
    } else if ("RssAnon".equals(key)) {
     stat.anon = parseFirstIntValue(line, valOff, 0);
    } else if ("RssFile".equals(key)) {
     stat.file = parseFirstIntValue(line, valOff, 0);
    } else if ("RssShmem".equals(key)) {
     stat.shmem = parseFirstIntValue(line, valOff, 0);
    } else if ("VmSwap".equals(key)) {
     stat.swap = parseFirstIntValue(line, valOff, 0);
    }
   }
  } catch (Throwable ignored) {
   return null;
  }

  String[] fds = new File(pidDir, "fd").list();
  stat.nrFds = fds != null ? fds.length : fdSize;

  File oomFile = new File(pidDir, "oom_score_adj");
  if (oomFile.isFile()) {
   try (BufferedReader r = new BufferedReader(new FileReader(oomFile))) {
    stat.oomScoreAdj = parseFirstIntValue(r.readLine(), 0, 0);
   } catch (Throwable ignored) {
   }
  }

  boolean hasPss = false;
  boolean hasSwapPss = false;
  File smapsRollup = new File(pidDir, "smaps_rollup");
  if (smapsRollup.isFile()) {
   try (BufferedReader r = new BufferedReader(new FileReader(smapsRollup))) {
    String line;
    while ((line = r.readLine()) != null) {
     if (line.startsWith("Pss:")) {
      stat.pss = parseFirstIntValue(line, 4, stat.pss);
      hasPss = true;
     } else if (line.startsWith("SwapPss:")) {
      stat.swapRss = parseFirstIntValue(line, 8, stat.swapRss);
      hasSwapPss = true;
     }
    }
   } catch (Throwable ignored) {
   }
  }
  if (!hasPss) {
   stat.pss = stat.anon + stat.file + stat.shmem;
  }
  if (!hasSwapPss) {
   stat.swapRss = stat.swap;
  }

  File exeFile = new File(pidDir, "exe");
  try (FileInputStream in = new FileInputStream(exeFile)) {
   byte[] hdr = new byte[5];
   if (in.read(hdr) == 5 && hdr[0] == 0x7f && hdr[1] == 'E' && hdr[2] == 'L' && hdr[3] == 'F') {
    stat.is32bit = (hdr[4] == 1);
   }
  } catch (Throwable ignored) {
  }
  return stat;
 }

 static List<ProcMemStatData> collectProcMemByPids(File procRoot, int[] pids) {
  List<ProcMemStatData> out = new ArrayList<>();
  if (procRoot == null || pids == null || pids.length == 0) return out;
  Set<Integer> seen = new HashSet<>();
  for (int i = 0; i < pids.length && out.size() < MAX_PROC_MEM_RESULTS; i++) {
   int pid = pids[i];
   if (pid <= 0 || !seen.add(Integer.valueOf(pid))) continue;
   ProcMemStatData stat = readProcMemStat(procRoot, pid);
   if (stat != null) out.add(stat);
  }
  return out;
 }

 static List<ProcMemStatData> collectProcMemByUids(File procRoot, int[] uids) {
  List<ProcMemStatData> out = new ArrayList<>();
  if (procRoot == null || uids == null || uids.length == 0) return out;
  Set<Integer> wantedUids = new HashSet<>();
  for (int i = 0; i < uids.length; i++) {
   if (uids[i] >= 0) wantedUids.add(Integer.valueOf(uids[i]));
  }
  if (wantedUids.isEmpty()) return out;
  String[] entries = procRoot.list();
  if (entries == null) return out;
  for (int i = 0; i < entries.length && out.size() < MAX_PROC_MEM_RESULTS; i++) {
   String name = entries[i];
   if (name == null || name.isEmpty()) continue;
   int pid = parseFirstIntValue(name, 0, -1);
   if (pid <= 0 || !Integer.toString(pid).equals(name)) continue;
   ProcMemStatData stat = readProcMemStat(procRoot, pid);
   if (stat != null && wantedUids.contains(Integer.valueOf(stat.uid))) {
    out.add(stat);
   }
  }
  return out;
 }

 static void writeProcMemStatRet(Parcel reply, int status, List<ProcMemStatData> stats) {
  reply.writeNoException();
  reply.writeInt(1);
  int retStart = reply.dataPosition();
  reply.writeInt(0);
  reply.writeInt(status);
  int count = stats != null ? stats.size() : 0;
  reply.writeInt(count);
  for (int i = 0; i < count; i++) {
   ProcMemStatData s = stats.get(i);
   reply.writeInt(1);
   int elStart = reply.dataPosition();
   reply.writeInt(0);
   reply.writeString(s.comm);
   reply.writeBoolean(s.is32bit);
   reply.writeInt(s.oomScoreAdj & 0xFFFF);
   reply.writeInt(s.nrFds);
   reply.writeInt(s.uid);
   reply.writeInt(s.pid);
   reply.writeInt(s.ppid);
   reply.writeInt(s.anon);
   reply.writeInt(s.file);
   reply.writeInt(s.shmem);
   reply.writeInt(s.swap);
   reply.writeInt(s.vss);
   reply.writeInt(s.pss);
   reply.writeInt(s.swapRss);
   reply.writeInt(s.javaheap);
   reply.writeInt(s.nativeheap);
   reply.writeInt(s.ashmem);
   reply.writeInt(s.dmabuf);
   reply.writeInt(s.gpu);
   int elEnd = reply.dataPosition();
   reply.setDataPosition(elStart);
   reply.writeInt(elEnd - elStart);
   reply.setDataPosition(elEnd);
  }
  int retEnd = reply.dataPosition();
  reply.setDataPosition(retStart);
  reply.writeInt(retEnd - retStart);
  reply.setDataPosition(retEnd);
 }

 private static boolean handlePerf(PerfAbi perfAbi, int code, Parcel data, Parcel reply, int flags) {
  if ((flags & IBinder.FLAG_ONEWAY) != 0 || reply == null) {
   return true;
  }
  switch (perfAbi.kindFor(code)) {
   case RET_VOID:
    reply.writeNoException();
    return true;
   case RET_HI_CPU_LOADING:
    reply.writeNoException();
    reply.writeString(readHiCpuLoading());
    return true;
   case RET_STRING:
    reply.writeNoException();
    reply.writeString("");
    return true;
   case RET_LONG:
    reply.writeNoException();
    reply.writeLong(0L);
    return true;
   case RET_PROC_REQ_HAL:
    reply.writeNoException();
    reply.writeInt(1);
    reply.writeInt(12);
    reply.writeString(null);
    reply.writeInt(-1);
    return true;
   case RET_PROC_MEM_STAT: {
    int[] ids = null;
    try {
     if (data != null && data.dataAvail() >= 4) {
      ids = data.createIntArray();
      if (data.dataAvail() >= 4) {
       data.readInt(); // type mask
      }
     }
    } catch (Throwable ignored) {
     ids = null;
    }
    File procRoot = new File("/proc");
    List<ProcMemStatData> stats = perfAbi.isReadMemByUids(code)
        ? collectProcMemByUids(procRoot, ids)
        : collectProcMemByPids(procRoot, ids);
    writeProcMemStatRet(reply, 0, stats);
    return true;
   }
   case RET_OSVELTE_VER:
    reply.writeNoException();
    reply.writeInt(1);
    reply.writeInt(16);
    reply.writeInt(0);
    reply.writeInt(0);
    reply.writeInt(0);
    return true;
   case RET_NULL_OBJ:
    reply.writeNoException();
    reply.writeInt(0);
    return true;
   case RET_INT:
   default:
    reply.writeNoException();
    reply.writeInt(0);
    return true;
  }
 }

 private static boolean isPerfOneway(int code) {
  switch (code) {
   case 5:
   case 116:
   case 123:
   case 124:
   case 125:
   case 127:
   case 128:
   case 129:
   case 132:
   case 133:
   case 134:
   case 135:
   case 136:
   case 137:
   case 138:
   case 139:
   case 147:
   case 148:
   case 150:
   case 151:
   case 168:
   case 169:
   case 172:
    return true;
   default:
    return false;
  }
 }

 private static boolean isPerfProcReqHal(int code) {
  if (code == 34) return true;
  return code >= 37 && code <= 46;
 }

 private static boolean isPerfString(int code) {
  if (code >= 27 && code <= 33) return true;
  if (code == 35) return true;
  if (code >= 48 && code <= 51) return true;
  if (code == 53) return true;
  if (code >= 56 && code <= 65) return true;
  if (code == 67) return true;
  if (code >= 72 && code <= 94) return true;
  if (code >= 97 && code <= 100) return true;
  if (code >= 102 && code <= 115) return true;
  if (code >= 162 && code <= 167) return true;
  return code == 173;
 }

 private static boolean handleCota(int code, Parcel reply) {
  if (reply == null) {
   return true;
  }
  reply.writeNoException();
  switch (code) {
   case 1:
   case 4:
   case 5:
    break;
   case 2:
   case 3:
    reply.writeInt(0);
    reply.writeInt(0);
    break;
   case 6:
   case 9:
   case 13:
    reply.writeStringList(Collections.<String>emptyList());
    break;
   case 7:
    reply.writeString("");
    break;
   case 8:
    reply.writeInt(0);
    break;
   case 10:
    reply.writeInt(1);
    reply.writeInt(12);
    reply.writeInt(0);
    reply.writeInt(-1);
    break;
   case 11:
   case 12:
    reply.writeInt(0);
    reply.writeStringList(Collections.<String>emptyList());
    break;
   case 14:
    reply.writeInt(1);
    reply.writeInt(44);
    for (int i = 0; i < 6; i++) {
     reply.writeString(null);
    }
    reply.writeLong(0L);
    reply.writeString(null);
    reply.writeInt(-1);
    break;
   default:
    reply.writeInt(0);
    break;
  }
  return true;
 }

 private static boolean handleOplusNetd(int code, Parcel reply) {
  if (reply == null) {
   return true;
  }
  reply.writeNoException();
  if (code == 1) {
   reply.writeInt(1);
  } else if (code == 2) {
   reply.writeString("");
  } else {
   reply.writeInt(0);
  }
  return true;
 }
}
