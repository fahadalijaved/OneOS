package com.android.server.lights;

import android.os.SystemProperties;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Treble-compatible Samsung extended backlight writer (persist.sys.phh.samsung_backlight=1).
 *
 * Samsung's Lights HAL clamps backlight writes to 0..255 even when the OLED panel's sysfs
 * max_brightness extends higher (e.g. 459 on Galaxy S21). When enabled, scales the 0..1
 * framework brightness float directly across 0..max_brightness and skips Lights HAL.
 */
public final class OneOSSamsungBacklight {
    private static final String PROP = "persist.sys.phh.samsung_backlight";
    private static final String[] CANDIDATES = new String[] {
        "/sys/class/backlight/panel0-backlight",
        "/sys/class/backlight/panel",
    };

    private static volatile boolean sProbed;
    private static String sBrightnessPath;
    private static int sMaxBrightness;

    private OneOSSamsungBacklight() {}

    private static void ensureProbed() {
        if (sProbed) return;
        synchronized (OneOSSamsungBacklight.class) {
            if (sProbed) return;
            for (String dir : CANDIDATES) {
                File maxFile = new File(dir, "max_brightness");
                File brFile = new File(dir, "brightness");
                if (!maxFile.isFile() || !brFile.exists()) continue;
                int max = readInt(maxFile);
                if (max > 255) {
                    sBrightnessPath = brFile.getPath();
                    sMaxBrightness = max;
                    break;
                }
            }
            sProbed = true;
        }
    }

    private static int readInt(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[32];
            int n = in.read(buf);
            if (n <= 0) return 0;
            return Integer.parseInt(new String(buf, 0, n, StandardCharsets.US_ASCII).trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static boolean trySet(int lightId, float brightness) {
        if (lightId != 0) return false;
        if (!SystemProperties.getBoolean(PROP, false)) return false;
        ensureProbed();
        String path = sBrightnessPath;
        int max = sMaxBrightness;
        if (path == null || max <= 255) return false;
        int val;
        if (brightness <= 0.0f) {
            val = 0;
        } else {
            val = Math.round(brightness * max);
            if (val < 1) val = 1;
            else if (val > max) val = max;
        }
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(Integer.toString(val).getBytes(StandardCharsets.US_ASCII));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
