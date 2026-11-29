package com.android.server.wm;

import android.graphics.Rect;
import android.graphics.Region;
import android.os.SystemClock;
import android.view.DisplayInfo;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * HyperOS's back gesture from the screen edges on a Galaxy's touch panel (patches/hyperos_gesture_edge.py).
 *
 * HyperOS's launcher (com.miui.home) puts two windows on the screen edges, GestureStubLeft and
 * GestureStubRight, 20 dp wide (73 px of 1440 on the S26 Ultra), and takes a back swipe only when its first
 * position is within that distance of the screen edge. Xiaomi's panels report a finger on the edge with its
 * centre almost at 0. Samsung's reports the first position of the same swipe 66 to 85 px in (S26 Ultra,
 * getevent, 2026-11-28: three left swipes at 79, 85 and 66 px), so most swipes missed: "I have to reach the
 * very end".
 *
 * The launcher's own check cannot be widened from outside: with the strips' touchable region at 30 dp it got
 * the swipes and ignored those that began beyond its 73 px, and with its windows laid out 30 dp wide as well
 * (injected swipes: 30 and 72 px went back, 85 and 100 px did not, on both sides). So:
 *
 * <ul>
 * <li>widen(): the strips' touchable region is EDGE_DP (30 dp, 105 px there; Android's own back gesture uses
 * 24 to 48 dp) wide, so a touch that begins between the launcher's width and EDGE_DP goes to the strip and
 * not to the app under it;</li>
 * <li>onPointer(): a swipe that begins in that band and moves inwards by SWIPE_DP within SWIPE_MS, more
 * sideways than up or down, with one finger, is a Back key (down and up), sent once when the finger lifts.
 * Swipes that begin inside the launcher's own width are the launcher's, with its arrow, as before.</li>
 * </ul>
 *
 * Only the two windows with those titles. Never throws.
 */
public final class OneOSGestureEdge {
    private static final int EDGE_DP = 30;
    private static final int SWIPE_DP = 36;
    private static final long SWIPE_MS = 700;

    /** From the strips as widen() last saw them: the launcher's width, ours, the display's, the strips' top and bottom. */
    private static volatile int sInner;
    private static volatile int sEdge;
    private static volatile int sWidth;
    private static volatile int sTop;
    private static volatile int sBottom;
    private static volatile int sDensity;

    private static boolean sTracking;
    private static boolean sFromLeft;
    private static float sDownX;
    private static float sDownY;
    private static long sDownTime;

    private OneOSGestureEdge() {
    }

    public static void widen(Region out, CharSequence title, DisplayInfo info) {
        try {
            if (out == null || title == null || info == null || out.isEmpty()) {
                return;
            }
            String t = title.toString();
            boolean left = t.equals("GestureStubLeft");
            if (!left && !t.equals("GestureStubRight")) {
                return;
            }
            int width = info.logicalWidth;
            int edge = EDGE_DP * info.logicalDensityDpi / 160;
            if (width <= 0 || edge <= 0 || edge > width / 4) {
                return;
            }
            Rect b = out.getBounds();
            if (left) {
                if (b.left <= 0 && b.right < edge) {
                    sInner = b.right;
                    sEdge = edge;
                    sWidth = width;
                    sTop = b.top;
                    sBottom = b.bottom;
                    sDensity = info.logicalDensityDpi;
                    out.union(new Rect(0, b.top, edge, b.bottom));
                }
            } else if (b.right >= width && b.left > width - edge) {
                out.union(new Rect(width - edge, b.top, width, b.bottom));
            }
        } catch (Throwable ignored) {
            // the strip as the launcher made it
        }
    }

    /** Every pointer event of the default display (SystemGesturesPointerEventListener.onPointerEvent). */
    public static void onPointer(MotionEvent ev) {
        try {
            int inner = sInner;
            int edge = sEdge;
            int width = sWidth;
            if (ev == null || edge <= inner || width <= 0) {
                return;
            }
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                float x = ev.getX();
                float y = ev.getY();
                sTracking = false;
                if (y < sTop || y > sBottom) {
                    return;
                }
                if (x > inner && x <= edge) {
                    sFromLeft = true;
                } else if (x < width - inner && x >= width - edge) {
                    sFromLeft = false;
                } else {
                    return;
                }
                sTracking = true;
                sDownX = x;
                sDownY = y;
                sDownTime = ev.getEventTime();
            } else if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
                sTracking = false;
            } else if (action == MotionEvent.ACTION_UP && sTracking) {
                sTracking = false;
                float dx = sFromLeft ? ev.getX() - sDownX : sDownX - ev.getX();
                float dy = Math.abs(ev.getY() - sDownY);
                if (dx >= SWIPE_DP * sDensity / 160f && dx > dy && ev.getEventTime() - sDownTime <= SWIPE_MS) {
                    back();
                }
            }
        } catch (Throwable ignored) {
            sTracking = false;
        }
    }

    private static void back() throws Exception {
        Class<?> c = Class.forName("android.hardware.input.InputManagerGlobal");
        Object im = c.getMethod("getInstance").invoke(null);
        java.lang.reflect.Method inject = c.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
        long now = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent k = new KeyEvent(now, now, action, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    KeyEvent.FLAG_FROM_SYSTEM | KeyEvent.FLAG_VIRTUAL_HARD_KEY, InputDevice.SOURCE_KEYBOARD);
            inject.invoke(im, k, 0);
        }
    }
}
