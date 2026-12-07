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

    private static final String GK_SERVICE = "android.service.gatekeeper.IGateKeeperService";
    private static File sDir = new File("/data/system");

    private static volatile boolean sOn;
    private static volatile boolean sChecked;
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
    }

    /** True when ONEOS_GUEST_FP_OWN is on for this guest (the flag file is present). */
    public static boolean on() {
        if (!sChecked) {
            try {
                sOn = new File(sDir, FLAG).exists();
            } catch (Throwable t) {
                sOn = false;
            }
            sChecked = true;
        }
        return sOn;
    }

    /**
     * Remap a fingerprint HAL user: user 0 becomes {@link #GUEST_UID} when on, so the guest's
     * templates are stored and matched under the throwaway user. Any other user is left alone.
     * Called from FingerprintStartUserClient (createSession) and the response handler.
     */
    public static int mapUser(int user) {
        try {
            if (on() && user == 0) {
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
            if (on() && user == GUEST_UID) {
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
        if (!on() || credential == null || credential.length == 0) {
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
        if (!on() || sHandle == null || sPin == null) {
            Log.w(TAG, "hatForChallenge: not ready (on " + on() + ", handle " + (sHandle != null) + ", pin " + (sPin != null) + ")");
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
