.class final Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;
.super Ljava/lang/Object;
.source "OneOSLinearHaptics.java"


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Lcom/android/server/vibrator/OneOSLinearHaptics;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "Beat"
.end annotation


# instance fields
.field final delayFromStartMs:J

.field final delays:[I

.field final fallbackMs:J

.field final prims:[I

.field final weights:[F


# direct methods
.method constructor <init>(J[I[F[IJ)V
    .locals 0

    .line 150
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 151
    iput-wide p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delayFromStartMs:J

    .line 152
    iput-object p3, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->prims:[I

    .line 153
    iput-object p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->weights:[F

    .line 154
    iput-object p5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delays:[I

    .line 155
    iput-wide p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->fallbackMs:J

    return-void
.end method
