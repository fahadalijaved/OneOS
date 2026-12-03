.class public final Lcom/android/internal/telephony/OneOSSignalGate;
.super Ljava/lang/Object;
.source "OneOSSignalGate.java"

# OneOS: fewer signal strength updates (OneOSSignalGate). Compiled from OneOSSignalGate.java (sha256 15c6f9bd2f0cd0e22c773fdd4bbd690abe288ff0406f05f564e42c33b61e61fd)
# with javac --release 17, d8 --min-api 31 and apktool d; do not edit, change the Java source and compile again.


# static fields
.field private static final OFF_MS:J = 0xea60L

.field private static final ON_MS:J = 0x2710L

.field private static final STATE:Ljava/util/WeakHashMap;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/WeakHashMap<",
            "Ljava/lang/Object;",
            "[J>;"
        }
    .end annotation
.end field

.field private static final STATS_MS:J = 0x927c0L

.field private static final TAG:Ljava/lang/String; = "OneOSSignalGate"

.field private static sDropped:J

.field private static sPassed:J

.field private static sPower:Landroid/os/PowerManager;

.field private static sPowerTried:Z

.field private static sStats:J


# direct methods
.method static constructor <clinit>()V
    .locals 1

    .line 24
    new-instance v0, Ljava/util/WeakHashMap;

    invoke-direct {v0}, Ljava/util/WeakHashMap;-><init>()V

    sput-object v0, Lcom/android/internal/telephony/OneOSSignalGate;->STATE:Ljava/util/WeakHashMap;

    return-void
.end method

.method private constructor <init>()V
    .locals 0

    .line 31
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method public static declared-synchronized drop(Ljava/lang/Object;Landroid/telephony/SignalStrength;)Z
    .locals 13

    const-string v0, "signal strength updates: passed "

    const-class v1, Lcom/android/internal/telephony/OneOSSignalGate;

    monitor-enter v1

    const/4 v2, 0x0

    if-nez p1, :cond_0

    .line 38
    monitor-exit v1

    return v2

    .line 40
    :cond_0
    :try_start_0
    invoke-virtual {p1}, Landroid/telephony/SignalStrength;->getLevel()I

    move-result v3

    int-to-long v3, v3

    invoke-virtual {p1}, Landroid/telephony/SignalStrength;->getCellSignalStrengths()Ljava/util/List;

    move-result-object p1

    invoke-interface {p1}, Ljava/util/List;->size()I

    move-result p1

    int-to-long v5, p1

    const-wide/16 v7, 0x10

    mul-long/2addr v5, v7

    add-long/2addr v3, v5

    .line 41
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v5

    .line 42
    sget-object p1, Lcom/android/internal/telephony/OneOSSignalGate;->STATE:Ljava/util/WeakHashMap;

    invoke-virtual {p1, p0}, Ljava/util/WeakHashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v7

    check-cast v7, [J

    const/4 v8, 0x1

    if-eqz v7, :cond_2

    .line 43
    aget-wide v9, v7, v2

    cmp-long v9, v9, v3

    if-nez v9, :cond_2

    aget-wide v9, v7, v8

    sub-long v9, v5, v9

    invoke-static {}, Lcom/android/internal/telephony/OneOSSignalGate;->interactive()Z

    move-result v7

    if-eqz v7, :cond_1

    const-wide/16 v11, 0x2710

    goto :goto_0

    :cond_1
    const-wide/32 v11, 0xea60

    :goto_0
    cmp-long v7, v9, v11

    if-gez v7, :cond_2

    move v7, v8

    goto :goto_1

    :cond_2
    move v7, v2

    :goto_1
    const-wide/16 v9, 0x1

    if-eqz v7, :cond_3

    .line 45
    sget-wide p0, Lcom/android/internal/telephony/OneOSSignalGate;->sDropped:J

    add-long/2addr p0, v9

    sput-wide p0, Lcom/android/internal/telephony/OneOSSignalGate;->sDropped:J

    goto :goto_2

    :cond_3
    const/4 v11, 0x2

    .line 47
    new-array v11, v11, [J

    aput-wide v3, v11, v2

    aput-wide v5, v11, v8

    invoke-virtual {p1, p0, v11}, Ljava/util/WeakHashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;

    .line 48
    sget-wide p0, Lcom/android/internal/telephony/OneOSSignalGate;->sPassed:J

    add-long/2addr p0, v9

    sput-wide p0, Lcom/android/internal/telephony/OneOSSignalGate;->sPassed:J

    .line 50
    :goto_2
    sget-wide p0, Lcom/android/internal/telephony/OneOSSignalGate;->sStats:J

    sub-long p0, v5, p0

    const-wide/32 v3, 0x927c0

    cmp-long p0, p0, v3

    if-ltz p0, :cond_4

    .line 51
    sput-wide v5, Lcom/android/internal/telephony/OneOSSignalGate;->sStats:J

    .line 52
    const-string p0, "OneOSSignalGate"

    sget-wide v3, Lcom/android/internal/telephony/OneOSSignalGate;->sPassed:J

    sget-wide v5, Lcom/android/internal/telephony/OneOSSignalGate;->sDropped:J

    new-instance p1, Ljava/lang/StringBuilder;

    invoke-direct {p1, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {p1, v3, v4}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    const-string v0, ", skipped "

    invoke-virtual {p1, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {p1, v5, v6}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    invoke-virtual {p1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    invoke-static {p0, p1}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_0
    .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 54
    :cond_4
    monitor-exit v1

    return v7

    :catchall_0
    move-exception p0

    :try_start_1
    monitor-exit v1
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0

    .line 56
    :catch_0
    monitor-exit v1

    return v2
.end method

.method private static interactive()Z
    .locals 6

    .line 61
    sget-boolean v0, Lcom/android/internal/telephony/OneOSSignalGate;->sPowerTried:Z

    const/4 v1, 0x0

    const/4 v2, 0x1

    if-nez v0, :cond_0

    .line 62
    sput-boolean v2, Lcom/android/internal/telephony/OneOSSignalGate;->sPowerTried:Z

    const/4 v0, 0x0

    .line 64
    :try_start_0
    const-string v3, "android.app.ActivityThread"

    invoke-static {v3}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v3

    const-string v4, "currentApplication"

    new-array v5, v1, [Ljava/lang/Class;

    invoke-virtual {v3, v4, v0}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v3

    invoke-virtual {v3, v0, v0}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v3

    .line 65
    instance-of v4, v3, Landroid/content/Context;

    if-eqz v4, :cond_0

    .line 66
    check-cast v3, Landroid/content/Context;

    const-class v4, Landroid/os/PowerManager;

    invoke-virtual {v3, v4}, Landroid/content/Context;->getSystemService(Ljava/lang/Class;)Ljava/lang/Object;

    move-result-object v3

    check-cast v3, Landroid/os/PowerManager;

    sput-object v3, Lcom/android/internal/telephony/OneOSSignalGate;->sPower:Landroid/os/PowerManager;
    :try_end_0
    .catch Ljava/lang/ReflectiveOperationException; {:try_start_0 .. :try_end_0} :catch_0
    .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0

    goto :goto_0

    .line 69
    :catch_0
    sput-object v0, Lcom/android/internal/telephony/OneOSSignalGate;->sPower:Landroid/os/PowerManager;

    .line 72
    :cond_0
    :goto_0
    sget-object v0, Lcom/android/internal/telephony/OneOSSignalGate;->sPower:Landroid/os/PowerManager;

    if-eqz v0, :cond_1

    invoke-virtual {v0}, Landroid/os/PowerManager;->isInteractive()Z

    move-result v0

    if-eqz v0, :cond_2

    :cond_1
    move v1, v2

    :cond_2
    return v1
.end method
