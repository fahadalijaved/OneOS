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
        if ("support_tee_face_unlock".equals(name)) {
            return faceOwn();
        }
        return "support_owner_faces_aon_v2".equals(name) && forced();
    }

    /**
     * miui.util.FeatureParser.getStringArray(name): the regions with face unlock
     * ("support_face_unlock_region_global" / "_dom", BaseMiuiFaceManager.isFaceFeatureSupport). Without a
     * device_features file the list is null and Settings shows no face unlock ("supportR:null nowR:gb", S26
     * Ultra). "ALL" in a session whose guest enrols its own face; null (HyperOS's own answer) otherwise.
     */
    public static String[] strings(String name) {
        if (("support_face_unlock_region_global".equals(name) || "support_face_unlock_region_dom".equals(name))
                && faceOwn()) {
            return new String[] {"ALL"};
        }
        return null;
    }

    /**
     * MiuiFaceManager.hasEnrolledTemplates(): forced true for the gaze alert as {@link #forced()}, except in a
     * session whose guest enrols its own face ({@link #faceOwn()}). There HyperOS's own answer is the truth
     * (the framework's FaceManager), and the sensing stand-in matches that face (OneOSAon.startMatch), so the
     * gaze alert waits for a face to be enrolled, as on a Xiaomi phone.
     */
    public static boolean enrolled() {
        return !faceOwn() && forced();
    }

    private static Boolean sFaceOwn;

    /**
     * "support_tee_face_unlock" in every process of a session whose guest enrols its own face in the phone's
     * face HAL (ro.oneos.guest.face_own=1, guest_props.sh; patches/hyperos_face_own.py). HyperOS then gives its
     * apps the framework's FaceManager (the face service, and through it the HAL) instead of Xiaomi's
     * camera face service ("miui.face.FaceService"), which this image does not ship.
     */
    public static boolean faceOwn() {
        Boolean f = sFaceOwn;
        if (f != null) {
            return f;
        }
        boolean on = false;
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class)
                    .invoke(null, "ro.oneos.guest.face_own", "0");
            on = "1".equals(v);
            sFaceOwn = on;
        } catch (Throwable ignored) {
            // HyperOS's own answer
        }
        return on;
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
