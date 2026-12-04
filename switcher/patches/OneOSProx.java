package com.android.server.display;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorManager;

/**
 * Proximity in calls from a Galaxy's touch-panel hover sensor (guest_prox_hover.py).
 *
 * A Galaxy without an IR proximity sensor (the A36) has only Samsung's "Hover Proximity Sensor"
 * (com.samsung.sensor.hover_proximity): 0 when nothing is near, 1 to 4 for a hand coming closer, 5 when the
 * top of the screen is covered. Held at the ear it stays at 5 but drops to 0 for about half a second roughly
 * once a second; One UI's own virtual proximity sensor filters that out, and AOSP's
 * DisplayPowerProximityStateController takes 0 for near and 5 for far: the screen flashed on and off in every
 * call. For that sensor near is level 3 or more and far must last a second; every other sensor keeps AOSP's
 * own test and 250 ms. The hover sensor is used only when the guest finds no proximity sensor of its own
 * (an IR sensor, the display config's, or the S24 FE/S24 Ultra sensor-HAL patch's android.sensor.proximity).
 */
public final class OneOSProx {
    static final String HOVER = "com.samsung.sensor.hover_proximity";
    static volatile boolean sHover;

    private OneOSProx() {
    }

    public static Sensor fallback(SensorManager manager, Sensor found) {
        if (found != null || manager == null) {
            return found;
        }
        for (Sensor sensor : manager.getSensorList(Sensor.TYPE_ALL)) {
            if (HOVER.equals(sensor.getStringType())) {
                return sensor;
            }
        }
        return null;
    }

    public static boolean positive(SensorEvent event, float threshold) {
        float value = event.values[0];
        if (event.sensor != null && HOVER.equals(event.sensor.getStringType())) {
            sHover = true;
            return value >= 3.0f;
        }
        sHover = false;
        return value >= 0.0f && value < threshold;
    }

    public static long negativeDelay() {
        return sHover ? 1000L : 250L;
    }
}
