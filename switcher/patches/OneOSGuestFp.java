package com.android.server.locksettings;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * OneOS: a real, finger-discriminating fingerprint for the guest, kept under a throwaway secure
 * user that One UI never owns (0.5.56, owner: "write fingerprint to oneos guest secure gatekeeper
 * and wipe them if something goes wrong").
 *
 * The guest shares the phone's gatekeeper and fingerprint HAL, and One UI owns user 0. This class
 * enrols a SEPARATE gatekeeper user ({@link #GUEST_UID}) with the guest's own PIN, so the chip mints
 * a genuine HardwareAuthToken the fingerprint HAL accepts, and the guest's templates land in that
 * user's own folder (/data/vendor/biometrics/.../User_90), never One UI's User_0. Validated on the
 * A36 (2026-11-29): gatekeeper enroll+verify of a synthetic uid returns a 69-byte HAT, and
 * clearSecureUserId leaves One UI's user-0 biometric tree byte-for-byte unchanged.
 *
 * Nothing of One UI's user 0 is read or written. {@link #wipe()} clears the throwaway user and its
 * handle; the switcher also wipes it on return to One UI and at the next switch, so a crash leaves
 * at most a stray secure user that the next OneOS run removes.
 *
 * Only the gatekeeper system service is used, through reflection (hidden API): enroll once per guest
 * data, verifyChallenge for each enrolment's challenge, clearSecureUserId to wipe. Every method
 * catches Throwable and never throws: a failure here must not take system_server down, it only means
 * the guest has no fingerprint, as before. Off unless {@link #FLAG} exists (guest_prepare.sh writes
 * it for ONEOS_GUEST_FP_OWN=1).
 */
public final class OneOSGuestFp {
    /** The throwaway gatekeeper user id the guest's fingerprints live under. Not an Android user. */
    public static final int GUEST_UID = 90;
    /** Logcat tag: every step that leaves the guest without its own fingerprint says why (Android 18 preview, 12-05). */
    private static final String TAG = "OneOSGuestFp";
    /** guest_prepare.sh writes this for ONEOS_GUEST_FP_OWN=1; absent -> this class does nothing. */
    static final String FLAG = "oneos_guest_fp_own";
    /** The gatekeeper password handle for GUEST_UID, kept in the guest's data. */
    static final String HANDLE = "oneos_guest_fp_handle";

    /**
     * guest_prepare.sh writes this for ONEOS_GUEST_FACE_OWN=1 in a set whose services.jar carries
     * patches/hyperos_face_own.py: the guest's faces go to the phone's face HAL under GUEST_UID too.
     */
    static final String FACE_FLAG = "oneos_guest_face_own";

    /**
     * 0.5.72: guest_prepare.sh writes this beside {@link #FLAG} on a phone whose fingerprint HAL is Samsung's HIDL
     * one (Galaxy S23 FE, S22s, F55/M55s, A52s, S26+), reached through Android's HidlToAidlSessionAdapter. That path
     * picks its HAL group in setActiveGroup and from the adapter's mUserId, not in FingerprintStartUserClient, so the
     * 0.5.56 remap never reached it: the guest's session was One UI's group 0 and its cleanup deleted One UI's print
     * (R2988). patches/guest_fp_own_hidl.py remaps those to {@link #GUEST_UID} and its own folder (as One UI does for
     * Secure Folder, group 150). Until that is proven on a phone, {@link #on()} stays false here, so the removal and
     * cleanup guards stay on and nothing can be deleted from the sensor; enrolment and matching use {@link #own()}.
     */
    static final String HIDL_FLAG = "oneos_guest_fp_hidl";
    /** The HIDL HAL's folder for {@link #GUEST_UID}, Samsung's own layout (One UI: User_0, Secure Folder: User_150). */
    static final String HIDL_DIR = "/data/vendor/biometrics/fp/User_" + GUEST_UID;

    private static final String GK_SERVICE = "android.service.gatekeeper.IGateKeeperService";
    private static File sDir = new File("/data/system");

    private static volatile boolean sOn;
    private static volatile boolean sChecked;
    private static volatile boolean sHidl;
    private static volatile boolean sFaceOn;
    private static volatile boolean sFaceChecked;
    private static byte[] sHandle;   // gatekeeper handle for GUEST_UID
    private static byte[] sPin;       // the guest PIN bytes, kept while a guest session runs

    private OneOSGuestFp() {
    }

    /** The guest's data dir; guest_local_lock sets the same one. */
    public static synchronized void setDir(File dir) {
        if (dir != null) {
            sDir = dir;
        }
        sChecked = false;
        sFaceChecked = false;
    }

    /**
     * True when the guest's faces live under the throwaway user as well: {@link #on()} (the token
     * for a face enrolment is the same gatekeeper user's) and the face flag file.
     */
    public static boolean faceOn() {
        if (!sFaceChecked) {
            try {
                sFaceOn = on() && new File(sDir, FACE_FLAG).exists();
            } catch (Throwable t) {
                sFaceOn = false;
            }
            sFaceChecked = true;
        }
        return sFaceOn;
    }

    /** Xiaomi's face HAL acquired code for "a stage is captured, keep the face in the frame" (vendor). */
    private static final int MI_FACE_STAGE = 19;
    private static final int FACE_ACQUIRED_VENDOR = 22;
    private static int sFaceStages;
    private static int sFaceProgress;

    /**
     * A face enrolment's progress from the phone's HAL (AidlResponseHandler.onEnrollmentProgress), for a
     * system whose enrol screen is made for Xiaomi's HAL (HyperOS Settings). That HAL reports the enrolment
     * as five "stage captured" vendor codes and ONE progress, the last; the screen takes any progress for
     * "enrolled", waits on "Loading camera" for the first stage code and moves a bar on each. Samsung's HAL
     * sends about thirteen progress steps (remaining 92, 85 ... 0) and no such code: the screen showed
     * success at the first step, then deleted the face it took for unfinished (S26 Ultra, 2026-12-03).
     *
     * So, when {@link #faceOn()}: an intermediate step becomes stage codes, one at the first step and one
     * at 25, 45, 65 and 85 percent, and is not passed on (true); the last step (remaining 0) is (false).
     *
     * @param handler the AidlResponseHandler (its public onAcquired(int, int) reaches the client)
     * @return true when the caller must not pass this progress on
     */
    public static synchronized boolean faceProgress(Object handler, int remaining) {
        try {
            if (!faceOn()) {
                return false;
            }
            if (remaining <= 0) {
                sFaceStages = 0;
                sFaceProgress = 0;
                sFaceLowerHintSent = false;
                return false;
            }
            int progress = 100 - remaining;
            long now = System.nanoTime() / 1000000L;
            // A new enrolment: the progress went back, or neither a frame nor a step came for a while
            // (faceFrame). Not a pause between two steps alone: the head-up pose can take the owner
            // 15 s, and counting from one again there put all five bars at 60 percent.
            if (progress < sFaceProgress || now - sFaceFrameAt > FACE_IDLE_MS) {
                sFaceStages = 0;
                sFaceLowerHintSent = false;
            }
            sFaceProgress = progress;
            sFaceFrameAt = now;
            // Four of the screen's five bars before the end; the last progress fills the fifth.
            int want = progress >= 80 ? 4 : progress >= 55 ? 3 : progress >= 30 ? 2 : 1;
            if (sFaceStages < want && handler != null) {
                Method acquired = handler.getClass().getMethod("onAcquired", int.class, int.class);
                while (sFaceStages < want) {
                    sFaceStages++;
                    acquired.invoke(handler, FACE_ACQUIRED_VENDOR, MI_FACE_STAGE);
                }
            }
            return true;
        } catch (Throwable t) {
            return remaining > 0;
        }
    }

    // Xiaomi's face HAL codes name what is wrong with the pose, and HyperOS's Settings shows the remedy:
    // 18 (face_unlock_down, "the head is down") asks to raise it, 16 (face_unlock_rise, "the head is up") to
    // lower it (S26 Ultra, 2026-12-03: with 16 in the head-up phase the owner lowered his head and waited).
    private static final int MI_FACE_HEAD_DOWN = 18;
    private static final int MI_FACE_HEAD_UP = 16;
    /** Settings: structure_face_data_input_error_keep_inface, "keep your face in the frame". */
    private static final int MI_FACE_KEEP_IN_FRAME = 33;
    private static final long FACE_IDLE_MS = 6000;
    /** android.hardware.biometrics.face.AcquiredInfo.VENDOR. */
    private static final int HAL_ACQUIRED_VENDOR = 23;
    private static long sFaceFrameAt;
    private static long sFaceHintAt;
    private static boolean sFaceLowerHintSent;

    /**
     * An enrolment frame from the phone's face HAL (AidlResponseHandler.onEnrollmentFrame), for the same
     * enrol screen as {@link #faceProgress}. Samsung's enrolment has three poses (its own enrol app,
     * FaceEnrollActivity: FaceGuideView.Pose CENTER up to 30 percent, UP from 30 to 70, CENTER again), and
     * while the pose is not the one it wants the engine sends "not detected" or its vendor codes 1006, 1050
     * and 1051. HyperOS's screen knows none of the vendor codes: it showed "face not found" or nothing, and
     * the enrolment stopped at 30 and at 70 percent until the owner happened to move the right way.
     *
     * Head-up phase (30 to 70 percent): no HAL frame is passed on (true), the screen gets "raise your head"
     * once a second. The two straight phases: a Samsung vendor frame is not passed on either, and becomes
     * "keep your face in the frame" before 30 percent; from 70 percent (head still raised from the phase
     * before), it sends "lower your head" once to bring the head back to level, then "keep your face in the
     * frame" so obeying "lower your head" does not trap the owner looking down past CENTER; every other frame
     * goes through (false), the standard codes among them are ones the screen translates itself. No frame and
     * no step for FACE_IDLE_MS: the next is a new enrolment.
     */
    public static synchronized boolean faceFrame(Object handler, Object frame) {
        try {
            if (!faceOn()) {
                return false;
            }
            long now = System.nanoTime() / 1000000L;
            if (now - sFaceFrameAt > FACE_IDLE_MS) {
                sFaceProgress = 0;
                sFaceStages = 0;
                sFaceHintAt = 0;
                sFaceLowerHintSent = false;
            }
            sFaceFrameAt = now;
            int hint;
            if (sFaceProgress >= 30 && sFaceProgress < 70) {
                hint = MI_FACE_HEAD_DOWN;
            } else if (!samsungVendorFrame(frame)) {
                return false;
            } else if (sFaceProgress >= 70 && !sFaceLowerHintSent) {
                hint = MI_FACE_HEAD_UP;
            } else {
                hint = MI_FACE_KEEP_IN_FRAME;
            }
            if (now - sFaceHintAt >= 1000 && handler != null) {
                sFaceHintAt = now;
                if (hint == MI_FACE_HEAD_UP) {
                    sFaceLowerHintSent = true;
                }
                handler.getClass().getMethod("onAcquired", int.class, int.class)
                        .invoke(handler, FACE_ACQUIRED_VENDOR, hint);
            }
            return true;
        } catch (Throwable t) {
            return false; // the HAL's own frame goes on
        }
    }

    /** android.hardware.biometrics.face.EnrollmentFrame: data.acquiredInfo VENDOR with a Samsung code. */
    private static boolean samsungVendorFrame(Object frame) throws Throwable {
        if (frame == null) {
            return false;
        }
        Object data = frame.getClass().getField("data").get(frame);
        if (data == null) {
            return false;
        }
        // The HAL interface's AcquiredInfo.VENDOR is 23; 22 (FACE_ACQUIRED_VENDOR) is the framework's number
        // for it, which onAcquired takes. With 22 here no Samsung frame was ever recognised.
        Object info = data.getClass().getField("acquiredInfo").get(data);
        if (!(info instanceof Number) || ((Number) info).intValue() != HAL_ACQUIRED_VENDOR) {
            return false;
        }
        Object code = data.getClass().getField("vendorCode").get(data);
        return code instanceof Number && ((Number) code).intValue() >= 1000;
    }

    /**
     * {@link #mapUser} for the face HAL (FaceStartUserClient, createSession): user 0 becomes
     * {@link #GUEST_UID} when {@link #faceOn()}, so One UI's user-0 faces are never listed, matched
     * or removed by the guest.
     */
    public static int mapFaceUser(int user) {
        try {
            if (faceOn() && user == 0) {
                return GUEST_UID;
            }
        } catch (Throwable t) {
            // fall through
        }
        return user;
    }

    /** Samsung's fingerprint HAL vendor codes: the capture of a finger begins, the finger left the sensor. */
    private static final int SEC_FP_CAPTURE_START = 10002;
    private static final int SEC_FP_FINGER_LEAVE = 10004;
    /** Xiaomi's fingerprint HAL vendor codes for the same (FingerprintServiceStubImpl.isFingerDownAcquireCode). */
    private static final int MI_FP_FINGER_DOWN = 22;
    private static final int MI_FP_FINGER_UP = 23;

    /**
     * A fingerprint acquired message's vendor code from the phone's HAL (AidlResponseHandler.onAcquired), for a
     * system whose fingerprint service is made for Xiaomi's HAL (HyperOS). That service takes vendor code 22 for
     * "finger down" and 23 for "finger up": it sends the keyguard its own acquired 100 and 101, which start and
     * stop the lock screen's fingerprint animation, and tells the power manager, which wakes the screen while
     * the match still runs. Samsung's HAL says 10002 and 10004, which the service did not know: no animation,
     * and the screen woke only after the match (S26 Ultra, 2026-12-03). Any other code is returned as it is;
     * Samsung's codes are above 10000 and Xiaomi's below 100, so nothing else is touched.
     */
    public static int fpVendor(int vendorCode) {
        if (vendorCode == SEC_FP_CAPTURE_START) {
            return MI_FP_FINGER_DOWN;
        }
        if (vendorCode == SEC_FP_FINGER_LEAVE) {
            return MI_FP_FINGER_UP;
        }
        return vendorCode;
    }

    /** True when ONEOS_GUEST_FP_OWN is on for this guest (the flag file is present): the guest enrols and matches its own. */
    public static boolean own() {
        if (!sChecked) {
            try {
                sOn = new File(sDir, FLAG).exists();
                sHidl = sOn && new File(sDir, HIDL_FLAG).exists();
            } catch (Throwable t) {
                sOn = false;
                sHidl = false;
            }
            sChecked = true;
        }
        return sOn;
    }

    /** True when the guest's own fingerprints go through Samsung's HIDL HAL ({@link #HIDL_FLAG}). */
    public static boolean hidl() {
        return own() && sHidl;
    }

    /**
     * True when the guest's own fingerprints are on and may also be removed from the sensor (removal and cleanup
     * guards lifted, guest faces under the throwaway user too): {@link #own()} on an AIDL HAL only. Patched code
     * (guest_fp_own_cleanup.py, guest_face_own.py) calls this one.
     */
    public static boolean on() {
        return own() && !sHidl;
    }

    /**
     * The HIDL HAL folder for a group: {@link #HIDL_DIR} for {@link #GUEST_UID} when the guest's own fingerprints go
     * through the HIDL HAL, else the folder the framework chose (patches/guest_fp_own_hidl.py, setActiveGroup).
     */
    public static String hidlDir(int group, String dir) {
        try {
            if (group == GUEST_UID && hidl()) {
                Log.i(TAG, "HIDL fingerprint group " + group + " in " + HIDL_DIR + " (framework asked for " + dir + ")");
                return HIDL_DIR;
            }
        } catch (Throwable t) {
            // fall through
        }
        return dir;
    }

    /**
     * Remap a fingerprint HAL user: user 0 becomes {@link #GUEST_UID} when on, so the guest's
     * templates are stored and matched under the throwaway user. Any other user is left alone.
     * Called from FingerprintStartUserClient (createSession) and the response handler.
     */
    public static int mapUser(int user) {
        try {
            if (own() && user == 0) {
                return GUEST_UID;
            }
        } catch (Throwable t) {
            // fall through
        }
        return user;
    }

    /** The reverse of {@link #mapUser}: GUEST_UID becomes 0 so the framework's user-0 bookkeeping matches. */
    public static int unmapUser(int user) {
        try {
            if (own() && user == GUEST_UID) {
                return 0;
            }
        } catch (Throwable t) {
            // fall through
        }
        return user;
    }

    /**
     * The guest PIN just matched (guest_local_lock verify): make sure the throwaway gatekeeper user
     * is enrolled with it and remember the PIN for the enrolment's verifyChallenge that follows.
     * Credentials are the guest's own; nothing of user 0 is touched.
     */
    public static synchronized void onPinVerified(byte[] credential) {
        if (!own() || credential == null || credential.length == 0) {
            return;
        }
        try {
            byte[] previous = sPin;
            sPin = credential.clone();
            if (sHandle == null) {
                sHandle = readHandle();
            }
            if (sHandle == null) {
                sHandle = enroll(credential);
                if (sHandle != null) {
                    writeHandle(sHandle);
                }
                Log.i(TAG, "onPinVerified: uid " + GUEST_UID + " enrolled: " + (sHandle != null));
            } else if (!verifies(sHandle, credential)) {
                // The guest PIN was changed. Settings had the old PIN confirmed earlier in this session
                // (previous): re-enrol with it as the current password, which keeps the throwaway user's
                // secure id, so the fingerprints enrolled under it keep working (a fresh enrolment mints
                // a new id and every template's token stops matching; owner, A36 Evolution X).
                if (previous != null && !Arrays.equals(previous, credential) && verifies(sHandle, previous)) {
                    byte[] kept = enroll(sHandle, previous, credential);
                    Arrays.fill(previous, (byte) 0);
                    if (kept != null) {
                        sHandle = kept;
                        writeHandle(kept);
                        return;
                    }
                }
                // No old PIN at hand (a reboot since the change): start over; the fingerprints have to
                // be added again.
                clear();
                sHandle = enroll(credential);
                if (sHandle != null) {
                    writeHandle(sHandle);
                }
            }
        } catch (Throwable t) {
            // leave the guest without a fingerprint rather than fail the unlock
            Log.w(TAG, "onPinVerified failed", t);
        }
    }

    /**
     * A challenge-bound HardwareAuthToken for the throwaway user, for a biometric enrolment
     * (LockSettingsService.verifyGatekeeperPasswordHandle). null when off, not ready, or the chip
     * refuses; the caller then answers as it does today.
     */
    public static synchronized byte[] hatForChallenge(long challenge) {
        if (!own() || sHandle == null || sPin == null) {
            Log.w(TAG, "hatForChallenge: not ready (on " + own() + ", handle " + (sHandle != null) + ", pin " + (sPin != null) + ")");
            return null;
        }
        try {
            Parcel data = Parcel.obtain();
            data.writeInterfaceToken(GK_SERVICE);
            data.writeInt(GUEST_UID);
            data.writeLong(challenge);
            data.writeByteArray(sHandle);
            data.writeByteArray(sPin);
            byte[] hat = call(TX_VERIFY_CHALLENGE, data);
            Log.i(TAG, "hatForChallenge: challenge " + (challenge != 0) + ", token " + (hat != null));
            return hat;
        } catch (Throwable t) {
            Log.w(TAG, "hatForChallenge failed", t);
            return null;
        }
    }

    /** Wipe the throwaway secure user and its handle. Safe to call when nothing is enrolled. */
    public static synchronized void wipe() {
        try {
            clear();
        } catch (Throwable t) {
            // ignore
        }
        try {
            sHandle = null;
            if (sPin != null) {
                Arrays.fill(sPin, (byte) 0);
                sPin = null;
            }
            new File(sDir, HANDLE).delete();
        } catch (Throwable t) {
            // ignore
        }
    }

    // ---- gatekeeper plumbing (reflection on the hidden IGateKeeperService) ----

    // The phone's gatekeeperd is One UI's: its IGateKeeperService codes are the same in every guest framework checked
    // (enroll 1, verify 2, verifyChallenge 3, clearSecureUserId 5), but the Android 18 preview rewrote
    // GateKeeperResponse as a size-prefixed parcelable with a new field, so its own class read One UI's flat reply
    // as garbage and every success looked like a failure (A36 Pixel 18 12-05: gatekeeperd "enroll ret = 0, uid = 90",
    // no handle kept, the enrolment token stayed challenge 0). The calls go straight to the binder and the reply is
    // read in One UI's format: exception header, non-null marker, code; 1 = retry (timeout); 0 = OK (re-enrol flag,
    // payload size, payload).
    private static final int TX_ENROLL = 1;
    private static final int TX_VERIFY = 2;
    private static final int TX_VERIFY_CHALLENGE = 3;
    private static final int TX_CLEAR_SECURE_USER_ID = 5;

    private static IBinder binder() throws Throwable {
        // ServiceManager is a hidden API: reach it by reflection so this compiles against the SDK.
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return (IBinder) sm.getMethod("getService", String.class).invoke(null, GK_SERVICE);
    }

    /** One transaction; the payload of an OK response, else null (data is recycled). */
    private static byte[] call(int code, Parcel data) throws Throwable {
        Parcel reply = Parcel.obtain();
        try {
            IBinder b = binder();
            if (b == null) {
                Log.w(TAG, "no " + GK_SERVICE);
                return null;
            }
            b.transact(code, data, reply, 0);
            reply.readException();
            if (code == TX_CLEAR_SECURE_USER_ID) {
                return new byte[0];
            }
            if (reply.readInt() == 0) {
                Log.w(TAG, "gatekeeper call " + code + ": null response");
                return null;
            }
            int rc = reply.readInt();
            if (rc != 0) {
                Log.w(TAG, "gatekeeper call " + code + ": response code " + rc);
                return null;
            }
            reply.readInt(); // re-enrol flag
            int n = reply.readInt();
            if (n <= 0 || n > 4096) {
                Log.w(TAG, "gatekeeper call " + code + ": payload size " + n);
                return null;
            }
            byte[] out = new byte[n];
            reply.readByteArray(out);
            return out;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static byte[] enroll(byte[] pin) throws Throwable {
        return enroll(null, null, pin);
    }

    /** Gatekeeper enroll; with the current handle and password the secure user id stays the same. */
    private static byte[] enroll(byte[] handle, byte[] current, byte[] pin) throws Throwable {
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(GK_SERVICE);
        data.writeInt(GUEST_UID);
        data.writeByteArray(handle);
        data.writeByteArray(current);
        data.writeByteArray(pin);
        return call(TX_ENROLL, data);
    }

    private static boolean verifies(byte[] handle, byte[] pin) throws Throwable {
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(GK_SERVICE);
        data.writeInt(GUEST_UID);
        data.writeByteArray(handle);
        data.writeByteArray(pin);
        return call(TX_VERIFY, data) != null;
    }

    private static void clear() throws Throwable {
        Parcel data = Parcel.obtain();
        data.writeInterfaceToken(GK_SERVICE);
        data.writeInt(GUEST_UID);
        call(TX_CLEAR_SECURE_USER_ID, data);
    }

    /** GateKeeperResponse: code 0 is OK; return its payload (handle or HAT), else null. */
    private static byte[] payloadIfOk(Object resp) {
        try {
            if (resp == null) {
                return null;
            }
            Method code = resp.getClass().getMethod("getResponseCode");
            int rc = (Integer) code.invoke(resp);
            if (rc != 0) {
                Log.w(TAG, "gatekeeper response code " + rc);
                return null;
            }
            Object p = resp.getClass().getMethod("getPayload").invoke(resp);
            return (byte[]) p;
        } catch (Throwable t) {
            Log.w(TAG, "gatekeeper response unreadable", t);
            return null;
        }
    }

    private static byte[] readHandle() {
        try {
            File f = new File(sDir, HANDLE);
            if (!f.isFile()) {
                return null;
            }
            long n = f.length();
            if (n <= 0 || n > 4096) {
                return null;
            }
            byte[] b = new byte[(int) n];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0, r;
                while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) {
                    off += r;
                }
                return off == b.length ? b : null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeHandle(byte[] handle) {
        try {
            File tmp = new File(sDir, HANDLE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(handle);
                out.getFD().sync();
            }
            tmp.renameTo(new File(sDir, HANDLE));
        } catch (Throwable t) {
            // ignore: next session re-enrols
        }
    }
}
