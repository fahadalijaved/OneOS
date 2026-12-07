.class public final Lcom/android/server/vibrator/OneOSLinearHaptics;
.super Ljava/lang/Object;
.source "OneOSLinearHaptics.java"


# annotations
.annotation system Ldalvik/annotation/MemberClasses;
    value = {
        Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;,
        Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;
    }
.end annotation


# static fields
.field private static final BREATH_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

.field private static final CAP_AMPLITUDE_CONTROL:J = 0x4L

.field private static final CAP_COMPOSE_EFFECTS:J = 0x20L

.field private static final DEFAULT_VMAX:I = 0x960

.field private static final HE_1_0_ITEM_V1:I = 0x11

.field private static final HE_1_0_ITEM_V3:I = 0x37

.field private static final HE_2_0_MAX_POINTS:I = 0x10

.field private static final HE_CONTINUOUS_EVENT:I = 0x1000

.field private static final HE_TRANSIENT_EVENT:I = 0x1001

.field private static final HE_VERSION_1_0:I = 0x1

.field private static final HE_VERSION_1_0_V3:I = 0x3

.field private static final HE_VERSION_2_0:I = 0x2

.field private static final LOCK:Ljava/lang/Object;

.field private static final MAX_COMPOSE_SIZE:I = 0xa

.field private static final MAX_PRIM_DELAY_MS:I = 0x3e8

.field private static final MAX_VMAX:I = 0x960

.field private static final MIN_TOUCH_VMAX:I = 0x2bc

.field private static final PREVIEW_CRISP_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

.field private static final PREVIEW_SOFT_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

.field private static final PRIM_CLICK:I = 0x1

.field private static final PRIM_LOW_TICK:I = 0x8

.field private static final PRIM_QUICK_FALL:I = 0x6

.field private static final PRIM_QUICK_RISE:I = 0x4

.field private static final PRIM_SLOW_RISE:I = 0x5

.field private static final PRIM_SPIN:I = 0x3

.field private static final PRIM_THUD:I = 0x2

.field private static final PRIM_TICK:I = 0x7

.field private static final SEH_DESCRIPTOR:Ljava/lang/String; = "vendor.samsung.hardware.vibrator.ISehVibrator"

.field private static final SEH_LOCK:Ljava/lang/Object;

.field private static final SEH_MAX_AMPLITUDE:I = 0x2710

.field private static final SEH_MIN_AMPLITUDE:I = 0x4b0

.field private static final SEH_TX_PERFORM_PREBAKED:I = 0xe

.field private static final SEH_VIBRATOR_SERVICE:Ljava/lang/String; = "android.hardware.vibrator.IVibrator/default"

.field private static final SEP_CLICK:I = 0x1

.field private static final SEP_DOUBLE:I = 0x5

.field private static final SEP_HEAVY:I = 0xe

.field private static final SEP_PUNCH_100:I = 0x3

.field private static final SEP_SOFT_RTP:I = 0x2

.field private static final SEP_TICK:I = 0x29

.field private static final SETTINGS_KEY_TOUCH_INTENSITY:Ljava/lang/String; = "touch_stepless_vibration_intensity"

.field private static final SETTINGS_LOCK:Ljava/lang/Object;

.field private static final STYLE_CRISP:I = 0x0

.field private static final STYLE_SOFT:I = 0x1

.field private static final TAG:Ljava/lang/String; = "OneOSLinearHaptics"

.field private static final TIER_CLICK:I = 0x1

.field private static final TIER_DOUBLE:I = 0x5

.field private static final TIER_HEAVY:I = 0x0

.field private static final TIER_PUNCH_100:I = 0x4

.field private static final TIER_SOFT:I = 0x3

.field private static final TIER_TICK:I = 0x2

.field private static final sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

.field private static sClearCallingIdentityMethod:Ljava/lang/reflect/Method;

.field private static volatile sCurrentScale:F

.field private static final sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

.field private static sExtContextField:Ljava/lang/reflect/Field;

.field private static final sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

.field private static sGetContentResolverMethod:Ljava/lang/reflect/Method;

.field private static volatile sGetExtensionMethod:Ljava/lang/reflect/Method;

.field private static volatile sGetServiceMethod:Ljava/lang/reflect/Method;

.field private static volatile sHandler:Landroid/os/Handler;

.field private static sHeStreamGen:J

.field private static sHeStreamPid:I

.field private static sHeStreamSeq:I

.field private static sHeStreamStartMs:J

.field private static volatile sInputFfNonConstant:Z

.field private static volatile sLastHal:Lcom/android/server/vibrator/HalVibrator;

.field private static volatile sLastOneShotStartMs:J

.field private static sLastSehProbeMs:J

.field private static volatile sMultiBeatActive:Z

.field private static volatile sNeedsExplicitOff:Z

.field private static sRestoreCallingIdentityMethod:Ljava/lang/reflect/Method;

.field private static volatile sRichtapAmpScale:F

.field private static volatile sSehBinder:Landroid/os/IBinder;

.field private static sSehProbeAttempts:I

.field private static sSettingsGetIntForUserMethod:Ljava/lang/reflect/Method;

.field private static sSettingsGetIntMethod:Ljava/lang/reflect/Method;

.field private static sSettingsInit:Z

.field private static sSettingsUnavailable:Z

.field private static final sStepSeq:Ljava/util/concurrent/atomic/AtomicLong;

.field private static volatile sTestSehPerformer:Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;

.field private static final sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;


# direct methods
.method static bridge synthetic -$$Nest$sfgetsCurrentScale()F
    .locals 1

    sget v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sCurrentScale:F

    return v0
.end method

.method static bridge synthetic -$$Nest$sfgetsGeneration()Ljava/util/concurrent/atomic/AtomicLong;
    .locals 1

    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    return-object v0
.end method

.method static bridge synthetic -$$Nest$smclampActiveAmp(F)F
    .locals 0

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result p0

    return p0
.end method

.method static bridge synthetic -$$Nest$smgetHandler()Landroid/os/Handler;
    .locals 1

    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getHandler()Landroid/os/Handler;

    move-result-object v0

    return-object v0
.end method

.method static bridge synthetic -$$Nest$smplayBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V
    .locals 0

    invoke-static/range {p0 .. p8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    return-void
.end method

.method static bridge synthetic -$$Nest$smplayComposeSingle(Lcom/android/server/vibrator/HalVibrator;IFJ)V
    .locals 0

    invoke-static {p0, p1, p2, p3, p4}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposeSingle(Lcom/android/server/vibrator/HalVibrator;IFJ)V

    return-void
.end method

.method static bridge synthetic -$$Nest$smplayContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V
    .locals 0

    invoke-static/range {p0 .. p8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V

    return-void
.end method

.method static bridge synthetic -$$Nest$smtryPlaySehTier(IF)Z
    .locals 0

    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tryPlaySehTier(IF)Z

    move-result p0

    return p0
.end method

.method static constructor <clinit>()V
    .locals 27

    .line 94
    new-instance v0, Ljava/lang/Object;

    invoke-direct {v0}, Ljava/lang/Object;-><init>()V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    .line 95
    new-instance v0, Ljava/lang/Object;

    invoke-direct {v0}, Ljava/lang/Object;-><init>()V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    .line 96
    new-instance v0, Ljava/lang/Object;

    invoke-direct {v0}, Ljava/lang/Object;-><init>()V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->SETTINGS_LOCK:Ljava/lang/Object;

    .line 97
    new-instance v0, Ljava/util/concurrent/atomic/AtomicInteger;

    const/16 v1, 0x960

    invoke-direct {v0, v1}, Ljava/util/concurrent/atomic/AtomicInteger;-><init>(I)V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    .line 98
    new-instance v0, Ljava/util/concurrent/atomic/AtomicInteger;

    const/4 v1, 0x0

    invoke-direct {v0, v1}, Ljava/util/concurrent/atomic/AtomicInteger;-><init>(I)V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    .line 99
    new-instance v0, Ljava/util/concurrent/atomic/AtomicLong;

    const-wide/16 v2, 0x0

    invoke-direct {v0, v2, v3}, Ljava/util/concurrent/atomic/AtomicLong;-><init>(J)V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    .line 100
    new-instance v0, Ljava/util/concurrent/atomic/AtomicLong;

    const-wide/16 v4, 0x1

    invoke-direct {v0, v4, v5}, Ljava/util/concurrent/atomic/AtomicLong;-><init>(J)V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sStepSeq:Ljava/util/concurrent/atomic/AtomicLong;

    .line 101
    new-instance v0, Ljava/util/concurrent/atomic/AtomicLong;

    invoke-direct {v0, v2, v3}, Ljava/util/concurrent/atomic/AtomicLong;-><init>(J)V

    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    const/high16 v0, 0x3f800000    # 1.0f

    .line 105
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sCurrentScale:F

    .line 106
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    .line 107
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 108
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 109
    sput-wide v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastOneShotStartMs:J

    const/4 v0, 0x1

    .line 110
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    .line 113
    sput v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehProbeAttempts:I

    .line 114
    sput-wide v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastSehProbeMs:J

    .line 119
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsInit:Z

    .line 120
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsUnavailable:Z

    const/4 v4, -0x1

    .line 128
    sput v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamPid:I

    .line 129
    sput v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamSeq:I

    .line 130
    sput-wide v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamStartMs:J

    const-wide/16 v2, -0x1

    .line 131
    sput-wide v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamGen:J

    const/4 v2, 0x5

    .line 329
    new-array v3, v2, [Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    new-instance v4, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v0}, [I

    move-result-object v7

    new-array v8, v0, [F

    const v5, 0x3f6b851f    # 0.92f

    aput v5, v8, v1

    filled-new-array {v1}, [I

    move-result-object v9

    const-wide/16 v10, 0x20

    const-wide/16 v5, 0x1a0

    invoke-direct/range {v4 .. v11}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v4, v3, v1

    new-instance v5, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v0}, [I

    move-result-object v8

    new-array v9, v0, [F

    const v4, 0x3f7ae148    # 0.98f

    aput v4, v9, v1

    filled-new-array {v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x20

    const-wide/16 v6, 0x729

    invoke-direct/range {v5 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v5, v3, v0

    new-instance v6, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v0, v0}, [I

    move-result-object v9

    const/4 v4, 0x2

    new-array v10, v4, [F

    fill-array-data v10, :array_0

    const/16 v5, 0x37

    filled-new-array {v1, v5}, [I

    move-result-object v11

    const-wide/16 v12, 0x6e

    const-wide/16 v7, 0x1335

    invoke-direct/range {v6 .. v13}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v6, v3, v4

    new-instance v7, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v0}, [I

    move-result-object v10

    new-array v11, v0, [F

    const v6, 0x3f75c28f    # 0.96f

    aput v6, v11, v1

    filled-new-array {v1}, [I

    move-result-object v12

    const-wide/16 v13, 0x20

    const-wide/16 v8, 0x159d

    invoke-direct/range {v7 .. v14}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    const/4 v6, 0x3

    aput-object v7, v3, v6

    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const/4 v7, 0x7

    filled-new-array {v7, v0}, [I

    move-result-object v11

    new-array v12, v4, [F

    fill-array-data v12, :array_1

    const/16 v7, 0x2d

    filled-new-array {v1, v7}, [I

    move-result-object v13

    const-wide/16 v14, 0x64

    const-wide/16 v9, 0x1817

    invoke-direct/range {v8 .. v15}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    const/4 v7, 0x4

    aput-object v8, v3, v7

    sput-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->PREVIEW_CRISP_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    .line 337
    new-array v3, v2, [Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const/16 v9, 0x8

    filled-new-array {v9}, [I

    move-result-object v11

    new-array v12, v0, [F

    const v16, 0x3f6147ae    # 0.88f

    aput v16, v12, v1

    filled-new-array {v1}, [I

    move-result-object v13

    const-wide/16 v14, 0x20

    move/from16 v17, v9

    const-wide/16 v9, 0x1a0

    move/from16 v18, v17

    invoke-direct/range {v8 .. v15}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v8, v3, v1

    new-instance v19, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array/range {v18 .. v18}, [I

    move-result-object v22

    new-array v8, v0, [F

    const v9, 0x3f70a3d7    # 0.94f

    aput v9, v8, v1

    filled-new-array {v1}, [I

    move-result-object v24

    const-wide/16 v25, 0x20

    const-wide/16 v20, 0x729

    move-object/from16 v23, v8

    invoke-direct/range {v19 .. v26}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v19, v3, v0

    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v7}, [I

    move-result-object v11

    new-array v12, v0, [F

    aput v16, v12, v1

    filled-new-array {v1}, [I

    move-result-object v13

    const-wide/16 v14, 0x8c

    const-wide/16 v9, 0x1335

    invoke-direct/range {v8 .. v15}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v8, v3, v4

    new-instance v19, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    move/from16 v8, v18

    filled-new-array {v8, v8}, [I

    move-result-object v22

    new-array v8, v4, [F

    fill-array-data v8, :array_2

    filled-new-array {v1, v5}, [I

    move-result-object v24

    const-wide/16 v25, 0x6e

    const-wide/16 v20, 0x159d

    move-object/from16 v23, v8

    invoke-direct/range {v19 .. v26}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v19, v3, v6

    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const/4 v5, 0x6

    filled-new-array {v5}, [I

    move-result-object v11

    new-array v12, v0, [F

    aput v16, v12, v1

    filled-new-array {v1}, [I

    move-result-object v13

    const-wide/16 v14, 0x64

    const-wide/16 v9, 0x1817

    invoke-direct/range {v8 .. v15}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v8, v3, v7

    sput-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->PREVIEW_SOFT_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    .line 345
    new-array v3, v7, [Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    new-instance v7, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v2}, [I

    move-result-object v10

    new-array v11, v0, [F

    const v15, 0x3f570a3d    # 0.84f

    aput v15, v11, v1

    filled-new-array {v1}, [I

    move-result-object v12

    const-wide/16 v13, 0x1e0

    const-wide/16 v8, 0x0

    invoke-direct/range {v7 .. v14}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v7, v3, v1

    new-instance v16, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v5}, [I

    move-result-object v19

    new-array v7, v0, [F

    const v8, 0x3f428f5c    # 0.76f

    aput v8, v7, v1

    filled-new-array {v1}, [I

    move-result-object v21

    const-wide/16 v22, 0x64

    const-wide/16 v17, 0x3b6

    move-object/from16 v20, v7

    invoke-direct/range {v16 .. v23}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v16, v3, v0

    new-instance v17, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v2}, [I

    move-result-object v20

    new-array v2, v0, [F

    aput v15, v2, v1

    filled-new-array {v1}, [I

    move-result-object v22

    const-wide/16 v23, 0x1e0

    const-wide/16 v18, 0x640

    move-object/from16 v21, v2

    invoke-direct/range {v17 .. v24}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v17, v3, v4

    new-instance v9, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    filled-new-array {v5}, [I

    move-result-object v12

    new-array v13, v0, [F

    aput v8, v13, v1

    filled-new-array {v1}, [I

    move-result-object v14

    const-wide/16 v15, 0x64

    const-wide/16 v10, 0x9f6

    invoke-direct/range {v9 .. v16}, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;-><init>(J[I[F[IJ)V

    aput-object v9, v3, v6

    sput-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->BREATH_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    return-void

    :array_0
    .array-data 4
        0x3f6b851f    # 0.92f
        0x3f800000    # 1.0f
    .end array-data

    :array_1
    .array-data 4
        0x3f666666    # 0.9f
        0x3f800000    # 1.0f
    .end array-data

    :array_2
    .array-data 4
        0x3f6147ae    # 0.88f
        0x3f75c28f    # 0.96f
    .end array-data
.end method

.method private constructor <init>()V
    .locals 0

    .line 352
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method private static applyAmplitudeIfActive(Lcom/android/server/vibrator/HalVibrator;F)V
    .locals 3

    if-eqz p0, :cond_0

    .line 1153
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->isCurrentlyActive(Lcom/android/server/vibrator/HalVibrator;)Z

    move-result v0

    if-eqz v0, :cond_0

    .line 1154
    invoke-interface {p0}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object v0

    if-eqz v0, :cond_0

    const-wide/16 v1, 0x20

    .line 1156
    invoke-virtual {v0, v1, v2}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v1

    if-nez v1, :cond_0

    const-wide/16 v1, 0x4

    .line 1157
    invoke-virtual {v0, v1, v2}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v0

    if-eqz v0, :cond_0

    .line 1158
    invoke-static {p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p1

    invoke-interface {p0, p1}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z

    :cond_0
    return-void
.end method

.method private static cancelPendingOnlyLocked()J
    .locals 4

    .line 2125
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->incrementAndGet()J

    move-result-wide v0

    .line 2126
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHandler:Landroid/os/Handler;

    if-eqz v2, :cond_0

    const/4 v3, 0x0

    .line 2128
    invoke-virtual {v2, v3}, Landroid/os/Handler;->removeCallbacksAndMessages(Ljava/lang/Object;)V

    :cond_0
    return-wide v0
.end method

.method private static clampActiveAmp(F)F
    .locals 2

    const v0, 0x3e0f5c29    # 0.14f

    cmpg-float v1, p0, v0

    if-gtz v1, :cond_0

    return v0

    :cond_0
    const/high16 v0, 0x3f800000    # 1.0f

    cmpl-float v1, p0, v0

    if-ltz v1, :cond_1

    return v0

    :cond_1
    return p0
.end method

.method private static clampAmp(F)F
    .locals 2

    const v0, 0x3d4ccccd    # 0.05f

    cmpg-float v1, p0, v0

    if-gtz v1, :cond_0

    return v0

    :cond_0
    const/high16 v0, 0x3f800000    # 1.0f

    cmpl-float v1, p0, v0

    if-ltz v1, :cond_1

    return v0

    :cond_1
    return p0
.end method

.method private static clampContinuousAmp(F)F
    .locals 2

    const v0, 0x3e19999a    # 0.15f

    cmpg-float v1, p0, v0

    if-gtz v1, :cond_0

    return v0

    :cond_0
    const/high16 v0, 0x3f800000    # 1.0f

    cmpl-float v1, p0, v0

    if-ltz v1, :cond_1

    return v0

    :cond_1
    return p0
.end method

.method public static completeOff(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 0

    .line 387
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->completeOffInternal(Lcom/android/server/vibrator/HalVibrator;)V

    return-void
.end method

.method private static completeOffInternal(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 4

    .line 2085
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 2086
    :try_start_1
    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    if-nez v1, :cond_0

    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    if-nez v1, :cond_0

    .line 2087
    monitor-exit v0

    return-void

    .line 2089
    :cond_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->cancelPendingOnlyLocked()J

    const/4 v1, 0x0

    .line 2090
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 2091
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 2092
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    const-wide/16 v2, 0x0

    invoke-virtual {v1, v2, v3}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 2093
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetHeStreamStateLocked()V

    .line 2094
    monitor-exit v0
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 2095
    :try_start_2
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    if-eqz p0, :cond_1

    .line 2097
    invoke-interface {p0}, Lcom/android/server/vibrator/HalVibrator;->off()Z
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    :cond_1
    return-void

    :catchall_0
    move-exception p0

    .line 2094
    :try_start_3
    monitor-exit v0
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    :try_start_4
    throw p0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_1

    :catchall_1
    move-exception p0

    .line 2100
    const-string v0, "OneOSLinearHaptics"

    const-string v1, "completeOffInternal failed"

    invoke-static {v0, v1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static curvePeakToFactor(I)F
    .locals 4

    if-gtz p0, :cond_0

    const p0, 0x3ed70a3d    # 0.42f

    return p0

    :cond_0
    const/16 v0, 0x64

    .line 1931
    invoke-static {v0, p0}, Ljava/lang/Math;->min(II)I

    move-result p0

    int-to-double v0, p0

    const-wide/high16 v2, 0x4059000000000000L    # 100.0

    div-double/2addr v0, v2

    .line 1932
    invoke-static {v0, v1}, Ljava/lang/Math;->sqrt(D)D

    move-result-wide v0

    double-to-float p0, v0

    const v0, 0x3f0a3d71    # 0.54f

    mul-float/2addr p0, v0

    const v0, 0x3eeb851f    # 0.46f

    add-float/2addr p0, v0

    return p0
.end method

.method private static getEffectiveTouchVmax()I
    .locals 15

    .line 2155
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->SETTINGS_LOCK:Ljava/lang/Object;

    monitor-enter v0

    .line 2156
    :try_start_0
    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsUnavailable:Z

    if-eqz v1, :cond_0

    .line 2157
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v1}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v1

    monitor-exit v0

    return v1

    .line 2159
    :cond_0
    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsInit:Z

    const/4 v2, 0x0

    const/4 v3, 0x0

    if-nez v1, :cond_1

    const/4 v1, 0x1

    .line 2160
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsInit:Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_4

    .line 2162
    :try_start_1
    const-class v4, Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;

    const-string v5, "mContext"

    invoke-virtual {v4, v5}, Ljava/lang/Class;->getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;

    move-result-object v4

    .line 2163
    invoke-virtual {v4, v1}, Ljava/lang/reflect/Field;->setAccessible(Z)V

    .line 2164
    const-string v5, "android.content.Context"

    invoke-static {v5}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v5

    .line 2165
    const-string v6, "getContentResolver"

    new-array v7, v2, [Ljava/lang/Class;

    invoke-virtual {v5, v6, v3}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v5

    .line 2166
    const-string v6, "android.content.ContentResolver"

    invoke-static {v6}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v6

    .line 2167
    const-string v7, "android.os.Binder"

    invoke-static {v7}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v7

    .line 2168
    const-string v8, "clearCallingIdentity"

    new-array v9, v2, [Ljava/lang/Class;

    invoke-virtual {v7, v8, v3}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v8

    .line 2169
    const-string v9, "restoreCallingIdentity"

    new-array v10, v1, [Ljava/lang/Class;

    sget-object v11, Ljava/lang/Long;->TYPE:Ljava/lang/Class;

    aput-object v11, v10, v2

    invoke-virtual {v7, v9, v10}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v7

    .line 2170
    const-string v9, "android.provider.Settings$System"

    invoke-static {v9}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v9
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_1

    const/4 v10, 0x2

    const/4 v11, 0x3

    .line 2173
    :try_start_2
    const-string v12, "getIntForUser"

    const/4 v13, 0x4

    new-array v13, v13, [Ljava/lang/Class;

    aput-object v6, v13, v2

    const-class v14, Ljava/lang/String;

    aput-object v14, v13, v1

    sget-object v14, Ljava/lang/Integer;->TYPE:Ljava/lang/Class;

    aput-object v14, v13, v10

    sget-object v14, Ljava/lang/Integer;->TYPE:Ljava/lang/Class;

    aput-object v14, v13, v11

    invoke-virtual {v9, v12, v13}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v12
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_0

    goto :goto_0

    :catchall_0
    move-object v12, v3

    .line 2177
    :goto_0
    :try_start_3
    const-string v13, "getInt"

    new-array v11, v11, [Ljava/lang/Class;

    aput-object v6, v11, v2

    const-class v6, Ljava/lang/String;

    aput-object v6, v11, v1

    sget-object v6, Ljava/lang/Integer;->TYPE:Ljava/lang/Class;

    aput-object v6, v11, v10

    invoke-virtual {v9, v13, v11}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v6

    .line 2178
    sput-object v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sExtContextField:Ljava/lang/reflect/Field;

    .line 2179
    sput-object v5, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetContentResolverMethod:Ljava/lang/reflect/Method;

    .line 2180
    sput-object v8, Lcom/android/server/vibrator/OneOSLinearHaptics;->sClearCallingIdentityMethod:Ljava/lang/reflect/Method;

    .line 2181
    sput-object v7, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRestoreCallingIdentityMethod:Ljava/lang/reflect/Method;

    .line 2182
    sput-object v12, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsGetIntForUserMethod:Ljava/lang/reflect/Method;

    .line 2183
    sput-object v6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsGetIntMethod:Ljava/lang/reflect/Method;
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_1

    goto :goto_1

    .line 2185
    :catchall_1
    :try_start_4
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsUnavailable:Z

    .line 2186
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v1}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v1

    monitor-exit v0

    return v1

    .line 2189
    :cond_1
    :goto_1
    monitor-exit v0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_4

    .line 2191
    :try_start_5
    invoke-static {v3}, Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;->getInstance(Ljava/lang/Object;)Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;

    move-result-object v0

    if-eqz v0, :cond_9

    .line 2192
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sExtContextField:Ljava/lang/reflect/Field;

    if-nez v1, :cond_2

    goto/16 :goto_3

    .line 2195
    :cond_2
    invoke-virtual {v1, v0}, Ljava/lang/reflect/Field;->get(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    if-nez v0, :cond_3

    .line 2197
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0

    return v0

    .line 2199
    :cond_3
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetContentResolverMethod:Ljava/lang/reflect/Method;

    invoke-virtual {v1, v0, v3}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    if-nez v0, :cond_4

    .line 2201
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0

    return v0

    .line 2203
    :cond_4
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sClearCallingIdentityMethod:Ljava/lang/reflect/Method;

    invoke-virtual {v1, v3, v3}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v1

    check-cast v1, Ljava/lang/Long;

    invoke-virtual {v1}, Ljava/lang/Long;->longValue()J
    :try_end_5
    .catchall {:try_start_5 .. :try_end_5} :catchall_3

    .line 2206
    :try_start_6
    sget-object v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsGetIntForUserMethod:Ljava/lang/reflect/Method;

    const/16 v5, 0x2bc

    const/4 v6, -0x1

    if-eqz v4, :cond_6

    .line 2207
    const-string v7, "touch_stepless_vibration_intensity"

    .line 2209
    invoke-static {v6}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v8

    const/4 v9, -0x2

    invoke-static {v9}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v9

    filled-new-array {v0, v7, v8, v9}, [Ljava/lang/Object;

    move-result-object v7

    .line 2207
    invoke-virtual {v4, v3, v7}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Ljava/lang/Integer;

    .line 2209
    invoke-virtual {v4}, Ljava/lang/Integer;->intValue()I

    move-result v4

    if-ge v4, v5, :cond_5

    .line 2211
    sget-object v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsGetIntForUserMethod:Ljava/lang/reflect/Method;

    const-string v7, "touch_stepless_vibration_intensity"

    .line 2213
    invoke-static {v6}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v6

    invoke-static {v2}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v2

    filled-new-array {v0, v7, v6, v2}, [Ljava/lang/Object;

    move-result-object v0

    .line 2211
    invoke-virtual {v4, v3, v0}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Ljava/lang/Integer;

    .line 2213
    invoke-virtual {v0}, Ljava/lang/Integer;->intValue()I

    move-result v6

    goto :goto_2

    :cond_5
    move v6, v4

    goto :goto_2

    .line 2215
    :cond_6
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSettingsGetIntMethod:Ljava/lang/reflect/Method;

    if-eqz v2, :cond_7

    .line 2216
    const-string v4, "touch_stepless_vibration_intensity"

    .line 2218
    invoke-static {v6}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v6

    filled-new-array {v0, v4, v6}, [Ljava/lang/Object;

    move-result-object v0

    .line 2216
    invoke-virtual {v2, v3, v0}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Ljava/lang/Integer;

    .line 2218
    invoke-virtual {v0}, Ljava/lang/Integer;->intValue()I

    move-result v6

    :cond_7
    :goto_2
    if-lt v6, v5, :cond_8

    const/16 v0, 0x960

    if-gt v6, v0, :cond_8

    .line 2221
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0, v6}, Ljava/util/concurrent/atomic/AtomicInteger;->set(I)V
    :try_end_6
    .catchall {:try_start_6 .. :try_end_6} :catchall_2

    .line 2225
    :try_start_7
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRestoreCallingIdentityMethod:Ljava/lang/reflect/Method;

    filled-new-array {v1}, [Ljava/lang/Object;

    move-result-object v1

    invoke-virtual {v0, v3, v1}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    return v6

    :cond_8
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRestoreCallingIdentityMethod:Ljava/lang/reflect/Method;

    filled-new-array {v1}, [Ljava/lang/Object;

    move-result-object v1

    invoke-virtual {v0, v3, v1}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    goto :goto_4

    :catchall_2
    move-exception v0

    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRestoreCallingIdentityMethod:Ljava/lang/reflect/Method;

    filled-new-array {v1}, [Ljava/lang/Object;

    move-result-object v1

    invoke-virtual {v2, v3, v1}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    .line 2226
    throw v0

    .line 2193
    :cond_9
    :goto_3
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0
    :try_end_7
    .catchall {:try_start_7 .. :try_end_7} :catchall_3

    return v0

    .line 2229
    :catchall_3
    :goto_4
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0

    return v0

    :catchall_4
    move-exception v1

    .line 2189
    :try_start_8
    monitor-exit v0
    :try_end_8
    .catchall {:try_start_8 .. :try_end_8} :catchall_4

    throw v1
.end method

.method private static getHandler()Landroid/os/Handler;
    .locals 4

    .line 2267
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHandler:Landroid/os/Handler;

    if-nez v0, :cond_1

    .line 2269
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v1

    .line 2270
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHandler:Landroid/os/Handler;

    if-nez v0, :cond_0

    .line 2272
    new-instance v0, Landroid/os/HandlerThread;

    const-string v2, "OneOSLinearHaptics"

    const/4 v3, -0x8

    invoke-direct {v0, v2, v3}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;I)V

    .line 2273
    invoke-virtual {v0}, Landroid/os/HandlerThread;->start()V

    .line 2274
    invoke-virtual {v0}, Landroid/os/HandlerThread;->getLooper()Landroid/os/Looper;

    move-result-object v0

    .line 2275
    new-instance v2, Landroid/os/Handler;

    invoke-direct {v2, v0}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    .line 2276
    sput-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHandler:Landroid/os/Handler;

    move-object v0, v2

    .line 2278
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

.method public static getTouchStyle(Lcom/android/server/vibrator/OplusVibratorHalWrapper;)I
    .locals 0

    .line 427
    sget-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {p0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result p0

    return p0
.end method

.method public static getVibratorStatus(Lcom/android/server/vibrator/OplusVibratorHalWrapper;)I
    .locals 0

    const/4 p0, 0x0

    .line 404
    :try_start_0
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->isCurrentlyActive(Lcom/android/server/vibrator/HalVibrator;)Z

    move-result p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return p0

    :catchall_0
    const/4 p0, 0x0

    return p0
.end method

.method private static interpCurveAt([I[III)I
    .locals 3

    if-gtz p2, :cond_0

    const/16 p0, 0x64

    return p0

    :cond_0
    const/4 v0, 0x0

    .line 1905
    aget v1, p0, v0

    if-gt p3, v1, :cond_1

    .line 1906
    aget p0, p1, v0

    return p0

    :cond_1
    add-int/lit8 v0, p2, -0x1

    .line 1908
    aget v1, p0, v0

    if-lt p3, v1, :cond_2

    .line 1909
    aget p0, p1, v0

    return p0

    :cond_2
    const/4 v1, 0x1

    :goto_0
    if-ge v1, p2, :cond_5

    .line 1912
    aget v2, p0, v1

    if-gt p3, v2, :cond_4

    add-int/lit8 p2, v1, -0x1

    .line 1914
    aget p0, p0, p2

    .line 1915
    aget p2, p1, p2

    .line 1916
    aget p1, p1, v1

    if-gt v2, p0, :cond_3

    .line 1918
    invoke-static {p2, p1}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0

    :cond_3
    sub-int/2addr p3, p0

    int-to-float p3, p3

    sub-int/2addr v2, p0

    int-to-float p0, v2

    div-float/2addr p3, p0

    int-to-float p0, p2

    sub-int/2addr p1, p2

    int-to-float p1, p1

    mul-float/2addr p1, p3

    add-float/2addr p0, p1

    .line 1921
    invoke-static {p0}, Ljava/lang/Math;->round(F)I

    move-result p0

    return p0

    :cond_4
    add-int/lit8 v1, v1, 0x1

    goto :goto_0

    .line 1924
    :cond_5
    aget p0, p1, v0

    return p0
.end method

.method private static invalidateSehBinder()V
    .locals 2

    .line 722
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    monitor-enter v0

    const/4 v1, 0x0

    .line 723
    :try_start_0
    sput-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehBinder:Landroid/os/IBinder;

    .line 724
    monitor-exit v0

    return-void

    :catchall_0
    move-exception v1

    monitor-exit v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    throw v1
.end method

.method private static isCurrentlyActive(Lcom/android/server/vibrator/HalVibrator;)Z
    .locals 4

    .line 2141
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    const-wide/16 v2, 0x0

    cmp-long v2, v0, v2

    if-lez v2, :cond_0

    .line 2142
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v2

    cmp-long v0, v2, v0

    if-gez v0, :cond_0

    const/4 p0, 0x1

    return p0

    :cond_0
    if-eqz p0, :cond_1

    .line 2147
    :try_start_0
    invoke-interface {p0}, Lcom/android/server/vibrator/HalVibrator;->isVibrating()Z

    move-result p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return p0

    :catchall_0
    :cond_1
    const/4 p0, 0x0

    return p0
.end method

.method private static isNotificationWaveform(I)Z
    .locals 1

    const/16 v0, 0x50

    if-lt p0, v0, :cond_0

    const/16 v0, 0x59

    if-le p0, v0, :cond_7

    :cond_0
    const/16 v0, 0x60

    if-eq p0, v0, :cond_7

    const/16 v0, 0x61

    if-eq p0, v0, :cond_7

    const/16 v0, 0x7b

    if-eq p0, v0, :cond_7

    const/16 v0, 0x7d

    if-lt p0, v0, :cond_1

    const/16 v0, 0x85

    if-le p0, v0, :cond_7

    :cond_1
    const/16 v0, 0x96

    if-eq p0, v0, :cond_7

    const/16 v0, 0xaa

    if-eq p0, v0, :cond_7

    const/16 v0, 0xc7

    if-eq p0, v0, :cond_7

    const/16 v0, 0xed

    if-lt p0, v0, :cond_2

    const/16 v0, 0x104

    if-le p0, v0, :cond_7

    :cond_2
    const/16 v0, 0x12c

    if-eq p0, v0, :cond_7

    const/16 v0, 0x12d

    if-eq p0, v0, :cond_7

    const/16 v0, 0x140

    if-lt p0, v0, :cond_3

    const/16 v0, 0x15f

    if-le p0, v0, :cond_7

    :cond_3
    const/16 v0, 0x16e

    if-lt p0, v0, :cond_4

    const/16 v0, 0x172

    if-le p0, v0, :cond_7

    :cond_4
    const/16 v0, 0x187

    if-lt p0, v0, :cond_5

    const/16 v0, 0x19a

    if-le p0, v0, :cond_7

    :cond_5
    const/16 v0, 0x1d7

    if-lt p0, v0, :cond_6

    const/16 v0, 0x1dc

    if-gt p0, v0, :cond_6

    goto :goto_0

    :cond_6
    const/4 p0, 0x0

    return p0

    :cond_7
    :goto_0
    const/4 p0, 0x1

    return p0
.end method

.method private static isRingtoneOrAlarmWaveform(I)Z
    .locals 1

    const/16 v0, 0x11

    if-lt p0, v0, :cond_0

    const/16 v0, 0x2d

    if-le p0, v0, :cond_c

    :cond_0
    const/16 v0, 0x31

    if-eq p0, v0, :cond_c

    const/16 v0, 0x46

    if-lt p0, v0, :cond_1

    const/16 v0, 0x4f

    if-le p0, v0, :cond_c

    :cond_1
    const/16 v0, 0x5a

    if-lt p0, v0, :cond_2

    const/16 v0, 0x5f

    if-le p0, v0, :cond_c

    :cond_2
    const/16 v0, 0x62

    if-eq p0, v0, :cond_c

    const/16 v0, 0x63

    if-eq p0, v0, :cond_c

    const/16 v0, 0x77

    if-eq p0, v0, :cond_c

    const/16 v0, 0x79

    if-eq p0, v0, :cond_c

    const/16 v0, 0x7c

    if-eq p0, v0, :cond_c

    const/16 v0, 0x86

    if-lt p0, v0, :cond_3

    const/16 v0, 0x95

    if-le p0, v0, :cond_c

    :cond_3
    const/16 v0, 0x97

    if-lt p0, v0, :cond_4

    const/16 v0, 0x99

    if-le p0, v0, :cond_c

    :cond_4
    const/16 v0, 0xa1

    if-lt p0, v0, :cond_5

    const/16 v0, 0xa3

    if-le p0, v0, :cond_c

    :cond_5
    const/16 v0, 0xc6

    if-eq p0, v0, :cond_c

    const/16 v0, 0xc8

    if-lt p0, v0, :cond_6

    const/16 v0, 0xec

    if-le p0, v0, :cond_c

    :cond_6
    const/16 v0, 0x106

    if-lt p0, v0, :cond_7

    const/16 v0, 0x12b

    if-le p0, v0, :cond_c

    :cond_7
    const/16 v0, 0x160

    if-lt p0, v0, :cond_8

    const/16 v0, 0x162

    if-le p0, v0, :cond_c

    :cond_8
    const/16 v0, 0x173

    if-lt p0, v0, :cond_9

    const/16 v0, 0x186

    if-le p0, v0, :cond_c

    :cond_9
    const/16 v0, 0x1dd

    if-lt p0, v0, :cond_a

    const/16 v0, 0x1e6

    if-le p0, v0, :cond_c

    :cond_a
    const/16 v0, 0x1f4

    if-lt p0, v0, :cond_b

    const/16 v0, 0x21b

    if-gt p0, v0, :cond_b

    goto :goto_0

    :cond_b
    const/4 p0, 0x0

    return p0

    :cond_c
    :goto_0
    const/4 p0, 0x1

    return p0
.end method

.method public static off(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 0

    .line 382
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->stopVibrationInternal(Lcom/android/server/vibrator/HalVibrator;)V

    return-void
.end method

.method public static on(Lcom/android/server/vibrator/HalVibrator;IIZJ)V
    .locals 1

    if-nez p0, :cond_0

    return-void

    .line 360
    :cond_0
    :try_start_0
    sput-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;

    .line 361
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->startFreshLocked()J

    move-result-wide p4

    const/16 v0, 0x2bc

    if-lt p2, v0, :cond_3

    const/16 v0, 0x960

    if-gt p2, v0, :cond_3

    if-nez p3, :cond_1

    const/4 v0, 0x1

    if-eq p1, v0, :cond_2

    const/4 v0, 0x2

    if-eq p1, v0, :cond_2

    const/4 v0, 0x6

    if-eq p1, v0, :cond_2

    :cond_1
    if-eqz p3, :cond_3

    const/16 v0, 0x6e

    if-eq p1, v0, :cond_2

    const/16 v0, 0x6f

    if-eq p1, v0, :cond_2

    const/16 v0, 0x70

    if-ne p1, v0, :cond_3

    .line 365
    :cond_2
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0, p2}, Ljava/util/concurrent/atomic/AtomicInteger;->set(I)V

    .line 367
    :cond_3
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result p2

    .line 368
    sput p2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sCurrentScale:F

    if-nez p3, :cond_4

    .line 371
    invoke-static {p0, p1, p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRamEffect(Lcom/android/server/vibrator/HalVibrator;IF)V

    return-void

    .line 373
    :cond_4
    invoke-static {p0, p4, p5, p1, p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRtpEffect(Lcom/android/server/vibrator/HalVibrator;JIF)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    :catchall_0
    move-exception p0

    .line 376
    new-instance p2, Ljava/lang/StringBuilder;

    const-string p4, "on failed wf="

    invoke-direct {p2, p4}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {p2, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    const-string p1, " rtp="

    invoke-virtual {p2, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {p2, p3}, Ljava/lang/StringBuilder;->append(Z)Ljava/lang/StringBuilder;

    invoke-virtual {p2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    const-string p2, "OneOSLinearHaptics"

    invoke-static {p2, p1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static parseHe10([IILjava/util/List;)V
    .locals 20
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "([II",
            "Ljava/util/List<",
            "Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;",
            ">;)V"
        }
    .end annotation

    move-object/from16 v0, p0

    move/from16 v1, p1

    .line 1121
    array-length v2, v0

    const/16 v3, 0x11

    if-ne v1, v3, :cond_0

    const/4 v3, 0x3

    goto :goto_0

    :cond_0
    const/16 v3, 0x10

    :goto_0
    const/4 v5, 0x1

    :goto_1
    add-int v6, v5, v1

    if-gt v6, v2, :cond_6

    .line 1125
    aget v7, v0, v5

    add-int/lit8 v8, v5, 0x1

    .line 1126
    aget v8, v0, v8

    add-int/lit8 v9, v5, 0x2

    .line 1127
    aget v14, v0, v9

    add-int/lit8 v9, v5, 0x3

    .line 1128
    aget v15, v0, v9

    add-int/lit8 v9, v5, 0x4

    .line 1129
    aget v16, v0, v9

    const/16 v9, 0x1000

    const/4 v10, 0x0

    if-ne v7, v9, :cond_1

    const/4 v13, 0x1

    goto :goto_2

    :cond_1
    move v13, v10

    :goto_2
    if-eqz v13, :cond_3

    add-int/lit8 v11, v5, 0x6

    if-gt v11, v2, :cond_3

    add-int/lit8 v5, v5, 0x5

    .line 1134
    aget v5, v0, v5

    invoke-static {v10, v5}, Ljava/lang/Math;->max(II)I

    move-result v5

    invoke-static {v3, v5}, Ljava/lang/Math;->min(II)I

    move-result v5

    if-lez v5, :cond_3

    mul-int/lit8 v12, v5, 0x3

    add-int/2addr v12, v11

    if-gt v12, v6, :cond_3

    .line 1136
    new-array v12, v5, [I

    const/16 v19, 0x1

    .line 1137
    new-array v4, v5, [I

    :goto_3
    if-ge v10, v5, :cond_2

    mul-int/lit8 v17, v10, 0x3

    add-int v17, v11, v17

    .line 1140
    aget v18, v0, v17

    aput v18, v12, v10

    add-int/lit8 v17, v17, 0x1

    .line 1141
    aget v17, v0, v17

    aput v17, v4, v10

    add-int/lit8 v10, v10, 0x1

    goto :goto_3

    :cond_2
    move-object/from16 v18, v4

    move-object/from16 v17, v12

    goto :goto_4

    :cond_3
    const/16 v19, 0x1

    const/4 v12, 0x0

    move-object/from16 v17, v12

    move-object/from16 v18, v17

    :goto_4
    if-eq v7, v9, :cond_5

    const/16 v4, 0x1001

    if-ne v7, v4, :cond_4

    goto :goto_5

    :cond_4
    move-object/from16 v4, p2

    goto :goto_6

    .line 1146
    :cond_5
    :goto_5
    new-instance v10, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    int-to-long v11, v8

    invoke-direct/range {v10 .. v18}, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;-><init>(JZIII[I[I)V

    move-object/from16 v4, p2

    invoke-interface {v4, v10}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :goto_6
    move v5, v6

    goto :goto_1

    :cond_6
    return-void
.end method

.method private static parseHe20([ILjava/util/List;)V
    .locals 22
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "([I",
            "Ljava/util/List<",
            "Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;",
            ">;)V"
        }
    .end annotation

    move-object/from16 v0, p0

    .line 1074
    array-length v1, v0

    const/4 v2, 0x5

    move v3, v2

    :goto_0
    add-int/lit8 v4, v3, 0x3

    if-gt v4, v1, :cond_9

    add-int/lit8 v5, v3, 0x1

    .line 1077
    aget v5, v0, v5

    add-int/lit8 v3, v3, 0x2

    .line 1078
    aget v3, v0, v3

    if-ltz v3, :cond_9

    const/16 v6, 0x100

    if-le v3, v6, :cond_0

    goto/16 :goto_7

    :cond_0
    const/4 v6, 0x0

    move v7, v6

    :goto_1
    if-ge v7, v3, :cond_8

    add-int/lit8 v8, v4, 0x7

    if-le v8, v1, :cond_1

    goto/16 :goto_7

    .line 1087
    :cond_1
    aget v9, v0, v4

    add-int/lit8 v10, v4, 0x1

    .line 1088
    aget v10, v0, v10

    if-lt v10, v2, :cond_9

    add-int/lit8 v11, v4, 0x2

    add-int/2addr v11, v10

    if-le v11, v1, :cond_2

    goto/16 :goto_7

    :cond_2
    add-int/lit8 v11, v4, 0x3

    .line 1092
    aget v11, v0, v11

    add-int/lit8 v12, v4, 0x4

    .line 1093
    aget v17, v0, v12

    add-int/lit8 v12, v4, 0x5

    .line 1094
    aget v18, v0, v12

    add-int/lit8 v12, v4, 0x6

    .line 1095
    aget v19, v0, v12

    const/16 v12, 0x1000

    const/4 v13, 0x1

    if-ne v9, v12, :cond_3

    move/from16 v16, v13

    goto :goto_2

    :cond_3
    move/from16 v16, v6

    :goto_2
    if-eqz v16, :cond_5

    const/4 v14, 0x6

    if-lt v10, v14, :cond_5

    add-int/lit8 v14, v4, 0x8

    if-gt v14, v1, :cond_5

    .line 1100
    aget v8, v0, v8

    invoke-static {v6, v8}, Ljava/lang/Math;->max(II)I

    move-result v8

    const/16 v15, 0x10

    invoke-static {v15, v8}, Ljava/lang/Math;->min(II)I

    move-result v8

    if-lez v8, :cond_5

    mul-int/lit8 v15, v8, 0x3

    add-int/2addr v15, v14

    if-gt v15, v1, :cond_5

    .line 1102
    new-array v15, v8, [I

    .line 1103
    new-array v2, v8, [I

    :goto_3
    if-ge v6, v8, :cond_4

    mul-int/lit8 v20, v6, 0x3

    add-int v20, v14, v20

    .line 1106
    aget v21, v0, v20

    aput v21, v15, v6

    add-int/lit8 v20, v20, 0x1

    .line 1107
    aget v20, v0, v20

    aput v20, v2, v6

    add-int/lit8 v6, v6, 0x1

    goto :goto_3

    :cond_4
    move-object/from16 v21, v2

    move-object/from16 v20, v15

    goto :goto_4

    :cond_5
    const/4 v15, 0x0

    move-object/from16 v20, v15

    move-object/from16 v21, v20

    :goto_4
    if-eq v9, v12, :cond_7

    const/16 v2, 0x1001

    if-ne v9, v2, :cond_6

    goto :goto_5

    :cond_6
    move-object/from16 v2, p1

    goto :goto_6

    .line 1112
    :cond_7
    :goto_5
    new-instance v13, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    int-to-long v8, v5

    int-to-long v11, v11

    add-long v14, v8, v11

    invoke-direct/range {v13 .. v21}, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;-><init>(JZIII[I[I)V

    move-object/from16 v2, p1

    invoke-interface {v2, v13}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    :goto_6
    add-int/lit8 v10, v10, 0x2

    add-int/2addr v4, v10

    add-int/lit8 v7, v7, 0x1

    const/4 v2, 0x5

    const/4 v6, 0x0

    goto/16 :goto_1

    :cond_8
    move-object/from16 v2, p1

    move v3, v4

    const/4 v2, 0x5

    goto/16 :goto_0

    :cond_9
    :goto_7
    return-void
.end method

.method private static performSehPrebaked(II)Z
    .locals 7

    const-string v0, "ISehVibrator tx14 failed sep="

    const/16 v1, 0x2710

    if-nez p0, :cond_0

    goto :goto_0

    :cond_0
    const/16 v2, 0x4b0

    .line 730
    invoke-static {v1, p1}, Ljava/lang/Math;->min(II)I

    move-result p1

    invoke-static {v2, p1}, Ljava/lang/Math;->max(II)I

    move-result v1

    .line 731
    :goto_0
    sget-object p1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTestSehPerformer:Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;

    const/4 v2, 0x1

    const/4 v3, 0x0

    if-eqz p1, :cond_2

    .line 734
    :try_start_0
    invoke-interface {p1, p0, v1, v3}, Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;->performPrebaked(IIZ)Z

    move-result p1

    if-eqz p1, :cond_1

    if-eqz p0, :cond_1

    .line 736
    sput-boolean v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_1
    return p1

    :catchall_0
    return v3

    .line 743
    :cond_2
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveSehBinder()Landroid/os/IBinder;

    move-result-object p1

    if-nez p1, :cond_3

    return v3

    .line 747
    :cond_3
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v4

    .line 748
    invoke-static {}, Landroid/os/Parcel;->obtain()Landroid/os/Parcel;

    move-result-object v5

    .line 750
    :try_start_1
    const-string v6, "vendor.samsung.hardware.vibrator.ISehVibrator"

    invoke-virtual {v4, v6}, Landroid/os/Parcel;->writeInterfaceToken(Ljava/lang/String;)V

    .line 751
    invoke-virtual {v4, p0}, Landroid/os/Parcel;->writeInt(I)V

    .line 752
    invoke-virtual {v4, v1}, Landroid/os/Parcel;->writeInt(I)V

    .line 753
    invoke-virtual {v4, v3}, Landroid/os/Parcel;->writeInt(I)V

    const/16 v1, 0xe

    .line 754
    invoke-interface {p1, v1, v4, v5, v3}, Landroid/os/IBinder;->transact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    move-result p1

    if-nez p1, :cond_4

    .line 756
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->invalidateSehBinder()V
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_1

    .line 769
    :goto_1
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 770
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v3

    .line 759
    :cond_4
    :try_start_2
    invoke-virtual {v5}, Landroid/os/Parcel;->readException()V

    if-eqz p0, :cond_5

    .line 761
    sput-boolean v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    .line 769
    :cond_5
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 770
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    return v2

    :catchall_1
    move-exception p1

    .line 765
    :try_start_3
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->invalidateSehBinder()V

    .line 766
    const-string v1, "OneOSLinearHaptics"

    new-instance v2, Ljava/lang/StringBuilder;

    invoke-direct {v2, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v2, p0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p0

    invoke-static {v1, p0, p1}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_2

    goto :goto_1

    :catchall_2
    move-exception p0

    .line 769
    invoke-virtual {v5}, Landroid/os/Parcel;->recycle()V

    .line 770
    invoke-virtual {v4}, Landroid/os/Parcel;->recycle()V

    .line 771
    throw p0
.end method

.method private static playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V
    .locals 17

    move-object/from16 v1, p3

    move-object/from16 v2, p4

    move-object/from16 v3, p5

    .line 2024
    :try_start_0
    array-length v0, v1

    array-length v4, v2

    array-length v5, v3

    const/16 v6, 0xa

    invoke-static {v5, v6}, Ljava/lang/Math;->min(II)I

    move-result v5

    invoke-static {v4, v5}, Ljava/lang/Math;->min(II)I

    move-result v4

    invoke-static {v0, v4}, Ljava/lang/Math;->min(II)I

    move-result v4

    if-gtz v4, :cond_0

    goto/16 :goto_3

    :cond_0
    const/4 v0, 0x0

    move v5, v0

    :goto_0
    if-ge v5, v4, :cond_2

    .line 2030
    aget v6, v2, v5

    mul-float v6, v6, p8

    invoke-static {v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v6

    .line 2031
    aget v7, v1, v5

    invoke-static {v7, v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->primToTier(IF)I

    move-result v6

    if-gez v6, :cond_1

    :goto_1
    move-object/from16 v0, p0

    move-wide/from16 v5, p6

    move/from16 v7, p8

    goto :goto_4

    :cond_1
    add-int/lit8 v5, v5, 0x1

    goto :goto_0

    .line 2037
    :cond_2
    aget v5, v2, v0

    mul-float v5, v5, p8

    invoke-static {v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v5

    .line 2038
    aget v0, v1, v0

    invoke-static {v0, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->primToTier(IF)I

    move-result v0

    .line 2039
    invoke-static {v0, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tryPlaySehTier(IF)Z

    move-result v6

    if-eqz v6, :cond_4

    const/4 v6, 0x1

    if-le v4, v6, :cond_3

    .line 2041
    sget-object v7, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v7}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v10

    .line 2042
    invoke-static {v0, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->sehDurEstimateMs(IF)J

    move-result-wide v7

    .line 2043
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getHandler()Landroid/os/Handler;

    move-result-object v0

    :goto_2
    if-ge v6, v4, :cond_3

    .line 2045
    aget v5, v3, v6

    int-to-long v12, v5

    const-wide/16 v14, 0x12

    invoke-static {v14, v15, v12, v13}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v12

    add-long/2addr v7, v12

    .line 2046
    aget v5, v2, v6

    mul-float v5, v5, p8

    invoke-static {v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v14

    .line 2047
    aget v5, v1, v6

    invoke-static {v5, v14}, Lcom/android/server/vibrator/OneOSLinearHaptics;->primToTier(IF)I

    move-result v12

    move-wide v15, v7

    .line 2048
    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;

    aget v13, v1, v6

    move-object/from16 v9, p0

    move-wide v1, v15

    invoke-direct/range {v8 .. v14}, Lcom/android/server/vibrator/OneOSLinearHaptics$SehTierTask;-><init>(Lcom/android/server/vibrator/HalVibrator;JIIF)V

    invoke-virtual {v0, v8, v1, v2}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    .line 2049
    invoke-static {v12, v14}, Lcom/android/server/vibrator/OneOSLinearHaptics;->sehDurEstimateMs(IF)J

    move-result-wide v7

    add-long/2addr v7, v1

    add-int/lit8 v6, v6, 0x1

    move-object/from16 v1, p3

    move-object/from16 v2, p4

    goto :goto_2

    :cond_3
    :goto_3
    return-void

    :cond_4
    move-object/from16 v1, p3

    move-object/from16 v2, p4

    goto :goto_1

    .line 2055
    :goto_4
    invoke-static/range {v0 .. v7}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposeArray(Lcom/android/server/vibrator/HalVibrator;[I[F[IIJF)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    :catchall_0
    move-exception v0

    .line 2057
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "playBeatNow failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static playComposeArray(Lcom/android/server/vibrator/HalVibrator;[I[F[IIJF)V
    .locals 16

    move-object/from16 v0, p0

    move/from16 v1, p4

    .line 1987
    :try_start_0
    invoke-interface {v0}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object v7

    .line 1988
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sStepSeq:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v2}, Ljava/util/concurrent/atomic/AtomicLong;->getAndIncrement()J

    move-result-wide v3

    const-wide/16 v8, 0x4

    const-wide/16 v10, 0x0

    if-eqz v7, :cond_2

    const-wide/16 v5, 0x20

    .line 1989
    invoke-virtual {v7, v5, v6}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v2

    if-eqz v2, :cond_2

    if-lez v1, :cond_2

    .line 1992
    invoke-virtual {v7, v8, v9}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v2

    if-eqz v2, :cond_0

    const/high16 v2, 0x3f800000    # 1.0f

    .line 1993
    invoke-interface {v0, v2}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z

    .line 1995
    :cond_0
    new-array v5, v1, [Landroid/os/vibrator/PrimitiveSegment;

    const/4 v2, 0x0

    move v6, v2

    :goto_0
    if-ge v6, v1, :cond_1

    .line 1997
    aget v12, p3, v6

    const/16 v13, 0x3e8

    invoke-static {v13, v12}, Ljava/lang/Math;->min(II)I

    move-result v12

    invoke-static {v2, v12}, Ljava/lang/Math;->max(II)I

    move-result v12

    .line 1998
    aget v13, p2, v6

    mul-float v13, v13, p7

    invoke-static {v13}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v13

    .line 1999
    new-instance v14, Landroid/os/vibrator/PrimitiveSegment;

    aget v15, p1, v6

    invoke-direct {v14, v15, v13, v12, v2}, Landroid/os/vibrator/PrimitiveSegment;-><init>(IFII)V

    aput-object v14, v5, v6

    add-int/lit8 v6, v6, 0x1

    goto :goto_0

    :cond_1
    const/4 v1, 0x1

    .line 2001
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    const-wide/16 v1, 0x0

    .line 2002
    invoke-interface/range {v0 .. v5}, Lcom/android/server/vibrator/HalVibrator;->on(JJ[Landroid/os/vibrator/PrimitiveSegment;)J

    move-result-wide v1

    cmp-long v0, v1, v10

    if-lez v0, :cond_2

    goto :goto_1

    :cond_2
    cmp-long v0, p5, v10

    if-lez v0, :cond_4

    .line 2008
    sget-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    if-eqz v0, :cond_3

    .line 2009
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetSehToConstantMode()Z

    :cond_3
    const-wide/16 v1, 0x0

    move-object/from16 v0, p0

    move-wide/from16 v5, p5

    .line 2011
    invoke-interface/range {v0 .. v6}, Lcom/android/server/vibrator/HalVibrator;->on(JJJ)J

    move-result-wide v1

    cmp-long v1, v1, v10

    if-lez v1, :cond_4

    if-eqz v7, :cond_4

    .line 2012
    invoke-virtual {v7, v8, v9}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v1

    if-eqz v1, :cond_4

    .line 2013
    invoke-static/range {p7 .. p7}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v1

    invoke-interface {v0, v1}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_4
    :goto_1
    return-void

    :catchall_0
    move-exception v0

    .line 2017
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "playComposeArray failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static playComposeSingle(Lcom/android/server/vibrator/HalVibrator;IFJ)V
    .locals 8

    .line 1981
    filled-new-array {p1}, [I

    move-result-object v1

    const/4 p1, 0x1

    new-array v2, p1, [F

    const/4 p1, 0x0

    aput p2, v2, p1

    filled-new-array {p1}, [I

    move-result-object v3

    const/4 v4, 0x1

    const/high16 v7, 0x3f800000    # 1.0f

    move-object v0, p0

    move-wide v5, p3

    invoke-static/range {v0 .. v7}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposeArray(Lcom/android/server/vibrator/HalVibrator;[I[F[IIJF)V

    return-void
.end method

.method private static playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V
    .locals 13

    .line 1704
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    .line 1705
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v2

    const/4 v3, 0x0

    .line 1706
    :try_start_0
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    const-wide/16 v4, 0x78

    cmp-long v4, p4, v4

    if-lez v4, :cond_0

    const/4 v3, 0x1

    .line 1707
    :cond_0
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1708
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastOneShotStartMs:J

    .line 1709
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    add-long v0, v0, p4

    invoke-virtual {v3, v0, v1}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1710
    monitor-exit v2
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    const-wide/16 v5, 0x0

    move-object v4, p0

    move-object v7, p1

    move-object v8, p2

    move-object/from16 v9, p3

    move-wide/from16 v10, p4

    move/from16 v12, p6

    .line 1711
    invoke-static/range {v4 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 1710
    :try_start_1
    monitor-exit v2
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0
.end method

.method private static playContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V
    .locals 17

    move-wide/from16 v6, p3

    move-object/from16 v0, p7

    move-object/from16 v1, p8

    if-nez p0, :cond_0

    goto/16 :goto_d

    .line 1732
    :cond_0
    :try_start_0
    invoke-interface/range {p0 .. p0}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object v2

    const/4 v3, 0x2

    const/4 v4, 0x0

    if-eqz v2, :cond_13

    const-wide/16 v8, 0x20

    .line 1733
    invoke-virtual {v2, v8, v9}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result v2

    if-eqz v2, :cond_13

    const-wide/16 v8, 0x2710

    .line 1734
    invoke-static {v8, v9, v6, v7}, Ljava/lang/Math;->min(JJ)J

    move-result-wide v8

    const-wide/16 v10, 0x14

    invoke-static {v10, v11, v8, v9}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v8

    long-to-int v2, v8

    .line 1735
    div-int/lit8 v5, v2, 0x2

    .line 1736
    invoke-static {v0, v1, v4, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->sampleCurvePeak([I[III)I

    move-result v8

    .line 1737
    invoke-static {v0, v1, v5, v2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->sampleCurvePeak([I[III)I

    move-result v9

    .line 1738
    invoke-static {v8, v9}, Ljava/lang/Math;->max(II)I

    move-result v10

    const/16 v11, 0x2d

    if-gt v2, v11, :cond_2

    const/16 v3, 0x41

    move/from16 v5, p6

    if-lt v5, v3, :cond_1

    const/4 v12, 0x1

    goto :goto_0

    :cond_1
    const/16 v12, 0x8

    .line 1745
    :goto_0
    filled-new-array {v12}, [I

    move-result-object v3

    .line 1746
    filled-new-array {v4}, [I

    move-result-object v5

    .line 1747
    filled-new-array {v2}, [I

    move-result-object v2

    goto/16 :goto_4

    :cond_2
    const/16 v11, 0x7d

    const/4 v13, 0x3

    const/4 v14, 0x6

    const/4 v15, 0x4

    if-gt v2, v11, :cond_5

    int-to-float v3, v9

    int-to-float v5, v8

    const v8, 0x3f933333    # 1.15f

    mul-float/2addr v5, v8

    cmpl-float v3, v3, v5

    if-lez v3, :cond_3

    const/16 v3, 0x5a

    if-lt v2, v3, :cond_3

    move v13, v15

    goto :goto_1

    :cond_3
    const/16 v3, 0x5f

    if-lt v2, v3, :cond_4

    goto :goto_1

    :cond_4
    move v13, v14

    .line 1752
    :goto_1
    filled-new-array {v13}, [I

    move-result-object v3

    .line 1753
    filled-new-array {v4}, [I

    move-result-object v5

    .line 1754
    filled-new-array {v2}, [I

    move-result-object v2

    goto/16 :goto_4

    :cond_5
    const p1, 0x3f99999a    # 1.2f

    const/16 v11, 0xc8

    const/16 p2, 0x1

    const/16 v12, 0x96

    if-gt v2, v11, :cond_8

    int-to-float v3, v9

    int-to-float v5, v8

    mul-float v11, v5, p1

    cmpl-float v8, v3, v11

    if-lez v8, :cond_6

    move v13, v15

    goto :goto_2

    :cond_6
    const v8, 0x3faccccd    # 1.35f

    mul-float/2addr v3, v8

    cmpl-float v3, v5, v3

    if-lez v3, :cond_7

    if-gt v2, v12, :cond_7

    move v13, v14

    .line 1759
    :cond_7
    :goto_2
    filled-new-array {v13}, [I

    move-result-object v3

    .line 1760
    filled-new-array {v4}, [I

    move-result-object v5

    .line 1761
    filled-new-array {v2}, [I

    move-result-object v2

    goto/16 :goto_4

    :cond_8
    const/16 v11, 0x113

    if-gt v2, v11, :cond_a

    int-to-float v3, v9

    int-to-float v8, v8

    const/high16 v9, 0x3fa00000    # 1.25f

    mul-float/2addr v8, v9

    cmpl-float v3, v3, v8

    if-lez v3, :cond_9

    move v14, v15

    .line 1764
    :cond_9
    filled-new-array {v13, v14}, [I

    move-result-object v3

    .line 1765
    filled-new-array {v4, v5}, [I

    move-result-object v8

    .line 1766
    filled-new-array {v5, v2}, [I

    move-result-object v2

    move-object v5, v8

    goto/16 :goto_4

    :cond_a
    const/16 v5, 0x1ae

    const/16 v11, 0x168

    if-gt v2, v5, :cond_d

    if-lt v2, v11, :cond_c

    if-ge v9, v8, :cond_b

    const/16 v5, 0x4b

    if-lt v10, v5, :cond_c

    .line 1769
    :cond_b
    filled-new-array {v15, v3}, [I

    move-result-object v3

    .line 1770
    filled-new-array {v4, v12}, [I

    move-result-object v5

    .line 1771
    filled-new-array {v12, v2}, [I

    move-result-object v2

    goto/16 :goto_4

    .line 1773
    :cond_c
    filled-new-array {v15, v13, v14}, [I

    move-result-object v3

    const/16 v5, 0xfa

    const/16 v8, 0x82

    .line 1774
    filled-new-array {v4, v8, v5}, [I

    move-result-object v9

    .line 1775
    filled-new-array {v8, v5, v2}, [I

    move-result-object v2

    move-object v5, v9

    goto/16 :goto_4

    :cond_d
    const/16 v5, 0x28a

    if-gt v2, v5, :cond_f

    int-to-float v5, v9

    int-to-float v8, v8

    mul-float v8, v8, p1

    cmpl-float v5, v5, v8

    if-lez v5, :cond_e

    const/4 v3, 0x5

    .line 1779
    filled-new-array {v3}, [I

    move-result-object v3

    .line 1780
    filled-new-array {v4}, [I

    move-result-object v5

    .line 1781
    filled-new-array {v2}, [I

    move-result-object v2

    goto :goto_4

    .line 1783
    :cond_e
    filled-new-array {v15, v3}, [I

    move-result-object v3

    .line 1784
    filled-new-array {v4, v12}, [I

    move-result-object v5

    .line 1785
    filled-new-array {v12, v2}, [I

    move-result-object v2

    goto :goto_4

    :cond_f
    const/16 v5, 0xa

    .line 1788
    new-array v8, v5, [I

    .line 1789
    new-array v9, v5, [I

    .line 1790
    new-array v5, v5, [I

    .line 1793
    invoke-static {v2, v12}, Ljava/lang/Math;->min(II)I

    move-result v10

    .line 1794
    aput v15, v8, v4

    .line 1795
    aput v4, v9, v4

    .line 1796
    aput v10, v5, v4

    move/from16 v12, p2

    :goto_3
    const/16 v15, 0x9

    move/from16 p1, v13

    if-ge v12, v15, :cond_10

    sub-int v13, v2, v10

    if-lt v13, v11, :cond_10

    add-int/lit16 v13, v10, 0x12c

    .line 1801
    aput v3, v8, v12

    .line 1802
    aput v10, v9, v12

    .line 1803
    aput v13, v5, v12

    add-int/lit8 v12, v12, 0x1

    move v10, v13

    move/from16 v13, p1

    goto :goto_3

    :cond_10
    if-ge v12, v15, :cond_11

    sub-int v3, v2, v10

    const/16 v11, 0xc8

    if-lt v3, v11, :cond_11

    add-int/lit16 v3, v10, 0x82

    .line 1809
    aput p1, v8, v12

    .line 1810
    aput v10, v9, v12

    .line 1811
    aput v3, v5, v12

    add-int/lit8 v12, v12, 0x1

    move v10, v3

    .line 1815
    :cond_11
    aput v14, v8, v12

    .line 1816
    aput v10, v9, v12

    .line 1817
    aput v2, v5, v12

    add-int/lit8 v12, v12, 0x1

    .line 1820
    new-array v3, v12, [I

    .line 1821
    new-array v2, v12, [I

    .line 1822
    new-array v10, v12, [I

    .line 1823
    invoke-static {v8, v4, v3, v4, v12}, Ljava/lang/System;->arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V

    .line 1824
    invoke-static {v9, v4, v2, v4, v12}, Ljava/lang/System;->arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V

    .line 1825
    invoke-static {v5, v4, v10, v4, v12}, Ljava/lang/System;->arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V

    move-object v5, v2

    move-object v2, v10

    .line 1828
    :goto_4
    array-length v8, v3

    new-array v8, v8, [F

    .line 1829
    array-length v9, v3

    new-array v9, v9, [I

    move v10, v4

    .line 1830
    :goto_5
    array-length v11, v3

    if-ge v10, v11, :cond_12

    .line 1831
    aget v11, v5, v10

    aget v12, v2, v10

    invoke-static {v0, v1, v11, v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->sampleCurvePeak([I[III)I

    move-result v11

    .line 1832
    invoke-static {v11}, Lcom/android/server/vibrator/OneOSLinearHaptics;->curvePeakToFactor(I)F

    move-result v11

    mul-float v11, v11, p5

    invoke-static {v11}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampContinuousAmp(F)F

    move-result v11

    aput v11, v8, v10

    .line 1833
    aput v4, v9, v10

    add-int/lit8 v10, v10, 0x1

    goto :goto_5

    :cond_12
    const-wide/16 v1, 0x0

    move-object v4, v8

    const/high16 v8, 0x3f800000    # 1.0f

    move-object/from16 v0, p0

    move-object v5, v9

    .line 1835
    invoke-static/range {v0 .. v8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    return-void

    :cond_13
    move-object/from16 v2, p0

    if-eqz v1, :cond_15

    move v5, v4

    move v8, v5

    .line 1842
    :goto_6
    array-length v9, v1

    if-ge v5, v9, :cond_16

    .line 1843
    aget v9, v1, v5

    if-le v9, v8, :cond_14

    move v8, v9

    :cond_14
    add-int/lit8 v5, v5, 0x1

    goto :goto_6

    :cond_15
    move v8, v4

    :cond_16
    const/high16 v5, 0x42c80000    # 100.0f

    const/high16 v9, 0x3f800000    # 1.0f

    if-lez v8, :cond_17

    int-to-float v8, v8

    div-float/2addr v8, v5

    .line 1849
    invoke-static {v9, v8}, Ljava/lang/Math;->min(FF)F

    move-result v8

    const v10, 0x3f0ccccd    # 0.55f

    invoke-static {v10, v8}, Ljava/lang/Math;->max(FF)F

    move-result v8

    goto :goto_7

    :cond_17
    move v8, v9

    :goto_7
    const v10, 0x3eb33333    # 0.35f

    const v11, 0x3e4ccccd    # 0.2f

    if-eqz v1, :cond_19

    .line 1852
    array-length v12, v1

    if-lt v12, v3, :cond_19

    .line 1853
    aget v12, v1, v4

    if-gtz v12, :cond_18

    mul-float v12, p5, v10

    mul-float/2addr v12, v8

    .line 1855
    invoke-static {v11, v12}, Ljava/lang/Math;->max(FF)F

    move-result v8

    invoke-static {v8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result v8

    goto :goto_8

    :cond_18
    int-to-float v8, v12

    div-float/2addr v8, v5

    .line 1856
    invoke-static {v9, v8}, Ljava/lang/Math;->min(FF)F

    move-result v8

    const v12, 0x3ee66666    # 0.45f

    invoke-static {v12, v8}, Ljava/lang/Math;->max(FF)F

    move-result v8

    mul-float v8, v8, p5

    invoke-static {v8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result v8

    goto :goto_8

    .line 1858
    :cond_19
    invoke-static/range {p5 .. p5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result v8

    .line 1860
    :goto_8
    invoke-static {v2, v6, v7, v8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playTimedRaw(Lcom/android/server/vibrator/HalVibrator;JF)V

    if-eqz v0, :cond_1e

    if-eqz v1, :cond_1e

    .line 1862
    array-length v8, v0

    if-lt v8, v3, :cond_1e

    .line 1863
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getHandler()Landroid/os/Handler;

    move-result-object v3

    const-wide/16 v12, 0x0

    .line 1865
    :goto_9
    array-length v8, v0

    if-ge v4, v8, :cond_1e

    .line 1866
    aget v8, v0, v4

    .line 1867
    aget v14, v1, v4

    if-lez v8, :cond_1d

    move/from16 p6, v5

    int-to-long v5, v8

    const-wide/16 v7, 0xf

    sub-long v7, p3, v7

    cmp-long v7, v5, v7

    if-gez v7, :cond_1c

    sub-long v7, v5, v12

    const-wide/16 v15, 0x1e

    cmp-long v7, v7, v15

    if-gez v7, :cond_1a

    goto :goto_b

    :cond_1a
    if-gtz v14, :cond_1b

    const v7, 0x3e0f5c29    # 0.14f

    goto :goto_a

    :cond_1b
    int-to-float v7, v14

    div-float v7, v7, p6

    const v8, 0x3f4ccccd    # 0.8f

    mul-float/2addr v7, v8

    add-float/2addr v7, v11

    .line 1873
    invoke-static {v10, v7}, Ljava/lang/Math;->max(FF)F

    move-result v7

    invoke-static {v9, v7}, Ljava/lang/Math;->min(FF)F

    move-result v7

    mul-float v7, v7, p5

    invoke-static {v7}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result v7

    .line 1875
    :goto_a
    new-instance v8, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;

    move-wide/from16 v14, p1

    invoke-direct {v8, v2, v14, v15, v7}, Lcom/android/server/vibrator/OneOSLinearHaptics$AmpTask;-><init>(Lcom/android/server/vibrator/HalVibrator;JF)V

    invoke-virtual {v3, v8, v5, v6}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    move-wide v12, v5

    goto :goto_c

    :cond_1c
    :goto_b
    move-wide/from16 v14, p1

    goto :goto_c

    :cond_1d
    move-wide/from16 v14, p1

    move/from16 p6, v5

    :goto_c
    add-int/lit8 v4, v4, 0x1

    move-wide/from16 v6, p3

    move/from16 v5, p6

    goto :goto_9

    :cond_1e
    :goto_d
    return-void

    :catchall_0
    move-exception v0

    .line 1879
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "playContinuousNow failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static playHePattern(Lcom/android/server/vibrator/HalVibrator;IIII[I)V
    .locals 54

    move/from16 v0, p1

    move/from16 v1, p3

    move-object/from16 v2, p5

    const/4 v3, 0x0

    .line 905
    aget v4, v2, v3

    .line 906
    new-instance v5, Ljava/util/ArrayList;

    invoke-direct {v5}, Ljava/util/ArrayList;-><init>()V

    .line 907
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v6

    const/4 v8, 0x3

    const/16 v10, 0x8

    const/4 v11, 0x1

    const/4 v12, 0x2

    if-ne v4, v12, :cond_1

    .line 911
    array-length v13, v2

    if-lt v13, v10, :cond_1

    .line 912
    aget v4, v2, v12

    .line 913
    aget v8, v2, v8

    const/4 v12, 0x5

    .line 914
    aget v12, v2, v12

    .line 915
    sget-object v13, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v13

    .line 916
    :try_start_0
    sget v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamPid:I

    if-ne v4, v14, :cond_0

    sget v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamSeq:I

    if-ne v8, v14, :cond_0

    if-lez v12, :cond_0

    sget-wide v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamGen:J

    sget-object v12, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    .line 917
    invoke-virtual {v12}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v16

    cmp-long v12, v14, v16

    if-nez v12, :cond_0

    .line 918
    sget-wide v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamGen:J

    .line 919
    sget-wide v16, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamStartMs:J

    goto :goto_0

    .line 921
    :cond_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->startFreshLocked()J

    move-result-wide v14

    .line 923
    sput v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamPid:I

    .line 924
    sput v8, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamSeq:I

    .line 925
    sput-wide v6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamStartMs:J

    .line 926
    sput-wide v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamGen:J

    move-wide/from16 v16, v6

    .line 928
    :goto_0
    monitor-exit v13
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 929
    invoke-static {v2, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->parseHe20([ILjava/util/List;)V

    move-wide/from16 v12, v16

    goto :goto_2

    :catchall_0
    move-exception v0

    .line 928
    :try_start_1
    monitor-exit v13
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw v0

    :cond_1
    if-eq v4, v11, :cond_2

    if-ne v4, v8, :cond_22

    .line 931
    :cond_2
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->startFreshLocked()J

    move-result-wide v14

    if-ne v4, v11, :cond_3

    const/16 v4, 0x11

    goto :goto_1

    :cond_3
    const/16 v4, 0x37

    .line 934
    :goto_1
    invoke-static {v2, v4, v5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->parseHe10([IILjava/util/List;)V

    move-wide v12, v6

    :goto_2
    move-wide/from16 v18, v14

    .line 939
    invoke-interface {v5}, Ljava/util/List;->isEmpty()Z

    move-result v2

    if-eqz v2, :cond_4

    goto/16 :goto_17

    .line 943
    :cond_4
    new-instance v2, Lcom/android/server/vibrator/OneOSLinearHaptics$1;

    invoke-direct {v2}, Lcom/android/server/vibrator/OneOSLinearHaptics$1;-><init>()V

    invoke-static {v5, v2}, Ljava/util/Collections;->sort(Ljava/util/List;Ljava/util/Comparator;)V

    move v2, v3

    const-wide/16 v16, 0x0

    .line 951
    :goto_3
    invoke-interface {v5}, Ljava/util/List;->size()I

    move-result v4

    const-wide/16 p4, 0x0

    const-wide/16 v14, 0x14

    if-ge v2, v4, :cond_7

    .line 952
    invoke-interface {v5, v2}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    .line 953
    iget-boolean v8, v4, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->continuous:Z

    if-eqz v8, :cond_5

    iget v8, v4, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->durationMs:I

    move/from16 v26, v11

    int-to-long v10, v8

    invoke-static {v14, v15, v10, v11}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v10

    goto :goto_4

    :cond_5
    move/from16 v26, v11

    const-wide/16 v10, 0x30

    .line 954
    :goto_4
    iget-wide v14, v4, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    add-long/2addr v14, v10

    cmp-long v4, v14, v16

    if-lez v4, :cond_6

    move-wide/from16 v16, v14

    :cond_6
    add-int/lit8 v2, v2, 0x1

    move/from16 v11, v26

    const/16 v10, 0x8

    goto :goto_3

    :cond_7
    move/from16 v26, v11

    if-gtz v0, :cond_8

    move/from16 v0, v26

    goto :goto_5

    :cond_8
    const/16 v2, 0x10

    .line 960
    invoke-static {v0, v2}, Ljava/lang/Math;->min(II)I

    move-result v0

    :goto_5
    move/from16 v2, p2

    .line 961
    invoke-static {v3, v2}, Ljava/lang/Math;->max(II)I

    move-result v2

    int-to-long v10, v2

    add-long v10, v16, v10

    move v2, v3

    const-wide/16 v3, 0x32

    invoke-static {v3, v4, v10, v11}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v3

    if-lez v1, :cond_9

    const/16 v8, 0xff

    .line 962
    invoke-static {v8, v1}, Ljava/lang/Math;->min(II)I

    move-result v1

    int-to-float v1, v1

    const/high16 v8, 0x437f0000    # 255.0f

    div-float/2addr v1, v8

    goto :goto_6

    :cond_9
    const/high16 v1, 0x3f800000    # 1.0f

    .line 963
    :goto_6
    invoke-static {v2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result v8

    mul-float/2addr v1, v8

    .line 966
    sget-object v8, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v8

    .line 967
    :try_start_2
    sget-object v10, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v10}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v10

    cmp-long v10, v10, v18

    if-eqz v10, :cond_a

    .line 968
    monitor-exit v8

    return-void

    .line 970
    :cond_a
    sput-boolean v26, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 971
    sput-boolean v26, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 972
    monitor-exit v8
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    .line 974
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getHandler()Landroid/os/Handler;

    move-result-object v8

    add-long v16, v12, v16

    move v10, v2

    :goto_7
    if-ge v10, v0, :cond_21

    move/from16 p1, v2

    move-wide/from16 v27, v3

    int-to-long v2, v10

    mul-long v2, v2, v27

    const-wide/high16 v20, -0x2000000000000000L    # -2.6815615859885194E154

    const/4 v4, -0x1

    move/from16 v11, p1

    move-wide/from16 v29, v20

    .line 982
    :goto_8
    invoke-interface {v5}, Ljava/util/List;->size()I

    move-result v14

    if-ge v11, v14, :cond_20

    .line 983
    invoke-interface {v5, v11}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v14

    check-cast v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    move/from16 p2, v10

    .line 984
    iget-wide v9, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    add-long/2addr v9, v2

    add-long v20, v12, v9

    sub-long v22, v20, v6

    const-wide/16 v24, -0x3c

    cmp-long v24, v22, v24

    if-gez v24, :cond_b

    move/from16 v33, v0

    move/from16 p3, v1

    goto :goto_a

    :cond_b
    cmp-long v24, v22, p4

    move/from16 v33, v0

    move/from16 p3, v1

    if-gez v24, :cond_c

    move-wide/from16 v0, p4

    goto :goto_9

    :cond_c
    move-wide/from16 v0, v22

    .line 994
    :goto_9
    iget-boolean v15, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->continuous:Z

    const-wide/16 v23, 0x10

    if-nez v15, :cond_14

    sub-long v34, v9, v29

    cmp-long v15, v34, v23

    if-gez v15, :cond_d

    .line 996
    iget v15, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    if-gt v15, v4, :cond_d

    :goto_a
    move-wide/from16 v34, v2

    move/from16 v9, v26

    const-wide/16 v31, 0x14

    goto/16 :goto_16

    .line 1000
    :cond_d
    iget v4, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    .line 1003
    iget v15, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    move-wide/from16 v34, v2

    const/16 v2, 0x37

    if-lt v15, v2, :cond_e

    :goto_b
    move/from16 v2, v26

    goto :goto_c

    .line 1005
    :cond_e
    iget v2, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    const/16 v3, 0x1e

    if-lt v2, v3, :cond_10

    .line 1006
    iget v2, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->frequency:I

    const/16 v3, 0x32

    if-lt v2, v3, :cond_f

    goto :goto_b

    :cond_f
    const/16 v2, 0x8

    goto :goto_c

    :cond_10
    const/4 v2, 0x7

    .line 1010
    :goto_c
    iget v3, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    invoke-static {v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toHeIntensityScale(I)F

    move-result v3

    mul-float v3, v3, p3

    sget v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    mul-float/2addr v3, v14

    invoke-static {v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v3

    const-wide/16 v22, 0x20

    add-long v20, v20, v22

    cmp-long v14, v20, v16

    if-lez v14, :cond_11

    move-wide/from16 v29, v20

    goto :goto_d

    :cond_11
    move-wide/from16 v29, v16

    :goto_d
    cmp-long v14, v0, p4

    if-nez v14, :cond_12

    .line 1016
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    cmp-long v0, v0, v18

    if-nez v0, :cond_13

    .line 1017
    filled-new-array {v2}, [I

    move-result-object v39

    move/from16 v14, v26

    new-array v0, v14, [F

    aput v3, v0, p1

    filled-new-array/range {p1 .. p1}, [I

    move-result-object v41

    const-wide/16 v42, 0x20

    const/high16 v44, 0x3f800000    # 1.0f

    const-wide/16 v37, 0x0

    move-object/from16 v36, p0

    move-object/from16 v40, v0

    invoke-static/range {v36 .. v44}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    goto :goto_e

    :cond_12
    move/from16 v14, v26

    .line 1020
    new-instance v16, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;

    filled-new-array {v2}, [I

    move-result-object v20

    new-array v2, v14, [F

    aput v3, v2, p1

    filled-new-array/range {p1 .. p1}, [I

    move-result-object v22

    const-wide/16 v23, 0x20

    const/high16 v25, 0x3f800000    # 1.0f

    move-object/from16 v17, p0

    move-object/from16 v21, v2

    invoke-direct/range {v16 .. v25}, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;-><init>(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    move-object/from16 v2, v16

    invoke-virtual {v8, v2, v0, v1}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    :cond_13
    :goto_e
    move-wide/from16 v16, v29

    const-wide/16 v31, 0x14

    move-wide/from16 v29, v9

    const/4 v9, 0x1

    goto/16 :goto_16

    :cond_14
    move-wide/from16 v34, v2

    .line 1024
    iget v2, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->durationMs:I

    int-to-long v2, v2

    const-wide/16 v9, 0x14

    invoke-static {v9, v10, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v2

    add-int/lit8 v9, v11, 0x1

    .line 1025
    :goto_f
    invoke-interface {v5}, Ljava/util/List;->size()I

    move-result v10

    if-ge v9, v10, :cond_16

    .line 1026
    invoke-interface {v5, v9}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v10

    check-cast v10, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;

    move-wide/from16 v36, v2

    iget-wide v2, v10, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    move-wide/from16 v38, v2

    iget-wide v2, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->absStartMs:J

    sub-long v2, v38, v2

    cmp-long v10, v2, v23

    if-lez v10, :cond_15

    const-wide/16 v9, 0xc

    sub-long/2addr v2, v9

    cmp-long v9, v36, v2

    if-lez v9, :cond_17

    const-wide/16 v9, 0x14

    .line 1029
    invoke-static {v9, v10, v2, v3}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v2

    move-wide/from16 v51, v2

    move-wide/from16 v31, v9

    goto :goto_10

    :cond_15
    const-wide/16 v31, 0x14

    add-int/lit8 v9, v9, 0x1

    move-wide/from16 v2, v36

    goto :goto_f

    :cond_16
    move-wide/from16 v36, v2

    :cond_17
    const-wide/16 v31, 0x14

    move-wide/from16 v51, v36

    :goto_10
    add-long v20, v20, v51

    cmp-long v2, v20, v16

    if-lez v2, :cond_18

    move-wide/from16 v2, v20

    goto :goto_11

    :cond_18
    move-wide/from16 v2, v16

    :goto_11
    const-wide/16 v9, 0x2d

    cmp-long v9, v51, v9

    if-gtz v9, :cond_1d

    .line 1040
    iget v9, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->frequency:I

    const/16 v10, 0x41

    if-ge v9, v10, :cond_1a

    iget v9, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    const/16 v15, 0x37

    if-lt v9, v15, :cond_19

    goto :goto_12

    :cond_19
    const/16 v9, 0x8

    goto :goto_13

    :cond_1a
    const/16 v15, 0x37

    :goto_12
    const/4 v9, 0x1

    .line 1041
    :goto_13
    iget v10, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    invoke-static {v10}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toHeIntensityScale(I)F

    move-result v10

    mul-float v10, v10, p3

    sget v14, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    mul-float/2addr v10, v14

    invoke-static {v10}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v10

    cmp-long v14, v0, p4

    if-nez v14, :cond_1c

    .line 1043
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    cmp-long v0, v0, v18

    if-nez v0, :cond_1b

    .line 1044
    filled-new-array {v9}, [I

    move-result-object v48

    const/4 v14, 0x1

    new-array v0, v14, [F

    aput v10, v0, p1

    filled-new-array/range {p1 .. p1}, [I

    move-result-object v50

    const/high16 v53, 0x3f800000    # 1.0f

    const-wide/16 v46, 0x0

    move-object/from16 v45, p0

    move-object/from16 v49, v0

    invoke-static/range {v45 .. v53}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    goto :goto_14

    :cond_1b
    const/4 v14, 0x1

    goto :goto_14

    :cond_1c
    move-wide/from16 v20, v51

    const/4 v14, 0x1

    .line 1048
    new-instance v16, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;

    filled-new-array {v9}, [I

    move-result-object v9

    new-array v15, v14, [F

    aput v10, v15, p1

    filled-new-array/range {p1 .. p1}, [I

    move-result-object v22

    const/high16 v25, 0x3f800000    # 1.0f

    move-object/from16 v17, p0

    move-wide/from16 v23, v20

    move-object/from16 v20, v9

    move-object/from16 v21, v15

    invoke-direct/range {v16 .. v25}, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;-><init>(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    move-object/from16 v9, v16

    invoke-virtual {v8, v9, v0, v1}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    :goto_14
    move v9, v14

    goto :goto_15

    :cond_1d
    move-wide/from16 v20, v51

    const/4 v9, 0x1

    .line 1052
    iget v10, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->intensity:I

    invoke-static {v10}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toHeIntensityScale(I)F

    move-result v10

    mul-float v10, v10, p3

    sget v15, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    mul-float v22, v10, v15

    cmp-long v10, v0, p4

    if-nez v10, :cond_1e

    .line 1054
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v0

    cmp-long v0, v0, v18

    if-nez v0, :cond_1f

    .line 1055
    iget v0, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->frequency:I

    iget-object v1, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveTimes:[I

    iget-object v10, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveInts:[I

    move-object/from16 v16, p0

    move-object/from16 v23, v1

    move-object/from16 v24, v10

    move-wide/from16 v17, v18

    move-wide/from16 v19, v20

    move/from16 v21, v22

    move/from16 v22, v0

    invoke-static/range {v16 .. v24}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V

    move-wide/from16 v18, v17

    goto :goto_15

    .line 1059
    :cond_1e
    new-instance v16, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;

    iget v10, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->frequency:I

    iget-object v15, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveTimes:[I

    iget-object v14, v14, Lcom/android/server/vibrator/OneOSLinearHaptics$HeEvent;->curveInts:[I

    move-object/from16 v17, p0

    move/from16 v23, v10

    move-object/from16 v25, v14

    move-object/from16 v24, v15

    invoke-direct/range {v16 .. v25}, Lcom/android/server/vibrator/OneOSLinearHaptics$ContinuousWaveTask;-><init>(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V

    move-object/from16 v10, v16

    invoke-virtual {v8, v10, v0, v1}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    :cond_1f
    :goto_15
    move-wide/from16 v16, v2

    :goto_16
    add-int/lit8 v11, v11, 0x1

    move/from16 v10, p2

    move/from16 v1, p3

    move/from16 v26, v9

    move/from16 v0, v33

    move-wide/from16 v2, v34

    goto/16 :goto_8

    :cond_20
    move/from16 v33, v0

    move/from16 p3, v1

    move/from16 p2, v10

    move/from16 v9, v26

    const-wide/16 v31, 0x14

    add-int/lit8 v10, p2, 0x1

    move/from16 v2, p1

    move-wide/from16 v3, v27

    move-wide/from16 v14, v31

    goto/16 :goto_7

    .line 1067
    :cond_21
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v1

    const-wide/16 v3, 0x1e

    add-long v3, v16, v3

    cmp-long v1, v3, v1

    if-lez v1, :cond_22

    .line 1069
    invoke-virtual {v0, v3, v4}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    :cond_22
    :goto_17
    return-void

    :catchall_1
    move-exception v0

    .line 972
    :try_start_3
    monitor-exit v8
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_1

    throw v0
.end method

.method private static playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V
    .locals 8

    const/4 v0, 0x2

    .line 1567
    invoke-static {v0, p2}, Ljava/lang/Math;->max(II)I

    move-result p2

    const/4 v0, 0x4

    invoke-static {v0, p2}, Ljava/lang/Math;->min(II)I

    move-result p2

    .line 1568
    new-array v1, p2, [I

    .line 1569
    new-array v2, p2, [F

    .line 1570
    new-array v3, p2, [I

    .line 1571
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0

    const/4 v4, 0x0

    const/4 v5, 0x1

    if-ne v0, v5, :cond_0

    move v0, v5

    goto :goto_0

    :cond_0
    move v0, v4

    :goto_0
    move v6, v4

    :goto_1
    if-ge v6, p2, :cond_5

    if-eqz v0, :cond_1

    const/16 v7, 0x8

    goto :goto_2

    :cond_1
    add-int/lit8 v7, p2, -0x1

    if-ne v6, v7, :cond_2

    move v7, v5

    goto :goto_2

    :cond_2
    const/4 v7, 0x7

    .line 1573
    :goto_2
    aput v7, v1, v6

    add-int/lit8 v7, p2, -0x1

    if-ne v6, v7, :cond_3

    const/high16 v7, 0x3f800000    # 1.0f

    goto :goto_3

    :cond_3
    const v7, 0x3f6147ae    # 0.88f

    .line 1574
    :goto_3
    aput v7, v2, v6

    if-nez v6, :cond_4

    move v7, v4

    goto :goto_4

    :cond_4
    move v7, p3

    .line 1575
    :goto_4
    aput v7, v3, v6

    add-int/lit8 v6, v6, 0x1

    goto :goto_1

    :cond_5
    int-to-long v4, p2

    const-wide/16 v6, 0x20

    int-to-long p2, p3

    add-long/2addr p2, v6

    mul-long/2addr v4, p2

    move-object v0, p0

    move v6, p1

    .line 1578
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void
.end method

.method private static playRamEffect(Lcom/android/server/vibrator/HalVibrator;IF)V
    .locals 15

    .line 1164
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v0

    const/4 v1, 0x0

    const/4 v2, 0x1

    if-ne v0, v2, :cond_0

    move v0, v2

    goto :goto_0

    :cond_0
    move v0, v1

    :goto_0
    const/16 v3, 0x16

    const v4, 0x3f75c28f    # 0.96f

    const/high16 v5, 0x3f800000    # 1.0f

    const/16 v6, 0x8

    const/4 v7, 0x2

    packed-switch p1, :pswitch_data_0

    if-eqz v0, :cond_10

    const v3, 0x3f666666    # 0.9f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1243
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_0
    const v11, 0x3f4ccccd    # 0.8f

    const-wide/16 v12, 0x10

    const/4 v9, 0x2

    const/16 v10, 0x8

    move-object v8, p0

    move/from16 v14, p2

    .line 1239
    invoke-static/range {v8 .. v14}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_1
    if-eqz v0, :cond_1

    const v3, 0x3f666666    # 0.9f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1233
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_1
    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1235
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    .line 1226
    :pswitch_2
    filled-new-array {v2, v2}, [I

    move-result-object v0

    new-array v2, v7, [F

    fill-array-data v2, :array_0

    const/16 v3, 0x12

    filled-new-array {v1, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x46

    move/from16 v6, p2

    move-object v1, v0

    move-object v0, p0

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_3
    const v3, 0x3f5c28f6    # 0.86f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object v0, p0

    move/from16 v6, p2

    .line 1223
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_4
    if-eqz v0, :cond_2

    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x23

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1217
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_2
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x23

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1219
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_5
    const v3, 0x3f6147ae    # 0.88f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object v0, p0

    move/from16 v6, p2

    .line 1213
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_6
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x1e

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1210
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_7
    if-eqz v0, :cond_3

    const v0, 0x3f570a3d    # 0.84f

    goto :goto_1

    :cond_3
    const v0, 0x3f666666    # 0.9f

    :goto_1
    move v3, v0

    const-wide/16 v4, 0x19

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object v0, p0

    move/from16 v6, p2

    .line 1207
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_8
    if-eqz v0, :cond_4

    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x23

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1201
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_4
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x23

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1203
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_9
    if-eqz v0, :cond_5

    move v8, v6

    goto :goto_2

    :cond_5
    const/4 v8, 0x7

    :goto_2
    if-eqz v0, :cond_6

    goto :goto_3

    :cond_6
    move v6, v2

    .line 1195
    :goto_3
    filled-new-array {v8, v6}, [I

    move-result-object v6

    if-eqz v0, :cond_7

    .line 1196
    new-array v5, v7, [F

    const v7, 0x3f51eb85    # 0.82f

    aput v7, v5, v1

    aput v4, v5, v2

    move-object v2, v5

    goto :goto_4

    :cond_7
    new-array v4, v7, [F

    const v7, 0x3f59999a    # 0.85f

    aput v7, v4, v1

    aput v5, v4, v2

    move-object v2, v4

    :goto_4
    if-eqz v0, :cond_8

    goto :goto_5

    :cond_8
    const/16 v3, 0x14

    .line 1197
    :goto_5
    filled-new-array {v1, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x5f

    move-object v0, p0

    move-object v1, v6

    move/from16 v6, p2

    .line 1194
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_a
    if-eqz v0, :cond_9

    move v8, v6

    goto :goto_6

    :cond_9
    move v8, v2

    :goto_6
    if-eqz v0, :cond_a

    goto :goto_7

    :cond_a
    move v6, v2

    .line 1189
    :goto_7
    filled-new-array {v8, v6}, [I

    move-result-object v6

    if-eqz v0, :cond_b

    .line 1190
    new-array v5, v7, [F

    const v7, 0x3f5c28f6    # 0.86f

    aput v7, v5, v1

    aput v4, v5, v2

    move-object v2, v5

    goto :goto_8

    :cond_b
    new-array v4, v7, [F

    const v7, 0x3f6b851f    # 0.92f

    aput v7, v4, v1

    aput v5, v4, v2

    move-object v2, v4

    :goto_8
    if-eqz v0, :cond_c

    const/16 v3, 0x18

    .line 1191
    :cond_c
    filled-new-array {v1, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x5a

    move-object v0, p0

    move-object v1, v6

    move/from16 v6, p2

    .line 1188
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_b
    if-eqz v0, :cond_d

    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x41

    const/4 v1, 0x0

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1182
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_d
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x6e

    const/4 v1, 0x4

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1184
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_c
    if-eqz v0, :cond_e

    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x28

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1175
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_e
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x28

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1177
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_d
    if-eqz v0, :cond_f

    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x23

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object v0, p0

    move/from16 v6, p2

    .line 1168
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_f
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1170
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_10
    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x18

    const/4 v1, 0x1

    const/4 v2, 0x1

    move-object v0, p0

    move/from16 v6, p2

    .line 1245
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_data_0
    .packed-switch 0x1
        :pswitch_d
        :pswitch_c
        :pswitch_b
        :pswitch_a
        :pswitch_9
        :pswitch_8
        :pswitch_7
        :pswitch_6
        :pswitch_5
        :pswitch_4
        :pswitch_3
        :pswitch_2
        :pswitch_1
        :pswitch_0
    .end packed-switch

    :array_0
    .array-data 4
        0x3f800000    # 1.0f
        0x3f666666    # 0.9f
    .end array-data
.end method

.method private static playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V
    .locals 15

    .line 1665
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    add-long v6, v0, p3

    .line 1666
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v1

    const/4 v0, 0x1

    .line 1667
    :try_start_0
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 1668
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1669
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0, v6, v7}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1670
    monitor-exit v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 1671
    new-instance v2, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;

    move-object v3, p0

    move-wide/from16 v4, p1

    move-wide/from16 v8, p5

    move-object/from16 v10, p7

    move-object/from16 v11, p8

    move-object/from16 v12, p9

    move-wide/from16 v13, p10

    invoke-direct/range {v2 .. v14}, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;-><init>(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    invoke-virtual {v2}, Lcom/android/server/vibrator/OneOSLinearHaptics$RhythmicTask;->run()V

    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 1670
    :try_start_1
    monitor-exit v1
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0
.end method

.method private static playRingtoneWaveform(Lcom/android/server/vibrator/HalVibrator;JI)V
    .locals 25

    move/from16 v0, p3

    const/16 v1, 0x87

    const/16 v2, 0x50

    const/4 v3, 0x2

    const/4 v4, 0x3

    const/4 v5, 0x0

    if-eq v0, v1, :cond_5

    const/16 v1, 0xdc

    const/4 v6, 0x6

    const/16 v7, 0x8c

    const/16 v8, 0x5a

    const/16 v9, 0x8

    const/4 v10, 0x7

    const/4 v11, 0x4

    const/4 v12, 0x1

    packed-switch v0, :pswitch_data_0

    .line 1622
    invoke-static {v0}, Ljava/lang/Math;->abs(I)I

    move-result v0

    rem-int/2addr v0, v6

    if-eqz v0, :cond_4

    if-eq v0, v12, :cond_3

    if-eq v0, v3, :cond_2

    if-eq v0, v4, :cond_1

    if-eq v0, v11, :cond_0

    .line 1654
    filled-new-array {v9, v9, v4}, [I

    move-result-object v20

    new-array v0, v4, [F

    fill-array-data v0, :array_0

    const/16 v1, 0xa0

    filled-new-array {v5, v1, v7}, [I

    move-result-object v22

    const-wide/16 v23, 0x258

    const-wide/32 v16, 0xea60

    const-wide/16 v18, 0x672

    move-object/from16 v13, p0

    move-wide/from16 v14, p1

    move-object/from16 v21, v0

    invoke-static/range {v13 .. v24}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1648
    :cond_0
    filled-new-array {v11, v6, v12}, [I

    move-result-object v8

    new-array v9, v4, [F

    fill-array-data v9, :array_1

    const/16 v0, 0x46

    const/16 v1, 0xc8

    filled-new-array {v5, v0, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x21c

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x546

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1642
    :cond_1
    filled-new-array {v10, v10, v9, v12}, [I

    move-result-object v8

    new-array v9, v11, [F

    fill-array-data v9, :array_2

    const/16 v0, 0x78

    const/16 v1, 0xb4

    filled-new-array {v5, v2, v0, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x1e0

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x5dc

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    :cond_2
    const/4 v0, 0x5

    .line 1636
    filled-new-array {v0, v3}, [I

    move-result-object v0

    new-array v9, v3, [F

    fill-array-data v9, :array_3

    filled-new-array {v5, v8}, [I

    move-result-object v10

    const-wide/16 v11, 0x2a8

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x73a

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    move-object v8, v0

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1630
    :cond_3
    filled-new-array {v12, v10, v12}, [I

    move-result-object v8

    new-array v9, v4, [F

    fill-array-data v9, :array_4

    const/16 v0, 0x6e

    const/16 v1, 0xa0

    filled-new-array {v5, v0, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x17c

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x4e2

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1624
    :cond_4
    filled-new-array {v9, v11, v12}, [I

    move-result-object v8

    new-array v9, v4, [F

    fill-array-data v9, :array_5

    const/16 v0, 0x78

    filled-new-array {v5, v7, v0}, [I

    move-result-object v10

    const-wide/16 v11, 0x208

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x578

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1608
    :pswitch_0
    filled-new-array {v12, v10, v12, v10, v12}, [I

    move-result-object v0

    const/4 v1, 0x5

    new-array v9, v1, [F

    fill-array-data v9, :array_6

    filled-new-array {v5, v8, v8, v8, v8}, [I

    move-result-object v10

    const-wide/16 v11, 0x208

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x41a

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    move-object v8, v0

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1602
    :pswitch_1
    filled-new-array {v9, v12}, [I

    move-result-object v8

    new-array v9, v3, [F

    fill-array-data v9, :array_7

    filled-new-array {v5, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x12c

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x834

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1596
    :pswitch_2
    filled-new-array {v12, v12, v12, v12}, [I

    move-result-object v8

    new-array v9, v11, [F

    fill-array-data v9, :array_8

    const/16 v0, 0x208

    const/16 v1, 0x96

    filled-new-array {v5, v1, v0, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x3b6

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x6d6

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1590
    :pswitch_3
    filled-new-array {v11, v4, v6}, [I

    move-result-object v8

    new-array v9, v4, [F

    fill-array-data v9, :array_9

    const/16 v0, 0x3c

    filled-new-array {v5, v0, v2}, [I

    move-result-object v10

    const-wide/16 v11, 0x1cc

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x514

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1584
    :pswitch_4
    filled-new-array {v10, v12, v11, v12}, [I

    move-result-object v8

    new-array v9, v11, [F

    fill-array-data v9, :array_a

    filled-new-array {v5, v7, v7, v1}, [I

    move-result-object v10

    const-wide/16 v11, 0x26c

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x640

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    .line 1614
    :cond_5
    filled-new-array {v4, v3}, [I

    move-result-object v8

    new-array v9, v3, [F

    fill-array-data v9, :array_b

    filled-new-array {v5, v2}, [I

    move-result-object v10

    const-wide/16 v11, 0x230

    const-wide/32 v4, 0xea60

    const-wide/16 v6, 0x5dc

    move-object/from16 v1, p0

    move-wide/from16 v2, p1

    invoke-static/range {v1 .. v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    nop

    :pswitch_data_0
    .packed-switch 0x29
        :pswitch_4
        :pswitch_3
        :pswitch_2
        :pswitch_1
        :pswitch_0
    .end packed-switch

    :array_0
    .array-data 4
        0x3f570a3d    # 0.84f
        0x3f6b851f    # 0.92f
        0x3f666666    # 0.9f
    .end array-data

    :array_1
    .array-data 4
        0x3f666666    # 0.9f
        0x3f51eb85    # 0.82f
        0x3f75c28f    # 0.96f
    .end array-data

    :array_2
    .array-data 4
        0x3f428f5c    # 0.76f
        0x3f570a3d    # 0.84f
        0x3f6147ae    # 0.88f
        0x3f800000    # 1.0f
    .end array-data

    :array_3
    .array-data 4
        0x3f5c28f6    # 0.86f
        0x3f75c28f    # 0.96f
    .end array-data

    :array_4
    .array-data 4
        0x3f75c28f    # 0.96f
        0x3f47ae14    # 0.78f
        0x3f6b851f    # 0.92f
    .end array-data

    :array_5
    .array-data 4
        0x3f51eb85    # 0.82f
        0x3f666666    # 0.9f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_6
    .array-data 4
        0x3f70a3d7    # 0.94f
        0x3f51eb85    # 0.82f
        0x3f70a3d7    # 0.94f
        0x3f51eb85    # 0.82f
        0x3f800000    # 1.0f
    .end array-data

    :array_7
    .array-data 4
        0x3f4ccccd    # 0.8f
        0x3f70a3d7    # 0.94f
    .end array-data

    :array_8
    .array-data 4
        0x3f51eb85    # 0.82f
        0x3f800000    # 1.0f
        0x3f47ae14    # 0.78f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_9
    .array-data 4
        0x3f6147ae    # 0.88f
        0x3f70a3d7    # 0.94f
        0x3f570a3d    # 0.84f
    .end array-data

    :array_a
    .array-data 4
        0x3f3851ec    # 0.72f
        0x3f6147ae    # 0.88f
        0x3f733333    # 0.95f
        0x3f800000    # 1.0f
    .end array-data

    :array_b
    .array-data 4
        0x3f70a3d7    # 0.94f
        0x3f800000    # 1.0f
    .end array-data
.end method

.method private static playRtpEffect(Lcom/android/server/vibrator/HalVibrator;JIF)V
    .locals 18

    move/from16 v0, p3

    .line 1252
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v1}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result v1

    const/4 v2, 0x0

    const/4 v3, 0x1

    if-ne v1, v3, :cond_0

    move v1, v3

    goto :goto_0

    :cond_0
    move v1, v2

    :goto_0
    const/16 v4, 0xb5

    if-ne v0, v4, :cond_1

    .line 1256
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->PREVIEW_CRISP_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const-wide/16 v5, 0x1a2c

    move-object/from16 v0, p0

    move-wide/from16 v1, p1

    move/from16 v4, p4

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->scheduleSequence(Lcom/android/server/vibrator/HalVibrator;J[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;FJ)V

    return-void

    :cond_1
    const/16 v4, 0xbc

    if-ne v0, v4, :cond_2

    .line 1260
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->PREVIEW_SOFT_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const-wide/16 v5, 0x1a2c

    move-object/from16 v0, p0

    move-wide/from16 v1, p1

    move/from16 v4, p4

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->scheduleSequence(Lcom/android/server/vibrator/HalVibrator;J[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;FJ)V

    return-void

    :cond_2
    const/16 v4, 0x76

    if-ne v0, v4, :cond_3

    .line 1264
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->BREATH_BEATS:[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;

    const-wide/16 v5, 0xc80

    move-object/from16 v0, p0

    move-wide/from16 v1, p1

    move/from16 v4, p4

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->scheduleSequence(Lcom/android/server/vibrator/HalVibrator;J[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;FJ)V

    return-void

    :cond_3
    move/from16 v6, p4

    const/16 v4, 0xc

    const/4 v5, 0x3

    if-eq v0, v4, :cond_39

    const/16 v4, 0xd

    if-eq v0, v4, :cond_39

    const/16 v4, 0xf

    if-eq v0, v4, :cond_38

    const/16 v4, 0x10

    if-eq v0, v4, :cond_38

    const/16 v4, 0x2e

    const/16 v7, 0x6e

    const/4 v8, 0x2

    const/16 v9, 0x8

    if-eq v0, v4, :cond_35

    const/16 v4, 0x2f

    const/4 v10, 0x7

    if-eq v0, v4, :cond_33

    const/16 v4, 0x13b

    const/16 v11, 0x23

    if-eq v0, v4, :cond_30

    const/16 v4, 0x13c

    const/16 v12, 0x2d

    if-eq v0, v4, :cond_2d

    const/16 v4, 0x26

    const/16 v13, 0x28

    const/16 v14, 0x8c

    const/4 v15, 0x4

    sparse-switch v0, :sswitch_data_0

    const/16 v11, 0x46

    const/high16 v16, 0x3f800000    # 1.0f

    packed-switch v0, :pswitch_data_0

    packed-switch v0, :pswitch_data_1

    packed-switch v0, :pswitch_data_2

    packed-switch v0, :pswitch_data_3

    packed-switch v0, :pswitch_data_4

    const/16 v4, 0x3c

    if-lt v0, v4, :cond_4

    const/16 v4, 0x45

    if-le v0, v4, :cond_6

    :cond_4
    const/16 v4, 0x64

    if-lt v0, v4, :cond_5

    const/16 v4, 0x68

    if-le v0, v4, :cond_6

    :cond_5
    const/16 v4, 0x19b

    if-lt v0, v4, :cond_8

    const/16 v4, 0x1bb

    if-gt v0, v4, :cond_8

    .line 1500
    :cond_6
    rem-int/lit8 v1, v0, 0x3

    add-int/2addr v1, v8

    const/16 v4, 0x1a1

    if-lt v0, v4, :cond_7

    const/16 v4, 0x1ab

    if-gt v0, v4, :cond_7

    .line 1502
    filled-new-array {v3, v15, v3}, [I

    move-result-object v7

    new-array v8, v5, [F

    fill-array-data v8, :array_0

    const/16 v0, 0x78

    filled-new-array {v2, v0, v14}, [I

    move-result-object v9

    const-wide/16 v10, 0x1a4

    const-wide/16 v3, 0x1770

    const-wide/16 v5, 0x1f4

    move-object/from16 v0, p0

    move-wide/from16 v1, p1

    invoke-static/range {v0 .. v11}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRhythmicPattern(Lcom/android/server/vibrator/HalVibrator;JJJ[I[F[IJ)V

    return-void

    :cond_7
    move-object/from16 v2, p0

    const/16 v0, 0x50

    .line 1507
    invoke-static {v2, v6, v1, v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    :cond_8
    move-object/from16 v2, p0

    .line 1513
    invoke-static {v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->isNotificationWaveform(I)Z

    move-result v3

    if-eqz v3, :cond_9

    .line 1514
    rem-int/lit8 v1, v0, 0x2

    add-int/2addr v1, v8

    .line 1515
    rem-int/2addr v0, v5

    mul-int/2addr v0, v12

    add-int/2addr v0, v7

    .line 1516
    invoke-static {v2, v6, v1, v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    .line 1521
    :cond_9
    invoke-static {v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->isRingtoneOrAlarmWaveform(I)Z

    move-result v3

    if-eqz v3, :cond_a

    .line 1522
    invoke-static/range {p0 .. p3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playRingtoneWaveform(Lcom/android/server/vibrator/HalVibrator;JI)V

    return-void

    :cond_a
    if-eqz v1, :cond_b

    const v3, 0x3f666666    # 0.9f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    .line 1528
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_b
    const v3, 0x3f6b851f    # 0.92f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1530
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_0
    if-eqz v1, :cond_c

    const v3, 0x3f6b851f    # 0.92f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1440
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_c
    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1442
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_1
    if-eqz v1, :cond_d

    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1433
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_d
    const v3, 0x3f7ae148    # 0.98f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1435
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_2
    if-eqz v1, :cond_e

    move v0, v9

    goto :goto_1

    :cond_e
    move v0, v3

    :goto_1
    if-eqz v1, :cond_f

    move v3, v9

    .line 1427
    :cond_f
    filled-new-array {v0, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_1

    const/16 v3, 0x37

    filled-new-array {v2, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x82

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1426
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_3
    const v3, 0x3f47ae14    # 0.78f

    const-wide/16 v4, 0x10

    const/4 v1, 0x2

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1423
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_4
    const v3, 0x3f6147ae    # 0.88f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1420
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_5
    const v3, 0x3f47ae14    # 0.78f

    const-wide/16 v4, 0x10

    const/4 v1, 0x2

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1417
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_6
    if-eqz v1, :cond_10

    const v3, 0x3f6147ae    # 0.88f

    const-wide/16 v4, 0x1c

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1411
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_10
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1413
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_7
    if-eqz v1, :cond_11

    move v10, v9

    .line 1405
    :cond_11
    filled-new-array {v9, v10}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_2

    const/16 v3, 0x1a

    filled-new-array {v2, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x55

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1404
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_8
    if-eqz v1, :cond_12

    move v10, v9

    :cond_12
    if-eqz v1, :cond_13

    move v3, v9

    .line 1399
    :cond_13
    filled-new-array {v10, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_3

    const/16 v3, 0x20

    filled-new-array {v2, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x5f

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1398
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_9
    if-eqz v1, :cond_14

    const v3, 0x3f666666    # 0.9f

    const-wide/16 v4, 0x1c

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1392
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_14
    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1394
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_a
    const v3, 0x3f6147ae    # 0.88f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1388
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_b
    if-eqz v1, :cond_15

    const v3, 0x3f70a3d7    # 0.94f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1382
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_15
    const v3, 0x3f7ae148    # 0.98f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1384
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_c
    if-eqz v1, :cond_16

    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1351
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_16
    const/high16 v3, 0x3f800000    # 1.0f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1353
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_d
    if-eqz v1, :cond_17

    const v3, 0x3f51eb85    # 0.82f

    const-wide/16 v4, 0x1c

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1344
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_17
    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1346
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_e
    if-eqz v1, :cond_18

    const v0, 0x3f1eb852    # 0.62f

    goto :goto_2

    :cond_18
    const v0, 0x3f47ae14    # 0.78f

    :goto_2
    move v3, v0

    const-wide/16 v4, 0x10

    const/4 v1, 0x2

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1340
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_f
    if-eqz v1, :cond_19

    move v0, v9

    goto :goto_3

    :cond_19
    move v0, v3

    :goto_3
    if-eqz v1, :cond_1a

    move v3, v9

    .line 1335
    :cond_1a
    filled-new-array {v0, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_4

    const/16 v3, 0x30

    filled-new-array {v2, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x8c

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1334
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_10
    if-eqz v1, :cond_1b

    move v10, v9

    :cond_1b
    if-eqz v1, :cond_1c

    move v3, v9

    .line 1329
    :cond_1c
    filled-new-array {v10, v3, v15}, [I

    move-result-object v1

    new-array v0, v5, [F

    fill-array-data v0, :array_5

    const/16 v3, 0x37

    filled-new-array {v2, v3, v11}, [I

    move-result-object v3

    const-wide/16 v4, 0x17c

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1328
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_11
    if-eqz v1, :cond_1d

    move v0, v9

    goto :goto_4

    :cond_1d
    move v0, v3

    :goto_4
    if-eqz v1, :cond_1e

    goto :goto_5

    :cond_1e
    move v9, v10

    .line 1323
    :goto_5
    filled-new-array {v0, v9}, [I

    move-result-object v0

    .line 1324
    new-array v5, v8, [F

    if-eqz v1, :cond_1f

    const v6, 0x3f75c28f    # 0.96f

    aput v6, v5, v2

    const v6, 0x3f570a3d    # 0.84f

    aput v6, v5, v3

    goto :goto_6

    :cond_1f
    aput v16, v5, v2

    const v6, 0x3f6147ae    # 0.88f

    aput v6, v5, v3

    :goto_6
    if-eqz v1, :cond_20

    const/16 v4, 0x2a

    .line 1325
    :cond_20
    filled-new-array {v2, v4}, [I

    move-result-object v3

    move-object v2, v5

    const-wide/16 v4, 0x69

    move/from16 v6, p4

    move-object v1, v0

    move-object/from16 v0, p0

    .line 1322
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_12
    if-eqz v1, :cond_21

    const v0, 0x3f4ccccd    # 0.8f

    goto :goto_7

    :cond_21
    const v0, 0x3f733333    # 0.95f

    :goto_7
    move v3, v0

    const-wide/16 v4, 0x10

    const/4 v1, 0x2

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1318
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :pswitch_13
    move-object/from16 v0, p0

    const-wide/16 v1, 0x3e8

    mul-float v3, p4, v16

    .line 1315
    invoke-static {v0, v1, v2, v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playTimed(Lcom/android/server/vibrator/HalVibrator;JF)V

    return-void

    :pswitch_14
    move-object/from16 v0, p0

    const-wide/16 v1, 0x190

    const v3, 0x3f7ae148    # 0.98f

    mul-float v3, v3, p4

    .line 1312
    invoke-static {v0, v1, v2, v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playTimed(Lcom/android/server/vibrator/HalVibrator;JF)V

    return-void

    :pswitch_15
    move-object/from16 v0, p0

    const-wide/16 v1, 0x15e

    const v3, 0x3f70a3d7    # 0.94f

    mul-float v3, v3, p4

    .line 1309
    invoke-static {v0, v1, v2, v3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playTimed(Lcom/android/server/vibrator/HalVibrator;JF)V

    return-void

    :pswitch_16
    move-object/from16 v0, p0

    const/4 v1, 0x6

    .line 1303
    filled-new-array {v15, v1}, [I

    move-result-object v1

    new-array v3, v8, [F

    fill-array-data v3, :array_6

    filled-new-array {v2, v11}, [I

    move-result-object v2

    const-wide/16 v4, 0x168

    move-object v6, v3

    move-object v3, v2

    move-object v2, v6

    move/from16 v6, p4

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :pswitch_17
    if-eqz v1, :cond_22

    move v3, v9

    .line 1298
    :cond_22
    filled-new-array {v9, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_7

    filled-new-array {v2, v13}, [I

    move-result-object v3

    const-wide/16 v4, 0x82

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1297
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_0
    if-eqz v1, :cond_23

    const v3, 0x3f6b851f    # 0.92f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1489
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_23
    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1491
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :sswitch_1
    if-eqz v1, :cond_24

    move v3, v9

    :cond_24
    if-eqz v1, :cond_25

    goto :goto_8

    :cond_25
    move v9, v10

    .line 1483
    :goto_8
    filled-new-array {v3, v9}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_8

    filled-new-array {v2, v11}, [I

    move-result-object v3

    const-wide/16 v4, 0x69

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1482
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_2
    if-eqz v1, :cond_26

    move v3, v9

    .line 1477
    :cond_26
    filled-new-array {v9, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_9

    filled-new-array {v2, v4}, [I

    move-result-object v3

    const-wide/16 v4, 0x6e

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1476
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_3
    if-eqz v1, :cond_27

    move v3, v9

    .line 1471
    :cond_27
    filled-new-array {v3, v9}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_a

    filled-new-array {v2, v12}, [I

    move-result-object v3

    const-wide/16 v4, 0x73

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1470
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_4
    if-eqz v1, :cond_28

    move v3, v9

    .line 1465
    :cond_28
    filled-new-array {v15, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_b

    filled-new-array {v2, v13}, [I

    move-result-object v3

    const-wide/16 v4, 0xf0

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1464
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_5
    if-eqz v1, :cond_29

    move v10, v9

    :cond_29
    if-eqz v1, :cond_2a

    move v3, v9

    .line 1459
    :cond_2a
    filled-new-array {v10, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_c

    const/16 v3, 0x1e

    filled-new-array {v2, v3}, [I

    move-result-object v3

    const-wide/16 v4, 0x5f

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1458
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_6
    const v3, 0x3f6147ae    # 0.88f

    const-wide/16 v4, 0x16

    const/4 v1, 0x1

    const/4 v2, 0x7

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1378
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :sswitch_7
    if-eqz v1, :cond_2b

    const v3, 0x3f6b851f    # 0.92f

    const-wide/16 v4, 0x20

    const/4 v1, 0x3

    const/16 v2, 0x8

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1366
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_2b
    const v3, 0x3f75c28f    # 0.96f

    const-wide/16 v4, 0x20

    const/4 v1, 0x0

    const/4 v2, 0x1

    move-object/from16 v0, p0

    move/from16 v6, p4

    .line 1368
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :sswitch_8
    if-eqz v1, :cond_2c

    goto :goto_9

    :cond_2c
    move v9, v10

    .line 1358
    :goto_9
    filled-new-array {v9, v15}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_d

    filled-new-array {v2, v11}, [I

    move-result-object v3

    const-wide/16 v4, 0xd2

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1357
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :sswitch_9
    move-object/from16 v0, p0

    const/16 v1, 0xa0

    .line 1274
    invoke-static {v0, v6, v15, v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    :sswitch_a
    move-object/from16 v0, p0

    .line 1271
    invoke-static {v0, v6, v8, v14}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    :cond_2d
    move-object/from16 v0, p0

    if-eqz v1, :cond_2e

    move v4, v9

    goto :goto_a

    :cond_2e
    move v4, v3

    :goto_a
    if-eqz v1, :cond_2f

    move v3, v9

    .line 1453
    :cond_2f
    filled-new-array {v4, v3}, [I

    move-result-object v1

    new-array v3, v8, [F

    fill-array-data v3, :array_e

    filled-new-array {v2, v12}, [I

    move-result-object v2

    const-wide/16 v4, 0x82

    move-object/from16 v17, v3

    move-object v3, v2

    move-object/from16 v2, v17

    .line 1452
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :cond_30
    if-eqz v1, :cond_31

    move v3, v9

    :cond_31
    if-eqz v1, :cond_32

    goto :goto_b

    :cond_32
    move v9, v10

    .line 1447
    :goto_b
    filled-new-array {v3, v9}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_f

    filled-new-array {v2, v11}, [I

    move-result-object v3

    const-wide/16 v4, 0x64

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1446
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :cond_33
    if-eqz v1, :cond_34

    move v3, v9

    .line 1292
    :cond_34
    filled-new-array {v9, v3, v10}, [I

    move-result-object v1

    new-array v0, v5, [F

    fill-array-data v0, :array_10

    const/16 v3, 0x32

    const/16 v4, 0x4b

    filled-new-array {v2, v3, v4}, [I

    move-result-object v3

    const-wide/16 v4, 0xdc

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1291
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :cond_35
    if-eqz v1, :cond_36

    move v0, v9

    goto :goto_c

    :cond_36
    move v0, v3

    :goto_c
    if-eqz v1, :cond_37

    move v3, v9

    .line 1286
    :cond_37
    filled-new-array {v0, v3}, [I

    move-result-object v1

    new-array v0, v8, [F

    fill-array-data v0, :array_11

    filled-new-array {v2, v7}, [I

    move-result-object v3

    const-wide/16 v4, 0xc8

    move/from16 v6, p4

    move-object v2, v0

    move-object/from16 v0, p0

    .line 1285
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    return-void

    :cond_38
    move-object/from16 v0, p0

    const/16 v1, 0x118

    .line 1282
    invoke-static {v0, v6, v5, v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    :cond_39
    move-object/from16 v0, p0

    const/16 v1, 0xb4

    .line 1278
    invoke-static {v0, v6, v5, v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playNotificationPattern(Lcom/android/server/vibrator/HalVibrator;FII)V

    return-void

    nop

    :sswitch_data_0
    .sparse-switch
        0x2 -> :sswitch_a
        0x9 -> :sswitch_9
        0x7a -> :sswitch_8
        0xab -> :sswitch_7
        0xac -> :sswitch_7
        0xad -> :sswitch_7
        0xae -> :sswitch_6
        0xaf -> :sswitch_6
        0xb0 -> :sswitch_6
        0xb1 -> :sswitch_6
        0xb2 -> :sswitch_6
        0xb3 -> :sswitch_6
        0xb4 -> :sswitch_6
        0x13e -> :sswitch_5
        0x16a -> :sswitch_4
        0x16b -> :sswitch_3
        0x16c -> :sswitch_2
        0x16d -> :sswitch_1
        0x21c -> :sswitch_0
    .end sparse-switch

    :pswitch_data_0
    .packed-switch 0x36
        :pswitch_17
        :pswitch_16
        :pswitch_15
        :pswitch_14
        :pswitch_13
    .end packed-switch

    :pswitch_data_1
    .packed-switch 0x69
        :pswitch_12
        :pswitch_11
        :pswitch_11
        :pswitch_10
        :pswitch_f
        :pswitch_e
        :pswitch_d
        :pswitch_c
    .end packed-switch

    :pswitch_data_2
    .packed-switch 0xb7
        :pswitch_b
        :pswitch_a
        :pswitch_9
        :pswitch_8
        :pswitch_7
    .end packed-switch

    :pswitch_data_3
    .packed-switch 0x12e
        :pswitch_6
        :pswitch_5
        :pswitch_4
        :pswitch_3
    .end packed-switch

    :pswitch_data_4
    .packed-switch 0x134
        :pswitch_2
        :pswitch_1
        :pswitch_0
    .end packed-switch

    :array_0
    .array-data 4
        0x3f666666    # 0.9f
        0x3f570a3d    # 0.84f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_1
    .array-data 4
        0x3f800000    # 1.0f
        0x3f70a3d7    # 0.94f
    .end array-data

    :array_2
    .array-data 4
        0x3f5c28f6    # 0.86f
        0x3f6b851f    # 0.92f
    .end array-data

    :array_3
    .array-data 4
        0x3f570a3d    # 0.84f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_4
    .array-data 4
        0x3f6b851f    # 0.92f
        0x3f800000    # 1.0f
    .end array-data

    :array_5
    .array-data 4
        0x3f570a3d    # 0.84f
        0x3f70a3d7    # 0.94f
        0x3f800000    # 1.0f
    .end array-data

    :array_6
    .array-data 4
        0x3f666666    # 0.9f
        0x3f570a3d    # 0.84f
    .end array-data

    :array_7
    .array-data 4
        0x3f570a3d    # 0.84f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_8
    .array-data 4
        0x3f75c28f    # 0.96f
        0x3f570a3d    # 0.84f
    .end array-data

    :array_9
    .array-data 4
        0x3f5c28f6    # 0.86f
        0x3f75c28f    # 0.96f
    .end array-data

    :array_a
    .array-data 4
        0x3f75c28f    # 0.96f
        0x3f570a3d    # 0.84f
    .end array-data

    :array_b
    .array-data 4
        0x3f6b851f    # 0.92f
        0x3f800000    # 1.0f
    .end array-data

    :array_c
    .array-data 4
        0x3f5c28f6    # 0.86f
        0x3f75c28f    # 0.96f
    .end array-data

    :array_d
    .array-data 4
        0x3f5c28f6    # 0.86f
        0x3f7ae148    # 0.98f
    .end array-data

    :array_e
    .array-data 4
        0x3f6b851f    # 0.92f
        0x3f800000    # 1.0f
    .end array-data

    :array_f
    .array-data 4
        0x3f75c28f    # 0.96f
        0x3f570a3d    # 0.84f
    .end array-data

    :array_10
    .array-data 4
        0x3f570a3d    # 0.84f
        0x3f7ae148    # 0.98f
        0x3f51eb85    # 0.82f
    .end array-data

    :array_11
    .array-data 4
        0x3f70a3d7    # 0.94f
        0x3f800000    # 1.0f
    .end array-data
.end method

.method private static playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V
    .locals 4

    .line 1688
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    .line 1689
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v2

    const/4 v3, 0x0

    .line 1690
    :try_start_0
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 1691
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1692
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastOneShotStartMs:J

    .line 1693
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    add-long/2addr v0, p4

    invoke-virtual {v3, v0, v1}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1694
    monitor-exit v2
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    mul-float/2addr p3, p6

    .line 1695
    invoke-static {p3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p3

    .line 1696
    invoke-static {p1, p3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tryPlaySehTier(IF)Z

    move-result p1

    if-eqz p1, :cond_0

    return-void

    .line 1699
    :cond_0
    invoke-static {p0, p2, p3, p4, p5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposeSingle(Lcom/android/server/vibrator/HalVibrator;IFJ)V

    return-void

    :catchall_0
    move-exception p0

    .line 1694
    :try_start_1
    monitor-exit v2
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0
.end method

.method private static playSingleTouch(Lcom/android/server/vibrator/HalVibrator;IFJF)V
    .locals 14

    .line 1676
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    .line 1677
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v2

    const/4 v3, 0x0

    .line 1678
    :try_start_0
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 1679
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1680
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastOneShotStartMs:J

    .line 1681
    sget-object v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    add-long v0, v0, p3

    invoke-virtual {v4, v0, v1}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1682
    monitor-exit v2
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 1683
    filled-new-array {p1}, [I

    move-result-object v8

    const/4 p1, 0x1

    new-array v9, p1, [F

    aput p2, v9, v3

    filled-new-array {v3}, [I

    move-result-object v10

    const-wide/16 v6, 0x0

    move-object v5, p0

    move-wide/from16 v11, p3

    move/from16 v13, p5

    invoke-static/range {v5 .. v13}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 1682
    :try_start_1
    monitor-exit v2
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0
.end method

.method private static playTimed(Lcom/android/server/vibrator/HalVibrator;JF)V
    .locals 11

    .line 1716
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v1

    .line 1717
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGeneration:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->get()J

    move-result-wide v3

    const/4 v0, 0x0

    .line 1718
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    const/4 v0, 0x1

    .line 1719
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1720
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v5

    add-long/2addr v5, p1

    invoke-virtual {v0, v5, v6}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1721
    monitor-exit v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    const/4 v9, 0x0

    const/4 v10, 0x0

    const/16 v8, 0x32

    move-object v2, p0

    move-wide v5, p1

    move v7, p3

    .line 1722
    invoke-static/range {v2 .. v10}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V

    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 1721
    :try_start_1
    monitor-exit v1
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw p0
.end method

.method private static playTimedRaw(Lcom/android/server/vibrator/HalVibrator;JF)V
    .locals 8

    .line 1947
    :try_start_0
    sget-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    if-eqz v0, :cond_0

    .line 1948
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetSehToConstantMode()Z

    .line 1950
    :cond_0
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sStepSeq:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-virtual {v0}, Ljava/util/concurrent/atomic/AtomicLong;->getAndIncrement()J

    move-result-wide v4

    const-wide/16 v2, 0x0

    move-object v1, p0

    move-wide v6, p1

    .line 1951
    invoke-interface/range {v1 .. v7}, Lcom/android/server/vibrator/HalVibrator;->on(JJJ)J

    move-result-wide p0

    .line 1952
    invoke-interface {v1}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object p2

    const-wide/16 v2, 0x0

    cmp-long p0, p0, v2

    if-lez p0, :cond_1

    if-eqz p2, :cond_1

    const-wide/16 p0, 0x4

    .line 1953
    invoke-virtual {p2, p0, p1}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result p0

    if-eqz p0, :cond_1

    .line 1954
    invoke-static {p3}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampActiveAmp(F)F

    move-result p0

    invoke-interface {v1, p0}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_1
    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 1957
    const-string p1, "OneOSLinearHaptics"

    const-string p2, "playTimedRaw failed"

    invoke-static {p1, p2, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static prepareStandardSegment(Landroid/os/vibrator/VibrationEffectSegment;Lcom/android/server/vibrator/HalVibrator;I)V
    .locals 4

    if-eqz p1, :cond_0

    .line 787
    :try_start_0
    sput-object p1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;

    :cond_0
    if-nez p2, :cond_1

    .line 790
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 791
    :try_start_1
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->cancelPendingOnlyLocked()J

    const/4 v1, 0x0

    .line 792
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 793
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 794
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    const-wide/16 v2, 0x0

    invoke-virtual {v1, v2, v3}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 795
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetHeStreamStateLocked()V

    .line 796
    monitor-exit v0

    goto :goto_0

    :catchall_0
    move-exception p0

    monitor-exit v0
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    :try_start_2
    throw p0

    :cond_1
    :goto_0
    if-eqz p0, :cond_2

    .line 798
    invoke-virtual {p0}, Ljava/lang/Object;->getClass()Ljava/lang/Class;

    move-result-object p0

    invoke-virtual {p0}, Ljava/lang/Class;->getName()Ljava/lang/String;

    move-result-object p0

    goto :goto_1

    :cond_2
    const-string p0, ""

    .line 799
    :goto_1
    const-string v0, "android.os.vibrator.StepSegment"

    invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v0

    if-nez v0, :cond_5

    const-string v0, "android.os.vibrator.RampSegment"

    .line 800
    invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v0

    if-eqz v0, :cond_3

    goto :goto_2

    .line 804
    :cond_3
    const-string v0, "android.os.vibrator.PrimitiveSegment"

    invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result p0

    const/4 v0, 0x1

    if-eqz p0, :cond_4

    .line 805
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    if-nez p2, :cond_6

    if-eqz p1, :cond_6

    .line 807
    invoke-interface {p1}, Lcom/android/server/vibrator/HalVibrator;->getInfo()Landroid/os/VibratorInfo;

    move-result-object p0

    if-eqz p0, :cond_6

    const-wide/16 v0, 0x4

    .line 808
    invoke-virtual {p0, v0, v1}, Landroid/os/VibratorInfo;->hasCapability(J)Z

    move-result p0

    if-eqz p0, :cond_6

    const/high16 p0, 0x3f800000    # 1.0f

    .line 809
    invoke-interface {p1, p0}, Lcom/android/server/vibrator/HalVibrator;->setAmplitude(F)Z

    return-void

    .line 813
    :cond_4
    sput-boolean v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    return-void

    .line 801
    :cond_5
    :goto_2
    sget-boolean p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    if-eqz p0, :cond_6

    .line 802
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetSehToConstantMode()Z
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    :cond_6
    return-void

    :catchall_1
    move-exception p0

    .line 816
    const-string p1, "OneOSLinearHaptics"

    const-string p2, "prepareStandardSegment failed"

    invoke-static {p1, p2, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static primToTier(IF)I
    .locals 1

    const/4 p1, 0x1

    if-eq p0, p1, :cond_2

    const/4 v0, 0x7

    if-eq p0, v0, :cond_1

    const/16 p1, 0x8

    if-eq p0, p1, :cond_0

    const/4 p0, -0x1

    return p0

    :cond_0
    const/4 p0, 0x3

    return p0

    :cond_1
    return p1

    :cond_2
    const/4 p0, 0x0

    return p0
.end method

.method private static resetHeStreamStateLocked()V
    .locals 2

    const/4 v0, -0x1

    .line 2134
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamPid:I

    .line 2135
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamSeq:I

    const-wide/16 v0, 0x0

    .line 2136
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamStartMs:J

    const-wide/16 v0, -0x1

    .line 2137
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sHeStreamGen:J

    return-void
.end method

.method private static resetRichtapSenderIdSafe()V
    .locals 3

    .line 637
    :try_start_0
    invoke-static {}, Lcom/android/server/vibrator/RichtapVibratorManager;->getInstance()Lcom/android/server/vibrator/RichtapVibratorManager;

    move-result-object v0

    if-eqz v0, :cond_0

    .line 639
    invoke-virtual {v0}, Lcom/android/server/vibrator/RichtapVibratorManager;->resetCurrentSenderId()V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_0
    return-void

    :catchall_0
    move-exception v0

    .line 642
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "resetRichtapSenderIdSafe failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static resetSehToConstantMode()Z
    .locals 2

    const/16 v0, 0x2710

    const/4 v1, 0x0

    .line 775
    invoke-static {v1, v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->performSehPrebaked(II)Z

    move-result v0

    if-eqz v0, :cond_0

    .line 776
    sput-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sInputFfNonConstant:Z

    const/4 v0, 0x1

    return v0

    :cond_0
    return v1
.end method

.method private static resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;
    .locals 3

    if-eqz p0, :cond_0

    .line 648
    sput-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;

    return-object p0

    .line 651
    :cond_0
    sget-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;

    if-eqz p0, :cond_1

    return-object p0

    :cond_1
    const/4 p0, 0x0

    .line 656
    :try_start_0
    invoke-static {p0}, Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;->getInstance(Ljava/lang/Object;)Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;

    move-result-object v0

    if-eqz v0, :cond_2

    .line 658
    invoke-virtual {v0}, Lcom/android/server/vibrator/VibratorManagerServiceExtImpl;->getVibrators()Landroid/util/SparseArray;

    move-result-object v0

    if-eqz v0, :cond_2

    .line 659
    invoke-virtual {v0}, Landroid/util/SparseArray;->size()I

    move-result v1

    if-lez v1, :cond_2

    const/4 v1, 0x0

    .line 660
    invoke-virtual {v0, v1}, Landroid/util/SparseArray;->valueAt(I)Ljava/lang/Object;

    move-result-object v0

    .line 661
    instance-of v1, v0, Lcom/android/server/vibrator/HalVibrator;

    if-eqz v1, :cond_2

    .line 662
    check-cast v0, Lcom/android/server/vibrator/HalVibrator;

    .line 663
    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-object v0

    :catchall_0
    move-exception v0

    .line 669
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "resolveHal failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    :cond_2
    return-object p0
.end method

.method private static resolveSehBinder()Landroid/os/IBinder;
    .locals 10

    .line 675
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehBinder:Landroid/os/IBinder;

    if-eqz v0, :cond_0

    .line 676
    invoke-interface {v0}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v1

    if-eqz v1, :cond_0

    return-object v0

    .line 679
    :cond_0
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v0

    .line 680
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->SEH_LOCK:Ljava/lang/Object;

    monitor-enter v2

    .line 681
    :try_start_0
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehBinder:Landroid/os/IBinder;

    if-eqz v3, :cond_1

    .line 682
    invoke-interface {v3}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v4

    if-eqz v4, :cond_1

    .line 683
    monitor-exit v2

    return-object v3

    .line 685
    :cond_1
    sget v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehProbeAttempts:I

    const/4 v4, 0x6

    const/4 v5, 0x0

    if-lt v3, v4, :cond_2

    sget-wide v6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastSehProbeMs:J

    sub-long v6, v0, v6

    const-wide/16 v8, 0x7530

    cmp-long v4, v6, v8

    if-gez v4, :cond_2

    .line 686
    monitor-exit v2

    return-object v5

    :cond_2
    if-lez v3, :cond_3

    .line 688
    sget-wide v6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastSehProbeMs:J

    sub-long v6, v0, v6

    const-wide/16 v8, 0x7d0

    cmp-long v4, v6, v8

    if-gez v4, :cond_3

    .line 689
    monitor-exit v2

    return-object v5

    .line 691
    :cond_3
    sput-wide v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastSehProbeMs:J

    const/4 v0, 0x1

    add-int/2addr v3, v0

    .line 692
    sput v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehProbeAttempts:I
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 694
    :try_start_1
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetServiceMethod:Ljava/lang/reflect/Method;

    const/4 v3, 0x0

    if-nez v1, :cond_4

    .line 696
    const-string v1, "android.os.ServiceManager"

    invoke-static {v1}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;

    move-result-object v1

    .line 697
    const-string v4, "getService"

    new-array v0, v0, [Ljava/lang/Class;

    const-class v6, Ljava/lang/String;

    aput-object v6, v0, v3

    invoke-virtual {v1, v4, v0}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v1

    .line 698
    sput-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetServiceMethod:Ljava/lang/reflect/Method;

    .line 700
    :cond_4
    const-string v0, "android.hardware.vibrator.IVibrator/default"

    filled-new-array {v0}, [Ljava/lang/Object;

    move-result-object v0

    invoke-virtual {v1, v5, v0}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Landroid/os/IBinder;

    if-eqz v0, :cond_6

    .line 702
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetExtensionMethod:Ljava/lang/reflect/Method;

    if-nez v1, :cond_5

    .line 704
    const-class v1, Landroid/os/IBinder;

    const-string v4, "getExtension"

    new-array v6, v3, [Ljava/lang/Class;

    invoke-virtual {v1, v4, v5}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;

    move-result-object v1

    .line 705
    sput-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sGetExtensionMethod:Ljava/lang/reflect/Method;

    .line 707
    :cond_5
    invoke-virtual {v1, v0, v5}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    check-cast v0, Landroid/os/IBinder;

    if-eqz v0, :cond_6

    .line 708
    invoke-interface {v0}, Landroid/os/IBinder;->isBinderAlive()Z

    move-result v1

    if-eqz v1, :cond_6

    .line 709
    sput-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehBinder:Landroid/os/IBinder;

    .line 710
    sput v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sSehProbeAttempts:I
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 711
    :try_start_2
    monitor-exit v2

    return-object v0

    .line 717
    :catchall_0
    :cond_6
    monitor-exit v2

    return-object v5

    :catchall_1
    move-exception v0

    .line 718
    monitor-exit v2
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    throw v0
.end method

.method public static richtapCompleteOff(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 0

    .line 599
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->completeOffInternal(Lcom/android/server/vibrator/HalVibrator;)V

    return-void
.end method

.method public static richtapPerformEffect(Lcom/android/server/vibrator/HalVibrator;IBJJ)I
    .locals 7

    const/16 p3, 0x23

    .line 539
    :try_start_0
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object v0

    const/16 p0, 0x1000

    if-lt p1, p0, :cond_0

    const/16 p0, 0x7530

    if-ge p1, p0, :cond_0

    add-int/lit16 p0, p1, -0x1000

    goto :goto_0

    :cond_0
    move p0, p1

    :goto_0
    and-int/lit16 p2, p2, 0xff

    const p4, 0x3f666666    # 0.9f

    if-gtz p2, :cond_1

    move p2, p4

    goto :goto_1

    :cond_1
    const/16 p5, 0x64

    if-gt p2, p5, :cond_2

    .line 542
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toHeIntensityScale(I)F

    move-result p2

    goto :goto_1

    :cond_2
    int-to-float p2, p2

    const/high16 p5, 0x437f0000    # 255.0f

    div-float/2addr p2, p5

    :goto_1
    const/4 p5, 0x0

    .line 543
    invoke-static {p5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result p6

    mul-float/2addr p2, p6

    sget p6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    mul-float/2addr p2, p6

    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p2

    if-nez v0, :cond_3

    return p3

    .line 547
    :cond_3
    sget-object p6, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter p6
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 548
    :try_start_1
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->cancelPendingOnlyLocked()J

    .line 549
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetHeStreamStateLocked()V

    .line 550
    monitor-exit p6
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 551
    :try_start_2
    sget-object p6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {p6}, Ljava/util/concurrent/atomic/AtomicInteger;->get()I

    move-result p6

    const/4 v1, 0x1

    if-ne p6, v1, :cond_4

    move p6, v1

    goto :goto_2

    :cond_4
    move p6, p5

    .line 552
    :goto_2
    invoke-static {p0}, Ljava/lang/Math;->abs(I)I

    move-result v2

    rem-int/lit8 v2, v2, 0x6

    const/16 v3, 0xa

    const v4, 0x3f6b851f    # 0.92f

    const/4 v5, 0x2

    if-eq p0, v3, :cond_a

    const/16 v3, 0xb

    if-eq p0, v3, :cond_a

    const/16 v3, 0x753a

    if-eq p0, v3, :cond_a

    const/4 p0, 0x4

    if-ne v2, p0, :cond_5

    goto :goto_4

    :cond_5
    const/4 v3, 0x5

    const v6, 0x3f7ae148    # 0.98f

    if-ne v2, v3, :cond_6

    .line 560
    filled-new-array {p0, v1}, [I

    move-result-object p0

    const p4, 0x3f6147ae    # 0.88f

    mul-float/2addr p4, p2

    .line 562
    invoke-static {p4}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p4

    mul-float/2addr p2, v6

    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p2

    new-array v2, v5, [F

    aput p4, v2, p5

    aput p2, v2, v1

    filled-new-array {p5, p3}, [I

    move-result-object v3

    const-wide/16 v4, 0x8c

    const/high16 v6, 0x3f800000    # 1.0f

    move-object v1, p0

    .line 560
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V

    const/16 p0, 0x8c

    return p0

    :cond_6
    const/16 p0, 0x20

    if-nez p6, :cond_9

    if-ne v2, v5, :cond_7

    goto :goto_3

    :cond_7
    const/4 p5, 0x3

    if-ne v2, p5, :cond_8

    mul-float/2addr p2, p4

    .line 569
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v3

    const-wide/16 v4, 0x19

    const/high16 v6, 0x3f800000    # 1.0f

    const/4 v1, 0x1

    const/4 v2, 0x7

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    const/16 p0, 0x19

    return p0

    :cond_8
    mul-float/2addr p2, v6

    .line 572
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v3

    const-wide/16 v4, 0x20

    const/high16 v6, 0x3f800000    # 1.0f

    const/4 v1, 0x0

    const/4 v2, 0x1

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return p0

    :cond_9
    :goto_3
    mul-float/2addr p2, v4

    .line 566
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v3

    const-wide/16 v4, 0x20

    const/high16 v6, 0x3f800000    # 1.0f

    const/4 v1, 0x3

    const/16 v2, 0x8

    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return p0

    :cond_a
    :goto_4
    if-eqz p6, :cond_b

    const/16 p0, 0x8

    goto :goto_5

    :cond_b
    move p0, v1

    .line 555
    :goto_5
    filled-new-array {p0, v1}, [I

    move-result-object p0

    mul-float/2addr v4, p2

    .line 556
    invoke-static {v4}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p4

    const/high16 p6, 0x3f800000    # 1.0f

    mul-float/2addr p2, p6

    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p2

    new-array v2, v5, [F

    aput p4, v2, p5

    aput p2, v2, v1

    const/16 p2, 0x30

    filled-new-array {p5, p2}, [I

    move-result-object v3

    const-wide/16 v4, 0x6e

    const/high16 v6, 0x3f800000    # 1.0f

    move-object v1, p0

    .line 554
    invoke-static/range {v0 .. v6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playComposed(Lcom/android/server/vibrator/HalVibrator;[I[F[IJF)V
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    const/16 p0, 0x6e

    return p0

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 550
    :try_start_3
    monitor-exit p6
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    :try_start_4
    throw p0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_1

    :catchall_1
    move-exception v0

    move-object p0, v0

    .line 576
    const-string p2, "OneOSLinearHaptics"

    new-instance p4, Ljava/lang/StringBuilder;

    const-string p5, "richtapPerformEffect failed id="

    invoke-direct {p4, p5}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {p4, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {p4}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    invoke-static {p2, p1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return p3
.end method

.method public static richtapPerformEnvelope(Lcom/android/server/vibrator/HalVibrator;[IZIJJ)V
    .locals 18

    move-object/from16 v0, p1

    move/from16 v1, p3

    .line 474
    :try_start_0
    invoke-static/range {p0 .. p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object v2

    if-eqz v2, :cond_c

    if-eqz v0, :cond_c

    .line 475
    array-length v3, v0

    const/4 v4, 0x3

    if-ge v3, v4, :cond_0

    goto/16 :goto_5

    .line 478
    :cond_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->startFreshLocked()J

    move-result-wide v5

    const/16 v3, 0xff

    if-lez v1, :cond_1

    .line 479
    invoke-static {v3, v1}, Ljava/lang/Math;->min(II)I

    move-result v3

    :cond_1
    int-to-float v1, v3

    const/high16 v3, 0x437f0000    # 255.0f

    div-float/2addr v1, v3

    invoke-static {v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v1

    sput v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    const/4 v1, 0x0

    .line 480
    invoke-static {v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result v3

    .line 482
    new-instance v7, Ljava/util/ArrayList;

    invoke-direct {v7}, Ljava/util/ArrayList;-><init>()V

    .line 483
    new-instance v8, Ljava/util/ArrayList;

    invoke-direct {v8}, Ljava/util/ArrayList;-><init>()V

    .line 484
    array-length v9, v0

    div-int/2addr v9, v4

    const/4 v4, 0x4

    invoke-static {v4, v9}, Ljava/lang/Math;->min(II)I

    move-result v9

    move v10, v1

    move v11, v10

    move v12, v11

    :goto_0
    if-ge v10, v9, :cond_5

    mul-int/lit8 v13, v10, 0x3

    .line 488
    aget v14, v0, v13

    invoke-static {v1, v14}, Ljava/lang/Math;->max(II)I

    move-result v14

    add-int/lit8 v15, v13, 0x1

    .line 489
    aget v15, v0, v15

    const/16 v4, 0x64

    invoke-static {v4, v15}, Ljava/lang/Math;->min(II)I

    move-result v4

    invoke-static {v1, v4}, Ljava/lang/Math;->max(II)I

    move-result v4

    if-lez v10, :cond_2

    if-nez v14, :cond_2

    if-nez v4, :cond_2

    add-int/lit8 v13, v13, 0x2

    .line 490
    aget v13, v0, v13

    if-nez v13, :cond_2

    goto :goto_1

    .line 493
    :cond_2
    invoke-static {v14}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v13

    invoke-interface {v7, v13}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    .line 494
    invoke-static {v4}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v13

    invoke-interface {v8, v13}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    if-le v14, v11, :cond_3

    move v11, v14

    :cond_3
    if-le v4, v12, :cond_4

    move v12, v4

    :cond_4
    :goto_1
    add-int/lit8 v10, v10, 0x1

    const/4 v4, 0x4

    goto :goto_0

    .line 502
    :cond_5
    invoke-interface {v7}, Ljava/util/List;->isEmpty()Z

    move-result v0

    if-eqz v0, :cond_6

    goto/16 :goto_5

    :cond_6
    const-wide/16 v9, 0x14

    int-to-long v13, v11

    .line 505
    invoke-static {v9, v10, v13, v14}, Ljava/lang/Math;->max(JJ)J

    move-result-wide v9

    .line 506
    sget v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    mul-float/2addr v0, v3

    const-wide/16 v3, 0x2d

    cmp-long v3, v9, v3

    const/4 v4, 0x1

    if-gtz v3, :cond_a

    if-eqz p2, :cond_7

    goto :goto_2

    :cond_7
    const/4 v4, 0x4

    :goto_2
    if-lez v12, :cond_8

    goto :goto_3

    :cond_8
    const/16 v12, 0x50

    .line 509
    :goto_3
    invoke-static {v12}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toHeIntensityScale(I)F

    move-result v1

    const v3, 0x3f428f5c    # 0.76f

    invoke-static {v3, v1}, Ljava/lang/Math;->max(FF)F

    move-result v1

    mul-float/2addr v1, v0

    invoke-static {v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v0

    if-eqz p2, :cond_9

    const/4 v1, 0x0

    const/high16 v3, 0x3f800000    # 1.0f

    move/from16 p3, v0

    move/from16 p1, v1

    move-object/from16 p0, v2

    move/from16 p6, v3

    move/from16 p2, v4

    move-wide/from16 p4, v9

    .line 511
    invoke-static/range {p0 .. p6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTier(Lcom/android/server/vibrator/HalVibrator;IIFJF)V

    return-void

    :cond_9
    move-object v1, v2

    move v2, v0

    move-object v0, v1

    move v1, v4

    move-wide v3, v9

    const/high16 v5, 0x3f800000    # 1.0f

    move-object/from16 p0, v0

    move/from16 p1, v1

    move/from16 p2, v2

    move-wide/from16 p3, v3

    move/from16 p5, v5

    .line 513
    invoke-static/range {p0 .. p5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playSingleTouch(Lcom/android/server/vibrator/HalVibrator;IFJF)V

    return-void

    :cond_a
    move-wide/from16 v16, v9

    move v9, v4

    move-wide/from16 v3, v16

    .line 518
    invoke-interface {v7}, Ljava/util/List;->size()I

    move-result v10

    new-array v10, v10, [I

    .line 519
    invoke-interface {v8}, Ljava/util/List;->size()I

    move-result v11

    new-array v11, v11, [I

    .line 520
    :goto_4
    invoke-interface {v7}, Ljava/util/List;->size()I

    move-result v12

    if-ge v1, v12, :cond_b

    .line 521
    invoke-interface {v7, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v12

    check-cast v12, Ljava/lang/Integer;

    invoke-virtual {v12}, Ljava/lang/Integer;->intValue()I

    move-result v12

    aput v12, v10, v1

    .line 522
    invoke-interface {v8, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v12

    check-cast v12, Ljava/lang/Integer;

    invoke-virtual {v12}, Ljava/lang/Integer;->intValue()I

    move-result v12

    aput v12, v11, v1

    add-int/lit8 v1, v1, 0x1

    goto :goto_4

    .line 525
    :cond_b
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 526
    :try_start_1
    sput-boolean v9, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 527
    sput-boolean v9, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 528
    sget-object v7, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v8

    add-long/2addr v8, v3

    const-wide/16 v12, 0x1e

    add-long/2addr v8, v12

    invoke-virtual {v7, v8, v9}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 529
    monitor-exit v1
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    move-wide/from16 v16, v5

    move v5, v0

    move-object v0, v2

    move-wide/from16 v1, v16

    const/16 v6, 0x32

    move-object v7, v10

    move-object v8, v11

    .line 530
    :try_start_2
    invoke-static/range {v0 .. v8}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playContinuousNow(Lcom/android/server/vibrator/HalVibrator;JJFI[I[I)V
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    return-void

    :catchall_0
    move-exception v0

    .line 529
    :try_start_3
    monitor-exit v1
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    :try_start_4
    throw v0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_1

    :cond_c
    :goto_5
    return-void

    :catchall_1
    move-exception v0

    .line 532
    const-string v1, "OneOSLinearHaptics"

    const-string v2, "richtapPerformEnvelope failed"

    invoke-static {v1, v2, v0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static richtapPerformHe(Lcom/android/server/vibrator/HalVibrator;IIII[IJJ)V
    .locals 1

    .line 445
    :try_start_0
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    if-eqz p0, :cond_1

    if-eqz p5, :cond_1

    .line 446
    array-length p6, p5

    const/4 p7, 0x2

    if-ge p6, p7, :cond_0

    goto :goto_0

    .line 449
    :cond_0
    invoke-static/range {p0 .. p5}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playHePattern(Lcom/android/server/vibrator/HalVibrator;IIII[I)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_1
    :goto_0
    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 451
    const-string p1, "OneOSLinearHaptics"

    const-string p2, "richtapPerformHe failed"

    invoke-static {p1, p2, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static richtapPerformHeFromWrapper(Lcom/android/server/vibrator/OplusVibratorHalWrapper;IIII[ILvendor/aac/hardware/richtap/vibrator/IRichtapCallback;)V
    .locals 1

    const/4 p0, 0x0

    .line 460
    :try_start_0
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    if-eqz p0, :cond_1

    if-eqz p5, :cond_1

    .line 461
    array-length p6, p5

    const/4 v0, 0x2

    if-ge p6, v0, :cond_0

    goto :goto_0

    :cond_0
    move-object p6, p5

    move p5, p4

    move p4, p3

    move p3, p2

    move p2, p1

    move-object p1, p0

    .line 464
    invoke-static/range {p1 .. p6}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playHePattern(Lcom/android/server/vibrator/HalVibrator;IIII[I)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_1
    :goto_0
    return-void

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 466
    const-string p1, "OneOSLinearHaptics"

    const-string p2, "richtapPerformHeFromWrapper failed"

    invoke-static {p1, p2, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static richtapPerformHeParamFromWrapper(Lcom/android/server/vibrator/OplusVibratorHalWrapper;IIILvendor/aac/hardware/richtap/vibrator/IRichtapCallback;)V
    .locals 0

    const/4 p0, 0x0

    if-nez p1, :cond_0

    if-nez p2, :cond_0

    if-nez p3, :cond_0

    const/high16 p1, 0x3f800000    # 1.0f

    .line 614
    :try_start_0
    sput p1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    .line 615
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->stopVibrationInternal(Lcom/android/server/vibrator/HalVibrator;)V

    .line 616
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetRichtapSenderIdSafe()V

    return-void

    :cond_0
    if-lez p2, :cond_1

    const/16 p1, 0xff

    .line 620
    invoke-static {p1, p2}, Ljava/lang/Math;->min(II)I

    move-result p1

    int-to-float p1, p1

    const/high16 p2, 0x437f0000    # 255.0f

    div-float/2addr p1, p2

    invoke-static {p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p1

    .line 621
    sput p1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    .line 622
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    const/4 p2, 0x0

    invoke-static {p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result p2

    mul-float/2addr p1, p2

    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->applyAmplitudeIfActive(Lcom/android/server/vibrator/HalVibrator;F)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    :catchall_0
    move-exception p0

    .line 625
    const-string p1, "OneOSLinearHaptics"

    const-string p2, "richtapPerformHeParamFromWrapper failed"

    invoke-static {p1, p2, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    :cond_1
    return-void
.end method

.method public static richtapSetAmplitude(Lcom/android/server/vibrator/HalVibrator;I)V
    .locals 2

    const/16 v0, 0xff

    if-lez p1, :cond_0

    .line 584
    :try_start_0
    invoke-static {v0, p1}, Ljava/lang/Math;->min(II)I

    move-result v0

    goto :goto_0

    :catchall_0
    move-exception p0

    goto :goto_1

    :cond_0
    :goto_0
    int-to-float v0, v0

    const/high16 v1, 0x437f0000    # 255.0f

    div-float/2addr v0, v1

    invoke-static {v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result v0

    .line 585
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    .line 586
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    const/4 v1, 0x0

    invoke-static {v1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result v1

    mul-float/2addr v0, v1

    invoke-static {p0, v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->applyAmplitudeIfActive(Lcom/android/server/vibrator/HalVibrator;F)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    .line 588
    :goto_1
    new-instance v0, Ljava/lang/StringBuilder;

    const-string v1, "richtapSetAmplitude failed amp="

    invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v0, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    const-string v0, "OneOSLinearHaptics"

    invoke-static {v0, p1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static richtapSetHapticParamFromWrapper(Lcom/android/server/vibrator/OplusVibratorHalWrapper;[IILvendor/aac/hardware/richtap/vibrator/IRichtapCallback;)V
    .locals 0

    return-void
.end method

.method public static richtapStop(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 0

    .line 594
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->stopVibrationInternal(Lcom/android/server/vibrator/HalVibrator;)V

    return-void
.end method

.method public static richtapStopFromWrapper(Lcom/android/server/vibrator/OplusVibratorHalWrapper;Lvendor/aac/hardware/richtap/vibrator/IRichtapCallback;)V
    .locals 0

    const/high16 p0, 0x3f800000    # 1.0f

    .line 604
    sput p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sRichtapAmpScale:F

    const/4 p0, 0x0

    .line 605
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->stopVibrationInternal(Lcom/android/server/vibrator/HalVibrator;)V

    .line 606
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetRichtapSenderIdSafe()V

    return-void
.end method

.method private static sampleCurvePeak([I[III)I
    .locals 6

    const/16 v0, 0x64

    if-eqz p0, :cond_3

    if-eqz p1, :cond_3

    .line 1884
    array-length v1, p0

    if-eqz v1, :cond_3

    array-length v1, p1

    if-nez v1, :cond_0

    goto :goto_1

    .line 1887
    :cond_0
    array-length v1, p0

    array-length v2, p1

    invoke-static {v1, v2}, Ljava/lang/Math;->min(II)I

    move-result v1

    .line 1888
    invoke-static {p2, p3}, Ljava/lang/Math;->min(II)I

    move-result v2

    .line 1889
    invoke-static {p2, p3}, Ljava/lang/Math;->max(II)I

    move-result p2

    .line 1890
    invoke-static {p0, p1, v1, v2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->interpCurveAt([I[III)I

    move-result p3

    .line 1891
    invoke-static {p0, p1, v1, p2}, Lcom/android/server/vibrator/OneOSLinearHaptics;->interpCurveAt([I[III)I

    move-result v3

    .line 1890
    invoke-static {p3, v3}, Ljava/lang/Math;->max(II)I

    move-result p3

    const/4 v3, 0x0

    move v4, v3

    :goto_0
    if-ge v4, v1, :cond_2

    .line 1893
    aget v5, p0, v4

    if-lt v5, v2, :cond_1

    if-gt v5, p2, :cond_1

    .line 1894
    aget v5, p1, v4

    if-le v5, p3, :cond_1

    move p3, v5

    :cond_1
    add-int/lit8 v4, v4, 0x1

    goto :goto_0

    .line 1898
    :cond_2
    invoke-static {v0, p3}, Ljava/lang/Math;->min(II)I

    move-result p0

    invoke-static {v3, p0}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0

    :cond_3
    :goto_1
    return v0
.end method

.method private static scheduleSequence(Lcom/android/server/vibrator/HalVibrator;J[Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;FJ)V
    .locals 23

    move-object/from16 v0, p3

    .line 1963
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v1

    const/4 v2, 0x1

    .line 1964
    :try_start_0
    sput-boolean v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 1965
    sput-boolean v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 1966
    sget-object v2, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v3

    add-long v3, v3, p5

    invoke-virtual {v2, v3, v4}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 1967
    monitor-exit v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 1968
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getHandler()Landroid/os/Handler;

    move-result-object v1

    const/4 v2, 0x0

    .line 1969
    :goto_0
    array-length v3, v0

    if-ge v2, v3, :cond_1

    .line 1970
    aget-object v3, v0, v2

    .line 1971
    iget-wide v4, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delayFromStartMs:J

    const-wide/16 v6, 0x0

    cmp-long v4, v4, v6

    if-gtz v4, :cond_0

    .line 1972
    iget-object v8, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->prims:[I

    iget-object v9, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->weights:[F

    iget-object v10, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delays:[I

    iget-wide v11, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->fallbackMs:J

    const-wide/16 v6, 0x0

    move-object/from16 v5, p0

    move/from16 v13, p4

    invoke-static/range {v5 .. v13}, Lcom/android/server/vibrator/OneOSLinearHaptics;->playBeatNow(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    goto :goto_1

    .line 1974
    :cond_0
    new-instance v13, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;

    iget-object v4, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->prims:[I

    iget-object v5, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->weights:[F

    iget-object v6, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delays:[I

    iget-wide v7, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->fallbackMs:J

    move-object/from16 v14, p0

    move-wide/from16 v15, p1

    move/from16 v22, p4

    move-object/from16 v17, v4

    move-object/from16 v18, v5

    move-object/from16 v19, v6

    move-wide/from16 v20, v7

    invoke-direct/range {v13 .. v22}, Lcom/android/server/vibrator/OneOSLinearHaptics$BeatTask;-><init>(Lcom/android/server/vibrator/HalVibrator;J[I[F[IJF)V

    iget-wide v3, v3, Lcom/android/server/vibrator/OneOSLinearHaptics$Beat;->delayFromStartMs:J

    invoke-virtual {v1, v13, v3, v4}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z

    :goto_1
    add-int/lit8 v2, v2, 0x1

    goto :goto_0

    :cond_1
    return-void

    :catchall_0
    move-exception v0

    .line 1967
    :try_start_1
    monitor-exit v1
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    throw v0
.end method

.method private static sehDurEstimateMs(IF)J
    .locals 0

    .line 865
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tierToSepIndex(IF)I

    move-result p0

    const/4 p1, 0x1

    if-eq p0, p1, :cond_4

    const/4 p1, 0x2

    if-eq p0, p1, :cond_3

    const/4 p1, 0x3

    if-eq p0, p1, :cond_2

    const/4 p1, 0x5

    if-eq p0, p1, :cond_1

    const/16 p1, 0xe

    if-eq p0, p1, :cond_3

    const/16 p1, 0x29

    if-eq p0, p1, :cond_0

    const-wide/16 p0, 0x18

    return-wide p0

    :cond_0
    const-wide/16 p0, 0xa

    return-wide p0

    :cond_1
    const-wide/16 p0, 0x6e

    return-wide p0

    :cond_2
    const-wide/16 p0, 0x64

    return-wide p0

    :cond_3
    const-wide/16 p0, 0x20

    return-wide p0

    :cond_4
    const-wide/16 p0, 0x14

    return-wide p0
.end method

.method public static setPowerOnSwitch(Lcom/android/server/vibrator/OplusVibratorHalWrapper;Ljava/lang/String;)V
    .locals 0

    return-void
.end method

.method public static setTestSehPerformer(Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;)V
    .locals 0

    .line 140
    sput-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTestSehPerformer:Lcom/android/server/vibrator/OneOSLinearHaptics$SehPerformer;

    return-void
.end method

.method public static setTouchStyle(Lcom/android/server/vibrator/OplusVibratorHalWrapper;I)V
    .locals 1

    .line 432
    sget-object p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sTouchStyle:Ljava/util/concurrent/atomic/AtomicInteger;

    const/4 v0, 0x1

    if-ne p1, v0, :cond_0

    goto :goto_0

    :cond_0
    const/4 v0, 0x0

    :goto_0
    invoke-virtual {p0, v0}, Ljava/util/concurrent/atomic/AtomicInteger;->set(I)V

    return-void
.end method

.method public static setVmax(Lcom/android/server/vibrator/HalVibrator;I)V
    .locals 2

    .line 393
    :try_start_0
    invoke-static {p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result v0

    .line 394
    sput v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sCurrentScale:F

    .line 395
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    invoke-static {p0, v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->applyAmplitudeIfActive(Lcom/android/server/vibrator/HalVibrator;F)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    :catchall_0
    move-exception p0

    .line 397
    new-instance v0, Ljava/lang/StringBuilder;

    const-string v1, "setVmax failed vmax="

    invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v0, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    const-string v0, "OneOSLinearHaptics"

    invoke-static {v0, p1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method public static setVmaxFromWrapper(Lcom/android/server/vibrator/OplusVibratorHalWrapper;I)V
    .locals 2

    if-lez p1, :cond_0

    const/16 p0, 0x64

    .line 414
    :try_start_0
    invoke-static {p0, p1}, Ljava/lang/Math;->max(II)I

    move-result p0

    const/16 v0, 0x960

    invoke-static {v0, p0}, Ljava/lang/Math;->min(II)I

    move-result p0

    .line 415
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sDefaultVmax:Ljava/util/concurrent/atomic/AtomicInteger;

    invoke-virtual {v0, p0}, Ljava/util/concurrent/atomic/AtomicInteger;->set(I)V

    .line 416
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->toNormScale(I)F

    move-result p0

    .line 417
    sput p0, Lcom/android/server/vibrator/OneOSLinearHaptics;->sCurrentScale:F

    const/4 v0, 0x0

    .line 418
    invoke-static {v0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object v0

    invoke-static {v0, p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->applyAmplitudeIfActive(Lcom/android/server/vibrator/HalVibrator;F)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return-void

    :catchall_0
    move-exception p0

    .line 421
    new-instance v0, Ljava/lang/StringBuilder;

    const-string v1, "setVmaxFromWrapper failed vmax="

    invoke-direct {v0, v1}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V

    invoke-virtual {v0, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    const-string v0, "OneOSLinearHaptics"

    invoke-static {v0, p1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    :cond_0
    return-void
.end method

.method private static startFreshLocked()J
    .locals 5

    .line 2105
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v0

    .line 2106
    :try_start_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->cancelPendingOnlyLocked()J

    move-result-wide v1

    .line 2107
    sget-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    const/4 v4, 0x0

    if-nez v3, :cond_1

    sget-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    if-eqz v3, :cond_0

    goto :goto_0

    :cond_0
    move v3, v4

    goto :goto_1

    :cond_1
    :goto_0
    const/4 v3, 0x1

    .line 2108
    :goto_1
    sput-boolean v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 2109
    sput-boolean v4, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 2110
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetHeStreamStateLocked()V

    if-eqz v3, :cond_2

    .line 2112
    sget-object v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastHal:Lcom/android/server/vibrator/HalVibrator;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    if-eqz v3, :cond_2

    .line 2115
    :try_start_1
    invoke-interface {v3}, Lcom/android/server/vibrator/HalVibrator;->off()Z
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 2120
    :catchall_0
    :cond_2
    :try_start_2
    monitor-exit v0

    return-wide v1

    :catchall_1
    move-exception v1

    .line 2121
    monitor-exit v0
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    throw v1
.end method

.method private static stopVibrationInternal(Lcom/android/server/vibrator/HalVibrator;)V
    .locals 8

    .line 2064
    :try_start_0
    sget-object v0, Lcom/android/server/vibrator/OneOSLinearHaptics;->LOCK:Ljava/lang/Object;

    monitor-enter v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    .line 2065
    :try_start_1
    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    const/4 v2, 0x1

    const/4 v3, 0x0

    if-nez v1, :cond_1

    sget-boolean v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    if-eqz v1, :cond_0

    goto :goto_0

    :cond_0
    move v1, v3

    goto :goto_1

    :cond_1
    :goto_0
    move v1, v2

    .line 2066
    :goto_1
    invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J

    move-result-wide v4

    sget-wide v6, Lcom/android/server/vibrator/OneOSLinearHaptics;->sLastOneShotStartMs:J

    sub-long/2addr v4, v6

    if-nez v1, :cond_3

    const-wide/16 v6, 0x24

    cmp-long v1, v4, v6

    if-lez v1, :cond_2

    goto :goto_2

    :cond_2
    move v2, v3

    .line 2068
    :cond_3
    :goto_2
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->cancelPendingOnlyLocked()J

    .line 2069
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sMultiBeatActive:Z

    .line 2070
    sput-boolean v3, Lcom/android/server/vibrator/OneOSLinearHaptics;->sNeedsExplicitOff:Z

    .line 2071
    sget-object v1, Lcom/android/server/vibrator/OneOSLinearHaptics;->sActiveUntilMs:Ljava/util/concurrent/atomic/AtomicLong;

    const-wide/16 v3, 0x0

    invoke-virtual {v1, v3, v4}, Ljava/util/concurrent/atomic/AtomicLong;->set(J)V

    .line 2072
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resetHeStreamStateLocked()V

    .line 2073
    monitor-exit v0
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    .line 2074
    :try_start_2
    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->resolveHal(Lcom/android/server/vibrator/HalVibrator;)Lcom/android/server/vibrator/HalVibrator;

    move-result-object p0

    if-eqz p0, :cond_4

    if-eqz v2, :cond_4

    .line 2076
    invoke-interface {p0}, Lcom/android/server/vibrator/HalVibrator;->off()Z
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    :cond_4
    return-void

    :catchall_0
    move-exception p0

    .line 2073
    :try_start_3
    monitor-exit v0
    :try_end_3
    .catchall {:try_start_3 .. :try_end_3} :catchall_0

    :try_start_4
    throw p0
    :try_end_4
    .catchall {:try_start_4 .. :try_end_4} :catchall_1

    :catchall_1
    move-exception p0

    .line 2079
    const-string v0, "OneOSLinearHaptics"

    const-string v1, "stopVibrationInternal failed"

    invoke-static {v0, v1, p0}, Landroid/util/Slog;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    return-void
.end method

.method private static tierToSehAmplitude(IF)I
    .locals 2

    const v0, 0x461c4000    # 10000.0f

    mul-float/2addr p1, v0

    .line 841
    invoke-static {p1}, Ljava/lang/Math;->round(F)I

    move-result p1

    const/16 v0, 0x5dc

    if-eqz p0, :cond_2

    const/4 v1, 0x1

    if-eq p0, v1, :cond_1

    const/4 v1, 0x2

    if-eq p0, v1, :cond_1

    const/4 v1, 0x3

    if-eq p0, v1, :cond_2

    const/4 v0, 0x4

    if-eq p0, v0, :cond_0

    const/4 v0, 0x5

    if-eq p0, v0, :cond_0

    const/16 v0, 0x578

    goto :goto_0

    :cond_0
    const/16 v0, 0x708

    goto :goto_0

    :cond_1
    const/16 v0, 0x4b0

    :cond_2
    :goto_0
    const/16 p0, 0x2710

    .line 861
    invoke-static {p0, p1}, Ljava/lang/Math;->min(II)I

    move-result p0

    invoke-static {v0, p0}, Ljava/lang/Math;->max(II)I

    move-result p0

    return p0
.end method

.method private static tierToSepIndex(IF)I
    .locals 1

    if-eqz p0, :cond_4

    const/4 p1, 0x2

    if-eq p0, p1, :cond_3

    const/4 v0, 0x3

    if-eq p0, v0, :cond_2

    const/4 p1, 0x4

    if-eq p0, p1, :cond_1

    const/4 p1, 0x5

    if-eq p0, p1, :cond_0

    const/4 p0, 0x1

    return p0

    :cond_0
    return p1

    :cond_1
    return v0

    :cond_2
    return p1

    :cond_3
    const/16 p0, 0x29

    return p0

    :cond_4
    const/16 p0, 0xe

    return p0
.end method

.method private static toHeIntensityScale(I)F
    .locals 2

    if-gtz p0, :cond_0

    const/4 p0, 0x0

    return p0

    :cond_0
    const/16 v0, 0x64

    .line 2242
    invoke-static {v0, p0}, Ljava/lang/Math;->min(II)I

    move-result p0

    int-to-float p0, p0

    const/high16 v0, 0x42c80000    # 100.0f

    div-float/2addr p0, v0

    float-to-double v0, p0

    .line 2243
    invoke-static {v0, v1}, Ljava/lang/Math;->sqrt(D)D

    move-result-wide v0

    double-to-float p0, v0

    const v0, 0x3f1eb852    # 0.62f

    mul-float/2addr p0, v0

    const v0, 0x3ec28f5c    # 0.38f

    add-float/2addr p0, v0

    return p0
.end method

.method private static toNormScale(I)F
    .locals 4

    if-lez p0, :cond_0

    goto :goto_0

    .line 2233
    :cond_0
    invoke-static {}, Lcom/android/server/vibrator/OneOSLinearHaptics;->getEffectiveTouchVmax()I

    move-result p0

    :goto_0
    int-to-float p0, p0

    const/high16 v0, 0x45160000    # 2400.0f

    div-float/2addr p0, v0

    const/high16 v0, 0x3f800000    # 1.0f

    .line 2234
    invoke-static {v0, p0}, Ljava/lang/Math;->min(FF)F

    move-result p0

    const v0, 0x3d23d70a    # 0.04f

    invoke-static {v0, p0}, Ljava/lang/Math;->max(FF)F

    move-result p0

    float-to-double v0, p0

    const-wide/high16 v2, 0x3ff8000000000000L    # 1.5

    .line 2235
    invoke-static {v0, v1, v2, v3}, Ljava/lang/Math;->pow(DD)D

    move-result-wide v0

    double-to-float p0, v0

    const v0, 0x3f733333    # 0.95f

    mul-float/2addr p0, v0

    const v0, 0x3d4ccccd    # 0.05f

    add-float/2addr p0, v0

    invoke-static {p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p0

    return p0
.end method

.method private static tryPlaySehTier(IF)Z
    .locals 1

    .line 897
    invoke-static {p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->clampAmp(F)F

    move-result p1

    .line 898
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tierToSepIndex(IF)I

    move-result v0

    .line 899
    invoke-static {p0, p1}, Lcom/android/server/vibrator/OneOSLinearHaptics;->tierToSehAmplitude(IF)I

    move-result p0

    .line 900
    invoke-static {v0, p0}, Lcom/android/server/vibrator/OneOSLinearHaptics;->performSehPrebaked(II)Z

    move-result p0

    return p0
.end method
