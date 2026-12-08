import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.Face;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Collections;

/**
 * Stands in for Xiaomi's always-on camera sensing service (AON) while a HyperOS guest runs, so that
 * HyperOS's gaze alert ("someone else is looking at your screen", Security app, Privacy Display) works on a
 * Galaxy.
 *
 * The chain in HyperOS (read from MIUISecurityCenterGlobal and MiAONServiceX, OS4.0.5.0):
 *
 *   SurfaceFlinger reports a privacy layer on screen (SurfaceControlPrivacyShieldInfoListener)
 *     -> Security app, ANTI.V2LayerCallback.onLayerAppeared: master switch on, not whole-screen mode, a face
 *        enrolled (MiuiFaceManager.hasEnrolledTemplates; patches/hyperos_face_enrolled.py)
 *     -> MiAONManager binds com.xiaomi.aon/.AONService, IMiAON.registerListener(7, 11.0 fps, 600000 ms, cb)
 *     -> AONAdapter picks its backend from ro.miui.support.aon.{facev2,faceaoc,facemtkv3,facecpu}. Only
 *        AONEnpu (facev2=1, guest_props.sh) and AONAoc pass type 7 on (AONCpu drops it). AONEnpu does
 *        ServiceManager.getService("vendor.xiaomi.hardware.aon.IAlwaysOn/miaonservicehal") and
 *        registerListener(6, 11.0, 600000, l): 6 is AONEnpu's HAL type for the app-side type 7
 *     -> the service calls l.onCallbackListener(type, int[13 or more]); for type 7 AONEnpu reads [13] as the
 *        number of faces and [14] as "looking": more than one face and [14] > 0 -> AONBase.StartAuthenticateV2
 *     -> ServiceManager.getService("vendor.xiaomi.hardware.aon.auth.IAONAuth/default").authenticateV2(700, cb)
 *        (who of them is the owner); the answer is cb.onAuthenticationResult(AonAuthResult{gazerCount,
 *        hasOwnerAmongGazers, hasNonOwnerAmongGazers, hasOwnerAmongNonGazers})
 *     -> "a non-owner looks and the owner is there" goes to the Security app as data[6] = 1, which shows its
 *        alert ("array longer than 6 and [6] > 0").
 *
 * On a Xiaomi phone that service is a vendor HAL on a low-power camera with the owner's face templates. A
 * Galaxy has none, so this registers binders under both names (plain system binders: servicemanager asks
 * for a VINTF declaration only of binders marked VINTF) and answers with the front camera's own face detection
 * (CaptureResult.STATISTICS_FACES): one face is taken to be the owner, every further face a non-owner looking. The camera is open only between registerListener and unregisterListener, that is while HyperOS shows
 * a privacy layer with gaze alert on; another camera client (the camera app) evicts it, and it tries again
 * every few seconds while still registered.
 *
 * IAlwaysOn (MiAONServiceX, vendor.xiaomi.hardware.aon.IAlwaysOn$Stub): 1 getCapability() -> int,
 * 2 registerListener(int type, float fps, int timeout, IAlwaysOnListener) -> int,
 * 3 unregisterListener(int type, IAlwaysOnListener) -> int, 4 aon_update_parameter(int, float, int, long),
 * 0xffffff getInterfaceVersion -> 1, 0xfffffe getInterfaceHash -> "notfrozen".
 * IAlwaysOnListener: 1 onCallbackListener(int type, int[] data).
 * IAONAuth (vendor.xiaomi.hardware.aon.auth, version 2): 1 prepareAuth(), 2 authenticate(int, cb) ->
 * ICancellationSignal, 3 authenticateV2(int, IAuthenticationCallbackV2) -> ICancellationSignal.
 * IAuthenticationCallbackV2: 1 onAuthenticationResult(AonAuthResult), 2 onError(int). AonAuthResult on the
 * wire: its size in bytes (20), gazerCount, then the three booleans as ints.
 *
 * Runs inside the guest as uid system through app_process, like OneOSEdmStub, and exits with the guest's
 * system_server (args[0]).
 */
public final class OneOSAon {
 private static final String NAME = "vendor.xiaomi.hardware.aon.IAlwaysOn/miaonservicehal";
 private static final String AUTH_NAME = "vendor.xiaomi.hardware.aon.auth.IAONAuth/default";
 private static final String AUTH = "vendor.xiaomi.hardware.aon.auth.IAONAuth";
 private static final String AUTH_CALLBACK = "vendor.xiaomi.hardware.aon.auth.IAuthenticationCallbackV2";
 private static final String AUTH_CANCEL = "vendor.xiaomi.hardware.aon.auth.ICancellationSignal";
 private static final String AUTH_HASH = "a03baa0b0cb7b4b1fe902724e21f155664d6acd7";
 private static final String DESCRIPTOR = "vendor.xiaomi.hardware.aon.IAlwaysOn";
 private static final String LISTENER = "vendor.xiaomi.hardware.aon.IAlwaysOnListener";
 private static final int GAZE = 6; // AONEnpu's HAL type for the app-side type 7 (it has 3 for its other one)
 private static final int DATA_LEN = 15;
 private static final int FACES = 13;
 private static final int LOOKING = 14;
 private static final long RETRY_MS = 4000;
 private static final long REPORT_MS = 1000;

 private static Handler sHandler;
 private static Context sContext;
 private static IBinder sListener;
 private static int sType;
 private static CameraDevice sCamera;
 private static CameraCaptureSession sSession;
 private static ImageReader sReader;
 private static boolean sOpening;
 private static int sLastPeepers = -1;
 private static volatile int sFaces;
 private static long sLastReport;

 // The owner's face, matched by the phone's face HAL (startMatch).
 private static final int OWNER_UNKNOWN = -1;
 private static final int OWNER_NO = 0;
 private static final int OWNER_YES = 1;
 private static final long OWNER_FRESH_MS = 60000;
 private static final long MATCH_CAMERA_MS = 300; // between closing the sensing camera and the HAL's use of it
 private static final long MATCH_TIMEOUT_MS = 4000;
 private static final long MATCH_BACKOFF_MS = 10000;
 private static final long MATCH_LONG_BACKOFF_MS = 120000;
 private static final int MATCH_MISSES = 3;
 private static int sOwner = OWNER_UNKNOWN;
 private static long sOwnerAt;
 private static long sNextMatch;
 private static int sMisses;
 private static int sMatchSeq;
 private static boolean sMatching;
 private static IBinder sPendingCb;
 private static CancellationSignal sMatchCancel;

 private static void log(String s) {
  System.out.println(android.os.SystemClock.elapsedRealtime() / 1000 + " " + s);
  System.out.flush();
 }

 public static void main(String[] args) throws Exception {
  final int guest = Integer.parseInt(args[0]);
  final String name = args.length > 1 ? args[1] : NAME;
  Looper.prepareMainLooper();
  sHandler = new Handler(Looper.myLooper());
  Class<?> at = Class.forName("android.app.ActivityThread");
  Object thread = at.getMethod("systemMain").invoke(null);
  sContext = (Context) at.getMethod("getSystemContext").invoke(thread);

  final Binder b = new Binder() {
   @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
    switch (code) {
     case INTERFACE_TRANSACTION:
      if (reply != null) reply.writeString(DESCRIPTOR);
      return true;
     case 1: // getCapability
      data.enforceInterface(DESCRIPTOR);
      reply.writeNoException();
      reply.writeInt(0x7fffffff);
      return true;
     case 2: { // registerListener
      data.enforceInterface(DESCRIPTOR);
      final int type = data.readInt();
      final float fps = data.readFloat();
      final int timeout = data.readInt();
      final IBinder l = data.readStrongBinder();
      log("registerListener type " + type + " fps " + fps + " timeout " + timeout + " listener " + l
        + (type == GAZE ? "" : " (not offered: no camera for it)"));
      // Only the gaze alert's type: the front camera must not run for anything else.
      if (type == GAZE) sHandler.post(new Runnable() { public void run() { register(type, l); } });
      reply.writeNoException();
      reply.writeInt(0);
      return true;
     }
     case 3: { // unregisterListener
      data.enforceInterface(DESCRIPTOR);
      final int type = data.readInt();
      data.readStrongBinder();
      log("unregisterListener type " + type);
      if (type == GAZE) sHandler.post(new Runnable() { public void run() { unregister("unregisterListener"); } });
      reply.writeNoException();
      reply.writeInt(0);
      return true;
     }
     case 4: // aon_update_parameter
      data.enforceInterface(DESCRIPTOR);
      reply.writeNoException();
      return true;
     case 0xffffff: // getInterfaceVersion
      data.enforceInterface(DESCRIPTOR);
      reply.writeNoException();
      reply.writeInt(1);
      return true;
     case 0xfffffe: // getInterfaceHash
      data.enforceInterface(DESCRIPTOR);
      reply.writeNoException();
      reply.writeString("notfrozen");
      return true;
     default:
      return super.onTransact(code, data, reply, flags);
    }
   }
  };
  final Binder cancel = new Binder() {
   @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
    if (code == INTERFACE_TRANSACTION) {
     if (reply != null) reply.writeString(AUTH_CANCEL);
     return true;
    }
    if (code == 0xffffff || code == 0xfffffe) return auth(code, data, reply, AUTH_CANCEL);
    if (code == 1) { // cancel
     data.enforceInterface(AUTH_CANCEL);
     if (reply != null) reply.writeNoException();
     return true;
    }
    return super.onTransact(code, data, reply, flags);
   }
  };
  final Binder auth = new Binder() {
   @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
    switch (code) {
     case INTERFACE_TRANSACTION:
      if (reply != null) reply.writeString(AUTH);
      return true;
     case 1: // prepareAuth
      data.enforceInterface(AUTH);
      if (reply != null) reply.writeNoException();
      return true;
     case 3: { // authenticateV2
      data.enforceInterface(AUTH);
      data.readInt();
      final IBinder cb = data.readStrongBinder();
      sHandler.post(new Runnable() { public void run() { authResult(cb); } });
      reply.writeNoException();
      reply.writeStrongBinder(cancel);
      return true;
     }
     case 0xffffff:
     case 0xfffffe:
      return auth(code, data, reply, AUTH);
     default: // 2 authenticate (the unlock path, type 3): not offered
      return super.onTransact(code, data, reply, flags);
    }
   }
  };
  final Class<?> sm = Class.forName("android.os.ServiceManager");
  final Method add = sm.getMethod("addService", String.class, IBinder.class, boolean.class, int.class);
  final Method check = sm.getMethod("checkService", String.class);
  add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
  if (check.invoke(null, name) == null) throw new IllegalStateException("addService " + name + " did not take");
  add.invoke(null, AUTH_NAME, auth, Boolean.FALSE, Integer.valueOf(1));
  if (check.invoke(null, AUTH_NAME) == null) throw new IllegalStateException("addService " + AUTH_NAME + " did not take");
  log("READY " + name + " uid=" + android.os.Process.myUid() + " guest=" + guest);
  sHandler.postDelayed(new Runnable() { public void run() {
   if (!new File("/proc/" + guest).exists()) {
    log("guest " + guest + " gone, exit");
    unregister("exit");
    System.exit(0);
   }
   try {
    if (check.invoke(null, name) == null) {
     add.invoke(null, name, b, Boolean.FALSE, Integer.valueOf(1));
     log("registered again");
    }
    if (check.invoke(null, AUTH_NAME) == null) add.invoke(null, AUTH_NAME, auth, Boolean.FALSE, Integer.valueOf(1));
   } catch (Throwable t) {
    log("check: " + t);
   }
   sHandler.postDelayed(this, 5000);
  } }, 5000);
  Looper.loop();
 }

 /** getInterfaceVersion and getInterfaceHash of the auth interfaces. */
 private static boolean auth(int code, Parcel data, Parcel reply, String descriptor) {
  data.enforceInterface(descriptor);
  reply.writeNoException();
  if (code == 0xffffff) reply.writeInt(2); else reply.writeString(AUTH_HASH);
  return true;
 }

 /**
  * authenticateV2's answer. Without the guest's own faces (no ro.oneos.guest.face_own): the first face is the
  * owner, every further face a non-owner looking. With them (patches/hyperos_face_own.py: the guest enrols its
  * faces in the phone's face HAL), "the owner is there" is a match of the enrolled face, as on a Xiaomi phone:
  * see {@link #startMatch}. Runs on sHandler, like everything below.
  */
 private static void authResult(IBinder cb) {
  if (cb == null) return;
  int faces = sFaces;
  if (!faceOwn()) {
   log("authenticateV2: faces " + faces);
   answer(cb, faces, faces > 0);
   return;
  }
  long now = SystemClock.elapsedRealtime();
  if (sMatching) {
   sPendingCb = cb; // answered when the match ends
  } else if (sOwner == OWNER_YES && now - sOwnerAt < OWNER_FRESH_MS) {
   answer(cb, faces, true);
  } else if (now < sNextMatch) {
   // A match that just said no stands until the next one is due; one that could not tell (an error, a
   // lockout, the HAL busy) leaves the first face as the owner, as without the guest's own faces.
   answer(cb, faces, sOwner == OWNER_NO ? false : faces > 0);
  } else {
   startMatch(cb);
  }
 }

 private static void answer(IBinder cb, int faces, boolean owner) {
  Parcel d = Parcel.obtain();
  Parcel r = Parcel.obtain();
  try {
   d.writeInterfaceToken(AUTH_CALLBACK);
   d.writeInt(1); // a non-null AonAuthResult
   d.writeInt(20); // its size, this int included
   d.writeInt(faces); // gazerCount
   d.writeInt(owner ? 1 : 0); // hasOwnerAmongGazers
   d.writeInt((owner ? faces > 1 : faces > 0) ? 1 : 0); // hasNonOwnerAmongGazers
   d.writeInt(0); // hasOwnerAmongNonGazers
   cb.transact(1, d, r, 0);
   r.readException();
  } catch (Throwable t) {
   log("auth callback: " + t);
  } finally {
   d.recycle();
   r.recycle();
  }
 }

 private static boolean faceOwn() {
  try {
   Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class)
     .invoke(null, "ro.oneos.guest.face_own", "0");
   return "1".equals(v);
  } catch (Throwable t) {
   return false;
  }
 }

 /**
  * Is the enrolled face among the faces in front of the phone? The phone's face HAL has the templates and
  * needs the front camera for itself, so the sensing camera is closed, the guest's face service is asked for
  * one authentication (user 0 of the guest: the HAL session's throwaway user, patches/hyperos_face_own.py), and
  * the camera is opened again. The HAL matches one face per attempt and does not say which one it took.
  *
  * A match holds for OWNER_FRESH_MS while a face stays in front of the camera (report() drops it when none
  * is left). A "no match" counts towards the HAL's lockout like a failed unlock, so the next attempt waits
  * MATCH_BACKOFF_MS, and MATCH_LONG_BACKOFF_MS after MATCH_MISSES in a row.
  */
 private static void startMatch(IBinder cb) {
  sMatching = true;
  sPendingCb = cb;
  final int seq = ++sMatchSeq;
  log("authenticateV2: faces " + sFaces + ", matching the enrolled face");
  closeCamera();
  sHandler.postDelayed(new Runnable() { public void run() { beginMatch(seq); } }, MATCH_CAMERA_MS);
 }

 private static void beginMatch(final int seq) {
  if (!sMatching || seq != sMatchSeq) return;
  try {
   android.hardware.face.FaceManager fm = (android.hardware.face.FaceManager) sContext.getSystemService("face");
   if (fm == null || !fm.hasEnrolledTemplates(0)) {
    endMatch(seq, OWNER_UNKNOWN, fm == null ? "no face service" : "no face enrolled");
    return;
   }
   sMatchCancel = new CancellationSignal();
   fm.authenticate(null, sMatchCancel, new android.hardware.face.FaceManager.AuthenticationCallback() {
    @Override public void onAuthenticationSucceeded(android.hardware.face.FaceManager.AuthenticationResult result) {
     endMatch(seq, OWNER_YES, "match");
    }
    @Override public void onAuthenticationFailed() {
     endMatch(seq, OWNER_NO, "no match");
    }
    @Override public void onAuthenticationError(int code, CharSequence text) {
     endMatch(seq, OWNER_UNKNOWN, "error " + code + " " + text);
    }
   }, sHandler, 0);
   sHandler.postDelayed(new Runnable() { public void run() { endMatch(seq, OWNER_UNKNOWN, "no answer"); } }, MATCH_TIMEOUT_MS);
  } catch (Throwable t) {
   endMatch(seq, OWNER_UNKNOWN, String.valueOf(t));
  }
 }

 private static void endMatch(int seq, int owner, String why) {
  if (!sMatching || seq != sMatchSeq) return;
  sMatching = false;
  if (owner != OWNER_YES) {
   try { if (sMatchCancel != null) sMatchCancel.cancel(); } catch (Throwable ignored) { }
  }
  sMatchCancel = null;
  long now = SystemClock.elapsedRealtime();
  sOwner = owner;
  sOwnerAt = now;
  if (owner == OWNER_YES) {
   sMisses = 0;
   sNextMatch = 0;
  } else if (owner == OWNER_NO) {
   sMisses++;
   sNextMatch = now + (sMisses >= MATCH_MISSES ? MATCH_LONG_BACKOFF_MS : MATCH_BACKOFF_MS);
  } else {
   sNextMatch = now + MATCH_BACKOFF_MS;
  }
  int faces = sFaces;
  log("enrolled face: " + why + " (faces " + faces + ", misses " + sMisses + ")");
  IBinder cb = sPendingCb;
  sPendingCb = null;
  if (cb != null) answer(cb, faces, owner == OWNER_YES || (owner == OWNER_UNKNOWN && faces > 0));
  sHandler.postDelayed(new Runnable() { public void run() {
   if (sListener != null && sCamera == null && !sOpening) openCamera();
  } }, MATCH_CAMERA_MS);
 }

 private static void register(int type, IBinder l) {
  if (l == null) return;
  sType = type;
  sListener = l;
  sLastPeepers = -1;
  try {
   l.linkToDeath(new IBinder.DeathRecipient() { public void binderDied() {
    sHandler.post(new Runnable() { public void run() { unregister("listener died"); } });
   } }, 0);
  } catch (RemoteException e) {
   unregister("listener already dead");
   return;
  }
  openCamera();
 }

 private static void unregister(String why) {
  if (sListener != null) log("stop: " + why);
  sListener = null;
  if (sMatching) {
   sMatching = false;
   sPendingCb = null;
   try { if (sMatchCancel != null) sMatchCancel.cancel(); } catch (Throwable ignored) { }
   sMatchCancel = null;
  }
  sOwner = OWNER_UNKNOWN;
  closeCamera();
 }

 private static void closeCamera() {
  try { if (sSession != null) sSession.close(); } catch (Throwable ignored) { }
  try { if (sCamera != null) sCamera.close(); } catch (Throwable ignored) { }
  try { if (sReader != null) sReader.close(); } catch (Throwable ignored) { }
  sSession = null;
  sCamera = null;
  sReader = null;
  sOpening = false;
 }

 private static void retryLater(String why) {
  log("camera: " + why + "; again in " + RETRY_MS + " ms");
  closeCamera();
  sHandler.postDelayed(new Runnable() { public void run() {
   if (sListener != null && sCamera == null && !sOpening) openCamera();
  } }, RETRY_MS);
 }

 private static void openCamera() {
  if (sListener == null || sCamera != null || sOpening || sMatching) return; // a match has the camera
  try {
   final CameraManager cm = (CameraManager) sContext.getSystemService(Context.CAMERA_SERVICE);
   String front = null;
   CameraCharacteristics chars = null;
   for (String id : cm.getCameraIdList()) {
    CameraCharacteristics c = cm.getCameraCharacteristics(id);
    Integer facing = c.get(CameraCharacteristics.LENS_FACING);
    if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
     front = id;
     chars = c;
     break;
    }
   }
   if (front == null) {
    log("no front camera: gaze alert cannot sense");
    return;
   }
   int mode = 0;
   int[] modes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
   if (modes != null) for (int m : modes) if (m > 0 && (mode == 0 || m < mode)) mode = m;
   if (mode == 0) {
    log("front camera " + front + " has no face detection: gaze alert cannot sense");
    return;
   }
   Range<Integer> fps = null;
   Range<Integer>[] ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
   if (ranges != null) for (Range<Integer> r : ranges) if (fps == null || r.getUpper() < fps.getUpper()) fps = r;
   Size size = new Size(640, 480);
   android.hardware.camera2.params.StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
   if (map != null) {
    Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
    if (sizes != null && sizes.length > 0) {
     Size best = null;
     for (Size s : sizes) {
      long a = (long) s.getWidth() * s.getHeight();
      if (a >= 320L * 240 && (best == null || a < (long) best.getWidth() * best.getHeight())) best = s;
     }
     if (best != null) size = best;
    }
   }
   final int faceMode = mode;
   final Range<Integer> fpsRange = fps;
   final Size sz = size;
   sOpening = true;
   log("opening front camera " + front + " " + sz + " face mode " + faceMode + " fps " + fpsRange);
   cm.openCamera(front, new CameraDevice.StateCallback() {
    @Override public void onOpened(CameraDevice camera) {
     sOpening = false;
     if (sListener == null) { camera.close(); return; }
     sCamera = camera;
     startSession(camera, sz, faceMode, fpsRange);
    }
    @Override public void onDisconnected(CameraDevice camera) {
     try { camera.close(); } catch (Throwable ignored) { }
     sCamera = null;
     retryLater("disconnected (another camera client)");
    }
    @Override public void onError(CameraDevice camera, int error) {
     try { camera.close(); } catch (Throwable ignored) { }
     sCamera = null;
     retryLater("error " + error);
    }
   }, sHandler);
  } catch (CameraAccessException e) {
   retryLater("open: " + e);
  } catch (Throwable t) {
   sOpening = false;
   log("camera: " + t);
  }
 }

 private static void startSession(final CameraDevice camera, Size size, final int faceMode, final Range<Integer> fps) {
  try {
   sReader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
   sReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
    @Override public void onImageAvailable(ImageReader reader) {
     try {
      Image i = reader.acquireLatestImage();
      if (i != null) i.close();
     } catch (Throwable ignored) { }
    }
   }, sHandler);
   final Surface surface = sReader.getSurface();
   camera.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
    @Override public void onConfigured(CameraCaptureSession session) {
     if (sCamera != camera || sListener == null) return;
     sSession = session;
     try {
      CaptureRequest.Builder rb = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
      rb.addTarget(surface);
      rb.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode);
      if (fps != null) rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps);
      session.setRepeatingRequest(rb.build(), new CameraCaptureSession.CaptureCallback() {
       @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request, TotalCaptureResult result) {
        Face[] faces = result.get(CaptureResult.STATISTICS_FACES);
        report(faces == null ? 0 : faces.length);
       }
      }, sHandler);
      log("sensing");
     } catch (Throwable t) {
      retryLater("request: " + t);
     }
    }
    @Override public void onConfigureFailed(CameraCaptureSession session) {
     retryLater("session not configured");
    }
   }, sHandler);
  } catch (Throwable t) {
   retryLater("session: " + t);
  }
 }

 /** The number of faces to com.xiaomi.aon; one face is the owner, any further face is someone else looking. */
 private static void report(int faces) {
  final IBinder l = sListener;
  if (l == null) return;
  // Test knob: "setprop debug.oneos.aon.faces 2" reports that many faces whatever the camera sees
  // (the alert without a second person); unset or negative: the camera's count.
  try {
   Object v = Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class)
     .invoke(null, "debug.oneos.aon.faces", -1);
   if ((Integer) v >= 0) faces = (Integer) v;
  } catch (Throwable ignored) {
   // the camera's count
  }
  int peepers = faces > 1 ? faces - 1 : 0;
  long now = SystemClock.elapsedRealtime();
  sFaces = faces;
  if (faces == 0) sOwner = OWNER_UNKNOWN; // whoever comes next is matched again
  // On a change, and once a second while someone else looks (each one makes com.xiaomi.aon ask who it is).
  if (peepers == sLastPeepers && (peepers == 0 || now - sLastReport < REPORT_MS)) return;
  if (peepers != sLastPeepers) log("faces " + faces + " -> others looking " + peepers);
  sLastPeepers = peepers;
  sLastReport = now;
  int[] data = new int[DATA_LEN];
  data[FACES] = faces;
  data[LOOKING] = peepers > 0 ? 1 : 0;
  Parcel d = Parcel.obtain();
  Parcel r = Parcel.obtain();
  try {
   d.writeInterfaceToken(LISTENER);
   d.writeInt(sType);
   d.writeIntArray(data);
   l.transact(1, d, r, 0);
   r.readException();
  } catch (Throwable t) {
   log("callback: " + t);
  } finally {
   d.recycle();
   r.recycle();
  }
 }
}
