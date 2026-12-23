package android.os;

import android.content.pm.ApplicationInfo;
import android.util.Log;

/**
 * Per-process Oplus/HeyTap brand and model spoof inside isolated target processes.
 *
 * Keeps global ro.product.brand=samsung intact for GMS/Play Integrity, Samsung Camera,
 * Samsung IMS, and One UI return, while letting isolated HeyTap account/cloud/MSP
 * processes pass BrandEnvActivity and report OPPO CPH2841.
 *
 * NOTE: Must NOT contain a static initializer (&lt;clinit&gt;), because SystemProperties.get
 * reads {@link #sActive} very early during Zygote initialization.
 */
public final class OneOSOplusBrand {
    public static volatile boolean sActive;

    private static final String TAG = "OneOSOplusBrand";
    private static final String BRAND = "OPPO";
    private static final String MANUFACTURER = "OPPO";
    private static final String MODEL = "CPH2841";
    private static final String PRODUCT = "CPH2841IN";

    private OneOSOplusBrand() {
    }

    public static boolean isTargetPackage(String pkg) {
        if (pkg == null) {
            return false;
        }
        switch (pkg) {
            case "com.oplus.account":
            case "com.oplus.vip":
            case "com.heytap.htms":
            case "com.heytap.cloud":
            case "com.heytap.usercenter":
            case "com.oplus.member":
            case "com.oplus.ocloud":
            case "com.heytap.ocloud":
                return true;
            default:
                return false;
        }
    }

    public static void maybeActivate(ApplicationInfo appInfo) {
        if (appInfo == null || !isTargetPackage(appInfo.packageName)) {
            return;
        }
        sActive = true;
        try {
            Build.BRAND = BRAND;
            Build.MANUFACTURER = MANUFACTURER;
            Build.MODEL = MODEL;
            Build.PRODUCT = PRODUCT;
            Build.BRAND_FOR_ATTESTATION = BRAND;
            Build.MANUFACTURER_FOR_ATTESTATION = MANUFACTURER;
            Build.MODEL_FOR_ATTESTATION = MODEL;
            Build.PRODUCT_FOR_ATTESTATION = PRODUCT;
        } catch (Throwable t) {
            Log.w(TAG, "Build spoof failed for " + appInfo.packageName, t);
        }
        Log.i(TAG, "Spoofed " + BRAND + "/" + MODEL + " for " + appInfo.packageName);
    }

    public static String getProp(String key) {
        if (key == null) {
            return null;
        }
        switch (key) {
            case "ro.product.brand":
            case "ro.product.system.brand":
            case "ro.product.vendor.brand":
            case "ro.product.odm.brand":
            case "ro.product.product.brand":
            case "ro.product.system_ext.brand":
            case "ro.product.bootimage.brand":
            case "ro.product.brand_for_attestation":
            case "ro.product.vendor.brand_for_attestation":
            case "ro.vendor.oplus.brand":
                return BRAND;
            case "ro.product.manufacturer":
            case "ro.product.system.manufacturer":
            case "ro.product.vendor.manufacturer":
            case "ro.product.odm.manufacturer":
            case "ro.product.product.manufacturer":
            case "ro.product.system_ext.manufacturer":
            case "ro.product.bootimage.manufacturer":
            case "ro.product.manufacturer_for_attestation":
            case "ro.product.vendor.manufacturer_for_attestation":
                return MANUFACTURER;
            case "ro.product.model":
            case "ro.product.system.model":
            case "ro.product.vendor.model":
            case "ro.product.odm.model":
            case "ro.product.product.model":
            case "ro.product.system_ext.model":
            case "ro.product.bootimage.model":
            case "ro.product.model_for_attestation":
            case "ro.product.vendor.model_for_attestation":
                return MODEL;
            case "ro.product.name":
            case "ro.product.system.name":
            case "ro.product.vendor.name":
            case "ro.product.odm.name":
            case "ro.product.product.name":
            case "ro.product.system_ext.name":
            case "ro.product.bootimage.name":
                return PRODUCT;
            default:
                return null;
        }
    }
}
