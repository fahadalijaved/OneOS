.class final Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;
.super Landroid/os/Binder;
.source "OneOSCameraA15Bridge.java"


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "A15CallbacksBinder"
.end annotation


# instance fields
.field private final blacklist mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;


# direct methods
.method constructor blacklist <init>(Landroid/hardware/camera2/ICameraDeviceCallbacks;)V
    .locals 1

    .line 221
    invoke-direct {p0}, Landroid/os/Binder;-><init>()V

    .line 222
    iput-object p1, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    .line 223
    const/4 p1, 0x0

    const-string v0, "android.hardware.camera2.ICameraDeviceCallbacks"

    invoke-virtual {p0, p1, v0}, Landroid/os/Binder;->attachInterface(Landroid/os/IInterface;Ljava/lang/String;)V

    .line 224
    return-void
.end method


# virtual methods
.method protected whitelist onTransact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z
    .locals 3
    .annotation system Ldalvik/annotation/Throws;
        value = {
            Landroid/os/RemoteException;
        }
    .end annotation

    .line 229
    const v0, 0x5f4e5446

    const/4 v1, 0x1

    const-string v2, "android.hardware.camera2.ICameraDeviceCallbacks"

    if-ne p1, v0, :cond_0

    .line 230
    invoke-virtual {p3, v2}, Landroid/os/Parcel;->writeString(Ljava/lang/String;)V

    .line 231
    return v1

    .line 233
    :cond_0
    packed-switch p1, :pswitch_data_0

    .line 283
    invoke-super {p0, p1, p2, p3, p4}, Landroid/os/Binder;->onTransact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    move-result p1

    return p1

    .line 278
    :pswitch_0
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 279
    iget-object p1, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p1}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onRequestQueueEmpty()V

    .line 280
    return v1

    .line 271
    :pswitch_1
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 272
    invoke-virtual {p2}, Landroid/os/Parcel;->readLong()J

    move-result-wide p3

    .line 273
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 274
    iget-object p2, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p2, p3, p4, p1}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onRepeatingRequestError(JI)V

    .line 275
    return v1

    .line 265
    :pswitch_2
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 266
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 267
    iget-object p2, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p2, p1}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onPrepared(I)V

    .line 268
    return v1

    .line 254
    :pswitch_3
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 255
    sget-object p1, Landroid/hardware/camera2/impl/CameraMetadataNative;->CREATOR:Landroid/os/Parcelable$Creator;

    invoke-virtual {p2, p1}, Landroid/os/Parcel;->readTypedObject(Landroid/os/Parcelable$Creator;)Ljava/lang/Object;

    move-result-object p1

    check-cast p1, Landroid/hardware/camera2/impl/CameraMetadataNative;

    .line 256
    sget-object p3, Landroid/hardware/camera2/impl/CaptureResultExtras;->CREATOR:Landroid/os/Parcelable$Creator;

    invoke-virtual {p2, p3}, Landroid/os/Parcel;->readTypedObject(Landroid/os/Parcelable$Creator;)Ljava/lang/Object;

    move-result-object p3

    check-cast p3, Landroid/hardware/camera2/impl/CaptureResultExtras;

    .line 257
    sget-object p4, Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;->CREATOR:Landroid/os/Parcelable$Creator;

    .line 258
    invoke-virtual {p2, p4}, Landroid/os/Parcel;->createTypedArray(Landroid/os/Parcelable$Creator;)[Ljava/lang/Object;

    move-result-object p2

    check-cast p2, [Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;

    .line 260
    if-eqz p1, :cond_1

    goto :goto_0

    :cond_1
    new-instance p1, Landroid/hardware/camera2/impl/CameraMetadataNative;

    invoke-direct {p1}, Landroid/hardware/camera2/impl/CameraMetadataNative;-><init>()V

    .line 259
    :goto_0
    invoke-static {p1}, Landroid/hardware/camera2/CameraMetadataInfo;->metadata(Landroid/hardware/camera2/impl/CameraMetadataNative;)Landroid/hardware/camera2/CameraMetadataInfo;

    move-result-object p1

    .line 261
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p4, p1, p3, p2}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onResultReceived(Landroid/hardware/camera2/CameraMetadataInfo;Landroid/hardware/camera2/impl/CaptureResultExtras;[Landroid/hardware/camera2/impl/PhysicalCaptureResultInfo;)V

    .line 262
    return v1

    .line 247
    :pswitch_4
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 248
    sget-object p1, Landroid/hardware/camera2/impl/CaptureResultExtras;->CREATOR:Landroid/os/Parcelable$Creator;

    invoke-virtual {p2, p1}, Landroid/os/Parcel;->readTypedObject(Landroid/os/Parcelable$Creator;)Ljava/lang/Object;

    move-result-object p1

    check-cast p1, Landroid/hardware/camera2/impl/CaptureResultExtras;

    .line 249
    invoke-virtual {p2}, Landroid/os/Parcel;->readLong()J

    move-result-wide p2

    .line 250
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p4, p1, p2, p3}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onCaptureStarted(Landroid/hardware/camera2/impl/CaptureResultExtras;J)V

    .line 251
    return v1

    .line 242
    :pswitch_5
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 243
    iget-object p1, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p1}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onDeviceIdle()V

    .line 244
    return v1

    .line 235
    :pswitch_6
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 236
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 237
    sget-object p3, Landroid/hardware/camera2/impl/CaptureResultExtras;->CREATOR:Landroid/os/Parcelable$Creator;

    invoke-virtual {p2, p3}, Landroid/os/Parcel;->readTypedObject(Landroid/os/Parcelable$Creator;)Ljava/lang/Object;

    move-result-object p2

    check-cast p2, Landroid/hardware/camera2/impl/CaptureResultExtras;

    .line 238
    iget-object p3, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15CallbacksBinder;->mTarget:Landroid/hardware/camera2/ICameraDeviceCallbacks;

    invoke-interface {p3, p1, p2}, Landroid/hardware/camera2/ICameraDeviceCallbacks;->onDeviceError(ILandroid/hardware/camera2/impl/CaptureResultExtras;)V

    .line 239
    return v1

    nop

    :pswitch_data_0
    .packed-switch 0x1
        :pswitch_6
        :pswitch_5
        :pswitch_4
        :pswitch_3
        :pswitch_2
        :pswitch_1
        :pswitch_0
    .end packed-switch
.end method
