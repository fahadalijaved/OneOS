package oneos.mictile;

import android.content.Context;
import android.media.AudioManager;

/**
 * The guest's call mic mode choices, shared by the tile and the panel. They are kept in this app's own file
 * ({@link #FILE}, two lines "voip=N" and "call=N"), which the helper (patches/OneOSMicMode.java, a root process)
 * reads every second; it reports what it did in {@link #STATE}. Not in Settings: a process started by app_process
 * is no app, and the settings provider serves it neither reads nor writes.
 */
final class MicModes {
    /** Internet calls (audio mode 3): 0 Standard, 1 Voice focus, 2 Wide spectrum; unset is 1. */
    static final String VOIP = "voip";
    /** Cellular calls (audio mode 2): 0 Standard, 1 Voice focus (Samsung's HAL has no third there). */
    static final String CALL = "call";
    /** In the app's files directory; the helper reads /data/user/0/oneos.mictile/files/mic_modes. */
    static final String FILE = "mic_modes";
    /**
     * The helper's report, a system property (the helper is no app and cannot write settings):
     * "<epoch ms>|<audio mode>|<mode sent, -1 none>|<result>|<silent track 0/1>", rewritten at least every 5 s
     * while it runs.
     */
    static final String STATE = "debug.oneos.mic.state";

    static final int STANDARD = 0;
    static final int FOCUS = 1;
    /** One UI's third mode, internet calls only (MicModeManager: l_mic_input_control_mode=2). */
    static final int WIDE = 2;

    private MicModes() {
    }

    private static final java.util.ArrayList<Runnable> sListeners = new java.util.ArrayList<>();

    /** Called on the main thread after a choice changed here (the tile and the panel share the process). */
    static void listen(Runnable r, boolean on) {
        synchronized (sListeners) {
            sListeners.remove(r);
            if (on) {
                sListeners.add(r);
            }
        }
    }

    private static int[] read(Context c) {
        int[] v = {FOCUS, FOCUS};
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader(new java.io.File(c.getFilesDir(), FILE)))) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    int n = Integer.parseInt(line.substring(eq + 1).trim());
                    if (VOIP.equals(k)) {
                        v[0] = clamp(VOIP, n);
                    } else if (CALL.equals(k)) {
                        v[1] = clamp(CALL, n);
                    }
                }
            }
        } catch (Throwable t) {
            // no file yet, or unreadable: Voice focus for both
        }
        return v;
    }

    static int get(Context c, String key) {
        int[] v = read(c);
        return VOIP.equals(key) ? v[0] : v[1];
    }

    /** A value the kind of call has: 0..2 for internet calls, 0..1 for cellular; anything else is Voice focus. */
    static int clamp(String key, int mode) {
        return mode == STANDARD ? STANDARD : mode == WIDE && VOIP.equals(key) ? WIDE : FOCUS;
    }

    /** The next mode of a tap: Standard, Voice focus, (Wide spectrum,) Standard. */
    static int next(String key, int mode) {
        return mode == STANDARD ? FOCUS : mode == FOCUS && VOIP.equals(key) ? WIDE : STANDARD;
    }

    /** False when the file could not be written. */
    static boolean set(Context c, String key, int mode) {
        int[] v = read(c);
        if (VOIP.equals(key)) {
            v[0] = clamp(VOIP, mode);
        } else {
            v[1] = clamp(CALL, mode);
        }
        try {
            java.io.File dir = c.getFilesDir();
            java.io.File tmp = new java.io.File(dir, FILE + ".tmp");
            try (java.io.FileWriter w = new java.io.FileWriter(tmp)) {
                w.write(VOIP + "=" + v[0] + "\n" + CALL + "=" + v[1] + "\n");
            }
            if (!tmp.renameTo(new java.io.File(dir, FILE))) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        Runnable[] ls;
        synchronized (sListeners) {
            ls = sListeners.toArray(new Runnable[0]);
        }
        for (Runnable r : ls) {
            r.run();
        }
        return true;
    }

    /** MODE_IN_COMMUNICATION, MODE_IN_CALL, or anything else for "no call". */
    static int audioMode(Context c) {
        try {
            return c.getSystemService(AudioManager.class).getMode();
        } catch (Throwable t) {
            return AudioManager.MODE_NORMAL;
        }
    }

    /** The setting the running call uses, or null when there is no call. */
    static String keyInUse(int audioMode) {
        if (audioMode == AudioManager.MODE_IN_COMMUNICATION) {
            return VOIP;
        }
        if (audioMode == AudioManager.MODE_IN_CALL) {
            return CALL;
        }
        return null;
    }

    static String name(int mode) {
        return mode == STANDARD ? "Standard" : mode == WIDE ? "Wide spectrum" : "Voice focus";
    }

    /** The helper's report split into its five fields, or null when there is none or it is malformed. */
    static String[] state() {
        try {
            Process p = new ProcessBuilder("/system/bin/getprop", STATE).redirectErrorStream(true).start();
            String s;
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()))) {
                s = r.readLine();
            }
            p.waitFor();
            if (s == null || s.isEmpty()) {
                return null;
            }
            String[] f = s.trim().split("\\|", -1);
            return f.length == 5 ? f : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** One line on what the helper last did, for the panel and the tile's subtitle. */
    static String status(Context c) {
        String[] f = state();
        if (f == null) {
            return "The mic helper has not reported yet";
        }
        long at;
        int mode, sent;
        try {
            at = Long.parseLong(f[0]);
            mode = Integer.parseInt(f[1]);
            sent = Integer.parseInt(f[2]);
        } catch (NumberFormatException e) {
            return "The mic helper's report is unreadable";
        }
        if (System.currentTimeMillis() - at > 15000) {
            return "The mic helper is not running (no report for " + (System.currentTimeMillis() - at) / 1000 + " s)";
        }
        String key = keyInUse(mode);
        if (key == null) {
            return "No call. The mode is applied when a call starts.";
        }
        String kind = key.equals(VOIP) ? "Internet call" : "Cellular call";
        if (sent < 0) {
            return kind + ": waiting to send the mode";
        }
        String how = "sent".equals(f[3]) ? "applied" : "not accepted (" + f[3] + ")";
        return kind + ": " + name(sent) + " " + how + ("1".equals(f[4]) ? ", voice track held" : "");
    }
}
