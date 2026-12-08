.class final Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;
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
    name = "BeatTask"
.end annotation


# instance fields
.field private final delays:[I

.field private final fallbackMs:J

.field private final generation:J

.field private final hal:Lcom/android/server/vibrator/HalVibrator;

.field private final prims:[I

.field private final scale:F

.field private final weights:[F


# direct methods
.method constructor <init>(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V
    .locals 0

    .line 169
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 170
    iput-object p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    .line 171
    iput-wide p2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->generation:J

    .line 172
    iput-object p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->prims:[I

    .line 173
    iput-object p5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->weights:[F

    .line 174
    iput-object p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->delays:[I

    .line 175
    iput-wide p7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->fallbackMs:J

    .line 176
    iput p9, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->scale:F

    return-void
.end method


# virtual methods
.method public run()V
    .locals 10

    .line 181
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v0

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->generation:J

    cmp-long v0, v0, v2

    if-eqz v0, :cond_0

    return-void

    .line 184
    :cond_0
    iget-object v1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    iget-object v4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->prims:[I

    iget-object v5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->weights:[F

    iget-object v6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->delays:[I

    iget-wide v7, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->fallbackMs:J

    iget v9, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;->scale:F

    const-wide/16 v2, 0x0

    invoke-static/range {v1 .. v9}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smplayBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    return-void
.end method
