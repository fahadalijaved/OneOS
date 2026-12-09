package com.android.server;

import java.io.FileInputStream;
import java.io.IOException;

/**
 * HyperOS's quick charge type and max wattage on a Galaxy (patches/miui_quick_charge.py).
 *
 * MiuiBatteryServiceImpl asks Xiaomi's charger service (miui.util.IMiCharge, vendor.xiaomi.hardware.micharge)
 * for the quick charge type and max wattage that SystemUI's charging animation and the "Super charging" /
 * "60W Max" / "45W Max" text go by. A Galaxy has no such service, so the answer is empty and every charger
 * was a plain one (owner's A36, HyperOS 4 Global, 11-20: 45 W Super Fast Charging, no animation). Furthermore
 * Samsung never sends Xiaomi's POWER_SUPPLY_QUICK_CHARGE_TYPE uevent, so MiuiBatteryServiceImpl$9 only polled
 * getQuickChargeType() if mQuickChargeDelay was already set. When the service gives nothing, this answers from
 * Samsung's own nodes in /sys/class/power_supply/battery:
 * <ul>
 * <li>Super Fast Charging 3.0 (hv_charger_status 5): quick charge type 4, max wattage 60</li>
 * <li>Super Fast Charging 2.0 (hv_charger_status 4): quick charge type 4, max wattage 45</li>
 * <li>Super Fast Charging 1.0 (hv_charger_status 3, APDO, or direct_charging_status 1): type 3, max wattage 25</li>
 * <li>Fast charging (hv_charger_status 1/2, HV, AFC, QC, PDIC, or charge_type Fast): type 1, max wattage 15</li>
 * <li>Otherwise what the service said (or "0" / "-1" when unplugged)</li>
 * </ul>
 * Never throws.
 */
public final class OneOSMiCharge {
    private static final String BATTERY = "/sys/class/power_supply/battery/";
    private static volatile int sLastType = -1;
    private static volatile int sLastPower = -1;

    private OneOSMiCharge() {
    }

    /** The service's answer when it has one (a number above 0), else Samsung's charger as Xiaomi's type. */
    public static String quickChargeType(String fromService) {
        try {
            if (isPositiveNumber(fromService)) {
                return fromService;
            }
            if (fromService != null && !fromService.trim().isEmpty()) {
                return fromService;
            }
            String status = read(BATTERY + "status");
            if (status == null || !(status.equalsIgnoreCase("Charging") || status.equalsIgnoreCase("Full"))) {
                return fromService;
            }
            String hv = read(BATTERY + "hv_charger_status");
            if ("4".equals(hv) || "5".equals(hv)) {
                return "4";
            }
            if ("3".equals(hv)) {
                return "3";
            }
            String type = read(BATTERY + "charging_type");
            String t = type == null ? "" : type.toUpperCase(java.util.Locale.ROOT);
            if (t.contains("APDO") || "1".equals(read(BATTERY + "direct_charging_status"))) {
                return "3";
            }
            if ("1".equals(hv) || "2".equals(hv) || t.contains("HV") || t.contains("AFC")
                    || t.contains("QC") || t.contains("PDIC")
                    || "Fast".equalsIgnoreCase(read(BATTERY + "charge_type"))) {
                return "1";
            }
            return fromService;
        } catch (Throwable e) {
            return fromService;
        }
    }

    /** The service's max wattage when it has one (> 0), else Samsung's charger wattage (60/45/25/15). */
    public static String chargingPowerMax(String fromService) {
        try {
            if (isPositiveNumber(fromService)) {
                return fromService;
            }
            if (fromService != null && !fromService.trim().isEmpty()) {
                return fromService;
            }
            String status = read(BATTERY + "status");
            if (status == null || !(status.equalsIgnoreCase("Charging") || status.equalsIgnoreCase("Full"))) {
                return fromService;
            }
            String hv = read(BATTERY + "hv_charger_status");
            if ("5".equals(hv)) {
                return "60";
            }
            if ("4".equals(hv)) {
                return "45";
            }
            if ("3".equals(hv)) {
                return "25";
            }
            String type = read(BATTERY + "charging_type");
            String t = type == null ? "" : type.toUpperCase(java.util.Locale.ROOT);
            if (t.contains("APDO") || "1".equals(read(BATTERY + "direct_charging_status"))) {
                return "25";
            }
            if ("1".equals(hv) || "2".equals(hv) || t.contains("HV") || t.contains("AFC")
                    || t.contains("QC") || t.contains("PDIC")
                    || "Fast".equalsIgnoreCase(read(BATTERY + "charge_type"))) {
                return "15";
            }
            return fromService;
        } catch (Throwable e) {
            return fromService;
        }
    }

    /**
     * Polled on ACTION_BATTERY_CHANGED because Samsung emits no Xiaomi quick_charge_type uevent:
     * returns 0..4 when type or max wattage changed and should be broadcast, or -1 if unchanged.
     */
    public static int pollQuickChargeType(int plugType) {
        try {
            if (plugType <= 0) {
                if (sLastType <= 0) {
                    sLastType = 0;
                    sLastPower = -1;
                    return -1;
                }
                sLastType = 0;
                sLastPower = -1;
                return 0;
            }
            int type = parseOrDefault(quickChargeType(null), 0);
            int power = parseOrDefault(chargingPowerMax(null), -1);
            if (type != sLastType || power != sLastPower) {
                sLastType = type;
                sLastPower = power;
                return type;
            }
            return -1;
        } catch (Throwable e) {
            return -1;
        }
    }

    private static boolean isPositiveNumber(String value) {
        if (value == null) {
            return false;
        }
        String s = value.trim();
        if (s.isEmpty()) {
            return false;
        }
        try {
            return Integer.parseInt(s) > 0;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private static int parseOrDefault(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String read(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] b = new byte[64];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, java.nio.charset.StandardCharsets.US_ASCII).trim();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
