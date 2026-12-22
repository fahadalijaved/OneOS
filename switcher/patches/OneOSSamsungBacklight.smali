.class public final Lcom/android/server/lights/OneOSSamsungBacklight;
.super Ljava/lang/Object;
.source "OneOSSamsungBacklight.java"


# static fields
.field private static final CANDIDATES:[Ljava/lang/String;

.field private static final PROP:Ljava/lang/String; = "persist.sys.phh.samsung_backlight"

.field private static sBrightnessPath:Ljava/lang/String;

.field private static sMaxBrightness:I

.field private static volatile sProbed:Z


# direct methods
.method static constructor <clinit>()V
    .locals 3

    .line 18
    const/4 v0, 0x2

    new-array v0, v0, [Ljava/lang/String;

    const/4 v1, 0x0

    const-string v2, "/sys/class/backlight/panel0-backlight"

    aput-object v2, v0, v1

    const/4 v1, 0x1

    const-string v2, "/sys/class/backlight/panel"

    aput-object v2, v0, v1

    sput-object v0, Lcom/android/server/lights/OneOSSamsungBacklight;->CANDIDATES:[Ljava/lang/String;

    return-void
.end method

.method private constructor <init>()V
    .locals 0

    .line 27
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method private static ensureProbed()V
    .locals 8

    .line 30
    sget-boolean v0, Lcom/android/server/lights/OneOSSamsungBacklight;->sProbed:Z

    if-eqz v0, :cond_0

    return-void

    .line 31
    :cond_0
    const-class v0, Lcom/android/server/lights/OneOSSamsungBacklight;

    monitor-enter v0

    .line 32
    :try_start_0
    sget-boolean v1, Lcom/android/server/lights/OneOSSamsungBacklight;->sProbed:Z

    if-eqz v1, :cond_1

    monitor-exit v0

    return-void

    .line 33
    :cond_1
    sget-object v1, Lcom/android/server/lights/OneOSSamsungBacklight;->CANDIDATES:[Ljava/lang/String;

    array-length v2, v1

    const/4 v3, 0x0

    :goto_0
    if-ge v3, v2, :cond_4

    aget-object v4, v1, v3

    .line 34
    new-instance v5, Ljava/io/File;

    const-string v6, "max_brightness"

    invoke-direct {v5, v4, v6}, Ljava/io/File;-><init>(Ljava/lang/String;Ljava/lang/String;)V

    .line 35
    new-instance v6, Ljava/io/File;

    const-string v7, "brightness"

    invoke-direct {v6, v4, v7}, Ljava/io/File;-><init>(Ljava/lang/String;Ljava/lang/String;)V

    .line 36
    invoke-virtual {v5}, Ljava/io/File;->isFile()Z

    move-result v4

    if-eqz v4, :cond_3

    invoke-virtual {v6}, Ljava/io/File;->exists()Z

    move-result v4

    if-nez v4, :cond_2

    goto :goto_1

    .line 37
    :cond_2
    invoke-static {v5}, Lcom/android/server/lights/OneOSSamsungBacklight;->readInt(Ljava/io/File;)I

    move-result v4

    .line 38
    const/16 v5, 0xff

    if-le v4, v5, :cond_3

    .line 39
    invoke-virtual {v6}, Ljava/io/File;->getPath()Ljava/lang/String;

    move-result-object v1

    sput-object v1, Lcom/android/server/lights/OneOSSamsungBacklight;->sBrightnessPath:Ljava/lang/String;

    .line 40
    sput v4, Lcom/android/server/lights/OneOSSamsungBacklight;->sMaxBrightness:I

    .line 41
    goto :goto_2

    .line 33
    :cond_3
    :goto_1
    add-int/lit8 v3, v3, 0x1

    goto :goto_0

    .line 44
    :cond_4
    :goto_2
    const/4 v1, 0x1

    sput-boolean v1, Lcom/android/server/lights/OneOSSamsungBacklight;->sProbed:Z

    .line 45
    monitor-exit v0

    .line 46
    return-void

    .line 45
    :catchall_0
    move-exception v1

    monitor-exit v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    throw v1
.end method

.method private static readInt(Ljava/io/File;)I
    .locals 5

    .line 49
    const/4 v0, 0x0

    :try_start_0
    new-instance v1, Ljava/io/FileInputStream;

    invoke-direct {v1, p0}, Ljava/io/FileInputStream;-><init>(Ljava/io/File;)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_2

    .line 50
    const/16 p0, 0x20

    :try_start_1
    new-array p0, p0, [B

    .line 51
    invoke-virtual {v1, p0}, Ljava/io/FileInputStream;->read([B)I

    move-result v2
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 52
    if-gtz v2, :cond_0

    .line 54
    :try_start_2
    invoke-virtual {v1}, Ljava/io/FileInputStream;->close()V
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_2

    .line 52
    return v0

    .line 53
    :cond_0
    :try_start_3
    new-instance v3, Ljava/lang/String;

    sget-object v4, Ljava/nio/charset/StandardCharsets;->US_ASCII:Ljava/nio/charset/Charset;

    invoke-direct {v3, p0, v0, v2, v4}, Ljava/lang/String;-><init>([BIILjava/nio/charset/Charset;)V

    invoke-virtual {v3}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object p0

    invoke-static {p0}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I

    move-result p0
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    .line 54
    :try_start_4
    invoke-virtual {v1}, Ljava/io/FileInputStream;->close()V
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_2

    .line 53
    return p0

    .line 49
    :catchall_0
    move-exception p0

    :try_start_5
    invoke-virtual {v1}, Ljava/io/FileInputStream;->close()V
    :try_end_5
    .catchall {:try_start_5 .. :try_end_5} :catchall_1

    goto :goto_0

    :catchall_1
    move-exception v1

    :try_start_6
    invoke-virtual {p0, v1}, Ljava/lang/Throwable;->addSuppressed(Ljava/lang/Throwable;)V

    :goto_0
    throw p0
    :try_end_6
    .catchall {:try_start_6 .. :try_end_6} :catchall_2

    .line 54
    :catchall_2
    move-exception p0

    .line 55
    return v0
.end method

.method public static trySet(IF)Z
    .locals 4

    .line 60
    const/4 v0, 0x0

    if-eqz p0, :cond_0

    return v0

    .line 61
    :cond_0
    const-string p0, "persist.sys.phh.samsung_backlight"

    invoke-static {p0, v0}, Landroid/os/SystemProperties;->getBoolean(Ljava/lang/String;Z)Z

    move-result p0

    if-nez p0, :cond_1

    return v0

    .line 62
    :cond_1
    invoke-static {}, Lcom/android/server/lights/OneOSSamsungBacklight;->ensureProbed()V

    .line 63
    sget-object p0, Lcom/android/server/lights/OneOSSamsungBacklight;->sBrightnessPath:Ljava/lang/String;

    .line 64
    sget v1, Lcom/android/server/lights/OneOSSamsungBacklight;->sMaxBrightness:I

    .line 65
    if-eqz p0, :cond_6

    const/16 v2, 0xff

    if-gt v1, v2, :cond_2

    goto :goto_2

    .line 67
    :cond_2
    const/4 v2, 0x0

    cmpg-float v2, p1, v2

    const/4 v3, 0x1

    if-gtz v2, :cond_3

    .line 68
    move v1, v0

    goto :goto_0

    .line 70
    :cond_3
    int-to-float v2, v1

    mul-float/2addr p1, v2

    invoke-static {p1}, Ljava/lang/Math;->round(F)I

    move-result p1

    .line 71
    if-ge p1, v3, :cond_4

    move v1, v3

    goto :goto_0

    .line 72
    :cond_4
    if-le p1, v1, :cond_5

    goto :goto_0

    :cond_5
    move v1, p1

    .line 74
    :goto_0
    :try_start_0
    new-instance p1, Ljava/io/FileOutputStream;

    invoke-direct {p1, p0}, Ljava/io/FileOutputStream;-><init>(Ljava/lang/String;)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_2

    .line 75
    :try_start_1
    invoke-static {v1}, Ljava/lang/Integer;->toString(I)Ljava/lang/String;

    move-result-object p0

    sget-object v1, Ljava/nio/charset/StandardCharsets;->US_ASCII:Ljava/nio/charset/Charset;

    invoke-virtual {p0, v1}, Ljava/lang/String;->getBytes(Ljava/nio/charset/Charset;)[B

    move-result-object p0

    invoke-virtual {p1, p0}, Ljava/io/FileOutputStream;->write([B)V
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 76
    nop

    .line 77
    :try_start_2
    invoke-virtual {p1}, Ljava/io/FileOutputStream;->close()V
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_2

    .line 76
    return v3

    .line 74
    :catchall_0
    move-exception p0

    :try_start_3
    invoke-virtual {p1}, Ljava/io/FileOutputStream;->close()V
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_1

    goto :goto_1

    :catchall_1
    move-exception p1

    :try_start_4
    invoke-virtual {p0, p1}, Ljava/lang/Throwable;->addSuppressed(Ljava/lang/Throwable;)V

    :goto_1
    throw p0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_2

    .line 77
    :catchall_2
    move-exception p0

    .line 78
    return v0

    .line 65
    :cond_6
    :goto_2
    return v0
.end method
