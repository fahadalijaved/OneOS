import android.os.FileObserver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Watches Samsung Camera's cache directory for Wi-Fi QR connection requests queued by
 * android.os.OneOSWifiQr and triggers connection via `cmd wifi connect-network`.
 *
 * Runs as a daemon thread inside `OneOSEdmStub --multi` (root in the guest mount namespace).
 * Passwords are never written to logs and request files are deleted immediately after reading.
 */
public final class OneOSWifiQrWatch {
    private static final String CAMERA_CACHE_DIR = "/data/user/0/com.sec.android.app.camera/cache";
    private static final String REQ_NAME = "oneos_wifi_qr.req";
    private static final long MAX_AGE_MS = 30_000L;
    private static final int MAX_REQ_BYTES = 4096;
    private static final int MAX_SSID_HEX_CHARS = 128;

    private OneOSWifiQrWatch() {
    }

    public static void runLoop(int guestPid) {
        final File cacheDir = new File(CAMERA_CACHE_DIR);
        final File reqFile = new File(cacheDir, REQ_NAME);
        final File guestProc = new File("/proc/" + guestPid);
        System.out.println("OneOSWifiQrWatch: watching " + reqFile.getAbsolutePath() + " for guest " + guestPid);
        System.out.flush();

        while (guestProc.exists()) {
            if (!cacheDir.isDirectory()) {
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException ignored) {
                }
                continue;
            }

            final Object lock = new Object();
            final boolean[] dirty = new boolean[] { true };
            final boolean[] dirGone = new boolean[] { false };
            int mask = FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE
                    | FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
            FileObserver observer = new FileObserver(cacheDir, mask) {
                @Override
                public void onEvent(int event, String path) {
                    int ev = event & FileObserver.ALL_EVENTS;
                    if ((ev & (FileObserver.DELETE_SELF | FileObserver.MOVE_SELF)) != 0) {
                        synchronized (lock) {
                            dirGone[0] = true;
                            lock.notifyAll();
                        }
                        return;
                    }
                    if (REQ_NAME.equals(path)) {
                        synchronized (lock) {
                            dirty[0] = true;
                            lock.notifyAll();
                        }
                    }
                }
            };

            try {
                observer.startWatching();
                while (guestProc.exists() && cacheDir.isDirectory()) {
                    boolean runNow;
                    synchronized (lock) {
                        if (dirGone[0]) {
                            break;
                        }
                        if (!dirty[0] && reqFile.isFile()) {
                            dirty[0] = true;
                        }
                        if (!dirty[0]) {
                            try {
                                lock.wait(5000L);
                            } catch (InterruptedException ignored) {
                            }
                        }
                        if (dirGone[0]) {
                            break;
                        }
                        runNow = dirty[0];
                        dirty[0] = false;
                    }
                    if (runNow && reqFile.isFile()) {
                        processRequestFile(reqFile);
                    }
                }
            } catch (Throwable t) {
                System.out.println("OneOSWifiQrWatch: observer cycle error: " + t);
                System.out.flush();
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException ignored) {
                }
            } finally {
                try {
                    observer.stopWatching();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void processRequestFile(File reqFile) {
        byte[] data = null;
        try {
            data = readBounded(reqFile, MAX_REQ_BYTES);
        } catch (Throwable t) {
            System.out.println("OneOSWifiQrWatch: read failed: " + t.getClass().getSimpleName());
            System.out.flush();
        } finally {
            // Delete immediately so credentials never sit on disk
            //noinspection ResultOfMethodCallIgnored
            reqFile.delete();
        }
        if (data == null || data.length == 0) {
            return;
        }
        Map<String, String> kv = parseRequest(data);
        List<String> cmd = buildConnectCommand(kv, System.currentTimeMillis());
        if (cmd == null) {
            String auth = kv.get("auth");
            System.out.println("OneOSWifiQrWatch: skipped request auth=" + (auth != null ? auth : "?"));
            System.out.flush();
            return;
        }
        String auth = kv.get("auth");
        String sec = cmd.get(4);
        String hidden = kv.get("hidden");
        String ssidHex = cmd.get(3);
        int ssidBytes = ssidHex.length() / 2;

        if (!ensureWifiEnabled()) {
            System.out.println("OneOSWifiQrWatch: Wi-Fi did not report enabled; attempting connect anyway");
            System.out.flush();
        }
        CmdResult res = runCmd(cmd, 15_000L);
        String summary = sanitizeOutput(res.output);
        System.out.println("OneOSWifiQrWatch: connect auth=" + auth
                + " sec=" + sec
                + " hidden=" + ("1".equals(hidden) ? 1 : 0)
                + " ssidBytes=" + ssidBytes
                + " rc=" + res.exitCode
                + " out=" + summary);
        System.out.flush();
    }

    private static boolean ensureWifiEnabled() {
        CmdResult st = runCmd(listOf("/system/bin/cmd", "wifi", "status"), 5000L);
        if (st.output.contains("Wifi is enabled")) {
            return true;
        }
        if (!st.output.contains("Wifi is disabled")) {
            return false;
        }
        runCmd(listOf("/system/bin/cmd", "wifi", "set-wifi-enabled", "enabled"), 5000L);
        long deadline = System.currentTimeMillis() + 6000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(250L);
            } catch (InterruptedException ignored) {
            }
            CmdResult poll = runCmd(listOf("/system/bin/cmd", "wifi", "status"), 5000L);
            if (poll.output.contains("Wifi is enabled")) {
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException ignored) {
                }
                return true;
            }
        }
        return false;
    }

    private static CmdResult runCmd(List<String> cmd, long timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            final Process procRef = p;
            final byte[] buf = new byte[512];
            Thread reader = new Thread(() -> {
                try (InputStream is = procRef.getInputStream()) {
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        if (baos.size() < 4096) {
                            baos.write(buf, 0, n);
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "oneos-wifi-cmd-io");
            reader.setDaemon(true);
            reader.start();
            boolean finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                reader.join(500L);
                return new CmdResult(-1, "timeout");
            }
            reader.join(500L);
            return new CmdResult(p.exitValue(), new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            if (p != null) {
                p.destroyForcibly();
            }
            return new CmdResult(-1, t.getClass().getSimpleName());
        }
    }

    private static byte[] readBounded(File f, int maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    return null;
                }
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private static String sanitizeOutput(String s) {
        if (s == null) {
            return "";
        }
        String single = s.replace('\r', ' ').replace('\n', ' ').trim();
        return single.length() > 160 ? single.substring(0, 160) : single;
    }

    private static List<String> listOf(String... items) {
        List<String> list = new ArrayList<>(items.length);
        for (String s : items) {
            list.add(s);
        }
        return list;
    }

    static Map<String, String> parseRequest(byte[] data) {
        Map<String, String> map = new LinkedHashMap<>();
        if (data == null || data.length == 0) {
            return map;
        }
        String text = new String(data, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            map.put(k, v);
        }
        return map;
    }

    static String decodeHexUtf8(String hex) {
        if (hex == null) {
            return null;
        }
        int len = hex.length();
        if ((len & 1) != 0) {
            return null;
        }
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = hexVal(hex.charAt(i));
            int lo = hexVal(hex.charAt(i + 1));
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
        if (c >= 'A' && c <= 'F') return 10 + (c - 'A');
        return -1;
    }

    static List<String> buildConnectCommand(Map<String, String> kv, long nowMs) {
        if (kv == null) {
            return null;
        }
        String tsStr = kv.get("ts");
        String authStr = kv.get("auth");
        String ssidHex = kv.get("ssid_hex");
        String passHex = kv.get("pass_hex");
        String hiddenStr = kv.get("hidden");
        if (tsStr == null || authStr == null || ssidHex == null || ssidHex.isEmpty()) {
            return null;
        }
        long ts;
        int auth;
        try {
            ts = Long.parseLong(tsStr);
            auth = Integer.parseInt(authStr);
        } catch (NumberFormatException e) {
            return null;
        }
        if (Math.abs(nowMs - ts) > MAX_AGE_MS) {
            return null;
        }
        if (ssidHex.length() > MAX_SSID_HEX_CHARS || decodeHexUtf8(ssidHex) == null) {
            return null;
        }
        String pass = passHex != null ? decodeHexUtf8(passHex) : "";
        if (pass == null) {
            return null;
        }

        String sec;
        boolean withPass = false;
        switch (auth) {
            case 0: // Open
                sec = "open";
                break;
            case 1: // WEP
                if (pass.isEmpty()) return null;
                sec = "wep";
                withPass = true;
                break;
            case 2: // WPA / WPA2
                if (pass.isEmpty()) {
                    sec = "open";
                } else {
                    sec = "wpa2";
                    withPass = true;
                }
                break;
            case 4: // SAE / WPA3
                if (pass.isEmpty()) {
                    sec = "open";
                } else {
                    sec = "wpa3";
                    withPass = true;
                }
                break;
            default: // EAP (3) / WAPI_PSK (5) / unknown
                return null;
        }

        List<String> cmd = new ArrayList<>(8);
        cmd.add("/system/bin/cmd");
        cmd.add("wifi");
        cmd.add("connect-network");
        cmd.add(ssidHex);
        cmd.add(sec);
        if (withPass) {
            cmd.add(pass);
        }
        cmd.add("-x");
        if ("1".equals(hiddenStr)) {
            cmd.add("-h");
        }
        return cmd;
    }

    private static final class CmdResult {
        final int exitCode;
        final String output;

        CmdResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }
}
