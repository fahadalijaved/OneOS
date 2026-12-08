.class Lcom/android/server/vibrator/OneOSLinearHaptics$1;
.super Ljava/lang/Object;
.source "OneOSLinearHaptics.java"

# interfaces
.implements Ljava/util/Comparator;


# annotations
.annotation system Ldalvik/annotation/EnclosingMethod;
    value = Lcom/android/server/vibrator/OneOSLinearHaptics;->playHePattern(Lcom/android/server/vibrator/HalVibrator;IIII[I)V
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x0
    name = null
.end annotation

.annotation system Ldalvik/annotation/Signature;
    value = {
        "Ljava/lang/Object;",
        "Ljava/util/Comparator<",
        "Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;",
        ">;"
    }
.end annotation


# direct methods
.method constructor <init>()V
    .locals 0

    .line 943
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method public compare(Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;)I
    .locals 2

    .line 946
    iget-wide p0, p1, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    iget-wide v0, p2, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    invoke-static {p0, p1, v0, v1}, Ljava/lang/Long;->compare(JJ)I

    move-result p0

    return p0
.end method

.method public bridge synthetic compare(Ljava/lang/Object;Ljava/lang/Object;)I
    .locals 0
    .annotation system Ldalvik/annotation/MethodParameters;
        accessFlags = {
            0x1000,
            0x1000
        }
        names = {
            null,
            null
        }
    .end annotation

    .line 943
    check-cast p1, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    check-cast p2, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    invoke-virtual {p0, p1, p2}, Lcom/android/server/vibrator/OneOSLinearHaptics$1;->compare(Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;)I

    move-result p0

    return p0
.end method
