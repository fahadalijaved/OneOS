import android.os.*;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Collections;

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
 public static final String NAME_CODECSOL = "vendor.samsung.frameworks.codecsolution.ISehCodecSolution/default";
 public static final String DESC_CODECSOL = "vendor.samsung.frameworks.codecsolution.ISehCodecSolution";

 private static final int TX_GET_INTERFACE_HASH = Binder.FIRST_CALL_TRANSACTION + 16777213;
 private static final int TX_GET_INTERFACE_VERSION = Binder.FIRST_CALL_TRANSACTION + 16777214;
 private static final int INTERFACE_VERSION = 1;
 private static final String INTERFACE_HASH = "notfrozen";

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
  h.postDelayed(new Runnable() { public void run() {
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
   h.postDelayed(this, 2000);
  } }, 2000);
  Looper.loop();
 }

 private static void markVintfStability(Binder b) {
  try {
   Binder.class.getMethod("markVintfStability").invoke(b);
  } catch (Throwable ignored) {
  }
 }

 public static Binder createBinder(final String descriptor) {
  Binder b = new Binder() {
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
      reply.writeInt(DESC_CODECSOL.equals(descriptor) ? 2 : INTERFACE_VERSION);
     }
     return true;
    }
    if (code == TX_GET_INTERFACE_HASH) {
     if (reply != null) {
      reply.writeNoException();
      reply.writeString(INTERFACE_HASH);
     }
     return true;
    }
    if (DESC_PERF.equals(descriptor)) {
     return handlePerf(code, reply, flags);
    }
    if (DESC_COTA.equals(descriptor)) {
     return handleCota(code, reply);
    }
    if (DESC_OPLUSNETD.equals(descriptor)) {
     return handleOplusNetd(code, reply);
    }
    if (DESC_CODECSOL.equals(descriptor)) {
     if ((flags & IBinder.FLAG_ONEWAY) == 0 && reply != null) {
      reply.writeException(new UnsupportedOperationException());
     }
     return true;
    }
    if (reply != null) {
     reply.writeNoException();
     reply.writeInt(0);
    }
    return true;
   }
  };
  b.attachInterface(null, descriptor);
  if (DESC_CODECSOL.equals(descriptor)) {
   markVintfStability(b);
  }
  return b;
 }

 private static boolean handlePerf(int code, Parcel reply, int flags) {
  if ((flags & IBinder.FLAG_ONEWAY) != 0 || isPerfOneway(code)) {
   return true;
  }
  if (reply == null) {
   return true;
  }
  reply.writeNoException();
  if (code == 94 || code == 95) {
   // ProcMemStatRet: size=12, status=0, stats=null (-1)
   reply.writeInt(1);
   reply.writeInt(12);
   reply.writeInt(0);
   reply.writeInt(-1);
   return true;
  }
  if (code == 100) {
   // OsvelteVersionRet: size=16, status=0, version=0, feature=0
   reply.writeInt(1);
   reply.writeInt(16);
   reply.writeInt(0);
   reply.writeInt(0);
   reply.writeInt(0);
   return true;
  }
  if (isPerfProcReqHal(code)) {
   // ProcReqHal: size=12, proc=null, items=null (-1)
   reply.writeInt(1);
   reply.writeInt(12);
   reply.writeString(null);
   reply.writeInt(-1);
   return true;
  }
  if (code == 24 || code == 26) {
   // getAcmDirFlag / getAcmPkgFlag -> long
   reply.writeLong(0L);
   return true;
  }
  if (isPerfString(code)) {
   reply.writeString("");
   return true;
  }
  reply.writeInt(0);
  return true;
 }

 private static boolean isPerfOneway(int code) {
  switch (code) {
   case 5:
   case 115:
   case 122:
   case 123:
   case 124:
   case 126:
   case 127:
   case 128:
   case 131:
   case 132:
   case 133:
   case 134:
   case 135:
   case 136:
   case 137:
   case 138:
   case 146:
   case 147:
   case 149:
   case 150:
    return true;
   default:
    return false;
  }
 }

 private static boolean isPerfProcReqHal(int code) {
  if (code == 33) return true;
  return code >= 36 && code <= 45;
 }

 private static boolean isPerfString(int code) {
  if (code >= 27 && code <= 32) return true;
  if (code == 34 || code == 35) return true;
  if (code >= 47 && code <= 50) return true;
  if (code == 52) return true;
  if (code >= 55 && code <= 64) return true;
  if (code == 66) return true;
  if (code >= 71 && code <= 93) return true;
  if (code >= 96 && code <= 99) return true;
  if (code >= 101 && code <= 114) return true;
  return code >= 161 && code <= 164;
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
