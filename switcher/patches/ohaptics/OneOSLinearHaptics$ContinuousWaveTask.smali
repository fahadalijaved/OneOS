.class final Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;
.super Ljava/lang/Object;
.source "OneOSLinearHaptics.java"

# interfaces
.implements Ljava/lang/Runnable;


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Lcom/android/server/vibrator/OneOSLinearHaptics;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "ContinuousWaveTask"
.end annotation


# instance fields
.field private final baseScale:F

.field private final curveInts:[I

.field private final curveTimes:[I

.field private final durationMs:J

.field private final frequency:I

.field private final generation:J

.field private final hal:Lcom/android/server/vibrator/HalVibrator;


# direct methods
.method constructor <init>(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V
    .locals 0

    .line 227
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 228
    iput-object p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    .line 229
    iput-wide p2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->generation:J

    .line 230
    iput-wide p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->durationMs:J

    .line 231
    iput p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->baseScale:F

    .line 232
    iput p7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->frequency:I

    .line 233
    iput-object p8, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->curveTimes:[I

    .line 234
    iput-object p9, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->curveInts:[I

    return-void
.end method


# virtual methods
.method public run()V
    .locals 11

    .line 239
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v0

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    iget-wide v3, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->generation:J

    cmp-long v0, v0, v3

    if-nez v0, :cond_1

    iget-object v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    if-nez v2, :cond_0

    goto :goto_0

    .line 242
    :cond_0
    iget-wide v5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->durationMs:J

    iget v7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->baseScale:F

    iget v8, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->frequency:I

    iget-object v9, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->curveTimes:[I

    iget-object v10, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;->curveInts:[I

    invoke-static/range {v2 .. v10}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smplayContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V

    :cond_1
    :goto_0
    return-void
.end method
