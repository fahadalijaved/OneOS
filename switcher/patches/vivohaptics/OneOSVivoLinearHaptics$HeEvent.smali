.class final Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;
.super Ljava/lang/Object;
.source "OneOSVivoLinearHaptics.java"


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Lcom/android/server/vibrator/OneOSVivoLinearHaptics;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "HeEvent"
.end annotation


# instance fields
.field final continuous:Z

.field final curveI:[I

.field final curveT:[I

.field final dur:I

.field final freq:I

.field final intensity:I

.field final start:J


# direct methods
.method constructor <init>(JZIII[I[I)V
    .locals 2

    .line 331
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    const-wide/16 v0, 0x0

    .line 332
    invoke-static {v0, v1, p1, p2}, Ljava/lang/Math;->max(JJ)J

    move-result-wide p1

    iput-wide p1, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    .line 333
    iput-boolean p3, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->continuous:Z

    .line 334
    iput p4, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    .line 335
    iput p5, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->freq:I

    .line 336
    iput p6, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->dur:I

    .line 337
    iput-object p7, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    .line 338
    iput-object p8, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveI:[I

    return-void
.end method
