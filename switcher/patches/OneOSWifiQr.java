package android.os;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Bridges Samsung Camera's Wi-Fi QR Intents to guest Wi-Fi connection on non-One UI ROMs.
 *
 * Samsung Camera builds Intent("android.settings.WIFI_SETTINGS") with Samsung-specific extras
 * ("SSID", "PASSWORD", "AUTH_TYPE", "HIDDEN", or "DPP") that non-Samsung Settings ignore.
 * Invoked from Instrumentation.execStartActivity on context.startActivity(intent).
 */
public final class OneOSWifiQr {
    private static final String TAG = "OneOSWifiQr";
    private static final String ACTION_WIFI_SETTINGS = "android.settings.WIFI_SETTINGS";
    private static final String ACTION_EASY_CONNECT = "android.settings.PROCESS_WIFI_EASY_CONNECT_URI";
    private static final String SAMSUNG_CAMERA_PKG = "com.sec.android.app.camera";
    private static final String REQ_FILE = "oneos_wifi_qr.req";
    private static final String TMP_FILE = "oneos_wifi_qr.req.tmp";

    private OneOSWifiQr() {
    }

    public static void onStartActivity(Context who, Intent intent) {
        if (who == null || intent == null || !ACTION_WIFI_SETTINGS.equals(intent.getAction())) {
            return;
        }
        try {
            if (intent.hasExtra("DPP")) {
                String dpp = intent.getStringExtra("DPP");
                if (dpp != null && !dpp.isEmpty()) {
                    Uri uri = Uri.parse(dpp);
                    Intent probe = new Intent(ACTION_EASY_CONNECT, uri);
                    if (who.getPackageManager() != null && who.getPackageManager().resolveActivity(probe, 0) != null) {
                        intent.setAction(ACTION_EASY_CONNECT);
                        intent.setData(uri);
                        intent.removeExtra("DPP");
                        Log.i(TAG, "routed DPP Easy Connect QR to system handler");
                    }
                }
                return;
            }
            if (!intent.hasExtra("SSID") || !SAMSUNG_CAMERA_PKG.equals(who.getPackageName())) {
                return;
            }
            String ssid = intent.getStringExtra("SSID");
            if (ssid == null || ssid.isEmpty()) {
                return;
            }
            String password = intent.getStringExtra("PASSWORD");
            if (password == null) {
                password = "";
            }
            int authType = intent.getIntExtra("AUTH_TYPE", 0);
            boolean hidden = intent.getBooleanExtra("HIDDEN", false);

            Context ceCtx = who;
            if (who.isDeviceProtectedStorage()) {
                try {
                    Object ceObj = Context.class.getMethod("createCredentialProtectedStorageContext").invoke(who);
                    if (ceObj instanceof Context) {
                        ceCtx = (Context) ceObj;
                    }
                } catch (Throwable ignored) {
                }
            }
            File cacheDir = ceCtx.getCacheDir();
            if (cacheDir == null) {
                cacheDir = who.getCacheDir();
            }
            if (cacheDir == null) {
                return;
            }
            if (!cacheDir.isDirectory() && !cacheDir.mkdirs() && !cacheDir.isDirectory()) {
                return;
            }

            byte[] ssidBytes = ssid.getBytes(StandardCharsets.UTF_8);
            byte[] passBytes = password.getBytes(StandardCharsets.UTF_8);
            String payload = "ts=" + System.currentTimeMillis() + "\n"
                    + "auth=" + authType + "\n"
                    + "hidden=" + (hidden ? '1' : '0') + "\n"
                    + "ssid_hex=" + toHex(ssidBytes) + "\n"
                    + "pass_hex=" + toHex(passBytes) + "\n";

            File tmp = new File(cacheDir, TMP_FILE);
            File req = new File(cacheDir, REQ_FILE);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(payload.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                fos.getFD().sync();
            }
            if (!tmp.renameTo(req)) {
                tmp.delete();
                return;
            }
            Log.i(TAG, "queued Wi-Fi QR request auth=" + authType + " hidden=" + (hidden ? 1 : 0) + " ssidBytes=" + ssidBytes.length);
        } catch (Throwable t) {
            Log.w(TAG, "wifi qr hook failed", t);
        }
    }

    public static String toHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            int hi = (b >>> 4) & 0xF;
            int lo = b & 0xF;
            out[i * 2] = (char) (hi < 10 ? ('0' + hi) : ('a' + hi - 10));
            out[i * 2 + 1] = (char) (lo < 10 ? ('0' + lo) : ('a' + lo - 10));
        }
        return new String(out);
    }
}
