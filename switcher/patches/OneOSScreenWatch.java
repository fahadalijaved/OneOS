import android.os.IBinder;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * OneOS (0.5.15+): coordinates /data/oneos_dt2w_aod for Nothing OS and ColorOS/Oplus guests.
 *
 * Values written to /data/oneos_dt2w_aod:
 *   0 — guest interactive (awake) with panel lit: touch IC stays on (2,1); TapWatch closes /dev/input and sleeps (0% CPU).
 *   1 — guest asleep in hardware Sponge LPWG (1,0): hardware DT2W (KEY_WAKEUP) handled by dt2w, and on Samsung
 *       optical-UDFPS hosts with fod_enable in /sys/class/sec/tsp/cmd_list, hardware FOD press/release uevents
 *       (NETLINK_KOBJECT_UEVENT GESTURE=15/16/17 on /devices/virtual/sec/tsp) are bridged to synthetic evdev
 *       slot 9 touches for OneOSFpTouch so blind screen-off FOD and DT2W both work indefinitely in deep sleep.
 *   2 — touch IC must stay in live touch mode (2,1) without LPWG resets:
 *       (a) guest interactive with panel darkened by PROXIMITY_SCREEN_OFF (phone/VoIP calls, voice messages) so
 *           dt2w never sends 1,0 to sec/tsp/enabled and never triggers a 255 TouchPocket reset while at the ear;
 *       (b) initial 5.5 s ColorOS off-screen FOD icon window after sleep (or full sleep fallback on optical-UDFPS
 *           hosts without hardware FOD LPWG uevents), while TapWatch handles double-tap-to-wake outside FOD.
 *
 * Run in the guest's mount namespace: app_process ... OneOSScreenWatch <guest system_server pid>.
 * Ends with that system_server.
 */
public final class OneOSScreenWatch implements Runnable {
 private static final String FLAG = "/data/oneos_dt2w_aod";
 private static final String WAKE_FIFO = "/data/oneos_dt2w_wake";
 static final String DT2W_TRIGGER_FIFO = "/data/oneos_dt2w_trigger";
 static final String DT2W_TRIGGER_PID = "/data/oneos_dt2w_trigger.pid";
 private static final long DT2W_TRIGGER_DEBOUNCE_MS = 350L;
 private static final Object TAP_LOCK = new Object();
 private static final Object SYNTH_LOCK = new Object();
 private static final Object TSP_LOCK = new Object();
 private static final Object MAIN_SLEEP_LOCK = new Object();
 private static final String[] BL_NODES = {
  "/sys/class/backlight/panel/brightness",
  "/sys/class/backlight/panel0-backlight/brightness",
  "/sys/class/backlight/panel0/brightness"
 };
 private static volatile File sBlNode;
 private static final String[] TSP_DIRS = {
  "/sys/class/sec/tsp",
  "/sys/class/sec/tsp1"
 };

 private static final int EV_SYN = 0;
 private static final int EV_ABS = 3;
 private static final int ABS_MT_SLOT = 0x2f;
 private static final int ABS_MT_POSITION_X = 0x35;
 private static final int ABS_MT_POSITION_Y = 0x36;
 private static final int ABS_MT_TRACKING_ID = 0x39;
 private static final int SLOTS = 10;
 private static final int SYNTH_SLOT = SLOTS - 1;
 private static final int AF_NETLINK = 16;
 private static final int NETLINK_KOBJECT_UEVENT = 15;
 private static final long LPWG_DELAY_MS = 5500L;
 private static final long SYNTH_FOD_MAX_MS = 3000L;
 private static final long REAL_LIFT_DEBOUNCE_MS = 60L;
 private static final long PANEL_ON_GRACE_MS = 800L;

 private static volatile int sGuestPid;
 private static volatile boolean sAwake = true;
 private static volatile boolean sLpwgActive = false;
 private static volatile boolean sLpwgWatchReady = false;
 private static volatile boolean sLiveTouchActive = false;
 private static volatile long sLastTapUpAt = 0L;
 private static volatile boolean sSynthDown = false;
 private static volatile long sSynthDownAt = 0L;
 private static int sSynthTid = 65000;
 private static volatile int sSynthGen = 0;
 private static final SynthFodState sSynthState = new SynthFodState();
 private static volatile long sSleepAt = 0L;
 private static volatile boolean sDt2wEnabled = true;
 private static volatile File sFodTspDir;
 private static volatile boolean sHasFodRectCmd;
 private static volatile boolean sHasFodLpCmd;
 private static volatile boolean sHasAotCmd;
 private static volatile boolean sIsHimaxTp;
 private static volatile int sSkippedFodLogs;
 private static volatile Object sPm;
 private static volatile Method sInteractive;
 private static volatile Method sWakeUp;
 private static volatile Method sGetService;
 private static volatile IBinder sAudioBinder;
 private static volatile Object sAudioSvc;
 private static volatile Method sAudioGetMode;
 private static volatile OneOSScreenWatch sWatch;
 private static volatile FileDescriptor sTriggerFd;
 private static volatile long sLastFastWakeAt = 0L;

 private final String mDev;
 private final float mSx;
 private final float mSy;
 private final int mPanelW;
 private final int mPanelH;
 private final int mCx;
 private final int mCy;
 private final int mR;
 private final int mRawCx;
 private final int mRawCy;

 private OneOSScreenWatch(String dev, float sx, float sy, int pw, int ph, int cx, int cy, int r, int rawCx, int rawCy) {
  mDev = dev;
  mSx = sx;
  mSy = sy;
  mPanelW = pw;
  mPanelH = ph;
  mCx = cx;
  mCy = cy;
  mR = r;
  mRawCx = rawCx;
  mRawCy = rawCy;
 }

 static boolean isScreenAwake() {
  return sAwake;
 }

 private static void wakeMainLoop() {
  synchronized (MAIN_SLEEP_LOCK) {
   MAIN_SLEEP_LOCK.notifyAll();
  }
 }

 private static void sleepMain(long ms) throws InterruptedException {
  if (ms <= 0L) return;
  synchronized (MAIN_SLEEP_LOCK) {
   if (sSynthDown && ms > 40L) return;
   MAIN_SLEEP_LOCK.wait(ms);
  }
 }

 public static void main(String[] args) throws Exception {
  final int guest = Integer.parseInt(args[0]);
  sGuestPid = guest;
  sAwake = true;
  sLpwgActive = false;
  sLpwgWatchReady = false;
  sLiveTouchActive = false;
  sLastTapUpAt = 0L;
  sSynthDown = false;
  sSynthDownAt = 0L;
  sSynthTid = 65000;
  sSynthGen = 0;
  sSynthState.reset();
  sSleepAt = 0L;
  sDt2wEnabled = true;
  sFodTspDir = null;
  sBlNode = null;
  sHasFodRectCmd = false;
  sHasFodLpCmd = false;
  sHasAotCmd = false;
  sIsHimaxTp = false;
  sSkippedFodLogs = 0;
  sPm = null;
  sInteractive = null;
  sWakeUp = null;
  sGetService = null;
  sAudioBinder = null;
  sAudioSvc = null;
  sAudioGetMode = null;
  sWatch = null;
  sTriggerFd = null;
  sLastFastWakeAt = 0L;
  final boolean isNothingOs = new File("/system_ext/framework/nt-telephony-common.jar").exists();
  final boolean hasOpticalUdfps = new File("/data/system/oneos_fp_touch").isFile();
  final boolean hasHwFodLpwg = hasOpticalUdfps && hasHardwareFodLpwg();
  Class<?> sm = Class.forName("android.os.ServiceManager");
  Method get = sm.getMethod("getService", String.class);
  sGetService = get;
  Object pm = null;
  for (int i = 0; pm == null && i < 60 && alive(guest); i++) {
   IBinder b = (IBinder) get.invoke(null, "power");
   if (b != null) pm = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
   if (pm == null) Thread.sleep(2000);
  }
  if (pm == null) { log("no power service; exiting"); return; }
  Method interactive = pm.getClass().getMethod("isInteractive");
  sPm = pm;
  sInteractive = interactive;
  try {
   sWakeUp = pm.getClass().getMethod("wakeUp", long.class, int.class, String.class, String.class);
  } catch (Throwable t) { }
  Method reason = null;
  try { reason = pm.getClass().getMethod("getLastSleepReason"); } catch (Throwable t) { }

  startDt2wTriggerWatch(guest);

  if (!isNothingOs && hasOpticalUdfps) {
   startWatches(hasHwFodLpwg);
  }

  boolean wasAwake = true;
  long sleepAt = 0L;
  int last = -1;
  int changes = 0;
  log("watching guest " + guest + " (power + udfps=" + hasOpticalUdfps + " hwFodLpwg=" + (hasHwFodLpwg && sLpwgWatchReady) + ")");
  try {
  while (alive(guest)) {
   boolean awake;
   try { awake = (Boolean) interactive.invoke(pm); } catch (Throwable t) { Thread.sleep(5000); continue; }
   long now = SystemClock.uptimeMillis();
   boolean justSlept = wasAwake && !awake;
   if (justSlept) {
    sleepAt = now;
    sSleepAt = now;
    if (!isNothingOs && hasOpticalUdfps) {
     sDt2wEnabled = dt2wEnabled();
    }
    if (isNothingOs && reason != null) {
     try { if (((Integer) reason.invoke(pm)) == 0) click("oneos_dt2s"); } catch (Throwable t) { }
    }
   }
   sAwake = awake;
   if (justSlept) {
    sLpwgActive = false;
    synchronized (TAP_LOCK) { TAP_LOCK.notifyAll(); }
   }
   wasAwake = awake;

   boolean dark = awake && panelDark();
   if (sSynthDown) {
    int synthGen = sSynthGen;
    String relReason = sSynthState.evaluateReleaseReason(awake, dark, justSlept, now);
    if (relReason != null) {
     OneOSScreenWatch w = sWatch;
     if (w != null) w.releaseSynthFod(relReason, synthGen);
    }
   }

   if (awake) {
    sLpwgActive = false;
    sLastTapUpAt = 0L;
    // While interactive with the panel darkened (PROXIMITY_SCREEN_OFF during calls or voice messages),
    // hold FLAG = 2 so dt2w never drops /sys/class/sec/tsp/enabled into LPWG (1,0), which would trigger
    // a 255 TouchPocket reset and flicker the screen while held to the ear.
    // Keep SYNTH_SLOT 9 held across awake && panelDark() -> panel-on -> dt2w 1,0->2,1 handoff.
    int av = dark ? 2 : 0;
    if (av != last || (av == 2 && readFlag() != 2)) {
     write(av);
     if (av != last && changes++ < 60) log("awake(proxOff=" + (av == 2) + "): " + FLAG + " = " + av);
     last = av;
    }
    sleepMain(sSynthDown ? 40L : (av == 2 ? 150L : 600L));
    continue;
   }

   if (isNothingOs) {
    if (last != 1) {
     if (!aodOn()) {
      Thread.sleep(400);
      continue;
     }
     long rem = 1500L - (now - sleepAt);
     if (rem > 0) {
      Thread.sleep(Math.min(rem, 300L));
      continue;
     }
     if (!alive(guest)) break;
     try { if ((Boolean) interactive.invoke(pm)) continue; } catch (Throwable t) { continue; }
     write(1);
     if (changes++ < 40) log("asleep(aod): " + FLAG + " = 1");
     last = 1;
    }
    Thread.sleep(300);
    continue;
   }

   // On Samsung optical-UDFPS hosts with hardware FOD LPWG uevents (fod_enable in tsp/cmd_list),
   // hold live touch (FLAG=2) for 5.5 s after sleep for ColorOS's off-screen FOD icon, then drop to
   // true hardware Sponge LPWG (FLAG=1) where both FOD (GESTURE=15 uevent -> synthetic slot 9 touch)
   // and double-tap-to-wake (KEY_WAKEUP -> dt2w) remain active across indefinite suspend-to-RAM.
   // Hosts without hardware FOD LPWG keep FLAG=2 + OneOSTapWatch.
   boolean useHwLpwg = hasHwFodLpwg && sLpwgWatchReady;
   int v;
   if (!hasOpticalUdfps) {
    v = 1;
   } else if (!useHwLpwg) {
    v = 2;
   } else if (last != 1 && inCall()) {
    v = 2;
   } else if (now - sleepAt < LPWG_DELAY_MS) {
    v = 2;
   } else if (last != 1 && (sLiveTouchActive || (sLastTapUpAt > 0L && now - sLastTapUpAt < 600L))) {
    v = 2;
   } else {
    v = 1;
   }

   if (v == 1 && last != 1) {
    if (!hasOpticalUdfps) {
     long rem = 1500L - (now - sleepAt);
     if (rem > 0) {
      Thread.sleep(Math.min(rem, 200L));
      continue;
     }
    }
    if (!alive(guest)) break;
    try { if ((Boolean) interactive.invoke(pm)) continue; } catch (Throwable t) { continue; }
    if (hasOpticalUdfps && useHwLpwg) {
     OneOSScreenWatch w = sWatch;
     if (w != null && !w.armHardwareFodLpwg(false)) {
      v = 2;
     }
    }
   }

   boolean prevLpwg = sLpwgActive;
   sLpwgActive = (v == 1);
   if (prevLpwg && !sLpwgActive) {
    synchronized (TAP_LOCK) { TAP_LOCK.notifyAll(); }
   }

   if (v != last || (v == 2 && readFlag() != 2)) {
    write(v);
    if (v != last && changes++ < 60) {
     log("asleep(udfps=" + hasOpticalUdfps + ",lpwg=" + (v == 1) + "): " + FLAG + " = " + v);
    }
    last = v;
   }
   sleepMain(sSynthDown ? 40L : (last == 1 ? 2500L : 150L));
  }
  } finally {
   stopDt2wTriggerWatch();
   if (sSynthDown) {
    OneOSScreenWatch w = sWatch;
    if (w != null) w.releaseSynthFod("exit", -1);
   }
   write(0);
   synchronized (TAP_LOCK) { TAP_LOCK.notifyAll(); }
  }
  log("guest system_server " + guest + " gone after " + changes + " changes");
 }

 private static boolean hasHardwareFodLpwg() {
  return findFodTspDir() != null;
 }

 private static File findFodTspDir() {
  for (int i = 0; i < TSP_DIRS.length; i++) {
   File dir = new File(TSP_DIRS[i]);
   File enabled = new File(dir, "enabled");
   File cmd = new File(dir, "cmd");
   File cmdList = new File(dir, "cmd_list");
   if (!enabled.exists() || !cmd.exists() || !cmdList.isFile()) continue;
   boolean hasEnable = false;
   boolean hasRect = false;
   boolean hasLp = false;
   boolean hasAot = false;
   try (BufferedReader r = new BufferedReader(new FileReader(cmdList))) {
    String line;
    while ((line = r.readLine()) != null) {
     String t = line.trim();
     if ("fod_enable".equals(t)) hasEnable = true;
     else if ("set_fod_rect".equals(t)) hasRect = true;
     else if ("fod_lp_mode".equals(t)) hasLp = true;
     else if ("aot_enable".equals(t)) hasAot = true;
    }
   } catch (Throwable t) { }
   if (hasEnable) {
    boolean isHimax = new File("/data/oneos_himax_aot." + dir.getName()).exists();
    if (!isHimax) {
     try {
      File drv = new File(dir, "input/device/driver");
      if (drv.exists() && drv.getCanonicalPath().endsWith("/himax_tp")) {
       isHimax = true;
      }
     } catch (Throwable ignored) { }
    }
    sFodTspDir = dir;
    sHasFodRectCmd = hasRect;
    sHasFodLpCmd = hasLp;
    sHasAotCmd = hasAot;
    sIsHimaxTp = isHimax;
    return dir;
   }
  }
  return null;
 }

 private static String runTspCmd(File dir, String command) {
  try {
   try (FileOutputStream out = new FileOutputStream(new File(dir, "cmd"))) {
    out.write((command + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
   }
   File res = new File(dir, "cmd_result");
   if (res.isFile()) {
    try (BufferedReader r = new BufferedReader(new FileReader(res))) {
     String line = r.readLine();
     if (line != null) return line.trim();
    }
   }
   return "";
  } catch (Throwable t) {
   return "ERR:" + t.getMessage();
  }
 }

 /**
  * Explicitly arm Samsung Sponge FOD LPWG via /sys/class/sec/tsp/cmd:
  * One UI's SemUdfpsTspManager leaves Sponge bit 0x10 (FOD press in LPWG) off once One UI is stopped,
  * so without set_fod_rect + fod_enable + fod_lp_mode the touch IC never emits GESTURE=15 in 1,0 LPWG.
  */
 private boolean armHardwareFodLpwg(boolean verbose) {
  File dir = sFodTspDir;
  if (dir == null) dir = findFodTspDir();
  if (dir == null) return false;
  synchronized (TSP_LOCK) {
   String rectRes = "skip";
   if (sHasFodRectCmd && mR > 0 && mPanelW > 0 && mPanelH > 0) {
    int l = clampRaw(mCx - mR, mPanelW - 1);
    int t = clampRaw(mCy - mR, mPanelH - 1);
    int r = clampRaw(mCx + mR, mPanelW - 1);
    int b = clampRaw(mCy + mR, mPanelH - 1);
    rectRes = runTspCmd(dir, "set_fod_rect," + l + "," + t + "," + r + "," + b);
   }
   String enRes = runTspCmd(dir, "fod_enable,1,1,0");
   boolean ok = enRes.endsWith(":OK");
   if (!ok) {
    enRes = runTspCmd(dir, "fod_enable,1,1,0,0");
    ok = enRes.endsWith(":OK");
   }
   String lpRes = "skip";
   if (ok && sHasFodLpCmd) {
    lpRes = runTspCmd(dir, "fod_lp_mode,1");
   }
   String aotRes = "skip";
   if (ok && sHasAotCmd && !sIsHimaxTp && sDt2wEnabled) {
    aotRes = runTspCmd(dir, "aot_enable,1");
   }
   if (verbose || !ok) {
    log("lpwg fod: arm " + dir.getPath() + " ok=" + ok + " (rect=" + rectRes + " enable=" + enRes + " lp=" + lpRes + " aot=" + aotRes + ")");
   }
   return ok;
  }
 }

 private static int clampRaw(int v, int max) {
  if (v < 0) return 0;
  return v > max ? max : v;
 }

 private static void startWatches(boolean startLpwgFod) {
  try {
   String[] t = firstTokens("/data/system/oneos_fp_touch");
   String[] u = firstTokens("/data/system/oneos_udfps");
   if (t == null || t.length < 5) return;
   int maxX = Integer.parseInt(t[1]);
   int maxY = Integer.parseInt(t[2]);
   int pw = Integer.parseInt(t[3]);
   int ph = Integer.parseInt(t[4]);
   float sx = (float) pw / (maxX + 1);
   float sy = (float) ph / (maxY + 1);
   int cx = (u != null && u.length >= 3) ? Integer.parseInt(u[0]) : -1000;
   int cy = (u != null && u.length >= 3) ? Integer.parseInt(u[1]) : -1000;
   int r = (u != null && u.length >= 3) ? Integer.parseInt(u[2]) : 0;
   int rawCx = clampRaw((int) ((cx + 0.5f) / sx), maxX);
   int rawCy = clampRaw((int) ((cy + 0.5f) / sy), maxY);
   OneOSScreenWatch watch = new OneOSScreenWatch(t[0], sx, sy, pw, ph, cx, cy, r, rawCx, rawCy);
   sWatch = watch;
   Thread th = new Thread(watch, "OneOSTapWatch");
   th.setDaemon(true);
   th.start();
   log("tap watch on " + t[0] + " (" + pw + "x" + ph + ", fod=" + cx + "," + cy + " r=" + r + ")");
   if (startLpwgFod && r > 0 && cx >= 0 && cy >= 0) {
    watch.startLpwgFodWatch();
   }
  } catch (Throwable e) {
   log("tap watch not started: " + e);
  }
 }

 private void startLpwgFodWatch() {
  if (!armHardwareFodLpwg(true)) {
   sLpwgWatchReady = false;
   log("lpwg fod watch unavailable (fod_enable failed; keeping live-touch fallback)");
   return;
  }
  FileDescriptor fd = null;
  try {
   fd = Os.socket(AF_NETLINK, OsConstants.SOCK_DGRAM, NETLINK_KOBJECT_UEVENT);
   Class<?> nlClass = Class.forName("android.system.NetlinkSocketAddress");
   Constructor<?> ctor = nlClass.getConstructor(int.class, int.class);
   SocketAddress addr = (SocketAddress) ctor.newInstance(Integer.valueOf(0), Integer.valueOf(1));
   Os.bind(fd, addr);
   final FileDescriptor nlFd = fd;
   sLpwgWatchReady = true;
   Thread th = new Thread(new Runnable() {
    @Override
    public void run() {
     runLpwgFodLoop(nlFd);
    }
   }, "OneOSLpwgFodWatch");
   th.setDaemon(true);
   th.start();
   log("lpwg fod watch active on NETLINK_KOBJECT_UEVENT (" + mDev + " rawFod=" + mRawCx + "," + mRawCy + ")");
  } catch (Throwable t) {
   sLpwgWatchReady = false;
   if (fd != null) {
    try { Os.close(fd); } catch (Throwable ignored) { }
   }
   log("lpwg fod watch unavailable (keeping live-touch fallback): " + t);
  }
 }

 private void runLpwgFodLoop(FileDescriptor fd) {
  byte[] buf = new byte[4096];
  try {
   while (alive(sGuestPid)) {
    int n;
    try {
     n = Os.read(fd, buf, 0, buf.length);
    } catch (InterruptedIOException ignored) {
     continue;
    } catch (ErrnoException ee) {
     if (ee.errno == OsConstants.EINTR || ee.errno == OsConstants.ENOBUFS || ee.errno == OsConstants.EAGAIN) {
      continue;
     }
     log("lpwg fod uevent read err: " + ee);
     break;
    }
    if (n <= 0) continue;
    handleUeventPacket(buf, n);
   }
  } catch (Throwable t) {
   log("lpwg fod watch stopped: " + t);
  } finally {
   sLpwgWatchReady = false;
   try { Os.close(fd); } catch (Throwable ignored) { }
  }
 }

 private void handleUeventPacket(byte[] buf, int len) {
  String devpath = null;
  String gesture = null;
  int start = 0;
  for (int i = 0; i <= len; i++) {
   if (i == len || buf[i] == 0) {
    if (i > start) {
     String s = new String(buf, start, i - start, StandardCharsets.UTF_8);
     if (s.startsWith("DEVPATH=")) {
      devpath = s.substring(8).trim();
     } else if (s.startsWith("GESTURE=")) {
      gesture = s.substring(8).trim();
     }
    }
    start = i + 1;
   }
  }
  if (devpath == null || gesture == null) return;
  if (!devpath.endsWith("/sec/tsp") && !devpath.endsWith("/sec/tsp1") && !devpath.endsWith("/sec/tsp2")) {
   return;
  }
  if ("15".equals(gesture)) {
   boolean interactive = isInteractiveNow();
   boolean calling = inCall();
   if (!sAwake && sLpwgActive && !interactive && !calling) {
    pressSynthFod();
   } else if (sSkippedFodLogs < 20) {
    sSkippedFodLogs++;
    log("lpwg fod: GESTURE=15 ignored (awake=" + sAwake + " lpwg=" + sLpwgActive + " interactive=" + interactive + " call=" + calling + ")");
   }
  } else if ("16".equals(gesture) || "17".equals(gesture)) {
   if (sSynthDown) {
    int synthGen = sSynthGen;
    boolean awakeNow = sAwake || isInteractiveNow();
    boolean darkNow = awakeNow && panelDark();
    if (sSynthState.shouldReleaseOnGesture(gesture, awakeNow, sLpwgActive, darkNow)) {
     releaseSynthFod("gesture=" + gesture, synthGen);
    } else if (sSkippedFodLogs < 20) {
     sSkippedFodLogs++;
     log("lpwg fod: GESTURE=" + gesture + " ignored during wake handoff (awake=" + awakeNow + " lpwg=" + sLpwgActive + " dark=" + darkNow + ")");
    }
   }
  }
 }

 private static void putInputEvent(byte[] pkt, int off, int type, int code, int val) {
  for (int i = 0; i < 16; i++) pkt[off + i] = 0;
  pkt[off + 16] = (byte) (type & 0xff);
  pkt[off + 17] = (byte) ((type >> 8) & 0xff);
  pkt[off + 18] = (byte) (code & 0xff);
  pkt[off + 19] = (byte) ((code >> 8) & 0xff);
  pkt[off + 20] = (byte) (val & 0xff);
  pkt[off + 21] = (byte) ((val >> 8) & 0xff);
  pkt[off + 22] = (byte) ((val >> 16) & 0xff);
  pkt[off + 23] = (byte) ((val >> 24) & 0xff);
 }

 public static byte[] buildSynthDownPacket(int tid, int rx, int ry) {
  byte[] pkt = new byte[24 * 6];
  putInputEvent(pkt, 0, EV_ABS, ABS_MT_SLOT, SYNTH_SLOT);
  putInputEvent(pkt, 24, EV_ABS, ABS_MT_TRACKING_ID, tid);
  putInputEvent(pkt, 48, EV_ABS, ABS_MT_POSITION_X, rx);
  putInputEvent(pkt, 72, EV_ABS, ABS_MT_POSITION_Y, ry);
  // Restore ABS_MT_SLOT 0 before EV_SYN so kernel slot 0 reports after 1,0->2,1 never collide onto slot 9.
  putInputEvent(pkt, 96, EV_ABS, ABS_MT_SLOT, 0);
  putInputEvent(pkt, 120, EV_SYN, 0, 0);
  return pkt;
 }

 private void pressSynthFod() {
  int gen = 0;
  synchronized (SYNTH_LOCK) {
   long now = SystemClock.uptimeMillis();
   if (sSynthDown) {
    if (now - sSynthDownAt < 120L) return;
    writeSynthUpLocked();
   }
   int tid = sSynthTid++;
   if (sSynthTid > 65500) sSynthTid = 65000;
   // Alternate by 1 raw touch unit (<0.3 px) so Linux input_handle_event never suppresses X/Y via absinfo dedup.
   int rx = ((tid & 1) == 0 || mRawCx <= 0) ? mRawCx : (mRawCx - 1);
   int ry = ((tid & 1) == 0 || mRawCy <= 0) ? mRawCy : (mRawCy - 1);
   byte[] pkt = buildSynthDownPacket(tid, rx, ry);
   try (FileOutputStream out = new FileOutputStream(mDev)) {
    out.write(pkt);
    out.flush();
    sSynthDown = true;
    sSynthDownAt = now;
    gen = ++sSynthGen;
    sSynthState.onSynthDown(now);
    log("lpwg fod: GESTURE=15 -> synth slot " + SYNTH_SLOT + " down (" + rx + "," + ry + ")");
   } catch (Throwable t) {
    log("lpwg fod: synth down failed on " + mDev + ": " + t);
    return;
   }
  }
  wakeMainLoop();
  startSynthFodWatch(gen);
 }

 boolean releaseSynthFod(String reason, int expectedGen) {
  synchronized (SYNTH_LOCK) {
   if (!sSynthDown) return false;
   if (expectedGen >= 0 && sSynthGen != expectedGen) return false;
   writeSynthUpLocked();
   log("lpwg fod: synth slot " + SYNTH_SLOT + " up (" + reason + ")");
   return true;
  }
 }

 private void writeSynthUpLocked() {
  sSynthDown = false;
  sSynthDownAt = 0L;
  sSynthGen++;
  sSynthState.reset();
  byte[] pkt = new byte[24 * 4];
  putInputEvent(pkt, 0, EV_ABS, ABS_MT_SLOT, SYNTH_SLOT);
  putInputEvent(pkt, 24, EV_ABS, ABS_MT_TRACKING_ID, -1);
  putInputEvent(pkt, 48, EV_ABS, ABS_MT_SLOT, 0);
  putInputEvent(pkt, 72, EV_SYN, 0, 0);
  try (FileOutputStream out = new FileOutputStream(mDev)) {
   out.write(pkt);
   out.flush();
  } catch (Throwable t) {
   log("lpwg fod: synth up failed on " + mDev + ": " + t);
  }
 }

 private void startSynthFodWatch(final int gen) {
  Thread th = new Thread(new Runnable() {
   @Override
   public void run() {
    runSynthFodWatch(gen);
   }
  }, "OneOSSynthFodWatch");
  th.setDaemon(true);
  th.start();
 }

 private void runSynthFodWatch(int gen) {
  FileDescriptor fd = null;
  try {
   fd = Os.open(mDev, OsConstants.O_RDONLY | OsConstants.O_NONBLOCK, 0);
   StructPollfd pfd = new StructPollfd();
   pfd.fd = fd;
   pfd.events = (short) OsConstants.POLLIN;
   StructPollfd[] pfds = new StructPollfd[] { pfd };
   EvdevSlotTracker tracker = new EvdevSlotTracker(mSx, mSy, mCx, mCy, mR);
   byte[] buf = new byte[24 * 32];
   int rem = 0;

   while (sSynthDown && sSynthGen == gen && alive(sGuestPid)) {
    pfd.revents = 0;
    int pr;
    try {
     pr = Os.poll(pfds, 40);
    } catch (ErrnoException ee) {
     if (ee.errno == OsConstants.EINTR) continue;
     break;
    }
    if (!sSynthDown || sSynthGen != gen) break;
    if (pr > 0) {
     if ((pfd.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) {
      break;
     }
     if ((pfd.revents & OsConstants.POLLIN) != 0) {
      while (sSynthDown && sSynthGen == gen) {
       int got;
       try {
        got = Os.read(fd, buf, rem, buf.length - rem);
       } catch (ErrnoException ee) {
        if (ee.errno == OsConstants.EAGAIN) break;
        if (ee.errno == OsConstants.EINTR) continue;
        got = -1;
       }
       if (got <= 0) break;
       int total = rem + got;
       int full = total - (total % 24);
       for (int off = 0; off < full && sSynthDown && sSynthGen == gen; off += 24) {
        EvdevSlotTracker.SynResult syn = tracker.feedPacket(buf, off);
        if (syn != null) {
         long now = SystemClock.uptimeMillis();
         sSynthState.onSynReport(syn, sAwake, sLpwgActive, now);
         boolean awakeNow = sAwake;
         String rel = sSynthState.evaluateReleaseReason(awakeNow, awakeNow && panelDark(), false, now);
         if (rel != null) {
          releaseSynthFod(rel, gen);
          break;
         }
        }
       }
       rem = total - full;
       if (rem > 0) System.arraycopy(buf, full, buf, 0, rem);
      }
     }
    }
    if (!sSynthDown || sSynthGen != gen) break;
    long now = SystemClock.uptimeMillis();
    boolean awakeNow = sAwake;
    String rel = sSynthState.evaluateReleaseReason(awakeNow, awakeNow && panelDark(), false, now);
    if (rel != null) {
     releaseSynthFod(rel, gen);
     break;
    }
   }
  } catch (Throwable t) {
   log("lpwg fod: synth watch err: " + t);
  } finally {
   if (fd != null) {
    try { Os.close(fd); } catch (Throwable ignored) { }
   }
  }
 }

 public static final class EvdevSlotTracker {
  public static final class SynResult {
   public final int realCount;
   public final int inFodCount;
   public final boolean movedOutOfFod;

   public SynResult(int realCount, int inFodCount, boolean movedOutOfFod) {
    this.realCount = realCount;
    this.inFodCount = inFodCount;
    this.movedOutOfFod = movedOutOfFod;
   }
  }

  private final float mSx;
  private final float mSy;
  private final int mCx;
  private final int mCy;
  private final int mR;
  private final long mFodReach;
  private final int[] mRawX = new int[SLOTS];
  private final int[] mRawY = new int[SLOTS];
  private final int[] mId = new int[SLOTS];
  private int mSlot;

  public EvdevSlotTracker(float sx, float sy, int cx, int cy, int r) {
   mSx = sx;
   mSy = sy;
   mCx = cx;
   mCy = cy;
   mR = r;
   mFodReach = r > 0 ? (long) (r + 40) * (r + 40) : 0L;
   reset();
  }

  public void reset() {
   for (int i = 0; i < SLOTS; i++) {
    mId[i] = -1;
    mRawX[i] = 0;
    mRawY[i] = 0;
   }
   mSlot = 0;
  }

  public SynResult feedPacket(byte[] buf, int off) {
   int type = (buf[off + 16] & 0xff) | ((buf[off + 17] & 0xff) << 8);
   int code = (buf[off + 18] & 0xff) | ((buf[off + 19] & 0xff) << 8);
   int val = (buf[off + 20] & 0xff) | ((buf[off + 21] & 0xff) << 8)
       | ((buf[off + 22] & 0xff) << 16) | ((buf[off + 23] & 0xff) << 24);
   return feedEvent(type, code, val);
  }

  public SynResult feedEvent(int type, int code, int val) {
   if (type == EV_ABS) {
    if (code == ABS_MT_SLOT) {
     mSlot = (val >= 0 && val < SLOTS) ? val : 0;
    } else if (mSlot >= 0 && mSlot < SYNTH_SLOT) {
     if (code == ABS_MT_POSITION_X) {
      mRawX[mSlot] = val;
     } else if (code == ABS_MT_POSITION_Y) {
      mRawY[mSlot] = val;
     } else if (code == ABS_MT_TRACKING_ID) {
      mId[mSlot] = val;
     }
    }
    return null;
   }
   if (type != EV_SYN || code != 0) return null;
   int realCount = 0;
   int inFodCount = 0;
   for (int i = 0; i < SYNTH_SLOT; i++) {
    if (mId[i] >= 0) {
     realCount++;
     if (mR > 0) {
      int px = (int) (mRawX[i] * mSx);
      int py = (int) (mRawY[i] * mSy);
      long dx = px - mCx;
      long dy = py - mCy;
      if (dx * dx + dy * dy <= mFodReach) {
       inFodCount++;
      }
     }
    }
   }
   return new SynResult(realCount, inFodCount, realCount > 0 && inFodCount == 0);
  }
 }

 public static final class SynthFodState {
  private boolean mSynthDown;
  private long mSynthDownAt;
  private long mPanelOnAt;
  private boolean mRealFodSeen;
  private boolean mRealFodActive;
  private long mRealFodLostAt;
  private boolean mRealFodMovedOut;

  public synchronized void reset() {
   mSynthDown = false;
   mSynthDownAt = 0L;
   mPanelOnAt = 0L;
   mRealFodSeen = false;
   mRealFodActive = false;
   mRealFodLostAt = 0L;
   mRealFodMovedOut = false;
  }

  public synchronized void onSynthDown(long now) {
   mSynthDown = true;
   mSynthDownAt = now;
   mPanelOnAt = 0L;
   mRealFodSeen = false;
   mRealFodActive = false;
   mRealFodLostAt = 0L;
   mRealFodMovedOut = false;
  }

  public synchronized void onSynReport(EvdevSlotTracker.SynResult syn, boolean awake, boolean lpwgActive, long now) {
   if (!mSynthDown || syn == null) return;
   if (!awake && lpwgActive) return;
   if (syn.inFodCount > 0) {
    mRealFodSeen = true;
    mRealFodActive = true;
    mRealFodLostAt = 0L;
    mRealFodMovedOut = false;
   } else if (syn.movedOutOfFod) {
    if (mRealFodSeen) {
     mRealFodActive = false;
     mRealFodMovedOut = true;
    }
   } else if (mRealFodSeen && mRealFodActive) {
    mRealFodActive = false;
    mRealFodLostAt = now;
   }
  }

  public synchronized String evaluateReleaseReason(boolean awake, boolean panelDark, boolean justSlept, long now) {
   if (!mSynthDown) return null;
   if (justSlept) return "slept";
   if (now - mSynthDownAt >= SYNTH_FOD_MAX_MS) return "timeout";
   if (mRealFodMovedOut) return "real-move-out";
   if (mRealFodSeen && !mRealFodActive && mRealFodLostAt > 0L && (now - mRealFodLostAt >= REAL_LIFT_DEBOUNCE_MS)) {
    return "real-lift";
   }
   if (awake && !panelDark) {
    if (mPanelOnAt == 0L) mPanelOnAt = now;
    if (!mRealFodSeen && (now - mPanelOnAt >= PANEL_ON_GRACE_MS)) {
     return "panel-on-grace";
    }
   } else {
    mPanelOnAt = 0L;
   }
   return null;
  }

  public synchronized boolean shouldReleaseOnGesture(String gesture, boolean awake, boolean lpwgActive, boolean panelDark) {
   if (!mSynthDown) return false;
   if (!"16".equals(gesture) && !"17".equals(gesture)) return false;
   if (!awake && lpwgActive) return true;
   return awake && !mRealFodSeen && !panelDark;
  }

  public synchronized boolean isSynthDown() { return mSynthDown; }
  public synchronized boolean isRealFodSeen() { return mRealFodSeen; }
  public synchronized boolean isRealFodActive() { return mRealFodActive; }
 }

 @Override
 public void run() {
  int[] rawX = new int[SLOTS];
  int[] rawY = new int[SLOTS];
  int[] id = new int[SLOTS];
  long fodReach = (long) (mR + 40) * (mR + 40);
  byte[] buf = new byte[24 * 32];

  while (alive(sGuestPid)) {
   sLiveTouchActive = false;
   synchronized (TAP_LOCK) {
    while ((sAwake || sLpwgActive) && alive(sGuestPid)) {
     try { TAP_LOCK.wait(2000L); } catch (InterruptedException ie) { }
    }
   }
   if (!alive(sGuestPid)) break;

   for (int i = 0; i < SLOTS; i++) id[i] = -1;
   int slot = 0;
   boolean activeDown = false;
   int downSlot = 0;
   int downX = 0, downY = 0, curX = 0, curY = 0;
   long downAt = 0L;
   boolean rejected = false;
   int prevX = 0, prevY = 0;
   long prevDownAt = 0L, prevUpAt = 0L;

   try (InputStream in = new FileInputStream(mDev)) {
    int rem = 0;
    while (!sAwake && !sLpwgActive && alive(sGuestPid)) {
     int got = in.read(buf, rem, buf.length - rem);
     if (got < 0) throw new java.io.EOFException();
     if (sAwake || sLpwgActive) break;
     int total = rem + got;
     int full = total - (total % 24);
     for (int off = 0; off < full && !sAwake && !sLpwgActive; off += 24) {
      int type = (buf[off + 16] & 0xff) | ((buf[off + 17] & 0xff) << 8);
      int code = (buf[off + 18] & 0xff) | ((buf[off + 19] & 0xff) << 8);
      int val = (buf[off + 20] & 0xff) | ((buf[off + 21] & 0xff) << 8)
          | ((buf[off + 22] & 0xff) << 16) | ((buf[off + 23] & 0xff) << 24);

      if (type == EV_ABS) {
       if (code == ABS_MT_SLOT) {
        slot = (val >= 0 && val < SLOTS) ? val : 0;
       } else if (slot != SYNTH_SLOT) {
        if (code == ABS_MT_POSITION_X) {
         rawX[slot] = val;
        } else if (code == ABS_MT_POSITION_Y) {
         rawY[slot] = val;
        } else if (code == ABS_MT_TRACKING_ID) {
         id[slot] = val;
        }
       }
       continue;
      }
      if (type != EV_SYN || code != 0) continue;

      long now = SystemClock.uptimeMillis();
      if (sAwake || sLpwgActive || (now - sSleepAt < 250L)) {
       activeDown = false;
       rejected = true;
       prevUpAt = 0L;
       sLiveTouchActive = false;
       continue;
      }

      int count = 0;
      int firstSlot = -1;
      for (int i = 0; i < SYNTH_SLOT; i++) {
       if (id[i] >= 0) {
        count++;
        if (firstSlot < 0) firstSlot = i;
       }
      }
      sLiveTouchActive = (count > 0);

      if (count > 1) {
       rejected = true;
       prevUpAt = 0L;
      }

      if (!activeDown && count == 1) {
       activeDown = true;
       downSlot = firstSlot;
       downX = (int) (rawX[downSlot] * mSx);
       downY = (int) (rawY[downSlot] * mSy);
       curX = downX;
       curY = downY;
       downAt = now;
       long fdx = downX - mCx;
       long fdy = downY - mCy;
       boolean inFod = mR > 0 && (fdx * fdx + fdy * fdy <= fodReach);
       boolean inEdge = downX < 30 || downX > mPanelW - 30 || downY < 60 || downY > mPanelH - 60;
       rejected = inFod || inEdge;
       if (rejected) prevUpAt = 0L;
      } else if (activeDown && count >= 1 && id[downSlot] >= 0) {
       curX = (int) (rawX[downSlot] * mSx);
       curY = (int) (rawY[downSlot] * mSy);
       long mdx = curX - downX;
       long mdy = curY - downY;
       if (mdx * mdx + mdy * mdy > 120L * 120L) rejected = true;
      } else if (activeDown && count == 0) {
       activeDown = false;
       if (!rejected && (now - downAt <= 360L)) {
        long pdx = downX - prevX;
        long pdy = downY - prevY;
        if (prevUpAt > 0L
            && (downAt - prevUpAt <= 500L)
            && (downAt - prevDownAt >= 50L)
            && (pdx * pdx + pdy * pdy <= 240L * 240L)) {
         prevUpAt = 0L;
         sLastTapUpAt = 0L;
         if (!isInteractiveNow() && !inCall() && sDt2wEnabled) {
          write(0);
          wakeGuest();
          break;
         }
        } else {
         prevX = downX;
         prevY = downY;
         prevDownAt = downAt;
         prevUpAt = now;
         sLastTapUpAt = now;
        }
       } else {
        prevUpAt = 0L;
       }
       rejected = false;
      }
     }
     rem = total - full;
     if (rem > 0) System.arraycopy(buf, full, buf, 0, rem);
    }
   } catch (Throwable e) {
    if (!sAwake) SystemClock.sleep(1000);
   }
  }
 }

 private static boolean isInteractiveNow() {
  try {
   Object pm = sPm;
   Method m = sInteractive;
   if (pm != null && m != null) return (Boolean) m.invoke(pm);
  } catch (Throwable t) { }
  return sAwake;
 }

 private static boolean inCall() {
  try {
   IBinder ab = sAudioBinder;
   Object as = sAudioSvc;
   Method gm = sAudioGetMode;
   if (ab == null || !ab.isBinderAlive() || as == null || gm == null) {
    Method get = sGetService;
    if (get == null) return false;
    ab = (IBinder) get.invoke(null, "audio");
    if (ab == null) {
     sAudioBinder = null;
     sAudioSvc = null;
     sAudioGetMode = null;
     return false;
    }
    as = Class.forName("android.media.IAudioService$Stub")
        .getMethod("asInterface", IBinder.class).invoke(null, ab);
    gm = as.getClass().getMethod("getMode");
    sAudioBinder = ab;
    sAudioSvc = as;
    sAudioGetMode = gm;
   }
   int mode = (Integer) gm.invoke(as);
   if (mode == 2 || mode == 3 || mode == 1) return true;
  } catch (Throwable t) {
   sAudioBinder = null;
   sAudioSvc = null;
   sAudioGetMode = null;
  }
  return false;
 }

 private static boolean dt2wEnabled() {
  try {
   Process p = Runtime.getRuntime().exec(new String[] {"/system/bin/settings", "get", "secure", "double_tap_to_wake"});
   BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
   String s = r.readLine();
   p.waitFor();
   if (s != null && "0".equals(s.trim())) return false;
  } catch (Throwable t) { }
  return true;
 }

 static boolean shouldTriggerFastWake(boolean interactive, boolean inCall, long nowMs, long lastWakeMs) {
  if (interactive || inCall) return false;
  if (lastWakeMs > 0L && nowMs >= lastWakeMs && (nowMs - lastWakeMs) < DT2W_TRIGGER_DEBOUNCE_MS) return false;
  return true;
 }

 private static boolean ensureTriggerFifo(String path) {
  try {
   StructStat st = Os.lstat(path);
   if (OsConstants.S_ISFIFO(st.st_mode)) {
    Os.chmod(path, 0666);
    return true;
   }
   new File(path).delete();
  } catch (Throwable ignored) { }
  String[] bins = new String[] { "/data/oneos_bin/busybox", "/system/bin/mkfifo" };
  for (int i = 0; i < bins.length; i++) {
   try {
    File b = new File(bins[i]);
    if (!b.isFile()) continue;
    String[] cmd = i == 0 ? new String[] { bins[i], "mkfifo", path } : new String[] { bins[i], path };
    Process p = Runtime.getRuntime().exec(cmd);
    p.waitFor();
    StructStat st = Os.lstat(path);
    if (OsConstants.S_ISFIFO(st.st_mode)) {
     Os.chmod(path, 0666);
     return true;
    }
   } catch (Throwable ignored) { }
  }
  return false;
 }

 private static void writePidFile(String path, int pid) {
  File tmp = new File(path + ".tmp");
  File dst = new File(path);
  try (FileOutputStream fos = new FileOutputStream(tmp)) {
   fos.write((pid + "\n").getBytes(StandardCharsets.UTF_8));
   fos.flush();
  } catch (Throwable t) {
   tmp.delete();
   return;
  }
  if (!tmp.renameTo(dst)) {
   tmp.delete();
   return;
  }
  try { Os.chmod(path, 0644); } catch (Throwable ignored) { }
 }

 private static void startDt2wTriggerWatch(final int guest) {
  if (!ensureTriggerFifo(DT2W_TRIGGER_FIFO)) {
   log("dt2w trigger: unable to create " + DT2W_TRIGGER_FIFO);
   return;
  }
  FileDescriptor fd = null;
  try {
   fd = Os.open(DT2W_TRIGGER_FIFO, OsConstants.O_RDWR, 0);
  } catch (Throwable t) {
   log("dt2w trigger: open failed: " + t);
   return;
  }
  final FileDescriptor trigFd = fd;
  sTriggerFd = trigFd;
  writePidFile(DT2W_TRIGGER_PID, android.os.Process.myPid());
  Thread th = new Thread(new Runnable() {
   @Override
   public void run() {
    runDt2wTriggerLoop(guest, trigFd);
   }
  }, "OneOSDt2wTriggerWatch");
  th.setDaemon(true);
  th.start();
  log("dt2w trigger watch active on " + DT2W_TRIGGER_FIFO);
 }

 private static void stopDt2wTriggerWatch() {
  FileDescriptor fd = sTriggerFd;
  sTriggerFd = null;
  new File(DT2W_TRIGGER_PID).delete();
  if (fd != null) {
   try { Os.close(fd); } catch (Throwable ignored) { }
  }
  new File(DT2W_TRIGGER_FIFO).delete();
 }

 private static void runDt2wTriggerLoop(int guest, FileDescriptor fd) {
  StructPollfd pfd = new StructPollfd();
  pfd.fd = fd;
  pfd.events = (short) OsConstants.POLLIN;
  StructPollfd[] pfds = new StructPollfd[] { pfd };
  byte[] buf = new byte[64];
  try {
   while (alive(guest) && sTriggerFd == fd) {
    pfd.revents = 0;
    int pr;
    try {
     pr = Os.poll(pfds, 5000);
    } catch (ErrnoException ee) {
     if (ee.errno == OsConstants.EINTR || ee.errno == OsConstants.EAGAIN) continue;
     break;
    }
    if (pr <= 0 || sTriggerFd != fd) continue;
    if ((pfd.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) {
     break;
    }
    if ((pfd.revents & OsConstants.POLLIN) == 0) continue;
    int n;
    try {
     n = Os.read(fd, buf, 0, buf.length);
    } catch (InterruptedIOException ignored) {
     continue;
    } catch (ErrnoException ee) {
     if (ee.errno == OsConstants.EINTR || ee.errno == OsConstants.EAGAIN) continue;
     break;
    }
    boolean hasNonWs = false;
    for (int i = 0; i < n; i++) {
     byte b = buf[i];
     if (b != ' ' && b != '\t' && b != '\r' && b != '\n' && b != 0) {
      hasNonWs = true;
      break;
     }
    }
    if (!hasNonWs) continue;
    long now = SystemClock.uptimeMillis();
    boolean interactive = isInteractiveNow();
    if (interactive) {
     write(0);
     continue;
    }
    boolean calling = inCall();
    if (!shouldTriggerFastWake(interactive, calling, now, sLastFastWakeAt)) {
     if (calling) log("dt2w trigger: in call, ignored");
     continue;
    }
    sLastFastWakeAt = now;
    wakeGuestFromTrigger();
   }
  } catch (Throwable t) {
   log("dt2w trigger loop stopped: " + t);
  }
 }

 private static void wakePowerManager() {
  boolean woke = false;
  try {
   Object pm = sPm;
   Method w = sWakeUp;
   if (pm != null && w != null) {
    w.invoke(pm, SystemClock.uptimeMillis(), 4, "oneos:dt2w", "android");
    woke = true;
   }
  } catch (Throwable t) { }
  if (!woke) {
   try {
    Runtime.getRuntime().exec(new String[] {"/system/bin/cmd", "input", "keyevent", "KEYCODE_WAKEUP"});
   } catch (Throwable t) { }
  }
 }

 private static void clickAsync(final String reason) {
  Thread th = new Thread(new Runnable() {
   @Override
   public void run() {
    click(reason);
   }
  }, "OneOSDt2wHaptic");
  th.setDaemon(true);
  th.start();
 }

 private static void wakeGuestFromTrigger() {
  log("dt2w trigger: fast wake");
  write(0);
  wakePowerManager();
  clickAsync("oneos_dt2w");
 }

 private static void wakeGuest() {
  log("tap watch: double-tap outside FOD -> waking guest");
  wakePowerManager();
  clickAsync("oneos_dt2w");
 }

 private static String[] firstTokens(String path) {
  File f = new File(path);
  if (!f.isFile()) return null;
  try (BufferedReader r = new BufferedReader(new FileReader(f))) {
   String s = r.readLine();
   return s == null ? null : s.trim().split("\\s+");
  } catch (Throwable t) {
   return null;
  }
 }

 /** True only when at least one readable panel backlight node is 0 and no readable node is > 0. */
 private static boolean panelDark() {
  byte[] buf = new byte[16];
  File cached = sBlNode;
  if (cached != null && cached.isFile()) {
   Boolean r = readBacklightDark(cached, buf);
   if (Boolean.FALSE.equals(r)) return false;
   if (r == null) sBlNode = null;
  }
  boolean sawZero = false;
  File blDir = new File("/sys/class/backlight");
  File[] dirs = blDir.listFiles();
  if (dirs != null) {
   java.util.Arrays.sort(dirs, new java.util.Comparator<File>() {
    @Override
    public int compare(File a, File b) {
     return a.getName().compareTo(b.getName());
    }
   });
   for (int i = 0; i < dirs.length; i++) {
    File f = new File(dirs[i], "brightness");
    if (!f.isFile()) continue;
    Boolean r = readBacklightDark(f, buf);
    if (Boolean.FALSE.equals(r)) {
     sBlNode = f;
     return false;
    }
    if (Boolean.TRUE.equals(r)) {
     sawZero = true;
    }
   }
  }
  for (int i = 0; i < BL_NODES.length; i++) {
   File f = new File(BL_NODES[i]);
   if (!f.isFile()) continue;
   Boolean r = readBacklightDark(f, buf);
   if (Boolean.FALSE.equals(r)) {
    sBlNode = f;
    return false;
   }
   if (Boolean.TRUE.equals(r)) {
    sawZero = true;
   }
  }
  return sawZero;
 }

 private static Boolean readBacklightDark(File f, byte[] buf) {
  try (FileInputStream in = new FileInputStream(f)) {
   int n = in.read(buf);
   if (n <= 0) return null;
   int val = 0;
   boolean any = false;
   for (int j = 0; j < n; j++) {
    byte c = buf[j];
    if (c >= '0' && c <= '9') { val = val * 10 + (c - '0'); any = true; }
    else if (any) break;
   }
   if (any) return val == 0;
  } catch (Throwable t) { }
  return null;
 }

 private static int readFlag() {
  byte[] buf = new byte[8];
  try (FileInputStream in = new FileInputStream(FLAG)) {
   int n = in.read(buf);
   if (n > 0 && buf[0] >= '0' && buf[0] <= '9') return buf[0] - '0';
  } catch (Throwable t) { }
  return -1;
 }

 /** doze_always_on, read once per sleep through the settings command. */
 private static boolean aodOn() {
  try {
   Process p = Runtime.getRuntime().exec(new String[] {"/system/bin/settings", "get", "secure", "doze_always_on"});
   BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
   String s = r.readLine();
   p.waitFor();
   return "1".equals(s == null ? null : s.trim());
  } catch (Throwable t) {
   return false;
  }
 }

 private static void write(int v) {
  try {
   File n = new File(FLAG + ".sw");
   try (FileOutputStream o = new FileOutputStream(n)) { o.write((v + "\n").getBytes()); }
   n.renameTo(new File(FLAG));
  } catch (Throwable t) { }
  nudgeDt2wWake();
 }

 private static void nudgeDt2wWake() {
  FileDescriptor fd = null;
  try {
   fd = Os.open(WAKE_FIFO, OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0);
   Os.write(fd, new byte[] { 'w', '\n' }, 0, 2);
  } catch (Throwable ignored) {
  } finally {
   if (fd != null) {
    try { Os.close(fd); } catch (Throwable ignored) { }
   }
  }
 }

 private static void click(String reason) {
  try { Runtime.getRuntime().exec(new String[] {"/system/bin/cmd", "vibrator_manager", "synced", "-f", "-d", reason, "prebaked", "0"}); } catch (Throwable t) { }
 }

 private static boolean alive(int pid) { return new File("/proc/" + pid).exists(); }

 private static void log(String s) { System.out.println(s); }
}
