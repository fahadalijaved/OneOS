.class final Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;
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
    name = "RhythmicTask"
.end annotation


# instance fields
.field private final deadlineMs:J

.field private final delays:[I

.field private final fallbackMs:J

.field private final generation:J

.field private final hal:Lcom/android/server/vibrator/HalVibrator;

.field private final periodMs:J

.field private final prims:[I

.field private final weights:[F


# direct methods
.method constructor <init>(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V
    .locals 0

    .line 283
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 284
    iput-object p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    .line 285
    iput-wide p2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->generation:J

    .line 286
    iput-wide p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->deadlineMs:J

    .line 287
    iput-wide p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->periodMs:J

    .line 288
    iput-object p8, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->prims:[I

    .line 289
    iput-object p9, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->weights:[F

    .line 290
    iput-object p10, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->delays:[I

    .line 291
    iput-wide p11, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->fallbackMs:J

    return-void
.end method


# virtual methods
.method public run()V
    .locals 10

    .line 296
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    .line 297
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v2

    invoke-virtual {v2}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v2

    iget-wide v4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->generation:J

    cmp-long v2, v2, v4

    if-nez v2, :cond_1

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->deadlineMs:J

    cmp-long v0, v0, v2

    if-ltz v0, :cond_0

    goto :goto_0

    .line 300
    :cond_0
    iget-object v1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    iget-object v4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->prims:[I

    iget-object v5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->weights:[F

    iget-object v6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->delays:[I

    iget-wide v7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->fallbackMs:J

    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsCurrentScale()F

    move-result v9

    const-wide/16 v2, 0x0

    invoke-static/range {v1 .. v9}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smplayBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    .line 301
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->periodMs:J

    add-long/2addr v0, v2

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->deadlineMs:J

    cmp-long v0, v0, v2

    if-gez v0, :cond_1

    .line 302
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smgetHandler()Landroid/os/Handler;

    move-result-object v0

    iget-wide v1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->periodMs:J

    invoke-virtual {v0, p0, v1, v2}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    :cond_1
    :goto_0
    return-void
.end method
