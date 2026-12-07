.class final Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;
.super Ljava/lang/Object;
.source "OneOSLinearHaptics.java"


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Lcom/android/server/vibrator/OneOSLinearHaptics;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "HeEvent"
.end annotation


# instance fields
.field final absStartMs:J

.field final continuous:Z

.field final curveInts:[I

.field final curveTimes:[I

.field final durationMs:I

.field final frequency:I

.field final intensity:I


# direct methods
.method constructor <init>(JZIII[I[I)V
    .locals 2

    .line 317
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    const-wide/16 v0, 0x0

    .line 318
    invoke-static {v0, v1, p1, p2}, Ljava/lang/Math;->max(JJ)J

    move-result-wide p1

    iput-wide p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    .line 319
    iput-boolean p3, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->continuous:Z

    .line 320
    iput p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    .line 321
    iput p5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->frequency:I

    .line 322
    iput p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->durationMs:I

    .line 323
    iput-object p7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveTimes:[I

    .line 324
    iput-object p8, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveInts:[I

    return-void
.end method
