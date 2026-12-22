.class public final Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;
.super Ljava/lang/Object;
.source "OneOSCameraA15Bridge.java"


# annotations
.annotation system Ldalvik/annotation/MemberClasses;
    value = {
        Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CameraServiceProxy;,
        Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CameraDeviceUserProxy;,
        Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;,
        Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;
    }
.end annotation


# static fields
.field private static final blacklist CS_ADD_LISTENER:I = 0x5

.field private static final blacklist CS_CONNECT:I = 0x3

.field private static final blacklist CS_CONNECT_DEVICE:I = 0x4

.field private static final blacklist CS_CREATE_DEFAULT_REQUEST:I = 0x19

.field private static final blacklist CS_GET_CAMERA_CHARACTERISTICS:I = 0xa

.field private static final blacklist CS_GET_CAMERA_INFO:I = 0x2

.field private static final blacklist CS_GET_CONCURRENT_IDS:I = 0x6

.field private static final blacklist CS_GET_LEGACY_PARAMETERS:I = 0xd

.field private static final blacklist CS_GET_NUMBER_OF_CAMERAS:I = 0x1

.field private static final blacklist CS_GET_SESSION_CHARS:I = 0x1b

.field private static final blacklist CS_GET_TORCH_STRENGTH:I = 0x13

.field private static final blacklist CS_GET_VENDOR_TAG_CACHE:I = 0xc

.field private static final blacklist CS_GET_VENDOR_TAG_DESC:I = 0xb

.field private static final blacklist CS_INJECT_CAMERA:I = 0x10

.field private static final blacklist CS_INJECT_SESSION_PARAMS:I = 0x8

.field private static final blacklist CS_IS_CONCURRENT_SUPPORTED:I = 0x7

.field private static final blacklist CS_IS_HIDDEN_PHYSICAL:I = 0xf

.field private static final blacklist CS_IS_SESSION_CFG_SUPPORTED:I = 0x1a

.field private static final blacklist CS_NOTIFY_DEVICE_STATE:I = 0x16

.field private static final blacklist CS_NOTIFY_DISPLAY_CFG:I = 0x15

.field private static final blacklist CS_NOTIFY_SYSTEM_EVENT:I = 0x14

.field private static final blacklist CS_REMOVE_LISTENER:I = 0x9

.field private static final blacklist CS_REPORT_EXT_STATS:I = 0x17

.field private static final blacklist CS_SET_TORCH_MODE:I = 0x11

.field private static final blacklist CS_TURN_ON_TORCH_STRENGTH:I = 0x12

.field private static final blacklist DESC_CALLBACKS:Ljava/lang/String; = "android.hardware.camera2.ICameraDeviceCallbacks"

.field private static final blacklist DESC_DEVICE:Ljava/lang/String; = "android.hardware.camera2.ICameraDeviceUser"

.field private static final blacklist DESC_LISTENER:Ljava/lang/String; = "android.hardware.ICameraServiceListener"

.field private static final blacklist DESC_SERVICE:Ljava/lang/String; = "android.hardware.ICameraService"

.field private static final blacklist DU_BEGIN_CONFIGURE:I = 0x5

.field private static final blacklist DU_CANCEL_REQUEST:I = 0x4

.field private static final blacklist DU_CREATE_DEFAULT_REQUEST:I = 0xd

.field private static final blacklist DU_CREATE_INPUT_STREAM:I = 0xa

.field private static final blacklist DU_CREATE_STREAM:I = 0x9

.field private static final blacklist DU_DELETE_STREAM:I = 0x8

.field private static final blacklist DU_DISCONNECT:I = 0x1

.field private static final blacklist DU_END_CONFIGURE:I = 0x6

.field private static final blacklist DU_FINALIZE_OUTPUT_CFGS:I = 0x15

.field private static final blacklist DU_FLUSH:I = 0x10

.field private static final blacklist DU_GET_AUDIO_RESTRICTION:I = 0x17

.field private static final blacklist DU_GET_CAMERA_INFO:I = 0xe

.field private static final blacklist DU_GET_INPUT_SURFACE:I = 0xc

.field private static final blacklist DU_IS_SESSION_CFG_SUPPORTED:I = 0x7

.field private static final blacklist DU_PREPARE:I = 0x11

.field private static final blacklist DU_PREPARE2:I = 0x13

.field private static final blacklist DU_SET_AUDIO_RESTRICTION:I = 0x16

.field private static final blacklist DU_SUBMIT_REQUEST:I = 0x2

.field private static final blacklist DU_SUBMIT_REQUEST_LIST:I = 0x3

.field private static final blacklist DU_SWITCH_TO_OFFLINE:I = 0x18

.field private static final blacklist DU_TEAR_DOWN:I = 0x12

.field private static final blacklist DU_UPDATE_OUTPUT_CFG:I = 0x14

.field private static final blacklist DU_WAIT_UNTIL_IDLE:I = 0xf


# direct methods
.method static bridge synthetic blacklist -$$Nest$smattrDeviceId(Landroid/content/AttributionSourceState;)I
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->attrDeviceId(Landroid/content/AttributionSourceState;)I

    move-result p0

    return p0
.end method

.method static bridge synthetic blacklist -$$Nest$smattrPid(Landroid/content/AttributionSourceState;)I
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->attrPid(Landroid/content/AttributionSourceState;)I

    move-result p0

    return p0
.end method

.method static bridge synthetic blacklist -$$Nest$smattrPkg(Landroid/content/AttributionSourceState;)Ljava/lang/String;
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->attrPkg(Landroid/content/AttributionSourceState;)Ljava/lang/String;

    move-result-object p0

    return-object p0
.end method

.method static bridge synthetic blacklist -$$Nest$smattrTag(Landroid/content/AttributionSourceState;)Ljava/lang/String;
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->attrTag(Landroid/content/AttributionSourceState;)Ljava/lang/String;

    move-result-object p0

    return-object p0
.end method

.method static bridge synthetic blacklist -$$Nest$smattrUid(Landroid/content/AttributionSourceState;)I
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->attrUid(Landroid/content/AttributionSourceState;)I

    move-result p0

    return p0
.end method

.method static bridge synthetic blacklist -$$Nest$smrotationOverride(Landroid/content/res/CameraCompatibilityInfo;)I
    .locals 0

    invoke-static {p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;->rotationOverride(Landroid/content/res/CameraCompatibilityInfo;)I

    move-result p0

    return p0
.end method

.method private constructor blacklist <init>()V
    .locals 0

    .line 105
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method private static blacklist attrDeviceId(Landroid/content/AttributionSourceState;)I
    .locals 0

    .line 120
    if-eqz p0, :cond_0

    iget p0, p0, Landroid/content/AttributionSourceState;->deviceId:I

    goto :goto_0

    :cond_0
    const/4 p0, 0x0

    :goto_0
    return p0
.end method

.method private static blacklist attrPid(Landroid/content/AttributionSourceState;)I
    .locals 3

    .line 128
    const/4 v0, -0x1

    if-eqz p0, :cond_1

    iget v1, p0, Landroid/content/AttributionSourceState;->pid:I

    if-eq v1, v0, :cond_1

    invoke-static {}, Landroid/os/Process;->myPid()I

    move-result v2

    if-eq v1, v2, :cond_1

    iget v2, p0, Landroid/content/AttributionSourceState;->uid:I

    invoke-static {}, Landroid/os/Process;->myUid()I

    move-result p0

    if-eq v2, p0, :cond_1

    return v1

    :cond_1
    return v0
.end method

.method private static blacklist attrPkg(Landroid/content/AttributionSourceState;)Ljava/lang/String;
    .locals 1

    .line 132
    if-eqz p0, :cond_0

    iget-object v0, p0, Landroid/content/AttributionSourceState;->packageName:Ljava/lang/String;

    if-eqz v0, :cond_0

    iget-object p0, p0, Landroid/content/AttributionSourceState;->packageName:Ljava/lang/String;

    goto :goto_0

    :cond_0
    const-string p0, ""

    :goto_0
    return-object p0
.end method

.method private static blacklist attrTag(Landroid/content/AttributionSourceState;)Ljava/lang/String;
    .locals 0

    .line 136
    if-eqz p0, :cond_0

    iget-object p0, p0, Landroid/content/AttributionSourceState;->attributionTag:Ljava/lang/String;

    goto :goto_0

    :cond_0
    const/4 p0, 0x0

    :goto_0
    return-object p0
.end method

.method private static blacklist attrUid(Landroid/content/AttributionSourceState;)I
    .locals 3

    .line 124
    const/4 v0, -0x1

    if-eqz p0, :cond_1

    iget v1, p0, Landroid/content/AttributionSourceState;->uid:I

    if-eq v1, v0, :cond_1

    invoke-static {}, Landroid/os/Process;->myUid()I

    move-result v2

    if-eq v1, v2, :cond_1

    return v1

    :cond_1
    return v0
.end method

.method private static blacklist rotationOverride(Landroid/content/res/CameraCompatibilityInfo;)I
    .locals 1

    .line 113
    if-eqz p0, :cond_2

    invoke-static {p0}, Landroid/content/res/CameraCompatibilityInfo;->isCameraCompatModeActive(Landroid/content/res/CameraCompatibilityInfo;)Z

    move-result v0

    if-nez v0, :cond_0

    goto :goto_1

    .line 116
    :cond_0
    invoke-virtual {p0}, Landroid/content/res/CameraCompatibilityInfo;->shouldOverrideSensorOrientation()Z

    move-result p0

    if-eqz p0, :cond_1

    const/4 p0, 0x1

    goto :goto_0

    :cond_1
    const/4 p0, 0x2

    :goto_0
    return p0

    .line 114
    :cond_2
    :goto_1
    const/4 p0, 0x0

    return p0
.end method

.method public static blacklist wrap(Landroid/os/IBinder;)Landroid/hardware/ICameraService;
    .locals 1

    .line 108
    if-nez p0, :cond_0

    const/4 p0, 0x0

    return-object p0

    .line 109
    :cond_0
    new-instance v0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CameraServiceProxy;

    invoke-direct {v0, p0}, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CameraServiceProxy;-><init>(Landroid/os/IBinder;)V

    return-object v0
.end method

.method public static blacklist makeMirrorModes(Landroid/hardware/camera2/params/OutputConfiguration;I)Landroid/util/IntArray;
    .locals 1

    invoke-virtual {p0}, Landroid/hardware/camera2/params/OutputConfiguration;->getSurfaces()Ljava/util/List;

    move-result-object v0

    invoke-interface {v0}, Ljava/util/List;->size()I

    move-result v0

    new-array v0, v0, [I

    invoke-static {v0, p1}, Ljava/util/Arrays;->fill([II)V

    invoke-static {v0}, Landroid/util/IntArray;->wrap([I)Landroid/util/IntArray;

    move-result-object v0

    return-object v0
.end method

.method public static blacklist isNonZero(J)Z
    .locals 3

    const-wide/16 v0, 0x0

    cmp-long v2, p0, v0

    if-eqz v2, :cond_0

    const/4 v2, 0x1

    return v2

    :cond_0
    const/4 v2, 0x0

    return v2
.end method
