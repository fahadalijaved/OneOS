.class final Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;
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
    name = "SehTierTask"
.end annotation


# instance fields
.field private final fallbackPrim:I

.field private final generation:J

.field private final hal:Lcom/android/server/vibrator/HalVibrator;

.field private final level:F

.field private final tier:I


# direct methods
.method constructor <init>(Lcom/android/server/vibrator/HalVibrator;JIIF)V
    .locals 0

    .line 195
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 196
    iput-object p1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    .line 197
    iput-wide p2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->generation:J

    .line 198
    iput p4, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->tier:I

    .line 199
    iput p5, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->fallbackPrim:I

    .line 200
    iput p6, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->level:F

    return-void
.end method


# virtual methods
.method public run()V
    .locals 4

    .line 205
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v0

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->generation:J

    cmp-long v0, v0, v2

    if-eqz v0, :cond_0

    goto :goto_0

    .line 208
    :cond_0
    iget v0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->tier:I

    iget v1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->level:F

    invoke-static {v0, v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smtryPlaySehTier(IF)Z

    move-result v0

    if-eqz v0, :cond_1

    goto :goto_0

    .line 211
    :cond_1
    iget-object v0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->hal:Lcom/android/server/vibrator/HalVibrator;

    if-eqz v0, :cond_2

    .line 212
    iget v1, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->fallbackPrim:I

    iget p0, p0, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;->level:F

    const-wide/16 v2, 0x20

    invoke-static {v0, v1, p0, v2, v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->-$$Nest$smplayComposeSingle(Lcom/android/server/vibrator/HalVibrator;IFJ)V

    :cond_2
    :goto_0
    return-void
.end method
