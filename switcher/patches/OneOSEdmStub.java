import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.*;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Stands in for One UI's "edmnativehelper" while the guest runs.
 *
 * One UI's cameraserver is shared with the guest (oneos_switch.sh leaves it
 * running) and asks Knox on every camera open:
 * EDMNativeHelper::isCameraEnabled() does getService("edmnativehelper").
 * That name is registered only by One UI's system_server, which the switch
 * stops, so the lookup blocks for libbinder's full 5 s ("Waiting for service
 * 'edmnativehelper'" then "didn't start") while CameraX gives up at 3 s: the
 * first camera open fails (Z Flip5 and S25 reports, both images; the HAL does
 * open afterwards, which is why a retry sometimes works).
 *
 * One UI's own wrapper returns "allowed" when the service is absent, so this is
 * latency, not policy. Registering any binder under the name makes the lookup
 * immediate. The wrapper uses the reply directly, though, so a wrong answer
 * would DISABLE the camera: One UI's onTransact writes a single plain int32 and
 * no exception header, so every code is answered with int32 1 ("enabled",
 * "allowed"). No transaction numbers are needed or assumed.
 *
 * Runs as uid system through app_process, like OneOSAngleRelay, and exits with
 * the guest. Off unless ONEOS_GUEST_EDM_STUB=1.
 */
public final class OneOSEdmStub {
 private static final String NAME = "edmnativehelper";
 private static final String DESCRIPTOR = "mdm.edmnativehelperservice";
 static final String CHARGE_EVENTS_FIFO = "/data/oneos_charge_events.fifo";
 static final String CHARGE_WATCH_READY = "/data/oneos_charge_watch.ready";
 static final String POWER_SAVE_FLAG = "/data/oneos_power_save";
 private static final Object POWER_SAVE_LOCK = new Object();
 private static int sLastPowerSaveFlag = -1;
 private static volatile OneOSTspOpt sTspOpt;
 private static IBinder sPowerBinder;
 private static Object sPowerMgr;
 private static Method sIsPowerSaveMode;

 static long computeRecheckDelayMs(int ticks, boolean screenAwake) {
  if (ticks < 45) return 2000L;
  return screenAwake ? 15000L : 60000L;
 }

 static boolean isWatchedChargingKey(String key) {
  if (key == null) return false;
  return key.startsWith("wireless_reverse_")
    || key.startsWith("bypass_charge_")
    || key.startsWith("Setting_SetTime")
    || "low_power_charging_state".equals(key)
    || "slient_mode_type_state".equals(key);
 }

 public static void main(String[] args) throws Exception {
  if (args.length >= 2 && "--set-process-limit".equals(args[0])) {
   int limit = Integer.parseInt(args[1]);
   IBinder am = (IBinder) Class.forName("android.os.ServiceManager")
     .getMethod("getService", String.class).invoke(null, "activity");
   if (am == null) throw new IllegalStateException("activity service unavailable");
   Object iam = Class.forName("android.app.IActivityManager$Stub")
     .getMethod("asInterface", IBinder.class).invoke(null, am);
   iam.getClass().getMethod("setProcessLimit", int.class).invoke(iam, Integer.valueOf(limit));
   System.out.println("SET_PROCESS_LIMIT " + limit);
   return;
  }
  if (args.length >= 2 && "--multi".equals(args[0])) {
   runMulti(args);
   return;
  }
  final int guest = Integer.parseInt(args[0]);
  // args[1] overrides the name, so the mechanism can be proved under a harmless
  // one instead of registering over One UI's live Knox service.
  final String name = args.length > 1 ? args[1] : NAME;
  Looper.prepareMainLooper();
  final Binder b = createEdmBinder();
  final Class<?> sm = Class.forName("android.os.ServiceManager");
  final Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
  // allowIsolated=false, dumpPriority NORMAL(1): the same call system_server makes.
  add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
  Object got = sm.getMethod("checkService", String.class).invoke(null, name);
  if (got == null) throw new IllegalStateException("addService " + name + " did not take");
  System.out.println("READY " + name + " uid=" + android.os.Process.myUid() + " guest=" + guest);
  System.out.flush();
  // Run 22: the name was gone 45 s after HOME (service check: not found) and
  // every camera open waited the 5 s again. Registered again whenever it is
  // missing; each event and the exit logged.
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
     if (sm.getMethod("checkService", String.class).invoke(null, name) == null) {
      add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
      System.out.println("REREGISTERED " + name + " at " + android.os.SystemClock.elapsedRealtime());
      System.out.flush();
     }
    } catch (Throwable t) {
     System.out.println("recheck failed: " + t);
     System.out.flush();
    }
    h.postDelayed(this, computeRecheckDelayMs(ticks++, true));
   }
  }, 2000);
  Looper.loop();
 }

 private static Binder createEdmBinder() {
  return new Binder() {
   @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
     throws RemoteException {
    if (code == INTERFACE_TRANSACTION) { if (reply != null) reply.writeString(DESCRIPTOR); return true; }
    // Every Knox query here is a boolean "is this allowed": answer yes, in the
    // shape One UI's own service replies in (one int32, no exception header).
    if (reply != null) reply.writeInt(1);
    return true;
   }
  };
 }

 private static final class ServiceEntry {
  final String name;
  final Binder binder;
  ServiceEntry(String name, Binder binder) {
   this.name = name;
   this.binder = binder;
  }
 }

 private static void addMultiService(
   List<ServiceEntry> entries, Method add, Method check,
   int guest, String name, Binder binder, boolean skipIfPresent) {
  try {
   if (skipIfPresent && check.invoke(null, name) != null) {
    System.out.println(name + " already registered; nothing to do");
    System.out.flush();
    return;
   }
   add.invoke(null, name, binder, Boolean.FALSE, Integer.valueOf(1));
   if (check.invoke(null, name) == null) {
    System.out.println("WARN addService " + name + " did not take");
    System.out.flush();
    return;
   }
   System.out.println("READY " + name + " uid=" + android.os.Process.myUid() + " guest=" + guest);
   System.out.flush();
   entries.add(new ServiceEntry(name, binder));
  } catch (Throwable t) {
   System.out.println("WARN addService " + name + " failed: " + t);
   System.out.flush();
  }
 }

 private static void runMulti(String[] args) throws Exception {
  final int guest = Integer.parseInt(args[1]);
  boolean wantEdm = false;
  boolean wantCfms = false;
  boolean wantPerf = false;
  boolean wantCota = false;
  boolean wantNetd = false;
  boolean wantCamera = false;
  boolean wantSoundFx = false;
  boolean wantScreenWatch = false;
  boolean wantWifiQr = false;
  boolean wantAppData = false;
  boolean wantAppFeatures = false;
  boolean wantTspOpt = false;
  for (int i = 2; i < args.length; i++) {
   String f = args[i];
   if ("--edm".equals(f)) wantEdm = true;
   else if ("--cfms".equals(f)) wantCfms = true;
   else if ("--perf".equals(f)) wantPerf = true;
   else if ("--cota".equals(f)) wantCota = true;
   else if ("--netd".equals(f)) wantNetd = true;
   else if ("--camera".equals(f)) wantCamera = true;
   else if ("--soundfx".equals(f)) wantSoundFx = true;
   else if ("--screenwatch".equals(f)) wantScreenWatch = true;
   else if ("--wifi-qr".equals(f)) wantWifiQr = true;
   else if ("--app-data".equals(f)) wantAppData = true;
   else if ("--app-features".equals(f)) wantAppFeatures = true;
   else if ("--tsp-opt".equals(f)) wantTspOpt = true;
  }
  Looper.prepareMainLooper();
  final Class<?> sm = Class.forName("android.os.ServiceManager");
  final Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
  final Method check = sm.getMethod("checkService", String.class);
  final List<ServiceEntry> watched = new ArrayList<>();
  if (wantEdm) {
   addMultiService(watched, add, check, guest, NAME, createEdmBinder(), false);
  }
  if (wantCfms) {
   addMultiService(watched, add, check, guest, OneOSCfmsStub.NAME_CFMS,
     OneOSCfmsStub.createBinder(OneOSCfmsStub.DESC_CFMS), true);
  }
  if (wantCamera) {
   addMultiService(watched, add, check, guest, "media.camera.worker",
     OneOSCameraWorker.createBinder(), false);
  }
  final Handler h = new Handler(Looper.myLooper());
  if (wantCamera) {
   OneOSCameraWorker.startPostureWatch(h);
  }
  final Thread sfxThread;
  if (wantSoundFx) {
   sfxThread = new Thread(new Runnable() {
    @Override public void run() {
     try {
      OneOSSoundFx.runLoop(guest, null);
     } catch (Throwable t) {
      System.out.println("soundfx thread failed: " + t);
      System.out.flush();
     }
    }
   }, "oneos-soundfx");
   sfxThread.start();
  } else {
   sfxThread = null;
  }
  if (wantScreenWatch) {
   Thread swThread = new Thread(new Runnable() {
    @Override public void run() {
     try {
      OneOSScreenWatch.main(new String[] { String.valueOf(guest) });
     } catch (Throwable t) {
      System.out.println("screenwatch thread failed: " + t);
      System.out.flush();
     }
    }
   }, "oneos-screenwatch");
   swThread.setDaemon(true);
   swThread.start();
  }
  if (wantWifiQr) {
   Thread wifiQrThread = new Thread(new Runnable() {
    @Override public void run() {
     try {
      OneOSWifiQrWatch.runLoop(guest);
     } catch (Throwable t) {
      System.out.println("wifi-qr thread failed: " + t);
      System.out.flush();
     }
    }
   }, "oneos-wifi-qr");
   wifiQrThread.setDaemon(true);
   wifiQrThread.start();
  }
  if (wantAppData) {
   Thread appDataThread = new Thread(new Runnable() {
    @Override public void run() {
     try {
      OneOSAppDataWatch.runLoop(guest);
     } catch (Throwable t) {
      System.out.println("app-data thread failed: " + t);
      System.out.flush();
     }
    }
   }, "oneos-appdata");
   appDataThread.setDaemon(true);
   appDataThread.start();
  }
  if (wantAppFeatures) {
   Thread appFeaturesThread = new Thread(new Runnable() {
    @Override public void run() {
     try {
      OneOSAppFeatureSeed.runWatch(guest);
     } catch (Throwable t) {
      System.out.println("app-features thread failed: " + t);
      System.out.flush();
     }
    }
   }, "oneos-appfeatures");
   appFeaturesThread.setDaemon(true);
   appFeaturesThread.start();
  }
  final boolean watchCharging = wantAppFeatures || new File("/data/oneos_charging_bridge.sh").isFile();
  final boolean enableTspOpt = wantTspOpt;
  Thread settingsWatchThread = new Thread(new Runnable() {
   @Override public void run() {
    startGuestSettingsWatch(guest, watchCharging, enableTspOpt);
   }
  }, "oneos-chargewatch");
  settingsWatchThread.setDaemon(true);
  settingsWatchThread.start();
  if (wantPerf) {
   addMultiService(watched, add, check, guest, OneOSCfmsStub.NAME_PERF,
     OneOSCfmsStub.createBinder(OneOSCfmsStub.DESC_PERF), true);
  }
  if (wantCota) {
   addMultiService(watched, add, check, guest, OneOSCfmsStub.NAME_COTA,
     OneOSCfmsStub.createBinder(OneOSCfmsStub.DESC_COTA), true);
  }
  if (wantNetd) {
   addMultiService(watched, add, check, guest, OneOSCfmsStub.NAME_OPLUSNETD,
     OneOSCfmsStub.createBinder(OneOSCfmsStub.DESC_OPLUSNETD), true);
  }
  h.postDelayed(new Runnable() {
   int ticks = 0;
   @Override public void run() {
    if (!new File("/proc/" + guest).exists()) {
     OneOSTspOpt tsp = sTspOpt;
     sTspOpt = null;
     if (tsp != null) {
      tsp.stop();
     }
     new File(OneOSTspOpt.DESIRED_FILE).delete();
     new File(OneOSTspOpt.HOST_STATE_FILE).delete();
     new File(CHARGE_WATCH_READY).delete();
     new File(POWER_SAVE_FLAG).delete();
     System.out.println("EXIT guest " + guest + " gone");
     System.out.flush();
     if (sfxThread != null) {
      try { sfxThread.join(500L); } catch (InterruptedException ignored) {}
     }
     System.exit(0);
    }
    for (int i = 0; i < watched.size(); i++) {
     ServiceEntry e = watched.get(i);
     try {
      if (check.invoke(null, e.name) == null) {
       add.invoke(null, e.name, e.binder, Boolean.FALSE, Integer.valueOf(1));
       System.out.println("REREGISTERED " + e.name + " at " + android.os.SystemClock.elapsedRealtime());
       System.out.flush();
      }
     } catch (Throwable t) {
      System.out.println("recheck " + e.name + " failed: " + t);
      System.out.flush();
     }
    }
    h.postDelayed(this, computeRecheckDelayMs(ticks++, OneOSScreenWatch.isScreenAwake()));
   }
  }, 2000);
  Looper.loop();
 }

 private static void writeChargingReadyFile() {
  File tmp = new File(CHARGE_WATCH_READY + ".tmp");
  File dst = new File(CHARGE_WATCH_READY);
  try (FileOutputStream fos = new FileOutputStream(tmp)) {
   fos.write((android.os.Process.myPid() + "\n").getBytes(StandardCharsets.UTF_8));
   fos.flush();
  } catch (Throwable t) {
   tmp.delete();
   return;
  }
  if (!tmp.renameTo(dst)) {
   tmp.delete();
  }
 }

 private static void emitChargingEventKey(String key) {
  FileDescriptor fd = null;
  try {
   StructStat st = Os.lstat(CHARGE_EVENTS_FIFO);
   if (!OsConstants.S_ISFIFO(st.st_mode)) {
    return;
   }
   fd = Os.open(CHARGE_EVENTS_FIFO, OsConstants.O_WRONLY | OsConstants.O_NONBLOCK, 0);
   byte[] data = (key + "\n").getBytes(StandardCharsets.UTF_8);
   int off = 0;
   while (off < data.length) {
    int n = Os.write(fd, data, off, data.length - off);
    if (n <= 0) break;
    off += n;
   }
  } catch (Throwable ignored) {
  } finally {
   if (fd != null) {
    try { Os.close(fd); } catch (Throwable ignored) {}
   }
  }
 }

 static boolean writePowerSaveFlagTo(File dst, boolean on) {
  File tmp = new File(dst.getPath() + ".tmp");
  try (FileOutputStream fos = new FileOutputStream(tmp)) {
   fos.write((on ? "1\n" : "0\n").getBytes(StandardCharsets.UTF_8));
   fos.flush();
  } catch (Throwable t) {
   tmp.delete();
   return false;
  }
  if (!tmp.renameTo(dst)) {
   tmp.delete();
   return false;
  }
  return true;
 }

 private static Boolean queryGuestPowerSaveMode() {
  try {
   IBinder b = sPowerBinder;
   Object pm = sPowerMgr;
   Method m = sIsPowerSaveMode;
   if (b == null || !b.isBinderAlive() || pm == null || m == null) {
    Class<?> sm = Class.forName("android.os.ServiceManager");
    b = (IBinder) sm.getMethod("checkService", String.class).invoke(null, "power");
    if (b == null || !b.isBinderAlive()) {
     sPowerBinder = null;
     sPowerMgr = null;
     sIsPowerSaveMode = null;
     return null;
    }
    Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
    pm = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
    if (pm == null) {
     sPowerBinder = null;
     sPowerMgr = null;
     sIsPowerSaveMode = null;
     return null;
    }
    m = pm.getClass().getMethod("isPowerSaveMode");
    sPowerBinder = b;
    sPowerMgr = pm;
    sIsPowerSaveMode = m;
   }
   Object r = m.invoke(pm);
   return (r instanceof Boolean) ? (Boolean) r : null;
  } catch (Throwable t) {
   sPowerBinder = null;
   sPowerMgr = null;
   sIsPowerSaveMode = null;
   return null;
  }
 }

 private static void syncGuestPowerSaveFlag() {
  Boolean on = queryGuestPowerSaveMode();
  if (on == null) return;
  int val = on.booleanValue() ? 1 : 0;
  synchronized (POWER_SAVE_LOCK) {
   if (val == sLastPowerSaveFlag) return;
   if (writePowerSaveFlagTo(new File(POWER_SAVE_FLAG), val != 0)) {
    sLastPowerSaveFlag = val;
   }
  }
  OneOSTspOpt tsp = sTspOpt;
  if (tsp != null) {
   tsp.onPowerSaveChanged(val != 0);
  }
 }

 private static Object registerSettingsObserver(Uri uri, boolean notifyDescendants, Object iObs) {
  try {
   Class<?> sm = Class.forName("android.os.ServiceManager");
   IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "content");
   if (b == null) {
    return null;
   }
   Class<?> stub = Class.forName("android.content.IContentService$Stub");
   Object cs = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
   int sdk = Build.VERSION.SDK_INT > 0 ? Build.VERSION.SDK_INT : 36;
   for (Method m : cs.getClass().getMethods()) {
    if (!"registerContentObserver".equals(m.getName())) {
     continue;
    }
    Class<?>[] pt = m.getParameterTypes();
    if (pt.length == 5 && pt[0] == Uri.class && pt[1] == boolean.class) {
     m.invoke(cs, uri, Boolean.valueOf(notifyDescendants), iObs, Integer.valueOf(0), Integer.valueOf(sdk));
     return cs;
    }
   }
   for (Method m : cs.getClass().getMethods()) {
    if (!"registerContentObserver".equals(m.getName())) {
     continue;
    }
    Class<?>[] pt = m.getParameterTypes();
    if (pt.length == 4 && pt[0] == Uri.class && pt[1] == boolean.class) {
     m.invoke(cs, uri, Boolean.valueOf(notifyDescendants), iObs, Integer.valueOf(0));
     return cs;
    }
   }
  } catch (Throwable ignored) {
  }
  return null;
 }

 private static void unregisterSettingsObserver(Object contentService, Object iObs) {
  if (contentService == null || iObs == null) {
   return;
  }
  try {
   for (Method m : contentService.getClass().getMethods()) {
    if ("unregisterContentObserver".equals(m.getName()) && m.getParameterTypes().length == 1) {
     m.invoke(contentService, iObs);
     break;
    }
   }
  } catch (Throwable ignored) {
  }
 }

 private static void startGuestSettingsWatch(
   final int guest, final boolean watchCharging, final boolean wantTspOpt) {
  synchronized (POWER_SAVE_LOCK) {
   sLastPowerSaveFlag = -1;
  }
  File guestProc = new File("/proc/" + guest);
  Object iChargeObs = null;
  Object chargeCs = null;
  Object iPowerObs = null;
  Object powerCs = null;
  OneOSTspOpt tspOpt = null;
  Object iTspObs = null;
  Object[] tspCs = null;
  try {
   Method getObs = ContentObserver.class.getMethod("getContentObserver");
   if (watchCharging) {
    ContentObserver chargeCo = new ContentObserver(null) {
     @Override
     public void onChange(boolean selfChange, Uri uri) {
      String key = uri != null ? uri.getLastPathSegment() : null;
      if (isWatchedChargingKey(key)) {
       emitChargingEventKey(key);
      }
     }
    };
    iChargeObs = getObs.invoke(chargeCo);
   }
   ContentObserver powerCo = new ContentObserver(null) {
    @Override
    public void onChange(boolean selfChange, Uri uri) {
     syncGuestPowerSaveFlag();
    }
   };
   iPowerObs = getObs.invoke(powerCo);
   if (wantTspOpt) {
    OneOSTspOpt candidate = new OneOSTspOpt(guest);
    if (candidate.hasTargets()) {
     tspOpt = candidate;
     sTspOpt = tspOpt;
     tspOpt.start();
     final OneOSTspOpt activeTsp = tspOpt;
     ContentObserver tspCo = new ContentObserver(null) {
      @Override
      public void onChange(boolean selfChange, Uri uri) {
       activeTsp.onSettingChanged(uri != null ? uri.getLastPathSegment() : null);
      }
     };
     iTspObs = getObs.invoke(tspCo);
     tspCs = new Object[OneOSTspOpt.WATCHED_URIS.length];
    } else {
     System.out.println("OneOSTspOpt: no writable sec/tsp nodes; inactive");
     System.out.flush();
    }
   }
   Uri sysUri = Uri.parse("content://settings/system");
   Uri lowPowerUri = Uri.parse("content://settings/global/low_power");
   for (int attempt = 0; attempt < 15 && guestProc.exists(); attempt++) {
    boolean needMore = false;
    if (watchCharging && chargeCs == null) {
     chargeCs = registerSettingsObserver(sysUri, true, iChargeObs);
     if (chargeCs == null) needMore = true;
    }
    if (powerCs == null) {
     powerCs = registerSettingsObserver(lowPowerUri, false, iPowerObs);
     if (powerCs == null) needMore = true;
    }
    if (tspCs != null && iTspObs != null) {
     for (int i = 0; i < tspCs.length; i++) {
      if (tspCs[i] == null) {
       tspCs[i] = registerSettingsObserver(OneOSTspOpt.WATCHED_URIS[i], false, iTspObs);
       if (tspCs[i] == null) needMore = true;
      }
     }
    }
    if (!needMore) break;
    Thread.sleep(1000L);
   }
   if (watchCharging) {
    if (chargeCs != null) {
     writeChargingReadyFile();
     System.out.println("OneOSEdmStub: charging settings ContentObserver active for guest " + guest);
     System.out.flush();
    } else {
     System.out.println("OneOSEdmStub: charging settings ContentObserver unavailable");
     System.out.flush();
    }
   }
   if (powerCs != null) {
    System.out.println("OneOSEdmStub: low_power ContentObserver active for guest " + guest);
    System.out.flush();
   } else {
    System.out.println("OneOSEdmStub: low_power ContentObserver unavailable; polling every 30 s");
    System.out.flush();
   }
   if (tspCs != null) {
    int registered = 0;
    for (Object cs : tspCs) {
     if (cs != null) registered++;
    }
    if (registered > 0) {
     System.out.println("OneOSEdmStub: TSP optimization ContentObservers active for guest "
       + guest + " (" + registered + "/" + tspCs.length + ")");
     System.out.flush();
    }
   }
   syncGuestPowerSaveFlag();
   while (guestProc.exists()) {
    Thread.sleep(30000L);
    syncGuestPowerSaveFlag();
   }
  } catch (Throwable t) {
   System.out.println("OneOSEdmStub: guest settings watcher failed: " + t);
   System.out.flush();
  } finally {
   if (tspOpt != null) {
    sTspOpt = null;
    tspOpt.stop();
   }
   new File(POWER_SAVE_FLAG).delete();
   if (watchCharging) {
    new File(CHARGE_WATCH_READY).delete();
   }
   unregisterSettingsObserver(chargeCs, iChargeObs);
   unregisterSettingsObserver(powerCs, iPowerObs);
   if (tspCs != null && iTspObs != null) {
    for (Object cs : tspCs) {
     unregisterSettingsObserver(cs, iTspObs);
    }
   }
  }
 }
}
