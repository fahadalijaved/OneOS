package com.android.server.vibrator;
public interface HalVibrator {
    android.os.VibratorInfo getInfo();
    boolean isVibrating();
    boolean off();
    long on(long a, long b, long c);
    long on(long a, long b, android.os.vibrator.PrimitiveSegment[] s);
    boolean setAmplitude(float f);
    default void linearMotorVibratorOff() {}
    default void linearMotorVibratorOn(int a, int b, boolean c, long d) {}
    default void linearMotorVibratorSetVmax(int a) {}
    default int richtapPerformEffect(int a, byte b, long c, long d) { return 0; }
    default void richtapPerformEnvelope(int[] a, boolean b, int c, long d, long e) {}
    default void richtapPerformHe(int a, int b, int c, int d, int[] e, long f, long g) {}
    default void richtapSetAmplitude(int a) {}
    default void richtapStop() {}
}
