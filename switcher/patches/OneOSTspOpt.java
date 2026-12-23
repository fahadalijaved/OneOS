import android.net.Uri;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Event-driven Samsung sec/tsp touchscreen optimization helper.
 *
 * Keeps verified Samsung touch IC commands synchronized with guest refresh rate,
 * power-save mode, and ColorOS game mode while honoring the host's touch sensitivity
 * (glove_mode) setting. Writes desired state to DESIRED_FILE so guest_start.sh's
 * wake_tsp restores commands after LPWG wakes (1,0 -> 2,1), and never writes to
 * sec/tsp/cmd while the touch IC is asleep in LPWG.
 */
public final class OneOSTspOpt {
    static final String DESIRED_FILE = "/data/oneos_tsp_desired";
    static final String HOST_STATE_FILE = "/data/oneos_tsp_host_state";
    static final String AOD_FLAG_FILE = "/data/oneos_dt2w_aod";
    static final String SYS_SEC_DIR = "/sys/class/sec";

    static final String KEY_DEBUG_GAME = "debug_gamemode_value";
    static final String KEY_MINI_GAME = "mini_gamemode_value";
    static final String KEY_OPLUS_RR = "oplus_customize_screen_refresh_rate";
    static final String KEY_ONEUI_RRM = "refresh_rate_mode";
    static final String KEY_PEAK_RR = "peak_refresh_rate";
    static final String KEY_OPLUS_GLOVE = "oplus_glove_mode";

    static final String[] WATCHED_KEYS = {
        KEY_DEBUG_GAME,
        KEY_MINI_GAME,
        KEY_OPLUS_RR,
        KEY_ONEUI_RRM,
        KEY_PEAK_RR,
        KEY_OPLUS_GLOVE
    };

    static final Uri[] WATCHED_URIS = {
        Uri.parse("content://settings/global/" + KEY_DEBUG_GAME),
        Uri.parse("content://settings/global/" + KEY_MINI_GAME),
        Uri.parse("content://settings/secure/" + KEY_OPLUS_RR),
        Uri.parse("content://settings/secure/" + KEY_ONEUI_RRM),
        Uri.parse("content://settings/system/" + KEY_PEAK_RR),
        Uri.parse("content://settings/secure/" + KEY_OPLUS_GLOVE)
    };

    private static final String[] WATCHED_NAMESPACES = {
        "global",
        "global",
        "secure",
        "secure",
        "system",
        "secure"
    };

    private static final long DEBOUNCE_MS = 100L;
    private static final long MAX_DEBOUNCE_MS = 500L;

    private final int mGuestPid;
    private final boolean mHostHighRr;
    private final int mGloveMode;
    private final List<File> mTargets;
    private final Map<String, Set<String>> mCmdLists = new HashMap<>();

    private final Object mLock = new Object();
    private final Object mWriteLock = new Object();
    private final Set<String> mDirtyKeys = new LinkedHashSet<>();
    private final Map<String, String> mLastSent = new HashMap<>();

    private boolean mStarted = false;
    private boolean mStopped = false;
    private boolean mPowerSave = false;
    private boolean mPowerDirty = false;
    private long mLastSignalMs = 0L;
    private long mFirstSignalMs = 0L;
    private Thread mWorker;

    private String mDebugGame;
    private String mMiniGame;
    private String mOplusRr;
    private String mOneUiRrm;
    private String mPeakRr;
    private String mOplusGlove;
    private List<String> mLastDesired;
    private int mLastGameMode = 0;

    OneOSTspOpt(int guestPid) {
        mGuestPid = guestPid;
        Map<String, String> host = parseKeyValueFile(new File(HOST_STATE_FILE));
        mHostHighRr = "1".equals(host.get("high_rr"));
        mGloveMode = "1".equals(host.get("glove")) ? 1 : 0;
        mTargets = discoverTargets(new File(SYS_SEC_DIR));
        for (File dir : mTargets) {
            mCmdLists.put(dir.getPath(), parseCmdList(new File(dir, "cmd_list")));
        }
    }

    boolean hasTargets() {
        return !mTargets.isEmpty();
    }

    void start() {
        synchronized (mLock) {
            if (mTargets.isEmpty() || mStarted || mStopped) {
                return;
            }
            mStarted = true;
            mDirtyKeys.addAll(Arrays.asList(WATCHED_KEYS));
            long now = System.currentTimeMillis();
            mFirstSignalMs = now;
            mLastSignalMs = now;
            mWorker = new Thread(new Runnable() {
                @Override
                public void run() {
                    runWorker();
                }
            }, "oneos-tsp-opt");
            mWorker.setDaemon(true);
            mWorker.start();
        }
        log("OneOSTspOpt: active for guest " + mGuestPid
            + " (targets=" + mTargets.size()
            + " high_rr=" + (mHostHighRr ? 1 : 0)
            + " glove=" + mGloveMode + ")");
    }

    void onSettingChanged(String key) {
        synchronized (mLock) {
            if (mStopped || !mStarted) {
                return;
            }
            if (key == null || key.isEmpty()) {
                mDirtyKeys.addAll(Arrays.asList(WATCHED_KEYS));
            } else {
                mDirtyKeys.add(key);
            }
            long now = System.currentTimeMillis();
            if (mFirstSignalMs == 0L) {
                mFirstSignalMs = now;
            }
            mLastSignalMs = now;
            mLock.notifyAll();
        }
    }

    void onPowerSaveChanged(boolean powerSaveOn) {
        synchronized (mLock) {
            if (mStopped || mPowerSave == powerSaveOn) {
                return;
            }
            mPowerSave = powerSaveOn;
            if (!mStarted) {
                return;
            }
            mPowerDirty = true;
            long now = System.currentTimeMillis();
            if (mFirstSignalMs == 0L) {
                mFirstSignalMs = now;
            }
            mLastSignalMs = now;
            mLock.notifyAll();
        }
    }

    void stop() {
        Thread worker;
        boolean resetGame;
        synchronized (mLock) {
            if (mStopped) {
                return;
            }
            mStopped = true;
            worker = mWorker;
            mWorker = null;
            mLock.notifyAll();
            resetGame = (mLastGameMode == 1);
        }
        if (worker != null && worker != Thread.currentThread()) {
            try {
                worker.join(500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (resetGame && !isLpwgAsleep(new File(AOD_FLAG_FILE), OneOSScreenWatch.isScreenAwake())) {
            List<String> resetCmds = Arrays.asList("set_game_mode,0", "set_fast_response,0");
            synchronized (mWriteLock) {
                for (File dir : mTargets) {
                    applyCommandsWithCache(dir, mCmdLists.get(dir.getPath()), resetCmds, mLastSent);
                }
            }
        }
    }

    private void runWorker() {
        while (true) {
            List<String> toRead;
            boolean powerSave;
            synchronized (mLock) {
                while (!mStopped && mDirtyKeys.isEmpty() && !mPowerDirty) {
                    try {
                        mLock.wait();
                    } catch (InterruptedException ignored) {
                    }
                }
                if (mStopped) {
                    return;
                }
                while (!mStopped) {
                    long now = System.currentTimeMillis();
                    long quietWait = (mLastSignalMs + DEBOUNCE_MS) - now;
                    long capWait = (mFirstSignalMs + MAX_DEBOUNCE_MS) - now;
                    long waitMs = Math.min(quietWait, capWait);
                    if (waitMs <= 0L) {
                        break;
                    }
                    try {
                        mLock.wait(waitMs);
                    } catch (InterruptedException ignored) {
                    }
                }
                if (mStopped) {
                    return;
                }
                toRead = new ArrayList<>(mDirtyKeys);
                mDirtyKeys.clear();
                mPowerDirty = false;
                mFirstSignalMs = 0L;
                mLastSignalMs = 0L;
                powerSave = mPowerSave;
            }
            if (!new File("/proc/" + mGuestPid).exists()) {
                return;
            }
            refreshSettings(toRead);
            applyCurrentState(powerSave);
        }
    }

    private void refreshSettings(List<String> keys) {
        if (keys.isEmpty()) {
            return;
        }
        if (keys.size() >= WATCHED_KEYS.length) {
            String[] vals = readAllSettingsBatch();
            if (vals != null) {
                mDebugGame = vals[0];
                mMiniGame = vals[1];
                mOplusRr = vals[2];
                mOneUiRrm = vals[3];
                mPeakRr = vals[4];
                mOplusGlove = vals[5];
                return;
            }
        }
        for (String key : keys) {
            String ns = namespaceForKey(key);
            if (ns == null) {
                continue;
            }
            String val = readSettingSingle(ns, key);
            storeSetting(key, val);
        }
    }

    private void storeSetting(String key, String val) {
        if (KEY_DEBUG_GAME.equals(key)) {
            mDebugGame = val;
        } else if (KEY_MINI_GAME.equals(key)) {
            mMiniGame = val;
        } else if (KEY_OPLUS_RR.equals(key)) {
            mOplusRr = val;
        } else if (KEY_ONEUI_RRM.equals(key)) {
            mOneUiRrm = val;
        } else if (KEY_PEAK_RR.equals(key)) {
            mPeakRr = val;
        } else if (KEY_OPLUS_GLOVE.equals(key)) {
            mOplusGlove = val;
        }
    }

    private void applyCurrentState(boolean powerSave) {
        int refreshMode = computeRefreshRateMode(mHostHighRr, powerSave, mOplusRr, mOneUiRrm, mPeakRr);
        int gloveMode = computeGloveMode(mGloveMode, mOplusGlove);
        int gameMode = computeGameMode(powerSave, mDebugGame, mMiniGame);
        List<String> desired = buildDesiredCommands(refreshMode, gloveMode, gameMode);
        synchronized (mWriteLock) {
            boolean desiredChanged = !desired.equals(mLastDesired);
            if (desiredChanged) {
                if (writeDesiredFile(new File(DESIRED_FILE), desired)) {
                    mLastDesired = new ArrayList<>(desired);
                }
            }
            synchronized (mLock) {
                mLastGameMode = gameMode;
            }
            if (isLpwgAsleep(new File(AOD_FLAG_FILE), OneOSScreenWatch.isScreenAwake())) {
                return;
            }
            List<String> appliedAll = new ArrayList<>();
            for (File dir : mTargets) {
                Set<String> supported = mCmdLists.get(dir.getPath());
                List<String> applied = applyCommandsWithCache(dir, supported, desired, mLastSent);
                appliedAll.addAll(applied);
            }
            if (!appliedAll.isEmpty()) {
                log("OneOSTspOpt: applied " + join(appliedAll)
                    + " (refresh=" + refreshMode + " glove=" + gloveMode
                    + " game=" + gameMode + " powerSave=" + (powerSave ? 1 : 0) + ")");
            }
        }
    }

    private static String namespaceForKey(String key) {
        for (int i = 0; i < WATCHED_KEYS.length; i++) {
            if (WATCHED_KEYS[i].equals(key)) {
                return WATCHED_NAMESPACES[i];
            }
        }
        return null;
    }

    private static List<File> discoverTargets(File secDir) {
        List<File> out = new ArrayList<>();
        if (secDir == null || !secDir.isDirectory()) {
            return out;
        }
        File[] children = secDir.listFiles();
        if (children == null) {
            return out;
        }
        Arrays.sort(children, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File child : children) {
            if (!child.isDirectory() || !child.getName().startsWith("tsp")) {
                continue;
            }
            File cmd = new File(child, "cmd");
            File cmdList = new File(child, "cmd_list");
            if (cmd.exists() && cmd.canWrite() && cmdList.exists() && cmdList.canRead()) {
                out.add(child);
            }
        }
        return out;
    }

    private static String[] readAllSettingsBatch() {
        StringBuilder script = new StringBuilder();
        for (int i = 0; i < WATCHED_KEYS.length; i++) {
            if (i > 0) {
                script.append("; ");
            }
            script.append("/system/bin/settings get ")
                .append(WATCHED_NAMESPACES[i]).append(' ')
                .append(WATCHED_KEYS[i]);
        }
        String[] cmd = new File("/system/bin/timeout").exists()
            ? new String[] { "/system/bin/timeout", "3", "/system/bin/sh", "-c", script.toString() }
            : new String[] { "/system/bin/sh", "-c", script.toString() };
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            List<String> lines = new ArrayList<>(WATCHED_KEYS.length);
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null && lines.size() < WATCHED_KEYS.length) {
                    lines.add(trimOrNull(line));
                }
            }
            if (!p.waitFor(3L, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            if (lines.size() != WATCHED_KEYS.length) {
                return null;
            }
            return lines.toArray(new String[WATCHED_KEYS.length]);
        } catch (Throwable ignored) {
            if (p != null) {
                p.destroyForcibly();
            }
            return null;
        }
    }

    private static String readSettingSingle(String ns, String key) {
        String[] cmd = new File("/system/bin/timeout").exists()
            ? new String[] { "/system/bin/timeout", "3", "/system/bin/settings", "get", ns, key }
            : new String[] { "/system/bin/settings", "get", ns, key };
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            String line = null;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                line = r.readLine();
            }
            if (!p.waitFor(3L, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return trimOrNull(line);
        } catch (Throwable ignored) {
            if (p != null) {
                p.destroyForcibly();
            }
            return null;
        }
    }

    private static String trimOrNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) {
            return null;
        }
        return t;
    }

    static int computeRefreshRateMode(
            boolean hostHighRr, boolean powerSave, String oplusRr, String oneUiRrm, String peakRr) {
        if (!hostHighRr || powerSave) {
            return 0;
        }
        String o = trimOrNull(oplusRr);
        if (o != null) {
            try {
                int v = Integer.parseInt(o);
                if (v == 2) {
                    return 0;
                }
                if (v == 0 || v == 1 || v == 3) {
                    return 1;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        String u = trimOrNull(oneUiRrm);
        if (u != null) {
            try {
                int v = Integer.parseInt(u);
                if (v == 0) {
                    return 0;
                }
                if (v > 0) {
                    return 1;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        String p = trimOrNull(peakRr);
        if (p != null) {
            try {
                float v = Float.parseFloat(p);
                if (v > 0.0f && v <= 61.0f) {
                    return 0;
                }
                if (v > 61.0f) {
                    return 1;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return 1;
    }

    static int computeGloveMode(int hostGlove, String oplusGlove) {
        String og = trimOrNull(oplusGlove);
        if ("0".equals(og)) {
            return 0;
        }
        if ("1".equals(og)) {
            return 1;
        }
        return hostGlove == 1 ? 1 : 0;
    }

    static int computeGameMode(boolean powerSave, String debugGame, String miniGame) {
        if (powerSave) {
            return 0;
        }
        return ("1".equals(trimOrNull(debugGame)) || "1".equals(trimOrNull(miniGame))) ? 1 : 0;
    }

    static List<String> buildDesiredCommands(int refreshMode, int gloveMode, int gameMode) {
        List<String> out = new ArrayList<>(5);
        out.add("low_sensitivity_mode_enable,0");
        out.add("glove_mode," + (gloveMode == 1 ? 1 : 0));
        out.add("refresh_rate_mode," + (refreshMode == 1 ? 1 : 0));
        out.add("set_game_mode," + (gameMode == 1 ? 1 : 0));
        out.add("set_fast_response," + (gameMode == 1 ? 1 : 0));
        return out;
    }

    static Set<String> parseCmdList(File cmdListFile) {
        Set<String> out = new HashSet<>();
        if (cmdListFile == null || !cmdListFile.isFile()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(new FileReader(cmdListFile))) {
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("++")) {
                    continue;
                }
                out.add(t);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static boolean isLpwgAsleep(File aodFlagFile, boolean screenAwake) {
        if (!screenAwake) {
            return true;
        }
        if (aodFlagFile != null && aodFlagFile.isFile()) {
            byte[] buf = new byte[16];
            try (FileInputStream in = new FileInputStream(aodFlagFile)) {
                int n = in.read(buf);
                for (int i = 0; i < n; i++) {
                    byte b = buf[i];
                    if (b == ' ' || b == '\t' || b == '\r' || b == '\n') {
                        continue;
                    }
                    return b == '1';
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    static boolean writeDesiredFile(File dst, List<String> commands) {
        if (dst == null || commands == null) {
            return false;
        }
        File tmp = new File(dst.getPath() + ".tmp");
        StringBuilder sb = new StringBuilder();
        for (String c : commands) {
            sb.append(c).append('\n');
        }
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Throwable t) {
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            return false;
        }
        try {
            dst.setReadable(true, false);
        } catch (Throwable ignored) {
        }
        try {
            Os.chmod(dst.getPath(), 0644);
        } catch (Throwable ignored) {
        }
        return true;
    }

    static List<String> applyCommandsToDir(
            File tspDir, List<String> commands, Map<String, String> lastSent) {
        if (tspDir == null || commands == null || commands.isEmpty()) {
            return Collections.emptyList();
        }
        File cmdFile = new File(tspDir, "cmd");
        File cmdListFile = new File(tspDir, "cmd_list");
        if (!cmdFile.exists() || !cmdFile.canWrite() || !cmdListFile.exists() || !cmdListFile.canRead()) {
            return Collections.emptyList();
        }
        Set<String> supported = parseCmdList(cmdListFile);
        return applyCommandsWithCache(tspDir, supported, commands, lastSent);
    }

    private static List<String> applyCommandsWithCache(
            File tspDir, Set<String> supported, List<String> commands, Map<String, String> lastSent) {
        if (tspDir == null || supported == null || supported.isEmpty() || commands == null || commands.isEmpty()) {
            return Collections.emptyList();
        }
        File cmdFile = new File(tspDir, "cmd");
        if (!cmdFile.exists() || !cmdFile.canWrite()) {
            return Collections.emptyList();
        }
        List<String> applied = new ArrayList<>();
        String dirPath = tspDir.getPath();
        for (String cmd : commands) {
            if (cmd == null) {
                continue;
            }
            int comma = cmd.indexOf(',');
            if (comma <= 0) {
                continue;
            }
            String cmdName = cmd.substring(0, comma);
            if (!supported.contains(cmdName)) {
                continue;
            }
            String dedupKey = dirPath + ":" + cmdName;
            if (lastSent != null && cmd.equals(lastSent.get(dedupKey))) {
                continue;
            }
            try (FileOutputStream fos = new FileOutputStream(cmdFile)) {
                fos.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
                fos.flush();
                if (lastSent != null) {
                    lastSent.put(dedupKey, cmd);
                }
                applied.add(cmd);
            } catch (Throwable ignored) {
            }
        }
        return applied;
    }

    static Map<String, String> parseKeyValueFile(File f) {
        Map<String, String> out = new HashMap<>();
        if (f == null || !f.isFile()) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (!k.isEmpty()) {
                    out.put(k, v);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static void log(String msg) {
        System.out.println(msg);
        System.out.flush();
    }
}
