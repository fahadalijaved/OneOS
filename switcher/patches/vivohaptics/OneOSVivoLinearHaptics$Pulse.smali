.class final Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;
.super Ljava/lang/Object;
.source "OneOSVivoLinearHaptics.java"

# interfaces
.implements Ljava/lang/Runnable;


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Lcom/android/server/vibrator/OneOSVivoLinearHaptics;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "Pulse"
.end annotation


# instance fields
.field private final amp:I

.field private final gen:J

.field private final sep:I


# direct methods
.method constructor <init>(JII)V
    .locals 0

    .line 302
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    .line 303
    iput-wide p1, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->gen:J

    .line 304
    iput p3, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->sep:I

    .line 305
    iput p4, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->amp:I

    return-void
.end method


# virtual methods
.method public run()V
    .locals 4

    .line 310
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->-$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;

    move-result-object v0

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    iget-wide v2, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->gen:J

    cmp-long v0, v0, v2

    if-nez v0, :cond_0

    .line 311
    iget v0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->sep:I

    iget p0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;->amp:I

    invoke-static {v0, p0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->-$$Nest$smsehPerform(II)Z

    :cond_0
    return-void
.end method
