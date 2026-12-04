import android.os.IBinder;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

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
 private static final Object TAP_LOCK = new Object();
 private static final Object SYNTH_LOCK = new Object();
 private static final Object TSP_LOCK = new Object();
 private static final String[] BL_NODES = {
  "/sys/class/backlight/panel/brightness",
  "/sys/class/backlight/panel0-backlight/brightness"
 };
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

 private static volatile int sGuestPid;
 private static volatile boolean sAwake = true;
 private static volatile boolean sLpwgActive = false;
 private static volatile boolean sLpwgWatchReady = false;
 private static volatile boolean sLiveTouchActive = false;
 private static volatile boolean sSynthDown = false;
 private static volatile long sSynthDownAt = 0L;
 private static int sSynthTid = 65000;
 private static volatile long sSleepAt = 0L;
 private static volatile boolean sDt2wEnabled = true;
 private static volatile File sFodTspDir;
 private static volatile boolean sHasFodRectCmd;
 private static volatile boolean sHasFodLpCmd;
 private static volatile int sSkippedFodLogs;
 private static volatile Object sPm;
 private static volatile Method sInteractive;
 private static volatile Method sWakeUp;
 private static volatile Method sGetService;
 private static volatile IBinder sAudioBinder;
 private static volatile Object sAudioSvc;
 private static volatile Method sAudioGetMode;
 private static volatile OneOSScreenWatch sWatch;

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

 public static void main(String[] args) throws Exception {
  final int guest = Integer.parseInt(args[0]);
  sGuestPid = guest;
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

  if (!isNothingOs && hasOpticalUdfps) {
   startWatches(hasHwFodLpwg);
  }

  boolean wasAwake = true;
  long sleepAt = 0L;
  int last = -1;
  int changes = 0;
  log("watching guest " + guest + " (power + udfps=" + hasOpticalUdfps + " hwFodLpwg=" + (hasHwFodLpwg && sLpwgWatchReady) + ")");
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

   if (awake) {
    sLpwgActive = false;
    if (sSynthDown) {
     OneOSScreenWatch w = sWatch;
     if (w != null) w.releaseSynthFod("awake");
    }
    // While interactive with the panel darkened (PROXIMITY_SCREEN_OFF during calls or voice messages),
    // hold FLAG = 2 so dt2w never drops /sys/class/sec/tsp/enabled into LPWG (1,0), which would trigger
    // a 255 TouchPocket reset and flicker the screen while held to the ear.
    int av = panelDark() ? 2 : 0;
    if (av != last || (av == 2 && readFlag() != 2)) {
     write(av);
     if (av != last && changes++ < 60) log("awake(proxOff=" + (av == 2) + "): " + FLAG + " = " + av);
     last = av;
    }
    Thread.sleep(av == 2 ? 150 : 200);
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

   if (sSynthDown && (now - sSynthDownAt >= SYNTH_FOD_MAX_MS)) {
    OneOSScreenWatch w = sWatch;
    if (w != null) w.releaseSynthFod("timeout");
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
   } else if (last != 1 && sLiveTouchActive) {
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
   Thread.sleep(sSynthDown ? 40 : (last == 1 ? 350 : 150));
  }
  if (sSynthDown) {
   OneOSScreenWatch w = sWatch;
   if (w != null) w.releaseSynthFod("exit");
  }
  write(0);
  synchronized (TAP_LOCK) { TAP_LOCK.notifyAll(); }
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
   try (BufferedReader r = new BufferedReader(new FileReader(cmdList))) {
    String line;
    while ((line = r.readLine()) != null) {
     String t = line.trim();
     if ("fod_enable".equals(t)) hasEnable = true;
     else if ("set_fod_rect".equals(t)) hasRect = true;
     else if ("fod_lp_mode".equals(t)) hasLp = true;
    }
   } catch (Throwable t) { }
   if (hasEnable) {
    sFodTspDir = dir;
    sHasFodRectCmd = hasRect;
    sHasFodLpCmd = hasLp;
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
   if (verbose || !ok) {
    log("lpwg fod: arm " + dir.getPath() + " ok=" + ok + " (rect=" + rectRes + " enable=" + enRes + " lp=" + lpRes + ")");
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
    releaseSynthFod("gesture=" + gesture);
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

 private void pressSynthFod() {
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
   byte[] pkt = new byte[24 * 5];
   putInputEvent(pkt, 0, EV_ABS, ABS_MT_SLOT, SYNTH_SLOT);
   putInputEvent(pkt, 24, EV_ABS, ABS_MT_TRACKING_ID, tid);
   putInputEvent(pkt, 48, EV_ABS, ABS_MT_POSITION_X, rx);
   putInputEvent(pkt, 72, EV_ABS, ABS_MT_POSITION_Y, ry);
   putInputEvent(pkt, 96, EV_SYN, 0, 0);
   try (FileOutputStream out = new FileOutputStream(mDev)) {
    out.write(pkt);
    out.flush();
    sSynthDown = true;
    sSynthDownAt = now;
    log("lpwg fod: GESTURE=15 -> synth slot " + SYNTH_SLOT + " down (" + rx + "," + ry + ")");
   } catch (Throwable t) {
    log("lpwg fod: synth down failed on " + mDev + ": " + t);
   }
  }
 }

 private void releaseSynthFod(String reason) {
  synchronized (SYNTH_LOCK) {
   if (!sSynthDown) return;
   writeSynthUpLocked();
   log("lpwg fod: synth slot " + SYNTH_SLOT + " up (" + reason + ")");
  }
 }

 private void writeSynthUpLocked() {
  sSynthDown = false;
  sSynthDownAt = 0L;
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
      if (sAwake || sLpwgActive || (now - sSleepAt < 350L)) {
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
       if (mdx * mdx + mdy * mdy > 80L * 80L) rejected = true;
      } else if (activeDown && count == 0) {
       activeDown = false;
       if (!rejected && (now - downAt <= 280L)) {
        long pdx = downX - prevX;
        long pdy = downY - prevY;
        if (prevUpAt > 0L
            && (downAt - prevUpAt <= 380L)
            && (downAt - prevDownAt >= 50L)
            && (pdx * pdx + pdy * pdy <= 160L * 160L)) {
         prevUpAt = 0L;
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

 private static void wakeGuest() {
  log("tap watch: double-tap outside FOD -> waking guest");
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
  click("oneos_dt2w");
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

 /** True only when a panel backlight node exists and explicitly reads 0 (dark / PROXIMITY_SCREEN_OFF). */
 private static boolean panelDark() {
  byte[] buf = new byte[16];
  for (int i = 0; i < BL_NODES.length; i++) {
   File f = new File(BL_NODES[i]);
   if (!f.isFile()) continue;
   try (FileInputStream in = new FileInputStream(f)) {
    int n = in.read(buf);
    if (n <= 0) continue;
    int val = 0;
    boolean any = false;
    for (int j = 0; j < n; j++) {
     byte c = buf[j];
     if (c >= '0' && c <= '9') { val = val * 10 + (c - '0'); any = true; }
     else if (any) break;
    }
    if (any) return val == 0;
   } catch (Throwable t) { }
  }
  return false;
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
