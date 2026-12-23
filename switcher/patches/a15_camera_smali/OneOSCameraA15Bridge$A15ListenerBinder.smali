.class final Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;
.super Landroid/os/Binder;
.source "OneOSCameraA15Bridge.java"


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Landroid/hardware/camera2/impl/OneOSCameraA15Bridge;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x1a
    name = "A15ListenerBinder"
.end annotation


# instance fields
.field private final blacklist mTarget:Landroid/hardware/ICameraServiceListener;


# direct methods
.method constructor blacklist <init>(Landroid/hardware/ICameraServiceListener;)V
    .locals 1

    .line 142
    invoke-direct {p0}, Landroid/os/Binder;-><init>()V

    .line 143
    iput-object p1, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    .line 144
    const/4 p1, 0x0

    const-string v0, "android.hardware.ICameraServiceListener"

    invoke-virtual {p0, p1, v0}, Landroid/os/Binder;->attachInterface(Landroid/os/IInterface;Ljava/lang/String;)V

    .line 145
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

    .line 150
    const v0, 0x5f4e5446

    const/4 v1, 0x1

    const-string v2, "android.hardware.ICameraServiceListener"

    if-ne p1, v0, :cond_0

    .line 151
    invoke-virtual {p3, v2}, Landroid/os/Parcel;->writeString(Ljava/lang/String;)V

    .line 152
    return v1

    .line 154
    :cond_0
    packed-switch p1, :pswitch_data_0

    .line 213
    invoke-super {p0, p1, p2, p3, p4}, Landroid/os/Binder;->onTransact(ILandroid/os/Parcel;Landroid/os/Parcel;I)Z

    move-result p1

    return p1

    .line 209
    :pswitch_0
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 210
    return v1

    .line 202
    :pswitch_1
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 203
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p1

    .line 204
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 205
    iget-object p3, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p3, p1, p2}, Landroid/hardware/ICameraServiceListener;->onCameraClosed(Ljava/lang/String;I)V

    .line 206
    return v1

    .line 194
    :pswitch_2
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 195
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p1

    .line 196
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p3

    .line 197
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 198
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p4, p1, p3, p2}, Landroid/hardware/ICameraServiceListener;->onCameraOpened(Ljava/lang/String;Ljava/lang/String;I)V

    .line 199
    return v1

    .line 189
    :pswitch_3
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 190
    iget-object p1, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p1}, Landroid/hardware/ICameraServiceListener;->onCameraAccessPrioritiesChanged()V

    .line 191
    return v1

    .line 181
    :pswitch_4
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 182
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p1

    .line 183
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p3

    .line 184
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 185
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p4, p1, p3, p2}, Landroid/hardware/ICameraServiceListener;->onTorchStrengthLevelChanged(Ljava/lang/String;II)V

    .line 186
    return v1

    .line 173
    :pswitch_5
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 174
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 175
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p3

    .line 176
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 177
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p4, p1, p3, p2}, Landroid/hardware/ICameraServiceListener;->onTorchStatusChanged(ILjava/lang/String;I)V

    .line 178
    return v1

    .line 164
    :pswitch_6
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 165
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 166
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p3

    .line 167
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p4

    .line 168
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 169
    iget-object v0, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {v0, p1, p3, p4, p2}, Landroid/hardware/ICameraServiceListener;->onPhysicalCameraStatusChanged(ILjava/lang/String;Ljava/lang/String;I)V

    .line 170
    return v1

    .line 156
    :pswitch_7
    invoke-virtual {p2, v2}, Landroid/os/Parcel;->enforceInterface(Ljava/lang/String;)V

    .line 157
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p1

    .line 158
    invoke-virtual {p2}, Landroid/os/Parcel;->readString()Ljava/lang/String;

    move-result-object p3

    .line 159
    invoke-virtual {p2}, Landroid/os/Parcel;->readInt()I

    move-result p2

    .line 160
    iget-object p4, p0, Landroid/hardware/camera2/impl/OneOSCameraA15Bridge$A15ListenerBinder;->mTarget:Landroid/hardware/ICameraServiceListener;

    invoke-interface {p4, p1, p3, p2}, Landroid/hardware/ICameraServiceListener;->onStatusChanged(ILjava/lang/String;I)V

    .line 161
    return v1

    nop

    :pswitch_data_0
    .packed-switch 0x1
        :pswitch_7
        :pswitch_6
        :pswitch_5
        :pswitch_4
        :pswitch_3
        :pswitch_2
        :pswitch_1
        :pswitch_0
    .end packed-switch
.end method
