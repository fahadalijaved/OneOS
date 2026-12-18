.class public final Lcom/android/server/vibrator/OneOSVivoLinearHaptics;
.super Ljava/lang/Object;
.source "OneOSVivoLinearHaptics.java"


# annotations
.annotation system Ldalvik/annotation/MemberClasses;
    value = {
        Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;,
        Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;
    }
.end annotation


# static fields
.field static final CLICK:I = 0x1

.field static final DOUBLE:I = 0x5

.field static final HEAVY:I = 0x2

.field private static final HE_CONTINUOUS:I = 0x1000

.field private static final HE_MAX_MS:J = 0x2710L

.field private static final HE_MAX_PULSES:I = 0x190

.field private static final HE_TRANSIENT:I = 0x1001

.field private static final KIND_MIN_AMP:[I

.field private static final KIND_MS:[I

.field private static final KIND_SEP:[I

.field static final PUNCH:I = 0x4

.field private static final REPEAT_TEXTURE_MS:J = 0x96L

.field private static final SEH_DESCRIPTOR:Ljava/lang/String; = "vendor.samsung.hardware.vibrator.ISehVibrator"

.field private static final SEH_LOCK:Ljava/lang/Object;

.field private static final SEH_MAX_AMPLITUDE:I = 0x2710

.field private static final SEH_TX_PERFORM_PREBAKED:I = 0xe

.field private static final SEH_VIBRATOR_SERVICE:Ljava/lang/String; = "android.hardware.vibrator.IVibrator/default"

.field private static final SEP_CLICK:I = 0x1

.field private static final SEP_DOUBLE:I = 0x5

.field private static final SEP_HEAVY:I = 0xe

.field private static final SEP_PUNCH:I = 0x3

.field private static final SEP_SOFT:I = 0x2

.field private static final SEP_TICK:I = 0x29

.field static final SOFT:I = 0x3

.field private static final TAG:Ljava/lang/String; = "OneOSVivoHaptics"

.field static final TICK:I = 0x0

.field private static final VIB_DESCRIPTOR:Ljava/lang/String; = "android.hardware.vibrator.IVibrator"

.field private static final VIB_TX_ON:I = 0x3

.field private static final VIB_TX_SET_AMPLITUDE:I = 0x6

.field private static volatile sGainDirty:Z

.field private static final sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

.field private static sGetExtension:Ljava/lang/reflect/Method;

.field private static sGetInt:Ljava/lang/reflect/Method;

.field private static sGetService:Ljava/lang/reflect/Method;

.field private static volatile sHandler:Landroid/os/Handler;

.field private static sHeGen:J

.field private static sHePid:I

.field private static sHeSeq:I

.field private static sHeStart:J

.field private static sLastBase:I

.field private static sLastMs:J

.field private static volatile sNonConstant:Z

.field private static volatile sSeh:Landroid/os/IBinder;

.field private static sSehLastProbe:J

.field private static sSehMisses:I

.field private static volatile sSehRefused:Z

.field private static volatile sVib:Landroid/os/IBinder;


# direct methods
.method static bridge synthetic -$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;
    .locals 1

    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    return-object v0
.end method

.method static bridge synthetic -$$Nest$smsehPerform(II)Z
    .locals 0

    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result p0

    return p0
.end method

.method static constructor <clinit>()V
    .locals 2

    const/4 v0, 0x6

    .line 68
    new-array v1, v0, [I

    fill-array-data v1, :array_0

    sput-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    .line 69
    new-array v1, v0, [I

    fill-array-data v1, :array_1

    sput-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MS:[I

    .line 71
    new-array v0, v0, [I

    fill-array-data v0, :array_2

    sput-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MIN_AMP:[I

    .line 77
    new-instance v0, Ljava/util/concurrent/atomic/AtomicLong;

    invoke-direct {v0}, Ljava/util/concurrent/atomic/AtomicLong;-><init>()V

    sput-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    .line 78
    new-instance v0, Ljava/lang/Object;

    invoke-direct {v0}, Ljava/lang/Object;-><init>()V

    sput-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    const/4 v0, -0x1

    .line 88
    sput v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sLastBase:I

    .line 90
    sput v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHePid:I

    .line 91
    sput v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeSeq:I

    const-wide/16 v0, -0x1

    .line 93
    sput-wide v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeGen:J

    return-void

    :array_0
    .array-data 4
        0x29
        0x1
        0xe
        0x2
        0x3
        0x5
    .end array-data

    :array_1
    .array-data 4
        0xa
        0x14
        0x20
        0x20
        0x64
        0x6e
    .end array-data

    :array_2
    .array-data 4
        0xdac
        0x960
        0x898
        0x960
        0x7d0
        0x7d0
    .end array-data
.end method

.method private constructor <init>()V
    .locals 0

    .line 95
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method static amplitude(IIF)I
    .locals 0

    int-to-float p1, p1

    mul-float/2addr p2, p1

    const/high16 p1, 0x42c80000    # 100.0f

    div-float/2addr p2, p1

    const p1, 0x461c4000    # 10000.0f

    mul-float/2addr p2, p1

    .line 269
    invoke-static {p2}, Ljava/lang/Math;->round(F)I

    move-result p1

    .line 270
    sget-object p2, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MIN_AMP:[I

    aget p0, p2, p0

    const/16 p2, 0x2710

    invoke-static {p2, p1}, Ljava/lang/Math;->min(II)I

    move-result p1

    invoke-static {p0, p1}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0
.end method

.method private static byRange(IZ)[I
    .locals 5

    const/4 v0, 0x2

    const/4 v1, 0x1

    const/4 v2, 0x0

    const/16 v3, 0x8d

    if-lt p0, v3, :cond_1

    const/16 v4, 0x96

    if-gt p0, v4, :cond_1

    const/16 p1, 0x93

    if-lt p0, p1, :cond_0

    goto :goto_0

    :cond_0
    move v0, v1

    :goto_0
    sub-int/2addr p0, v3

    mul-int/lit8 p0, p0, 0xa

    .line 227
    div-int/lit8 p0, p0, 0x3

    add-int/lit8 p0, p0, 0x46

    filled-new-array {v2, v0, p0}, [I

    move-result-object p0

    return-object p0

    :cond_1
    const/16 v3, 0x64

    if-lt p0, v1, :cond_2

    const/16 v4, 0x12c

    if-le p0, v4, :cond_3

    :cond_2
    const/16 v4, 0x238d

    if-lt p0, v4, :cond_6

    const/16 v4, 0x24b8

    if-gt p0, v4, :cond_6

    :cond_3
    if-eqz p1, :cond_4

    .line 231
    filled-new-array {v2, v2, v3}, [I

    move-result-object p0

    return-object p0

    :cond_4
    const/16 p1, 0x23f1

    if-lt p0, p1, :cond_5

    .line 234
    filled-new-array {v2, v0, v3}, [I

    move-result-object p0

    return-object p0

    .line 236
    :cond_5
    filled-new-array {v2, v1, v3}, [I

    move-result-object p0

    return-object p0

    :cond_6
    const/16 p1, 0x12d

    if-lt p0, p1, :cond_7

    const/16 p1, 0x190

    if-le p0, p1, :cond_8

    :cond_7
    const/16 p1, 0x1f5

    if-lt p0, p1, :cond_9

    const/16 p1, 0x258

    if-gt p0, p1, :cond_9

    :cond_8
    const/16 p0, 0xc

    .line 239
    new-array p0, p0, [I

    fill-array-data p0, :array_0

    return-object p0

    :cond_9
    const/16 p1, 0x191

    if-lt p0, p1, :cond_a

    const/16 p1, 0x1f4

    if-gt p0, p1, :cond_a

    const/4 p0, 0x6

    .line 242
    new-array p0, p0, [I

    fill-array-data p0, :array_1

    return-object p0

    :cond_a
    const/16 p1, 0x2329

    if-lt p0, p1, :cond_b

    const/16 p1, 0x238c

    if-gt p0, p1, :cond_b

    const/4 p0, 0x5

    .line 245
    filled-new-array {v2, p0, v3}, [I

    move-result-object p0

    return-object p0

    .line 247
    :cond_b
    filled-new-array {v2, v1, v3}, [I

    move-result-object p0

    return-object p0

    :array_0
    .array-data 4
        0x0
        0x4
        0x64
        0xa0
        0x4
        0x64
        0x1a4
        0x5
        0x5a
        0x4b0
        0x0
        0x0
    .end array-data

    :array_1
    .array-data 4
        0x0
        0x2
        0x64
        0x82
        0x2
        0x5a
    .end array-data
.end method

.method public static cancel()V
    .locals 1

    .line 147
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    return-void
.end method

.method private static clampPct(I)I
    .locals 1

    const/16 v0, 0x64

    .line 496
    invoke-static {v0, p0}, Ljava/lang/Math;->min(II)I

    move-result p0

    const/4 v0, 0x0

    invoke-static {v0, p0}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0
.end method

.method private static curve([IIII)[[I
    .locals 4

    if-lez p2, :cond_2

    mul-int/lit8 v0, p2, 0x3

    add-int/2addr v0, p1

    if-le v0, p3, :cond_0

    goto :goto_1

    .line 557
    :cond_0
    new-array p3, p2, [I

    .line 558
    new-array v0, p2, [I

    const/4 v1, 0x0

    :goto_0
    if-ge v1, p2, :cond_1

    mul-int/lit8 v2, v1, 0x3

    add-int/2addr v2, p1

    .line 560
    aget v3, p0, v2

    aput v3, p3, v1

    add-int/lit8 v2, v2, 0x1

    .line 561
    aget v2, p0, v2

    aput v2, v0, v1

    add-int/lit8 v1, v1, 0x1

    goto :goto_0

    .line 563
    :cond_1
    filled-new-array {p3, v0}, [[I

    move-result-object p0

    return-object p0

    :cond_2
    :goto_1
    const/4 p0, 0x0

    return-object p0
.end method

.method private static curveAt(Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;I)I
    .locals 5

    .line 472
    iget-object v0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    if-eqz v0, :cond_5

    iget-object v0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    array-length v0, v0

    if-nez v0, :cond_0

    goto :goto_1

    .line 475
    :cond_0
    iget-object v0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    array-length v0, v0

    .line 476
    iget-object v1, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    const/4 v2, 0x0

    aget v1, v1, v2

    if-gt p1, v1, :cond_1

    .line 477
    iget-object p0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveI:[I

    aget p0, p0, v2

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->clampPct(I)I

    move-result p0

    return p0

    :cond_1
    const/4 v1, 0x1

    move v2, v1

    :goto_0
    if-ge v2, v0, :cond_4

    .line 480
    iget-object v3, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    aget v3, v3, v2

    if-gt p1, v3, :cond_3

    .line 481
    iget-object v0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    add-int/lit8 v1, v2, -0x1

    aget v0, v0, v1

    .line 482
    iget-object v3, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveT:[I

    aget v3, v3, v2

    .line 483
    iget-object v4, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveI:[I

    aget v1, v4, v1

    .line 484
    iget-object p0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveI:[I

    aget p0, p0, v2

    if-gt v3, v0, :cond_2

    .line 486
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->clampPct(I)I

    move-result p0

    return p0

    :cond_2
    sub-int/2addr p0, v1

    sub-int/2addr p1, v0

    mul-int/2addr p0, p1

    sub-int/2addr v3, v0

    .line 488
    div-int/2addr p0, v3

    add-int/2addr v1, p0

    invoke-static {v1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->clampPct(I)I

    move-result p0

    return p0

    :cond_3
    add-int/lit8 v2, v2, 0x1

    goto :goto_0

    .line 491
    :cond_4
    iget-object p0, p0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->curveI:[I

    sub-int/2addr v0, v1

    aget p0, p0, v0

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->clampPct(I)I

    move-result p0

    return p0

    :cond_5
    :goto_1
    const/16 p0, 0x64

    return p0
.end method

.method private static enabled()Z
    .locals 2

    .line 733
    const-string v0, "persist.oneos.vivo_haptics_rich"

    const/4 v1, 0x1

    invoke-static {v0, v1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->prop(Ljava/lang/String;I)I

    move-result v0

    if-eqz v0, :cond_0

    const-string v0, "persist.oneos.vivo_haptics"

    invoke-static {v0, v1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->prop(Ljava/lang/String;I)I

    move-result v0

    if-eqz v0, :cond_0

    return v1

    :cond_0
    const/4 v0, 0x0

    return v0
.end method

.method private static handler()Landroid/os/Handler;
    .locals 4

    .line 717
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHandler:Landroid/os/Handler;

    if-nez v0, :cond_1

    .line 719
    const-class v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;

    monitor-enter v1

    .line 720
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHandler:Landroid/os/Handler;

    if-nez v0, :cond_0

    .line 722
    new-instance v0, Landroid/os/HandlerThread;

    const-string v2, "OneOSVivoHaptics"

    const/4 v3, -0x8

    invoke-direct {v0, v2, v3}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;I)V

    .line 723
    invoke-virtual {v0}, Landroid/os/HandlerThread;->start()V

    .line 724
    new-instance v2, Landroid/os/Handler;

    invoke-virtual {v0}, Landroid/os/HandlerThread;->getLooper()Landroid/os/Looper;

    move-result-object v0

    invoke-direct {v2, v0}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    .line 725
    sput-object v2, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHandler:Landroid/os/Handler;

    move-object v0, v2

    .line 727
    :cond_0
    monitor-exit v1

    return-object v0

    :catchall_0
    move-exception v0

    monitor-exit v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    throw v0

    :cond_1
    return-object v0
.end method

.method private static heWeight(I)I
    .locals 1

    const/16 v0, 0x64

    .line 467
    invoke-static {v0, p0}, Ljava/lang/Math;->min(II)I

    move-result p0

    const/16 v0, 0x1e

    invoke-static {v0, p0}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0
.end method

.method static level(I)F
    .locals 5

    if-nez p0, :cond_0

    const p0, 0x3f0ccccd    # 0.55f

    return p0

    :cond_0
    const/4 v0, 0x1

    const v1, 0x3f4ccccd    # 0.8f

    if-ne p0, v0, :cond_1

    return v1

    :cond_1
    const/4 v0, 0x2

    const/high16 v2, 0x3f800000    # 1.0f

    if-ne p0, v0, :cond_2

    return v2

    :cond_2
    const/16 v0, 0xa

    if-lt p0, v0, :cond_3

    const/16 v3, 0xff

    if-gt p0, v3, :cond_3

    sub-int/2addr p0, v0

    int-to-double v0, p0

    const-wide v3, 0x406ea00000000000L    # 245.0

    div-double/2addr v0, v3

    .line 263
    invoke-static {v0, v1}, Ljava/lang/Math;->sqrt(D)D

    move-result-wide v0

    double-to-float p0, v0

    const v0, 0x3f333333    # 0.7f

    mul-float/2addr p0, v0

    const v0, 0x3e99999a    # 0.3f

    add-float/2addr p0, v0

    invoke-static {v2, p0}, Ljava/lang/Math;->min(FF)F

    move-result p0

    return p0

    :cond_3
    return v1
.end method

.method public static needsGainReset()Z
    .locals 2

    .line 162
    sget-boolean v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGainDirty:Z

    const/4 v1, 0x0

    .line 163
    sput-boolean v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGainDirty:Z

    return v0
.end method

.method private static oneShot(II)Z
    .locals 11

    .line 592
    const-string v0, "android.hardware.vibrator.IVibrator"

    .line 0
    const-string v1, "IVibrator one-shot sep="

    const/4 v2, 0x0

    if-nez p0, :cond_0

    return v2

    .line 595
    :cond_0
    sget-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sVib:Landroid/os/IBinder;

    .line 596
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v4

    .line 597
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v5

    const/4 v6, 0x1

    const/4 v7, 0x0

    if-eqz v3, :cond_1

    .line 599
    :try_start_0
    invoke-interface {v3}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v8

    if-nez v8, :cond_3

    .line 600
    :cond_1
    sget-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    if-nez v3, :cond_2

    .line 601
    const-string v3, "android.os.ServiceManager"

    invoke-static {v3}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v3

    const-string v8, "getService"

    new-array v9, v6, [Ljava/lang/Class;

    const-class v10, Ljava/lang/String;

    aput-object v10, v9, v2

    invoke-virtual {v3, v8, v9}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v3

    sput-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    .line 603
    :cond_2
    sget-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    const-string v8, "android.hardware.vibrator.IVibrator/default"

    filled-new-array {v8}, [Ljava/lang/Object;

    move-result-object v8

    invoke-virtual {v3, v7, v8}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v3

    check-cast v3, Landroid/os/IBinder;

    .line 604
    sput-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sVib:Landroid/os/IBinder;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    if-nez v3, :cond_3

    .line 631
    :goto_0
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 632
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v2

    .line 609
    :cond_3
    :try_start_1
    invoke-virtual {v4, v0}, Landroid/os/Parcel;->writeInterfaceToken(Ljava/lang/String;)V

    .line 610
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sepMs(I)I

    move-result v8

    invoke-virtual {v4, v8}, Landroid/os/Parcel;->writeInt(I)V

    .line 611
    invoke-virtual {v4, v7}, Landroid/os/Parcel;->writeStrongBinder(Landroid/os/IBinder;)V

    const/4 v8, 0x3

    .line 612
    invoke-interface {v3, v8, v4, v5, v2}, Landroid/os/IBinder;->transact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    move-result v8

    if-nez v8, :cond_4

    .line 613
    sput-object v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sVib:Landroid/os/IBinder;

    goto :goto_0

    .line 616
    :cond_4
    invoke-virtual {v5}, Landroid/os/Parcel;->readException()V

    .line 617
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    .line 618
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 619
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v4

    .line 620
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v5

    .line 621
    invoke-virtual {v4, v0}, Landroid/os/Parcel;->writeInterfaceToken(Ljava/lang/String;)V

    int-to-float p1, p1

    const v0, 0x461c4000    # 10000.0f

    div-float/2addr p1, v0

    const/high16 v0, 0x3f800000    # 1.0f

    .line 622
    invoke-static {v0, p1}, Ljava/lang/Math;->min(FF)F

    move-result p1

    const v0, 0x3d4ccccd    # 0.05f

    invoke-static {v0, p1}, Ljava/lang/Math;->max(FF)F

    move-result p1

    invoke-virtual {v4, p1}, Landroid/os/Parcel;->writeFloat(F)V

    const/4 p1, 0x6

    .line 623
    invoke-interface {v3, p1, v4, v5, v2}, Landroid/os/IBinder;->transact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    .line 624
    invoke-virtual {v5}, Landroid/os/Parcel;->readException()V
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 631
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 632
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v6

    :catchall_0
    move-exception p1

    .line 627
    :try_start_2
    sput-object v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sVib:Landroid/os/IBinder;

    .line 628
    const-string v0, "OneOSVivoHaptics"

    new-instance v3, Ljava/lang/StringBuilder;

    invoke-direct {v3, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v3, p0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v3}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p0

    invoke-static {v0, p0, p1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    goto :goto_0

    :catchall_1
    move-exception p0

    .line 631
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 632
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    .line 633
    throw p0
.end method

.method private static parseHe10([IILjava/util/List;)V
    .locals 22
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "([II",
            "Ljava/util/List<",
            "Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;",
            ">;)V"
        }
    .end annotation

    move-object/from16 v0, p0

    move/from16 v1, p1

    .line 533
    array-length v2, v0

    const/16 v3, 0x11

    if-ne v1, v3, :cond_0

    const/4 v3, 0x3

    goto :goto_0

    :cond_0
    const/16 v3, 0x10

    :goto_0
    const/4 v4, 0x1

    move v5, v4

    :goto_1
    add-int v6, v5, v1

    if-gt v6, v2, :cond_7

    .line 537
    aget v7, v0, v5

    const/4 v8, 0x0

    const/16 v9, 0x1000

    const/4 v10, 0x0

    if-ne v7, v9, :cond_1

    add-int/lit8 v11, v5, 0x6

    if-gt v11, v2, :cond_1

    add-int/lit8 v12, v5, 0x5

    .line 540
    aget v12, v0, v12

    invoke-static {v8, v12}, Ljava/lang/Math;->max(II)I

    move-result v12

    invoke-static {v3, v12}, Ljava/lang/Math;->min(II)I

    move-result v12

    mul-int/lit8 v13, v12, 0x3

    add-int/2addr v13, v11

    if-gt v13, v6, :cond_1

    .line 542
    invoke-static {v0, v11, v12, v2}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->curve([IIII)[[I

    move-result-object v11

    goto :goto_2

    :cond_1
    move-object v11, v10

    :goto_2
    if-eq v7, v9, :cond_3

    const/16 v12, 0x1001

    if-ne v7, v12, :cond_2

    goto :goto_3

    :cond_2
    move-object/from16 v5, p2

    goto :goto_7

    .line 546
    :cond_3
    :goto_3
    new-instance v13, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;

    add-int/lit8 v12, v5, 0x1

    aget v12, v0, v12

    int-to-long v14, v12

    if-ne v7, v9, :cond_4

    move/from16 v16, v4

    goto :goto_4

    :cond_4
    move/from16 v16, v8

    :goto_4
    add-int/lit8 v7, v5, 0x2

    aget v17, v0, v7

    add-int/lit8 v7, v5, 0x3

    aget v18, v0, v7

    add-int/lit8 v5, v5, 0x4

    aget v19, v0, v5

    if-nez v11, :cond_5

    move-object/from16 v20, v10

    goto :goto_5

    .line 547
    :cond_5
    aget-object v5, v11, v8

    move-object/from16 v20, v5

    :goto_5
    if-nez v11, :cond_6

    goto :goto_6

    :cond_6
    aget-object v10, v11, v4

    :goto_6
    move-object/from16 v21, v10

    invoke-direct/range {v13 .. v21}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;-><init>(JZIII[I[I)V

    move-object/from16 v5, p2

    .line 546
    invoke-interface {v5, v13}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :goto_7
    move v5, v6

    goto :goto_1

    :cond_7
    return-void
.end method

.method private static parseHe20([ILjava/util/List;)V
    .locals 26
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "([I",
            "Ljava/util/List<",
            "Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;",
            ">;)V"
        }
    .end annotation

    move-object/from16 v0, p0

    .line 500
    array-length v1, v0

    const/4 v2, 0x5

    move v3, v2

    :goto_0
    add-int/lit8 v4, v3, 0x3

    if-gt v4, v1, :cond_a

    add-int/lit8 v5, v3, 0x1

    .line 503
    aget v5, v0, v5

    add-int/lit8 v3, v3, 0x2

    .line 504
    aget v3, v0, v3

    if-ltz v3, :cond_a

    const/16 v6, 0x100

    if-le v3, v6, :cond_0

    goto/16 :goto_8

    :cond_0
    const/4 v6, 0x0

    move v7, v6

    :goto_1
    if-ge v7, v3, :cond_9

    add-int/lit8 v8, v4, 0x7

    if-le v8, v1, :cond_1

    goto/16 :goto_8

    .line 513
    :cond_1
    aget v9, v0, v4

    add-int/lit8 v10, v4, 0x1

    .line 514
    aget v10, v0, v10

    if-lt v10, v2, :cond_a

    add-int/lit8 v11, v4, 0x2

    add-int/2addr v11, v10

    if-le v11, v1, :cond_2

    goto/16 :goto_8

    :cond_2
    const/16 v11, 0x1000

    const/4 v12, 0x0

    if-ne v9, v11, :cond_3

    const/4 v13, 0x6

    if-lt v10, v13, :cond_3

    add-int/lit8 v13, v4, 0x8

    if-gt v13, v1, :cond_3

    .line 520
    aget v8, v0, v8

    invoke-static {v6, v8}, Ljava/lang/Math;->max(II)I

    move-result v8

    const/16 v14, 0x10

    invoke-static {v14, v8}, Ljava/lang/Math;->min(II)I

    move-result v8

    invoke-static {v0, v13, v8, v1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->curve([IIII)[[I

    move-result-object v8

    goto :goto_2

    :cond_3
    move-object v8, v12

    :goto_2
    if-eq v9, v11, :cond_5

    const/16 v13, 0x1001

    if-ne v9, v13, :cond_4

    goto :goto_3

    :cond_4
    move-object/from16 v2, p1

    move/from16 v23, v3

    move/from16 v24, v6

    move/from16 v25, v7

    goto :goto_7

    .line 523
    :cond_5
    :goto_3
    new-instance v14, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;

    move/from16 v23, v3

    int-to-long v2, v5

    add-int/lit8 v15, v4, 0x3

    aget v15, v0, v15

    move/from16 v24, v6

    move/from16 v25, v7

    int-to-long v6, v15

    add-long v15, v2, v6

    const/4 v2, 0x1

    if-ne v9, v11, :cond_6

    move/from16 v17, v2

    goto :goto_4

    :cond_6
    move/from16 v17, v24

    :goto_4
    add-int/lit8 v3, v4, 0x4

    aget v18, v0, v3

    add-int/lit8 v3, v4, 0x5

    aget v19, v0, v3

    add-int/lit8 v3, v4, 0x6

    aget v20, v0, v3

    if-nez v8, :cond_7

    move-object/from16 v21, v12

    goto :goto_5

    .line 524
    :cond_7
    aget-object v3, v8, v24

    move-object/from16 v21, v3

    :goto_5
    if-nez v8, :cond_8

    goto :goto_6

    .line 525
    :cond_8
    aget-object v12, v8, v2

    :goto_6
    move-object/from16 v22, v12

    invoke-direct/range {v14 .. v22}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;-><init>(JZIII[I[I)V

    move-object/from16 v2, p1

    .line 523
    invoke-interface {v2, v14}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :goto_7
    add-int/lit8 v10, v10, 0x2

    add-int/2addr v4, v10

    add-int/lit8 v7, v25, 0x1

    move/from16 v3, v23

    move/from16 v6, v24

    const/4 v2, 0x5

    goto/16 :goto_1

    :cond_9
    move-object/from16 v2, p1

    move v3, v4

    const/4 v2, 0x5

    goto/16 :goto_0

    :cond_a
    :goto_8
    return-void
.end method

.method static pattern(IZZ)[I
    .locals 11

    const/16 v0, 0x60

    const/16 v1, 0x64

    const/4 v2, 0x3

    const/4 v3, 0x1

    const/4 v4, 0x2

    const/4 v5, 0x0

    if-eq p0, v0, :cond_d

    const/16 v0, 0x6c

    const/16 v6, 0xe

    const/16 v7, 0x46

    const/4 v8, 0x5

    const/4 v9, 0x6

    const/4 v10, 0x4

    if-eq p0, v0, :cond_c

    const/16 v0, 0x77

    if-eq p0, v0, :cond_a

    const/16 v0, 0x85

    if-eq p0, v0, :cond_9

    const/16 v0, 0xab

    if-eq p0, v0, :cond_8

    const/16 v0, 0xff

    if-eq p0, v0, :cond_7

    const/16 v0, 0x23c0

    if-eq p0, v0, :cond_6

    const/16 v0, 0x70

    if-eq p0, v0, :cond_5

    const/16 v0, 0x71

    if-eq p0, v0, :cond_3

    const/16 v0, 0x81

    const/16 v6, 0x3c

    if-eq p0, v0, :cond_2

    const/16 v0, 0x82

    if-eq p0, v0, :cond_1

    const/16 v0, 0x8a

    if-eq p0, v0, :cond_0

    const/16 v0, 0x8b

    if-eq p0, v0, :cond_0

    .line 211
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->byRange(IZ)[I

    move-result-object p0

    goto/16 :goto_0

    .line 199
    :cond_0
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v5, p0, v3

    aput v6, p0, v4

    const/16 p1, 0xc

    aput p1, p0, v2

    aput v4, p0, v10

    aput v1, p0, v8

    goto/16 :goto_0

    .line 192
    :cond_1
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v4, p0, v3

    aput v1, p0, v4

    aput v6, p0, v2

    aput v3, p0, v10

    aput v7, p0, v8

    goto/16 :goto_0

    .line 189
    :cond_2
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v4, p0, v3

    aput v1, p0, v4

    const/16 p1, 0x2d

    aput p1, p0, v2

    aput v5, p0, v10

    aput v6, p0, v8

    goto/16 :goto_0

    .line 180
    :cond_3
    new-array p0, v2, [I

    if-eqz p1, :cond_4

    aput v5, p0, v5

    aput v5, p0, v3

    aput v1, p0, v4

    goto/16 :goto_0

    :cond_4
    aput v5, p0, v5

    aput v4, p0, v3

    const/16 p1, 0x5c

    aput p1, p0, v4

    goto :goto_0

    .line 177
    :cond_5
    new-array p0, v2, [I

    aput v5, p0, v5

    aput v5, p0, v3

    aput v1, p0, v4

    goto :goto_0

    .line 208
    :cond_6
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v10, p0, v3

    aput v1, p0, v4

    const/16 p1, 0x8c

    aput p1, p0, v2

    aput v10, p0, v10

    const/16 p1, 0x5a

    aput p1, p0, v8

    goto :goto_0

    .line 205
    :cond_7
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v4, p0, v3

    aput v1, p0, v4

    aput v6, p0, v2

    aput v5, p0, v10

    const/16 p1, 0x37

    aput p1, p0, v8

    goto :goto_0

    .line 202
    :cond_8
    new-array p0, v2, [I

    aput v5, p0, v5

    aput v3, p0, v3

    aput v1, p0, v4

    goto :goto_0

    .line 195
    :cond_9
    new-array p0, v2, [I

    aput v5, p0, v5

    aput v4, p0, v3

    aput v1, p0, v4

    goto :goto_0

    .line 183
    :cond_a
    new-array p0, v2, [I

    if-eqz p1, :cond_b

    aput v5, p0, v5

    aput v5, p0, v3

    aput v1, p0, v4

    goto :goto_0

    :cond_b
    aput v5, p0, v5

    aput v3, p0, v3

    aput v1, p0, v4

    goto :goto_0

    .line 174
    :cond_c
    new-array p0, v9, [I

    aput v5, p0, v5

    aput v5, p0, v3

    aput v7, p0, v4

    aput v6, p0, v2

    aput v4, p0, v10

    aput v1, p0, v8

    goto :goto_0

    .line 186
    :cond_d
    new-array p0, v2, [I

    aput v5, p0, v5

    aput v2, p0, v3

    aput v1, p0, v4

    :goto_0
    if-eqz p2, :cond_10

    .line 215
    invoke-virtual {p0}, [I->clone()Ljava/lang/Object;

    move-result-object p0

    check-cast p0, [I

    move p1, v3

    .line 216
    :goto_1
    array-length p2, p0

    if-ge p1, p2, :cond_10

    .line 217
    aget p2, p0, p1

    if-eq p2, v3, :cond_e

    if-ne p2, v4, :cond_f

    .line 218
    :cond_e
    aput v2, p0, p1

    :cond_f
    add-int/lit8 p1, p1, 0x3

    goto :goto_1

    :cond_10
    return-object p0
.end method

.method private static play([IF)I
    .locals 11

    .line 277
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    move-result-wide v0

    const/4 v2, 0x2

    .line 278
    aget v2, p0, v2

    const/4 v3, 0x1

    if-lez v2, :cond_0

    sget-object v4, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    aget v5, p0, v3

    aget v4, v4, v5

    invoke-static {v5, v2, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->amplitude(IIF)I

    move-result v2

    invoke-static {v4, v2}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result v2

    if-nez v2, :cond_0

    const/4 p0, -0x1

    return p0

    .line 281
    :cond_0
    sget-object v2, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MS:[I

    aget v3, p0, v3

    aget v2, v2, v3

    const/4 v3, 0x3

    const/4 v4, 0x0

    :goto_0
    add-int/lit8 v5, v3, 0x2

    .line 283
    array-length v6, p0

    if-ge v5, v6, :cond_4

    .line 284
    aget v6, p0, v3

    add-int/lit8 v7, v3, 0x1

    .line 285
    aget v7, p0, v7

    .line 286
    aget v8, p0, v5

    if-lez v8, :cond_2

    if-nez v4, :cond_1

    .line 288
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->handler()Landroid/os/Handler;

    move-result-object v4

    .line 290
    :cond_1
    new-instance v8, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;

    sget-object v9, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    aget v9, v9, v7

    aget v10, p0, v5

    invoke-static {v7, v10, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->amplitude(IIF)I

    move-result v10

    invoke-direct {v8, v0, v1, v9, v10}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;-><init>(JII)V

    int-to-long v9, v6

    invoke-virtual {v4, v8, v9, v10}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    .line 292
    :cond_2
    aget v5, p0, v5

    if-lez v5, :cond_3

    sget-object v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MS:[I

    aget v5, v5, v7

    goto :goto_1

    :cond_3
    const/4 v5, 0x0

    :goto_1
    add-int/2addr v6, v5

    invoke-static {v2, v6}, Ljava/lang/Math;->max(II)I

    move-result v2

    add-int/lit8 v3, v3, 0x3

    goto :goto_0

    :cond_4
    return v2
.end method

.method public static playEffect(III)I
    .locals 16

    move/from16 v1, p0

    move/from16 v0, p1

    const-string v2, "effect "

    const/4 v3, -0x1

    .line 103
    :try_start_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->enabled()Z

    move-result v4

    if-nez v4, :cond_0

    return v3

    :cond_0
    add-int v4, v1, v0

    if-ltz v4, :cond_1

    const/16 v5, 0x15

    if-gt v4, v5, :cond_1

    return v3

    :cond_1
    const/16 v5, 0x2710

    const/4 v6, 0x1

    const/4 v7, 0x0

    if-lt v4, v5, :cond_2

    move v5, v6

    goto :goto_0

    :cond_2
    move v5, v7

    :goto_0
    if-eqz v5, :cond_3

    .line 111
    rem-int/lit16 v4, v4, 0x2710

    .line 112
    :cond_3
    invoke-static/range {p2 .. p2}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->level(I)F

    move-result v8

    .line 113
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v9

    .line 115
    sget-object v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    monitor-enter v11
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 116
    :try_start_1
    sget v12, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sLastBase:I

    if-ne v4, v12, :cond_4

    sget-wide v12, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sLastMs:J

    sub-long v12, v9, v12

    const-wide/16 v14, 0x96

    cmp-long v12, v12, v14

    if-gez v12, :cond_4

    move v12, v6

    goto :goto_1

    :cond_4
    move v12, v7

    .line 117
    :goto_1
    sput v4, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sLastBase:I

    .line 118
    sput-wide v9, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sLastMs:J

    .line 119
    monitor-exit v11
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 120
    :try_start_2
    invoke-static {v4, v12, v5}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->pattern(IZZ)[I

    move-result-object v5

    .line 121
    const-string v9, "persist.oneos.vivo_haptics_log"

    invoke-static {v9, v7}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->prop(Ljava/lang/String;I)I

    move-result v7

    if-ne v7, v6, :cond_6

    .line 122
    const-string v6, "OneOSVivoHaptics"

    if-eqz v12, :cond_5

    .line 123
    const-string v7, " (repeat)"

    goto :goto_2

    :cond_5
    const-string v7, ""

    :goto_2
    array-length v9, v5

    div-int/lit8 v9, v9, 0x3

    new-instance v10, Ljava/lang/StringBuilder;

    invoke-direct {v10, v2}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v10, v1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string v2, "+"

    invoke-virtual {v10, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string v0, " strength "

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move/from16 v0, p2

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string v0, " -> base "

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v10, v4}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v10, v7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    const-string v0, " level "

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v10, v8}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    const-string v0, " pulses "

    invoke-virtual {v10, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v10, v9}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v10}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    .line 122
    invoke-static {v6, v0}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I

    .line 125
    :cond_6
    invoke-static {v5, v8}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->play([IF)I

    move-result v0
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    return v0

    :catchall_0
    move-exception v0

    .line 119
    :try_start_3
    monitor-exit v11
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    :try_start_4
    throw v0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_1

    :catchall_1
    move-exception v0

    .line 127
    const-string v2, "OneOSVivoHaptics"

    new-instance v4, Ljava/lang/StringBuilder;

    const-string v5, "playEffect "

    invoke-direct {v4, v5}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v4, v1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v4}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v1

    invoke-static {v2, v1, v0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return v3
.end method

.method public static playHe(II[I)I
    .locals 2

    const/4 p1, -0x1

    .line 135
    :try_start_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->enabled()Z

    move-result v0

    if-eqz v0, :cond_1

    if-eqz p2, :cond_1

    array-length v0, p2

    const/4 v1, 0x2

    if-ge v0, v1, :cond_0

    goto :goto_0

    .line 138
    :cond_0
    invoke-static {p0, p2}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->playHePattern(I[I)I

    move-result p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return p0

    :cond_1
    :goto_0
    return p1

    :catchall_0
    move-exception p0

    .line 140
    const-string p2, "OneOSVivoHaptics"

    const-string v0, "playHe"

    invoke-static {p2, v0, p0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return p1
.end method

.method private static playHePattern(I[I)I
    .locals 33

    move/from16 v0, p0

    move-object/from16 v1, p1

    const/4 v2, 0x0

    .line 343
    aget v3, v1, v2

    .line 344
    new-instance v4, Ljava/util/ArrayList;

    invoke-direct {v4}, Ljava/util/ArrayList;-><init>()V

    .line 345
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v5

    const/4 v8, 0x3

    const/4 v9, -0x1

    const/4 v10, 0x1

    const/4 v11, 0x2

    if-ne v3, v11, :cond_1

    .line 348
    array-length v12, v1

    const/16 v13, 0x8

    if-lt v12, v13, :cond_1

    .line 349
    aget v3, v1, v11

    .line 350
    aget v12, v1, v8

    const/4 v13, 0x5

    .line 351
    aget v13, v1, v13

    .line 352
    sget-object v14, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    monitor-enter v14

    .line 353
    :try_start_0
    sget v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHePid:I

    if-ne v3, v15, :cond_0

    sget v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeSeq:I

    if-ne v12, v15, :cond_0

    if-lez v13, :cond_0

    sget-wide v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeGen:J

    sget-object v13, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v13}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v17

    cmp-long v13, v15, v17

    if-nez v13, :cond_0

    .line 354
    sget-wide v12, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeGen:J

    .line 355
    sget-wide v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeStart:J

    goto :goto_0

    .line 357
    :cond_0
    sget-object v13, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v13}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    move-result-wide v15

    .line 358
    sput v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHePid:I

    .line 359
    sput v12, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeSeq:I

    .line 360
    sput-wide v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeStart:J

    .line 361
    sput-wide v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sHeGen:J

    move-wide v12, v15

    move-wide v15, v5

    .line 363
    :goto_0
    monitor-exit v14
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 364
    invoke-static {v1, v4}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->parseHe20([ILjava/util/List;)V

    goto :goto_3

    :catchall_0
    move-exception v0

    .line 363
    :try_start_1
    monitor-exit v14
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw v0

    :cond_1
    if-eq v3, v10, :cond_3

    if-ne v3, v8, :cond_2

    goto :goto_1

    :cond_2
    return v9

    .line 366
    :cond_3
    :goto_1
    sget-object v12, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v12}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    move-result-wide v12

    if-ne v3, v10, :cond_4

    const/16 v3, 0x11

    goto :goto_2

    :cond_4
    const/16 v3, 0x37

    .line 367
    :goto_2
    invoke-static {v1, v3, v4}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->parseHe10([IILjava/util/List;)V

    move-wide v15, v5

    .line 371
    :goto_3
    invoke-interface {v4}, Ljava/util/List;->isEmpty()Z

    move-result v1

    if-eqz v1, :cond_5

    return v9

    .line 374
    :cond_5
    new-instance v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$1;

    invoke-direct {v1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$1;-><init>()V

    invoke-static {v4, v1}, Ljava/util/Collections;->sort(Ljava/util/List;Ljava/util/Comparator;)V

    if-lez v0, :cond_6

    const/16 v1, 0xff

    .line 380
    invoke-static {v1, v0}, Ljava/lang/Math;->min(II)I

    move-result v0

    int-to-float v0, v0

    const/high16 v1, 0x437f0000    # 255.0f

    div-float/2addr v0, v1

    goto :goto_4

    :cond_6
    const/high16 v0, 0x3f800000    # 1.0f

    :goto_4
    const v1, 0x3f333333    # 0.7f

    mul-float/2addr v0, v1

    const v1, 0x3e99999a    # 0.3f

    add-float/2addr v0, v1

    .line 382
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->handler()Landroid/os/Handler;

    move-result-object v1

    const-wide/high16 v17, -0x2000000000000000L    # -2.6815615859885194E154

    move v3, v2

    move v14, v3

    move/from16 v20, v9

    move/from16 v19, v10

    move-wide v9, v5

    .line 387
    :goto_5
    invoke-interface {v4}, Ljava/util/List;->size()I

    move-result v2

    if-ge v3, v2, :cond_1a

    const/16 v2, 0x190

    if-ge v14, v2, :cond_1a

    .line 388
    invoke-interface {v4, v3}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v22

    move-object/from16 v11, v22

    check-cast v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;

    move/from16 v22, v3

    .line 389
    iget-wide v2, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    const-wide/16 v23, 0x2710

    cmp-long v2, v2, v23

    if-lez v2, :cond_7

    goto/16 :goto_11

    .line 392
    :cond_7
    iget-wide v2, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    add-long/2addr v2, v15

    const-wide/16 v23, 0x3c

    sub-long v25, v5, v23

    cmp-long v25, v2, v25

    if-gez v25, :cond_8

    goto :goto_6

    .line 396
    :cond_8
    iget-boolean v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->continuous:Z

    const-wide/16 v27, 0x10

    if-nez v7, :cond_f

    .line 397
    iget-wide v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    sub-long v7, v7, v17

    cmp-long v7, v7, v27

    if-gez v7, :cond_9

    :goto_6
    move/from16 p1, v0

    move-object/from16 v23, v4

    move-wide v11, v12

    move-wide/from16 v29, v15

    const/4 v15, 0x3

    goto/16 :goto_10

    .line 400
    :cond_9
    iget-wide v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    move-wide/from16 v17, v7

    .line 401
    iget v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    const/16 v8, 0x46

    if-lt v7, v8, :cond_a

    const/4 v7, 0x2

    goto :goto_7

    :cond_a
    iget v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    const/16 v8, 0x23

    if-lt v7, v8, :cond_c

    iget v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->freq:I

    const/16 v8, 0x32

    if-lt v7, v8, :cond_b

    const/4 v7, 0x1

    goto :goto_7

    :cond_b
    const/4 v7, 0x3

    goto :goto_7

    :cond_c
    const/4 v7, 0x0

    .line 402
    :goto_7
    iget v8, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    invoke-static {v8}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->heWeight(I)I

    move-result v8

    invoke-static {v7, v8, v0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->amplitude(IIF)I

    move-result v8

    if-eqz v19, :cond_e

    cmp-long v11, v2, v5

    if-gtz v11, :cond_e

    .line 404
    sget-object v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    aget v11, v11, v7

    invoke-static {v11, v8}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result v8

    if-nez v8, :cond_d

    return v20

    :cond_d
    move/from16 v23, v7

    goto :goto_8

    .line 408
    :cond_e
    new-instance v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;

    sget-object v19, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    move/from16 v23, v7

    aget v7, v19, v23

    invoke-direct {v11, v12, v13, v7, v8}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;-><init>(JII)V

    invoke-static {v5, v6, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v7

    invoke-virtual {v1, v11, v7, v8}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    :goto_8
    add-int/lit8 v14, v14, 0x1

    .line 412
    invoke-static {v5, v6, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v2

    sget-object v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MS:[I

    aget v7, v7, v23

    int-to-long v7, v7

    add-long/2addr v2, v7

    invoke-static {v9, v10, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v9

    move/from16 p1, v0

    move-object/from16 v23, v4

    move-wide v11, v12

    move-wide/from16 v29, v15

    :goto_9
    const/4 v15, 0x3

    const/16 v19, 0x0

    goto/16 :goto_10

    .line 415
    :cond_f
    iget v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->dur:I

    int-to-long v7, v7

    move-wide/from16 v29, v15

    move/from16 v16, v14

    const-wide/16 v14, 0x14

    invoke-static {v14, v15, v7, v8}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v7

    add-int/lit8 v14, v22, 0x1

    .line 416
    invoke-interface {v4}, Ljava/util/List;->size()I

    move-result v15

    if-ge v14, v15, :cond_10

    .line 417
    invoke-interface {v4, v14}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v14

    check-cast v14, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;

    iget-wide v14, v14, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    move-wide/from16 v31, v7

    iget-wide v7, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->start:J

    sub-long/2addr v14, v7

    cmp-long v7, v14, v27

    if-lez v7, :cond_11

    const-wide/16 v7, 0xc

    sub-long/2addr v14, v7

    cmp-long v7, v31, v14

    if-lez v7, :cond_11

    const-wide/16 v7, 0x14

    .line 419
    invoke-static {v7, v8, v14, v15}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v7

    goto :goto_a

    :cond_10
    move-wide/from16 v31, v7

    :cond_11
    move-wide/from16 v7, v31

    :goto_a
    cmp-long v14, v7, v23

    if-gtz v14, :cond_16

    .line 423
    iget v14, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->freq:I

    const/16 v15, 0x3c

    if-ge v14, v15, :cond_13

    iget v14, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    const/16 v15, 0x37

    if-lt v14, v15, :cond_12

    goto :goto_b

    :cond_12
    const/4 v14, 0x3

    goto :goto_c

    :cond_13
    const/16 v15, 0x37

    :goto_b
    const/4 v14, 0x1

    .line 424
    :goto_c
    iget v11, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    invoke-static {v11}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->heWeight(I)I

    move-result v11

    invoke-static {v14, v11, v0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->amplitude(IIF)I

    move-result v11

    if-eqz v19, :cond_15

    cmp-long v19, v2, v5

    if-gtz v19, :cond_15

    .line 426
    sget-object v19, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    aget v15, v19, v14

    invoke-static {v15, v11}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result v11

    if-nez v11, :cond_14

    return v20

    :cond_14
    move-object/from16 v23, v4

    move-wide/from16 v27, v12

    goto :goto_d

    .line 430
    :cond_15
    new-instance v15, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;

    sget-object v19, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_SEP:[I

    move-object/from16 v23, v4

    aget v4, v19, v14

    invoke-direct {v15, v12, v13, v4, v11}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;-><init>(JII)V

    move-wide/from16 v27, v12

    invoke-static {v5, v6, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v11

    invoke-virtual {v1, v15, v11, v12}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    :goto_d
    add-int/lit8 v4, v16, 0x1

    .line 434
    invoke-static {v5, v6, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v2

    sget-object v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->KIND_MS:[I

    aget v11, v11, v14

    int-to-long v11, v11

    invoke-static {v7, v8, v11, v12}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v7

    add-long/2addr v2, v7

    invoke-static {v9, v10, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v9

    move/from16 p1, v0

    move v14, v4

    move-wide/from16 v11, v27

    goto/16 :goto_9

    :cond_16
    move-object/from16 v23, v4

    move-wide/from16 v27, v12

    const-wide/16 v12, 0x0

    move/from16 v14, v16

    :goto_e
    const-wide/16 v15, 0x28

    add-long/2addr v15, v12

    cmp-long v4, v15, v7

    if-gtz v4, :cond_19

    const/16 v4, 0x190

    if-ge v14, v4, :cond_19

    long-to-int v15, v12

    .line 438
    invoke-static {v11, v15}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->curveAt(Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;I)I

    move-result v15

    .line 439
    iget v4, v11, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$HeEvent;->intensity:I

    mul-int/2addr v4, v15

    div-int/lit8 v4, v4, 0x64

    invoke-static {v4}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->heWeight(I)I

    move-result v4

    const/4 v15, 0x4

    invoke-static {v15, v4, v0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->amplitude(IIF)I

    move-result v4

    move-wide/from16 v24, v7

    add-long v7, v2, v12

    .line 440
    invoke-static {v5, v6, v7, v8}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v7

    if-eqz v19, :cond_18

    cmp-long v15, v7, v5

    if-gtz v15, :cond_18

    const/4 v15, 0x3

    .line 442
    invoke-static {v15, v4}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result v4

    if-nez v4, :cond_17

    return v20

    :cond_17
    move/from16 p1, v0

    move-object/from16 v21, v11

    move-wide/from16 v31, v12

    move-wide/from16 v11, v27

    goto :goto_f

    :cond_18
    const/4 v15, 0x3

    move/from16 p1, v0

    .line 446
    new-instance v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;

    move-object/from16 v21, v11

    move-wide/from16 v31, v12

    move-wide/from16 v11, v27

    invoke-direct {v0, v11, v12, v15, v4}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics$Pulse;-><init>(JII)V

    invoke-virtual {v1, v0, v7, v8}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    :goto_f
    add-int/lit8 v14, v14, 0x1

    const-wide/16 v7, 0x64

    add-long v7, v31, v7

    move/from16 v0, p1

    move-wide/from16 v27, v11

    move-object/from16 v11, v21

    const/16 v19, 0x0

    move-wide v12, v7

    move-wide/from16 v7, v24

    goto :goto_e

    :cond_19
    move/from16 p1, v0

    move-wide/from16 v24, v7

    move-wide/from16 v11, v27

    const/4 v15, 0x3

    .line 451
    invoke-static {v5, v6, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v2

    add-long v2, v2, v24

    invoke-static {v9, v10, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v9

    :goto_10
    add-int/lit8 v3, v22, 0x1

    move/from16 v0, p1

    move-wide v12, v11

    move v8, v15

    move-object/from16 v4, v23

    move-wide/from16 v15, v29

    const/4 v11, 0x2

    goto/16 :goto_5

    :cond_1a
    :goto_11
    move/from16 v16, v14

    if-nez v16, :cond_1b

    return v20

    :cond_1b
    if-eqz v19, :cond_1c

    .line 458
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->resolveSeh()Landroid/os/IBinder;

    move-result-object v0

    if-nez v0, :cond_1c

    .line 459
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    return v20

    :cond_1c
    sub-long/2addr v9, v5

    const-wide/16 v14, 0x14

    .line 463
    invoke-static {v14, v15, v9, v10}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v0

    long-to-int v0, v0

    return v0
.end method

.method public static prepareOneShot()V
    .locals 2

    .line 153
    :try_start_0
    sget-boolean v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sNonConstant:Z

    if-eqz v0, :cond_0

    const/16 v0, 0x2710

    const/4 v1, 0x0

    invoke-static {v1, v0}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sehPerform(II)Z

    move-result v0

    if-eqz v0, :cond_0

    .line 154
    sput-boolean v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sNonConstant:Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :catchall_0
    :cond_0
    return-void
.end method

.method private static prop(Ljava/lang/String;I)I
    .locals 5

    .line 738
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetInt:Ljava/lang/reflect/Method;

    if-nez v0, :cond_0

    .line 739
    const-string v0, "android.os.SystemProperties"

    invoke-static {v0}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v0

    const-string v1, "getInt"

    const/4 v2, 0x2

    new-array v2, v2, [Ljava/lang/Class;

    const-class v3, Ljava/lang/String;

    const/4 v4, 0x0

    aput-object v3, v2, v4

    sget-object v3, Ljava/lang/Integer;->TYPE:Ljava/lang/Class;

    const/4 v4, 0x1

    aput-object v3, v2, v4

    invoke-virtual {v0, v1, v2}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v0

    sput-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetInt:Ljava/lang/reflect/Method;

    .line 741
    :cond_0
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetInt:Ljava/lang/reflect/Method;

    invoke-static {p1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v1

    filled-new-array {p0, v1}, [Ljava/lang/Object;

    move-result-object p0

    const/4 v1, 0x0

    invoke-virtual {v0, v1, p0}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object p0

    check-cast p0, Ljava/lang/Integer;

    invoke-virtual {p0}, Ljava/lang/Integer;->intValue()I

    move-result p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return p0

    :catchall_0
    return p1
.end method

.method private static resolveSeh()Landroid/os/IBinder;
    .locals 9

    .line 680
    sget-object v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSeh:Landroid/os/IBinder;

    if-eqz v0, :cond_0

    .line 681
    invoke-interface {v0}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v1

    if-eqz v1, :cond_0

    return-object v0

    .line 684
    :cond_0
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 685
    sget-object v2, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    monitor-enter v2

    .line 686
    :try_start_0
    sget-object v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSeh:Landroid/os/IBinder;

    if-eqz v3, :cond_1

    .line 687
    invoke-interface {v3}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v4

    if-eqz v4, :cond_1

    .line 688
    monitor-exit v2

    return-object v3

    .line 691
    :cond_1
    sget v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehMisses:I

    const/4 v4, 0x0

    if-lez v3, :cond_3

    sget-wide v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehLastProbe:J

    sub-long v5, v0, v5

    const/4 v7, 0x6

    if-lt v3, v7, :cond_2

    const-wide/16 v7, 0x7530

    goto :goto_0

    :cond_2
    const-wide/16 v7, 0x7d0

    :goto_0
    cmp-long v3, v5, v7

    if-gez v3, :cond_3

    .line 692
    monitor-exit v2

    return-object v4

    .line 694
    :cond_3
    sput-wide v0, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehLastProbe:J
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    const/4 v0, 0x1

    .line 696
    :try_start_1
    sget-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    const/4 v3, 0x0

    if-nez v1, :cond_4

    .line 697
    const-string v1, "android.os.ServiceManager"

    invoke-static {v1}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v1

    const-string v5, "getService"

    new-array v6, v0, [Ljava/lang/Class;

    const-class v7, Ljava/lang/String;

    aput-object v7, v6, v3

    invoke-virtual {v1, v5, v6}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v1

    sput-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    .line 699
    :cond_4
    sget-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetService:Ljava/lang/reflect/Method;

    const-string v5, "android.hardware.vibrator.IVibrator/default"

    filled-new-array {v5}, [Ljava/lang/Object;

    move-result-object v5

    invoke-virtual {v1, v4, v5}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v1

    check-cast v1, Landroid/os/IBinder;

    .line 700
    sget-object v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetExtension:Ljava/lang/reflect/Method;

    if-nez v5, :cond_5

    .line 701
    const-class v5, Landroid/os/IBinder;

    const-string v6, "getExtension"

    new-array v7, v3, [Ljava/lang/Class;

    invoke-virtual {v5, v6, v4}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v5

    sput-object v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetExtension:Ljava/lang/reflect/Method;

    :cond_5
    if-nez v1, :cond_6

    move-object v1, v4

    goto :goto_1

    .line 703
    :cond_6
    sget-object v5, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGetExtension:Ljava/lang/reflect/Method;

    invoke-virtual {v5, v1, v4}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v1

    check-cast v1, Landroid/os/IBinder;

    :goto_1
    if-eqz v1, :cond_7

    .line 704
    const-string v5, "vendor.samsung.hardware.vibrator.ISehVibrator"

    invoke-interface {v1}, Landroid/os/IBinder;->getInterfaceDescriptor()Ljava/lang/String;

    move-result-object v6

    invoke-virtual {v5, v6}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v5

    if-eqz v5, :cond_7

    .line 705
    sput-object v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSeh:Landroid/os/IBinder;

    .line 706
    sput v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehMisses:I
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 707
    :try_start_2
    monitor-exit v2

    return-object v1

    .line 711
    :catchall_0
    :cond_7
    sget v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehMisses:I

    add-int/2addr v1, v0

    sput v1, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehMisses:I

    .line 712
    monitor-exit v2

    return-object v4

    :catchall_1
    move-exception v0

    .line 713
    monitor-exit v2
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    throw v0
.end method

.method private static sehPerform(II)Z
    .locals 10

    .line 637
    const-string v0, "OneOSVivoHaptics"

    .line 0
    const-string v1, "ISehVibrator refuses prebaked patterns (sep="

    const-string v2, "ISehVibrator tx14 sep="

    .line 637
    sget-boolean v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehRefused:Z

    if-eqz v3, :cond_0

    .line 638
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->oneShot(II)Z

    move-result p0

    return p0

    .line 640
    :cond_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->resolveSeh()Landroid/os/IBinder;

    move-result-object v3

    if-nez v3, :cond_1

    .line 642
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->oneShot(II)Z

    move-result p0

    return p0

    .line 644
    :cond_1
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v4

    .line 645
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v5

    const/4 v6, 0x0

    const/4 v7, 0x1

    .line 647
    :try_start_0
    const-string v8, "vendor.samsung.hardware.vibrator.ISehVibrator"

    invoke-virtual {v4, v8}, Landroid/os/Parcel;->writeInterfaceToken(Ljava/lang/String;)V

    .line 648
    invoke-virtual {v4, p0}, Landroid/os/Parcel;->writeInt(I)V

    if-nez p0, :cond_2

    const/16 v8, 0x2710

    goto :goto_0

    :cond_2
    move v8, p1

    .line 649
    :goto_0
    invoke-virtual {v4, v8}, Landroid/os/Parcel;->writeInt(I)V

    const/4 v8, 0x0

    .line 650
    invoke-virtual {v4, v8}, Landroid/os/Parcel;->writeInt(I)V

    const/16 v9, 0xe

    .line 651
    invoke-interface {v3, v9, v4, v5, v8}, Landroid/os/IBinder;->transact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    move-result v3

    if-nez v3, :cond_3

    .line 652
    sput-object v6, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSeh:Landroid/os/IBinder;
    :try_end_0
    .catch Ljava/lang/IllegalStateException; {:try_start_0 .. :try_end_0} :catch_0
    .catch Ljava/lang/UnsupportedOperationException; {:try_start_0 .. :try_end_0} :catch_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 674
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 675
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v8

    .line 655
    :cond_3
    :try_start_1
    invoke-virtual {v5}, Landroid/os/Parcel;->readException()V

    if-eqz p0, :cond_4

    .line 657
    sput-boolean v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sNonConstant:Z

    .line 658
    sput-boolean v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sGainDirty:Z
    :try_end_1
    .catch Ljava/lang/IllegalStateException; {:try_start_1 .. :try_end_1} :catch_0
    .catch Ljava/lang/UnsupportedOperationException; {:try_start_1 .. :try_end_1} :catch_0
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 674
    :cond_4
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 675
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v7

    :catchall_0
    move-exception v1

    .line 670
    :try_start_2
    sput-object v6, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSeh:Landroid/os/IBinder;

    .line 671
    new-instance v3, Ljava/lang/StringBuilder;

    invoke-direct {v3, v2}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v3, p0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v3}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v2

    invoke-static {v0, v2, v1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    .line 672
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->oneShot(II)Z

    move-result p0
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    .line 674
    :goto_1
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 675
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return p0

    :catch_0
    move-exception v2

    .line 663
    :try_start_3
    sget-boolean v3, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehRefused:Z

    if-nez v3, :cond_5

    .line 664
    invoke-virtual {v2}, Ljava/lang/RuntimeException;->getMessage()Ljava/lang/String;

    move-result-object v2

    new-instance v3, Ljava/lang/StringBuilder;

    invoke-direct {v3, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v3, p0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string v1, ": "

    invoke-virtual {v3, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v3, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    const-string v1, "); one-shots through IVibrator from now on"

    invoke-virtual {v3, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v3}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v1

    invoke-static {v0, v1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I

    .line 667
    :cond_5
    sput-boolean v7, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->sSehRefused:Z

    .line 668
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSVivoLinearHaptics;->oneShot(II)Z

    move-result p0
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_1

    goto :goto_1

    :catchall_1
    move-exception p0

    .line 674
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 675
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    .line 676
    throw p0
.end method

.method private static sepMs(I)I
    .locals 2

    const/4 v0, 0x2

    if-eq p0, v0, :cond_4

    const/4 v0, 0x3

    if-eq p0, v0, :cond_3

    const/4 v0, 0x5

    if-eq p0, v0, :cond_2

    const/16 v0, 0xe

    if-eq p0, v0, :cond_1

    const/16 v1, 0x29

    if-eq p0, v1, :cond_0

    return v0

    :cond_0
    const/16 p0, 0x8

    return p0

    :cond_1
    const/16 p0, 0x18

    return p0

    :cond_2
    const/16 p0, 0x1e

    return p0

    :cond_3
    const/16 p0, 0x28

    return p0

    :cond_4
    const/16 p0, 0x12

    return p0
.end method
