package com.oplus.hardware.cryptoeng;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * ColorOS privacy password (app lock, hidden apps, private safe) without OPPO's cryptoeng HAL.
 *
 * On an OPPO phone the password lives in a trusted app reached through
 * vendor.oplus.hardware.cryptoeng.ICryptoeng (RPMB storage). A Samsung phone has no such service, so
 * CryptoEngManager.cryptoEngCommand returned null, Settings logged "isMethodExecuteSuccess resultSummary is null"
 * and the "set password" screen came back forever (A36 and A34, 12-12). patches/coloros_privacy_pass.py makes
 * cryptoEngCommand call {@link #command} when the HAL is missing; this class answers the privacy password
 * commands (CE_CMD_PMS_*, 4001..4007) the way Settings' com.oplus.settings.privacy.sdk expects and returns null
 * for every other command, as before.
 *
 * Wire format (Settings' MethodBuffer / RpmbResultParser, big-endian ints):
 *   request  = code, version 10000, param count, then per param: type, length, bytes
 *   response = code, status (0 = success), param count, then per param: type, length (> 0), bytes
 *
 * Stored per system type (1 privacy password, 2 screen lock) in {@link #DIR}, readable by uid 1000 only (Settings
 * and safecenter both run as system): password type, SHA-256 of the password (what ENROLL sends), an 8-byte
 * handler, SHA-256 of the security answer, the e-mail, failed tries. Weaker than OPPO's RPMB: a root user can read
 * the hash. Challenges (64 random bytes from a successful VERIFY) live in memory for {@link #CHALLENGE_MS}.
 */
public final class OneOSPrivacyPass {
    private static final String TAG = "OneOSPrivacyPass";
    /** Settings's own device-encrypted storage (uid 1000); the property only exists in scripts/test-privacy-pass.sh. */
    private static final String DIR = System.getProperty("oneos.privacy.dir", "/data/user_de/0/com.android.settings/oneos_privacy");

    private static final int ENROLL = 4001;
    private static final int VERIFY = 4002;
    private static final int MODIFY = 4003;
    private static final int DELETE = 4004;
    private static final int GET_INFO = 4005;
    private static final int RESET_ALL = 4007;

    private static final int P_TYPE = 201;
    private static final int P_PWD_INFO = 202;
    private static final int P_SECURE_INFO = 203;
    private static final int P_VERIFY_TYPE = 204;
    private static final int P_VERIFY_BUFFER = 205;
    private static final int P_CHALLENGE = 206;
    private static final int P_INFO_TYPE = 207;
    private static final int P_INFO_BUFFER = 208;
    private static final int P_HANDLER = 209;
    private static final int P_PWD_TYPE = 210;
    private static final int P_RETRY_LEFT = 211;
    private static final int P_LOCK_LEFT = 212;
    private static final int P_HIDE_EMAIL = 217;
    private static final int P_SQ_RETRY_LEFT = 219;
    private static final int P_SQ_LOCK_LEFT = 220;

    private static final int VERIFY_PWD = 1;
    private static final int VERIFY_ANSWER = 2;
    private static final int VERIFY_TOKEN = 8;
    private static final int INFO_PWD = 1;
    private static final int INFO_ANSWER = 2;
    private static final int INFO_EMAIL = 4;
    private static final int SECURE_EMAIL_REST = 10;

    private static final int MAX_TRIES = 5;
    private static final long LOCK_MS = 60_000L;
    private static final long CHALLENGE_MS = 10 * 60_000L;

    private static final SecureRandom RNG = new SecureRandom();
    /** Issued challenges: {challenge, system type as 4 bytes, expiry as 8 bytes}. */
    private static final ArrayList<byte[][]> sChallenges = new ArrayList<>();

    private OneOSPrivacyPass() {}

    /** The reply to {@code req}, or null for commands this class does not handle (same as without the HAL). */
    public static synchronized byte[] command(byte[] req) {
        try {
            if (req == null || req.length < 12) return null;
            int code = readInt(req, 0);
            if (code < ENROLL || code > RESET_ALL) return null;
            int n = readInt(req, 8);
            ArrayList<Object> params = new ArrayList<>();
            int at = 12;
            for (int i = 0; i < n && at + 8 <= req.length; i++) {
                int type = readInt(req, at);
                int len = readInt(req, at + 4);
                at += 8;
                if (len < 0 || at + len > req.length) return null;
                params.add(type);
                params.add(Arrays.copyOfRange(req, at, at + len));
                at += len;
            }
            int sys = intParam(params, P_TYPE, 1);
            byte[] reply;
            switch (code) {
                case ENROLL: reply = enroll(sys, params); break;
                case VERIFY: reply = verify(sys, params); break;
                case MODIFY: reply = modify(sys, params); break;
                case DELETE: reply = delete(sys, params); break;
                case GET_INFO: reply = info(sys); break;
                case RESET_ALL: reply = resetAll(sys); break;
                default: reply = fail(code); break;
            }
            Log.i(TAG, "command " + code + " type " + sys + " -> " + (readInt(reply, 4) == 0 ? "ok" : "refused"));
            return reply;
        } catch (Throwable t) {
            Log.w(TAG, "command failed", t);
            return null;
        }
    }

    private static byte[] enroll(int sys, ArrayList<Object> params) throws Exception {
        byte[] pwd = param(params, P_PWD_INFO);
        if (pwd == null || pwd.length == 0) return fail(ENROLL);
        String[] s = new String[8];
        s[0] = Integer.toString(intParam(params, P_PWD_TYPE, 0));
        s[1] = hex(pwd);
        byte[] handler = new byte[8];
        RNG.nextBytes(handler);
        s[2] = hex(handler);
        s[3] = "";
        s[4] = "";
        byte[] secure = param(params, P_SECURE_INFO);
        if (secure != null) {
            StringBuilder email = new StringBuilder();
            int at = 0;
            while (at + 8 <= secure.length) {
                int type = readInt(secure, at);
                int len = readInt(secure, at + 4);
                at += 8;
                if (len < 0 || at + len > secure.length) break;
                byte[] v = Arrays.copyOfRange(secure, at, at + len);
                at += len;
                if (type == INFO_ANSWER) s[3] = hex(v);
                else if (type == INFO_EMAIL || type == SECURE_EMAIL_REST) email.append(new String(trimZeros(v), "UTF-8"));
            }
            s[4] = hex(email.toString().getBytes("UTF-8"));
        }
        s[5] = "0";
        s[6] = "0";
        s[7] = "0";
        save(sys, s);
        return ok(ENROLL, P_HANDLER, handler);
    }

    private static byte[] verify(int sys, ArrayList<Object> params) throws Exception {
        String[] s = load(sys);
        int how = intParam(params, P_VERIFY_TYPE, 0);
        byte[] got = param(params, P_VERIFY_BUFFER);
        if (s == null || got == null) return fail(VERIFY);
        long now = System.currentTimeMillis();
        if (how == VERIFY_TOKEN) {
            return takeChallenge(sys, got, false) ? okChallenge(sys) : fail(VERIFY);
        }
        int failsAt = how == VERIFY_ANSWER ? 7 : 5;
        if (Long.parseLong(s[6]) > now && how != VERIFY_ANSWER) return info(sys, VERIFY);
        boolean match = false;
        if (how == VERIFY_PWD) {
            byte[] hash = unhex(s[1]);
            byte[] handler = unhex(s[2]);
            match = MessageDigest.isEqual(got, sha256(concat(hash, handler)))
                    || MessageDigest.isEqual(got, sha256(concat(hash, new byte[8])));
        } else if (how == VERIFY_ANSWER) {
            match = s[3].length() > 0 && MessageDigest.isEqual(got, unhex(s[3]));
        }
        if (match) {
            s[failsAt] = "0";
            if (how == VERIFY_PWD) s[6] = "0";
            save(sys, s);
            return okChallenge(sys);
        }
        int fails = Integer.parseInt(s[failsAt]) + 1;
        s[failsAt] = Integer.toString(fails);
        if (how == VERIFY_PWD && fails >= MAX_TRIES) {
            s[failsAt] = "0";
            s[6] = Long.toString(now + LOCK_MS);
        }
        save(sys, s);
        return info(sys, VERIFY);
    }

    private static byte[] modify(int sys, ArrayList<Object> params) throws Exception {
        String[] s = load(sys);
        byte[] challenge = param(params, P_CHALLENGE);
        byte[] value = param(params, P_INFO_BUFFER);
        if (s == null || value == null || !takeChallenge(sys, challenge, true)) return fail(MODIFY);
        int what = intParam(params, P_INFO_TYPE, 0);
        if (what == INFO_PWD) {
            s[0] = Integer.toString(intParam(params, P_PWD_TYPE, Integer.parseInt(s[0])));
            s[1] = hex(value);
            byte[] handler = new byte[8];
            RNG.nextBytes(handler);
            s[2] = hex(handler);
            save(sys, s);
            return ok(MODIFY, P_HANDLER, handler);
        }
        if (what == INFO_ANSWER) s[3] = hex(value);
        else if (what == INFO_EMAIL) s[4] = hex(trimZeros(value));
        else return fail(MODIFY);
        save(sys, s);
        return ok(MODIFY, P_HANDLER, unhex(s[2]));
    }

    private static byte[] delete(int sys, ArrayList<Object> params) throws Exception {
        if (load(sys) == null || !takeChallenge(sys, param(params, P_CHALLENGE), true)) return fail(DELETE);
        new File(DIR, "type" + sys).delete();
        return ok(DELETE, 0, null);
    }

    private static byte[] resetAll(int sys) {
        new File(DIR, "type" + sys).delete();
        return ok(RESET_ALL, 0, null);
    }

    private static byte[] info(int sys) throws Exception {
        return info(sys, GET_INFO);
    }

    /** GET_INFO's answer; for a refused VERIFY the same fields with status 1, so the UI can show tries left. */
    private static byte[] info(int sys, int code) throws Exception {
        String[] s = load(sys);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(body);
        int count = 0;
        long now = System.currentTimeMillis();
        int pwdType = s == null ? 0 : Integer.parseInt(s[0]);
        long lockLeft = s == null ? 0 : Math.max(0, (Long.parseLong(s[6]) - now + 999) / 1000);
        int fails = s == null ? 0 : Integer.parseInt(s[5]);
        int sqFails = s == null ? 0 : Integer.parseInt(s[7]);
        count += put(out, P_PWD_TYPE, intBytes(pwdType));
        if (s != null) count += put(out, P_HANDLER, unhex(s[2]));
        count += put(out, P_RETRY_LEFT, intBytes(lockLeft > 0 ? 0 : MAX_TRIES - fails));
        count += put(out, P_LOCK_LEFT, intBytes((int) lockLeft));
        if (s != null && s[4].length() > 0) count += put(out, P_HIDE_EMAIL, hideEmail(new String(unhex(s[4]), "UTF-8")));
        count += put(out, P_SQ_RETRY_LEFT, intBytes(Math.max(0, MAX_TRIES - sqFails)));
        count += put(out, P_SQ_LOCK_LEFT, intBytes(0));
        out.flush();
        return frame(code, code == GET_INFO ? 0 : 1, count, body.toByteArray());
    }

    private static byte[] okChallenge(int sys) {
        byte[] c = new byte[64];
        RNG.nextBytes(c);
        long until = System.currentTimeMillis() + CHALLENGE_MS;
        sChallenges.add(new byte[][] {c, intBytes(sys), longBytes(until)});
        return ok(VERIFY, P_CHALLENGE, c);
    }

    /** True when {@code c} is a live challenge for {@code sys}; {@code consume} removes it. */
    private static boolean takeChallenge(int sys, byte[] c, boolean consume) {
        if (c == null) return false;
        long now = System.currentTimeMillis();
        for (int i = sChallenges.size() - 1; i >= 0; i--) {
            byte[][] e = sChallenges.get(i);
            if (readLong(e[2], 0) < now) {
                sChallenges.remove(i);
                continue;
            }
            if (readInt(e[1], 0) == sys && MessageDigest.isEqual(e[0], c)) {
                if (consume) sChallenges.remove(i);
                return true;
            }
        }
        return false;
    }

    private static byte[] hideEmail(String email) throws Exception {
        int at = email.indexOf('@');
        String shown = at > 2 ? email.substring(0, 2) + "****" + email.substring(at) : email;
        return shown.getBytes("UTF-8");
    }

    private static byte[] ok(int code, int type, byte[] value) {
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(body);
            int count = value == null ? 0 : put(out, type, value);
            out.flush();
            return frame(code, 0, count, body.toByteArray());
        } catch (Exception e) {
            return fail(code);
        }
    }

    private static byte[] fail(int code) {
        return frame(code, 1, 0, new byte[0]);
    }

    private static byte[] frame(int code, int status, int count, byte[] body) {
        byte[] head = concat(concat(intBytes(code), intBytes(status)), intBytes(count));
        return concat(head, body);
    }

    private static int put(DataOutputStream out, int type, byte[] value) throws Exception {
        if (value == null || value.length == 0) return 0;
        out.writeInt(type);
        out.writeInt(value.length);
        out.write(value);
        return 1;
    }

    /** Fields: pwd type, pwd hash, handler, answer hash, e-mail, pwd fails, locked until, answer fails. */
    private static String[] load(int sys) {
        File f = new File(DIR, "type" + sys);
        if (!f.isFile()) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            String[] s = new String[8];
            for (int i = 0; i < s.length; i++) s[i] = in.readUTF();
            if (s[1].length() != 64 || s[2].length() != 16) return null;
            return s;
        } catch (Exception e) {
            Log.w(TAG, "unreadable " + f, e);
            return null;
        }
    }

    private static void save(int sys, String[] s) throws Exception {
        File dir = new File(DIR);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("cannot create " + DIR);
        dir.setReadable(false, false);
        dir.setExecutable(false, false);
        dir.setReadable(true, true);
        dir.setWritable(true, true);
        dir.setExecutable(true, true);
        File tmp = new File(dir, "type" + sys + ".new");
        try (FileOutputStream fo = new FileOutputStream(tmp); DataOutputStream out = new DataOutputStream(fo)) {
            for (String v : s) out.writeUTF(v);
            out.flush();
            fo.getFD().sync();
        }
        tmp.setReadable(false, false);
        tmp.setReadable(true, true);
        if (!tmp.renameTo(new File(dir, "type" + sys))) throw new java.io.IOException("cannot store type" + sys);
    }

    private static int intParam(ArrayList<Object> params, int type, int fallback) {
        byte[] v = param(params, type);
        if (v == null || v.length == 0) return fallback;
        if (v.length < 4) return v[0];
        return readInt(v, 0);
    }

    private static byte[] param(ArrayList<Object> params, int type) {
        for (int i = 0; i + 1 < params.size(); i += 2) {
            if (((Integer) params.get(i)) == type) return (byte[]) params.get(i + 1);
        }
        return null;
    }

    private static byte[] sha256(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    private static byte[] trimZeros(byte[] b) {
        int end = b.length;
        while (end > 0 && b[end - 1] == 0) end--;
        return Arrays.copyOf(b, end);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static int readInt(byte[] b, int at) {
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16) | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }

    private static long readLong(byte[] b, int at) {
        return ((long) readInt(b, at) << 32) | (readInt(b, at + 4) & 0xffffffffL);
    }

    private static byte[] intBytes(int v) {
        return new byte[] {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static byte[] longBytes(long v) {
        return concat(intBytes((int) (v >>> 32)), intBytes((int) v));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
