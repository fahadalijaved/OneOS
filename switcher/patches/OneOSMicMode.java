import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * OneOS: Samsung's call mic modes (Standard, Voice focus) for a guest whose audio framework does not know them
 * (HyperOS 4 Global on the S26 Ultra, 2026-12-03, owner: "no noise cancellation is applied ... its raw mic audio
 * to other user").
 *
 * One UI's MicModeManager sets two keys of Samsung's audio HAL: l_mic_input_control_mode for internet calls
 * (audio mode 3) and l_mic_input_control_mode_call for cellular calls (audio mode 2); 0 is Standard, 1 Voice
 * focus. A guest has no MicModeManager, and its AudioFlinger drops the keys (no Samsung vendor-parameter
 * extension), so the HAL stays on Standard. This helper watches the guest's audio mode and sends the key
 * straight to the HAL (IModule.setVendorParameters, the route guest_start.sh uses for g_call_sim_slot).
 *
 * Internet calls need one thing more. The HAL applies that mode in AudioEffect::SetVoipMicModeEffect, which
 * returns early unless both of its VoIP streams are active, the mic (VOIP_RECORD) and the playback
 * (VOIP_PLAYBACK). HyperOS plays a call through its fast output, so the playback stream stays idle: a silent
 * voice-communication track (48 kHz stereo, no fast flag) is held while such a call runs with a mode other than
 * Standard, which lands on the guest's VoIP output and keeps that stream active.
 *
 * The choice is the tile app's (switcher/apps/mic_tile): its file /data/user/0/oneos.mictile/files/mic_modes,
 * two lines "voip=N" (internet calls: 0, 1 or One UI's third, 2, Wide spectrum) and "call=N" (cellular: 0 or 1);
 * no file, or no line: 1, Voice focus. It is read every second, so the tile switches during a call and the choice
 * is kept across calls. Not Settings: this process is started by app_process and is no app, so the settings
 * provider refuses it ("Unable to find app for caller"), reads included; the first build read Settings, got the
 * default every time and never followed the tile (owner, S26 Ultra, 2026-12-04: "did the mic modes switch? i tried
 * a lot"). What the helper did is in the property debug.oneos.mic.state for that tile's panel:
 * "<epoch ms>|<audio mode>|<mode sent, -1 none>|<result>|<silent track 0/1>", rewritten at every change and at
 * least every 5 s. Run in the guest by the UI activator: app_process ... OneOSMicMode <guest
 * system_server pid>; it ends with that process. It does nothing on a phone whose audio HAL has no such key
 * (searched once per vendor build, answer kept in /data/oneos_mic_mode.cache).
 */
public final class OneOSMicMode {
    static final String KEY_VOIP = "l_mic_input_control_mode";
    static final String KEY_CALL = "l_mic_input_control_mode_call";
    static final String SET_VOIP = "voip";
    static final String SET_CALL = "call";
    /** The tile app's choices (switcher/apps/mic_tile, MicModes.FILE). */
    private static final String CHOICES = "/data/user/0/oneos.mictile/files/mic_modes";
    static final String PROP_STATE = "debug.oneos.mic.state";
    private static final String MODULE = "android.hardware.audio.core.IModule";
    private static final String VSTRING = "qti.audio.core.VString";
    /** IModule.setVendorParameters (BpModule in android.hardware.audio.core-V4-ndk.so; guest_start.sh). */
    private static final int SET_VENDOR_PARAMETERS = 34;
    private static final String CACHE = "/data/oneos_mic_mode.cache";
    /** Seconds after a call began (or the choice changed) at which the key is sent again: the HAL has no call
     *  stream to put it on in the first moments ("configureMicMode: invalid pal handle"). */
    private static final int[] RESEND = {2, 5, 10};

    private static volatile boolean sSilent;
    private static boolean sReportFailed;
    private static Thread sTrackThread;

    private OneOSMicMode() {
    }

    public static void main(String[] args) throws Exception {
        // OneOSMicMode --send <key> <0|1>: one of the two keys to the HAL, once (for a test from adb).
        if (args.length == 3 && args[0].equals("--send") && (args[1].equals(KEY_VOIP) || args[1].equals(KEY_CALL))
                && (args[2].equals("0") || args[2].equals("1") || (args[2].equals("2") && args[1].equals(KEY_VOIP)))) {
            System.out.println(args[1] + "=" + args[2] + ": " + send(args[1], args[2]));
            System.exit(0);
        }
        final int guest = Integer.parseInt(args[0]);
        String lib = halLibrary();
        if (lib == null) {
            System.out.println("OneOSMicMode: no vendor audio library has " + KEY_VOIP + ": off");
            System.exit(0);
        }
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        Context context = (Context) at.getMethod("getSystemContext").invoke(thread);
        AudioManager am = context.getSystemService(AudioManager.class);
        System.out.println("OneOSMicMode: keys in " + lib + "; internet calls " + choice(context, SET_VOIP)
                + ", cellular calls " + choice(context, SET_CALL)
                + " (0 standard, 1 voice focus, 2 wide spectrum for internet calls; " + CHOICES + ")");

        int lastMode = AudioManager.MODE_NORMAL;
        int sent = -1;       // the value the HAL last got for the running call, -1: none yet
        int age = 0;         // seconds since that value was first sent
        String mics = "";    // the voice-communication recordings seen in the running internet call
        String result = "";  // what the last send answered
        String state = "";   // the report last written, less its time
        int stateAge = 0;
        while (new File("/proc/" + guest).exists()) {
            try {
                Thread.sleep(1000);
                int mode = am.getMode();
                boolean voip = mode == AudioManager.MODE_IN_COMMUNICATION;
                boolean cell = mode == AudioManager.MODE_IN_CALL;
                if (mode != lastMode) {
                    System.out.println(now() + " audio mode " + lastMode + " -> " + mode);
                    lastMode = mode;
                    sent = -1;
                    mics = "";
                    result = "";
                }
                // The report for the tile's panel: at every change and every 5 s (a stale one reads "not running").
                String res = result.length() > 40 ? result.substring(0, 40) : result;
                String st = mode + "|" + sent + "|" + res.replace('|', ' ') + "|" + (sSilent ? 1 : 0);
                if (!st.equals(state) || ++stateAge >= 5) {
                    state = st;
                    stateAge = 0;
                    report(st);
                }
                if (!voip && !cell) {
                    silent(false);
                    continue;
                }
                String key = voip ? KEY_VOIP : KEY_CALL;
                int want = choice(context, voip ? SET_VOIP : SET_CALL);
                // The playback stream first: the HAL looks at it when the key arrives.
                silent(voip && want != 0);
                boolean again = false;
                if (voip) {
                    String seen = voiceMics(am);
                    if (!seen.equals(mics)) {
                        mics = seen;
                        again = !seen.isEmpty();
                    }
                }
                if (want != sent) {
                    result = send(key, Integer.toString(want));
                    System.out.println(now() + " " + key + "=" + want + ": " + result);
                    sent = want;
                    age = 0;
                } else {
                    age++;
                    for (int at2 : RESEND) {
                        again |= age == at2;
                    }
                    if (again) {
                        result = send(key, Integer.toString(want));
                        System.out.println(now() + " " + key + "=" + want + " again (" + age + " s"
                                + (voip ? ", mics " + (mics.isEmpty() ? "none" : mics) : "") + "): " + result);
                    }
                }
            } catch (Throwable t) {
                System.out.println(now() + " " + t);
            }
        }
        silent(false);
        System.out.println(now() + " guest system_server " + guest + " is gone");
        System.exit(0);
    }

    /**
     * The choice for a kind of call from the tile app's file: 0, 1, or 2 for internet calls only (One UI's
     * MicModeManager sends l_mic_input_control_mode=2 and has no third value for the cellular key); anything
     * else, no line or no file is 1.
     */
    static int choice(Context context, String kind) {
        try {
            File f = new File(CHOICES);
            if (!f.isFile() || f.length() > 256) {
                return 1;
            }
            for (String line : new String(readAll(f), StandardCharsets.UTF_8).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && line.substring(0, eq).trim().equals(kind)) {
                    int v = Integer.parseInt(line.substring(eq + 1).trim());
                    return v == 0 ? 0 : v == 2 && SET_VOIP.equals(kind) ? 2 : 1;
                }
            }
        } catch (Throwable t) {
            // unreadable: Voice focus
        }
        return 1;
    }

    /** The helper's report for the tile's panel (PROP_STATE, at most 91 characters); a failure is logged once. */
    private static void report(String state) {
        try {
            String v = System.currentTimeMillis() + "|" + state;
            Class.forName("android.os.SystemProperties").getMethod("set", String.class, String.class)
                    .invoke(null, PROP_STATE, v.length() > 91 ? v.substring(0, 91) : v);
        } catch (Throwable t) {
            if (!sReportFailed) {
                sReportFailed = true;
                System.out.println(now() + " no report for the tile's panel: " + t);
            }
        }
    }

    /** The session ids of the running voice-communication recordings, "" when there is none. */
    private static String voiceMics(AudioManager am) {
        StringBuilder b = new StringBuilder();
        List<AudioRecordingConfiguration> all = am.getActiveRecordingConfigurations();
        for (AudioRecordingConfiguration c : all) {
            if (c.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                b.append(b.length() == 0 ? "" : ",").append(c.getClientAudioSessionId());
            }
        }
        return b.toString();
    }

    /**
     * One vendor parameter straight to the audio HAL. The parcel is the one Qualcomm's vendor extension builds
     * (guest_start.sh, g_call_sim_slot): count 1, non-null, VendorParameter {size, String16 id, non-null,
     * holder stability 1 (VINTF), holder size, String16 qti.audio.core.VString, VString {size, String16 value}},
     * async false. Each size counts its own four bytes.
     */
    static String send(String key, String value) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            IBinder hal = (IBinder) Class.forName("android.os.ServiceManager").getMethod("checkService", String.class)
                    .invoke(null, MODULE + "/default");
            if (hal == null) {
                // A HIDL audio HAL (S23/S24 family, audio@7.1 IDevicesFactory): no IModule, and the guest's
                // AudioFlinger hands every key to the HAL's set_parameters as it is (Pixel 18 on the S24 Ultra,
                // report 5c0cc378: g_effect_dolby_* and g_hw_speaker_amp_temp_* from the guest reached
                // "AHAL: AudioDevice: SetParameters ... exit"). One UI's MicModeManager.restoreMicMode sends the
                // same pair through its AudioFlinger ("set call_isolation_mode as 1", "set voip_isolation_mode as 1").
                Class<?> as = Class.forName("android.media.AudioSystem");
                int st = (Integer) as.getMethod("setParameters", String.class).invoke(null, key + "=" + value);
                return st == 0 ? "sent (AudioFlinger)" : "AudioFlinger status " + st;
            }
            int vs = 4 + s16(value);
            int hs = s16(VSTRING) + vs;
            int ps = 4 + s16(key) + 12 + hs;
            d.writeInterfaceToken(MODULE);
            d.writeInt(1);
            d.writeInt(1);
            d.writeInt(ps);
            d.writeString(key);
            d.writeInt(1);
            d.writeInt(1);
            d.writeInt(hs);
            d.writeString(VSTRING);
            d.writeInt(vs);
            d.writeString(value);
            d.writeInt(0);
            if (!hal.transact(SET_VENDOR_PARAMETERS, d, r, 0)) {
                return "the HAL does not know the call";
            }
            int status = r.dataAvail() >= 4 ? r.readInt() : 0;
            return status == 0 ? "sent" : "HAL status " + status;
        } catch (Throwable t) {
            return t.toString();
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** The parcel size of a String16: its length, the UTF-16 text with a NUL, padded to four bytes. */
    static int s16(String s) {
        return 4 + (s.length() * 2 + 5) / 4 * 4;
    }

    /** Start or stop the silent voice-communication track. */
    private static synchronized void silent(boolean on) {
        if (on == sSilent) {
            return;
        }
        sSilent = on;
        if (!on) {
            sTrackThread = null;
            System.out.println(now() + " silent VoIP track: stopping");
            return;
        }
        Thread t = new Thread("oneos-voip-rx") {
            @Override public void run() {
                AudioTrack track = null;
                try {
                    int rate = 48000;
                    int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                            AudioFormat.ENCODING_PCM_16BIT);
                    track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                            .setBufferSizeInBytes(Math.max(min, 9600))
                            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                    track.play();
                    System.out.println(now() + " silent VoIP track: playing, session " + track.getAudioSessionId());
                    byte[] zeros = new byte[9600];
                    while (sSilent && sTrackThread == this) {
                        if (track.write(zeros, 0, zeros.length) < 0) {
                            break;
                        }
                    }
                } catch (Throwable e) {
                    System.out.println(now() + " silent VoIP track: " + e);
                } finally {
                    if (track != null) {
                        try {
                            track.stop();
                        } catch (Throwable e) {
                            // already stopped
                        }
                        track.release();
                    }
                }
            }
        };
        sTrackThread = t;
        t.setDaemon(true);
        t.start();
    }

    /**
     * The vendor audio library that holds the internet-call key, or null. The answer changes only with the
     * vendor build, so it is kept beside the build's fingerprint (line 1: fingerprint, line 2: the library or
     * nothing).
     */
    private static String halLibrary() {
        String fp = prop("ro.vendor.build.fingerprint");
        try {
            File c = new File(CACHE);
            if (!fp.isEmpty() && c.isFile() && c.length() < 4096) {
                String[] l = new String(readAll(c), StandardCharsets.UTF_8).split("\n", -1);
                if (l.length >= 2 && l[0].equals(fp)) {
                    return l[1].isEmpty() || !new File(l[1]).isFile() ? null : l[1];
                }
            }
        } catch (Throwable t) {
            // search again
        }
        String found = null;
        byte[] want = KEY_VOIP.getBytes(StandardCharsets.US_ASCII);
        for (String dir : new String[] {"/vendor/lib64", "/vendor/lib64/hw"}) {
            File[] files = new File(dir).listFiles();
            if (files == null || found != null) {
                continue;
            }
            for (File f : files) {
                String n = f.getName();
                if (!n.contains("audio") || !n.endsWith(".so") || !f.isFile() || f.length() > 64L << 20) {
                    continue;
                }
                try {
                    if (indexOf(readAll(f), want) >= 0) {
                        found = f.getPath();
                        break;
                    }
                } catch (Throwable t) {
                    // unreadable: not this one
                }
            }
        }
        if (!fp.isEmpty()) {
            try (FileOutputStream out = new FileOutputStream(CACHE)) {
                out.write((fp + "\n" + (found == null ? "" : found) + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                // searched again next time
            }
        }
        return found;
    }

    private static byte[] readAll(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, r;
            while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) {
                off += r;
            }
        }
        return b;
    }

    static int indexOf(byte[] all, byte[] want) {
        outer:
        for (int i = 0; i + want.length <= all.length; i++) {
            for (int j = 0; j < want.length; j++) {
                if (all[i + j] != want[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String prop(String name) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, name);
            return v == null ? "" : (String) v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String now() {
        return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());
    }
}
