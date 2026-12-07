.class public final Lcom/android/server/display/OneOSProx;
.super Ljava/lang/Object;
.source "OneOSProx.java"

# OneOS: proximity from Samsung's hover sensor (OneOSProx). Compiled from OneOSProx.java (sha256 961b2f2ffa351d9d6b13d66407b49be68b0f93e5b52079179cd24bf14e898a01)
# with javac --release 17, d8 --min-api 31 and apktool d; do not edit, change the Java source and compile again.


# static fields
.field static final HOVER:Ljava/lang/String; = "com.samsung.sensor.hover_proximity"

.field static volatile sHover:Z


# direct methods
.method private constructor <init>()V
    .locals 0

    .line 23
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method public static fallback(Landroid/hardware/SensorManager;Landroid/hardware/Sensor;)Landroid/hardware/Sensor;
    .locals 2

    if-nez p1, :cond_3

    if-nez p0, :cond_0

    goto :goto_0

    :cond_0
    const/4 p1, -0x1

    .line 30
    invoke-virtual {p0, p1}, Landroid/hardware/SensorManager;->getSensorList(I)Ljava/util/List;

    move-result-object p0

    invoke-interface {p0}, Ljava/util/List;->iterator()Ljava/util/Iterator;

    move-result-object p0

    :cond_1
    invoke-interface {p0}, Ljava/util/Iterator;->hasNext()Z

    move-result p1

    if-eqz p1, :cond_2

    invoke-interface {p0}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    move-result-object p1

    check-cast p1, Landroid/hardware/Sensor;

    .line 31
    const-string v0, "com.samsung.sensor.hover_proximity"

    invoke-virtual {p1}, Landroid/hardware/Sensor;->getStringType()Ljava/lang/String;

    move-result-object v1

    invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v0

    if-eqz v0, :cond_1

    return-object p1

    :cond_2
    const/4 p0, 0x0

    return-object p0

    :cond_3
    :goto_0
    return-object p1
.end method

.method public static negativeDelay()J
    .locals 2

    .line 49
    sget-boolean v0, Lcom/android/server/display/OneOSProx;->sHover:Z

    if-eqz v0, :cond_0

    const-wide/16 v0, 0x3e8

    return-wide v0

    :cond_0
    const-wide/16 v0, 0xfa

    return-wide v0
.end method

.method public static positive(Landroid/hardware/SensorEvent;F)Z
    .locals 4

    .line 39
    iget-object v0, p0, Landroid/hardware/SensorEvent;->values:[F

    const/4 v1, 0x0

    aget v0, v0, v1

    .line 40
    iget-object v2, p0, Landroid/hardware/SensorEvent;->sensor:Landroid/hardware/Sensor;

    const/4 v3, 0x1

    if-eqz v2, :cond_1

    iget-object p0, p0, Landroid/hardware/SensorEvent;->sensor:Landroid/hardware/Sensor;

    invoke-virtual {p0}, Landroid/hardware/Sensor;->getStringType()Ljava/lang/String;

    move-result-object p0

    const-string v2, "com.samsung.sensor.hover_proximity"

    invoke-virtual {v2, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result p0

    if-eqz p0, :cond_1

    .line 41
    sput-boolean v3, Lcom/android/server/display/OneOSProx;->sHover:Z

    const/high16 p0, 0x40400000    # 3.0f

    cmpl-float p0, v0, p0

    if-ltz p0, :cond_0

    return v3

    :cond_0
    return v1

    .line 44
    :cond_1
    sput-boolean v1, Lcom/android/server/display/OneOSProx;->sHover:Z

    const/4 p0, 0x0

    cmpl-float p0, v0, p0

    if-ltz p0, :cond_2

    cmpg-float p0, v0, p1

    if-gez p0, :cond_2

    return v3

    :cond_2
    return v1
.end method
