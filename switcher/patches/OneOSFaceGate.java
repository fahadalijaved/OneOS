package android.hardware.face;

/**
 * "A face is enrolled" for HyperOS's gaze alert on a Galaxy (patches/hyperos_face_enrolled.py).
 *
 * HyperOS's Security app starts gaze detection only when MiuiFaceManager.hasEnrolledTemplates() is true
 * ("skip: no face enrolled, no AON detection"): on a Xiaomi phone the sensing service tells the owner's face
 * from others with the enrolled templates. In a guest on a Galaxy HyperOS has no face of its own (the owner's
 * is One UI's, in Samsung's face HAL, which the guest must not touch), and the sensing stand-in (OneOSAon)
 * needs none: it takes one face as the owner and any further face as someone else.
 *
 * True only in the Security app's processes (com.miui.securitycenter*) and only in a session that runs the
 * stand-in (ro.miui.support.aon.facev2=1, guest_props.sh). Everything else, the lock screen's face unlock
 * included, gets HyperOS's own answer. Never throws.
 */
public final class OneOSFaceGate {
    private static Boolean sForced;

    private OneOSFaceGate() {
    }

    /**
     * miui.util.FeatureParser.getBoolean(name, ...) for the one device feature the gaze alert needs
     * ("support_owner_faces_aon_v2": the Security app's "bind: not supported" and "not featured device").
     * A Galaxy has no device_features file at all, so the answer would be the default, false.
     */
    public static boolean feature(String name) {
        return "support_owner_faces_aon_v2".equals(name) && forced();
    }

    public static boolean forced() {
        Boolean f = sForced;
        if (f != null) {
            return f;
        }
        boolean on = false;
        try {
            String process = (String) Class.forName("android.app.ActivityThread").getMethod("currentProcessName").invoke(null);
            if (process != null && process.startsWith("com.miui.securitycenter")) {
                Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class)
                        .invoke(null, "ro.miui.support.aon.facev2", "0");
                on = "1".equals(v);
            }
            if (process != null) {
                sForced = on;
            }
        } catch (Throwable ignored) {
            // HyperOS's own answer
        }
        return on;
    }
}
