.class final Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;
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
    name = "AmpTask"
.end annotation


# instance fields
.field private final amp:F

.field private final generation:J

.field private final hal:Lcom/android/server/vibrator/HalVibrator;


# direct methods
.method constructor <init>(Lcom/android/server/vibrator/HalVibrator;JF)V
    .locals 0

    .line 251
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 252
    iput-object p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    .line 253
    iput-wide p2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->generation:J

    .line 254
    iput p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->amp:F

    return-void
.end method


# virtual methods
.method public run()V
    .locals 4

    .line 259
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v0

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->generation:J

    cmp-long v0, v0, v2

    if-nez v0, :cond_1

    iget-object v0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    if-nez v0, :cond_0

    goto :goto_0

    .line 263
    :cond_0
    :try_start_0
    invoke-interface {v0}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object v0

    if-eqz v0, :cond_1

    const-wide/16 v1, 0x4

    .line 264
    invoke-virtual {v0, v1, v2}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v0

    if-eqz v0, :cond_1

    .line 265
    iget-object v0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    iget p0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;->amp:F

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smclampActiveAmp(F)F

    move-result p0

    invoke-interface {v0, p0}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :catchall_0
    :cond_1
    :goto_0
    return-void
.end method
