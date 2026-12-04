package oneos.mictile;

import android.content.Context;
import android.media.AudioManager;
import android.provider.Settings;

/**
 * The guest's call mic mode settings, shared by the tile and the panel. The helper (patches/OneOSMicMode.java)
 * reads the two choices every second and reports what it did in {@link #STATE}.
 */
final class MicModes {
    /** Internet calls (audio mode 3): 0 Standard, 1 Voice focus, 2 Wide spectrum; unset is 1. */
    static final String VOIP = "oneos_voip_mic_mode";
    /** Cellular calls (audio mode 2): 0 Standard, 1 Voice focus (Samsung's HAL has no third there). */
    static final String CALL = "oneos_call_mic_mode";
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

    static int get(Context c, String key) {
        try {
            return clamp(key, Settings.Global.getInt(c.getContentResolver(), key, FOCUS));
        } catch (Throwable t) {
            return FOCUS;
        }
    }

    /** A value the kind of call has: 0..2 for internet calls, 0..1 for cellular; anything else is Voice focus. */
    static int clamp(String key, int mode) {
        return mode == STANDARD ? STANDARD : mode == WIDE && VOIP.equals(key) ? WIDE : FOCUS;
    }

    /** The next mode of a tap: Standard, Voice focus, (Wide spectrum,) Standard. */
    static int next(String key, int mode) {
        return mode == STANDARD ? FOCUS : mode == FOCUS && VOIP.equals(key) ? WIDE : STANDARD;
    }

    /** False when the app has not been granted WRITE_SECURE_SETTINGS (the UI activator does that). */
    static boolean set(Context c, String key, int mode) {
        try {
            return Settings.Global.putInt(c.getContentResolver(), key, clamp(key, mode));
        } catch (Throwable t) {
            return false;
        }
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
