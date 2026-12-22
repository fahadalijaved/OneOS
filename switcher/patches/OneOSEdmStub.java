import android.os.*;
import java.io.*;
import java.lang.reflect.Method;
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
  h.postDelayed(new Runnable() { public void run() {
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
   h.postDelayed(this, 2000);
  } }, 2000);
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
   addMultiService(watched, add, check, guest, OneOSCfmsStub.NAME_CODECSOL,
     OneOSCfmsStub.createBinder(OneOSCfmsStub.DESC_CODECSOL), true);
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
   @Override public void run() {
    if (!new File("/proc/" + guest).exists()) {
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
    h.postDelayed(this, 2000);
   }
  }, 2000);
  Looper.loop();
 }
}
