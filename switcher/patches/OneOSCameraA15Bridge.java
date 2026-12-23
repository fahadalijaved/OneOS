/*
 * OneOS Android 17 -> One UI 7 (AP3A / Android 15 QPR0) Camera Binder Bridge.
 * Translates Android 17 ICameraService / ICameraDeviceUser / ICameraServiceListener /
 * ICameraDeviceCallbacks wire format to One UI 7 cameraserver in-process (preserving
 * the real calling UID and PID).
 */
package android.hardware.camera2.impl;

import android.content.AttributionSourceState;
import android.content.res.CameraCompatibilityInfo;
import android.hardware.CameraExtensionSessionStats;
import android.hardware.CameraInfo;
import android.hardware.CameraStatus;
import android.hardware.ICamera;
import android.hardware.ICameraClient;
import android.hardware.ICameraService;
import android.hardware.ICameraServiceListener;
import android.hardware.camera2.CameraMetadataInfo;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.ICameraDeviceCallbacks;
import android.hardware.camera2.ICameraDeviceUser;
import android.hardware.camera2.ICameraInjectionCallback;
import android.hardware.camera2.ICameraInjectionSession;
import android.hardware.camera2.ICameraOfflineSession;
import android.hardware.camera2.params.InputConfiguration;
import android.hardware.camera2.params.OutputConfiguration;
import java.util.List;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.VendorTagDescriptor;
import android.hardware.camera2.params.VendorTagDescriptorCache;
import android.hardware.camera2.utils.CameraIdAndSessionConfiguration;
import android.hardware.camera2.utils.ConcurrentCameraIdCombination;
import android.hardware.camera2.utils.OutputAndInputStreamIds;
import android.hardware.camera2.utils.SessionConfigurationAndStreamIds;
import android.hardware.camera2.utils.SubmitInfo;
import android.hardware.common.fmq.MQDescriptor;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Surface;

import java.util.IdentityHashMap;

/** @hide */
public final class OneOSCameraA15Bridge {
    private static final String DESC_SERVICE = "android.hardware.ICameraService";
    private static final String DESC_LISTENER = "android.hardware.ICameraServiceListener";
    private static final String DESC_DEVICE = "android.hardware.camera2.ICameraDeviceUser";
    private static final String DESC_CALLBACKS = "android.hardware.camera2.ICameraDeviceCallbacks";

    // One UI 7 (AP3A / host_camera_a15.txt) ICameraService transaction codes
    private static final int CS_GET_NUMBER_OF_CAMERAS = IBinder.FIRST_CALL_TRANSACTION + 0;
    private static final int CS_GET_CAMERA_INFO = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int CS_CONNECT = IBinder.FIRST_CALL_TRANSACTION + 2;
    private static final int CS_CONNECT_DEVICE = IBinder.FIRST_CALL_TRANSACTION + 3;
    private static final int CS_ADD_LISTENER = IBinder.FIRST_CALL_TRANSACTION + 4;
    private static final int CS_GET_CONCURRENT_IDS = IBinder.FIRST_CALL_TRANSACTION + 5;
    private static final int CS_IS_CONCURRENT_SUPPORTED = IBinder.FIRST_CALL_TRANSACTION + 6;
    private static final int CS_INJECT_SESSION_PARAMS = IBinder.FIRST_CALL_TRANSACTION + 7;
    private static final int CS_REMOVE_LISTENER = IBinder.FIRST_CALL_TRANSACTION + 8;
    private static final int CS_GET_CAMERA_CHARACTERISTICS = IBinder.FIRST_CALL_TRANSACTION + 9;
    private static final int CS_GET_VENDOR_TAG_DESC = IBinder.FIRST_CALL_TRANSACTION + 10;
    private static final int CS_GET_VENDOR_TAG_CACHE = IBinder.FIRST_CALL_TRANSACTION + 11;
    private static final int CS_GET_LEGACY_PARAMETERS = IBinder.FIRST_CALL_TRANSACTION + 12;
    // +13 is supportsCameraApi on One UI 7
    private static final int CS_IS_HIDDEN_PHYSICAL = IBinder.FIRST_CALL_TRANSACTION + 14;
    private static final int CS_INJECT_CAMERA = IBinder.FIRST_CALL_TRANSACTION + 15;
    private static final int CS_SET_TORCH_MODE = IBinder.FIRST_CALL_TRANSACTION + 16;
    private static final int CS_TURN_ON_TORCH_STRENGTH = IBinder.FIRST_CALL_TRANSACTION + 17;
    private static final int CS_GET_TORCH_STRENGTH = IBinder.FIRST_CALL_TRANSACTION + 18;
    private static final int CS_NOTIFY_SYSTEM_EVENT = IBinder.FIRST_CALL_TRANSACTION + 19;
    private static final int CS_NOTIFY_DISPLAY_CFG = IBinder.FIRST_CALL_TRANSACTION + 20;
    private static final int CS_NOTIFY_DEVICE_STATE = IBinder.FIRST_CALL_TRANSACTION + 21;
    private static final int CS_REPORT_EXT_STATS = IBinder.FIRST_CALL_TRANSACTION + 22;
    // +23 is notifyDeviceStateChangeSync on One UI 7
    private static final int CS_CREATE_DEFAULT_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 24;
    private static final int CS_IS_SESSION_CFG_SUPPORTED = IBinder.FIRST_CALL_TRANSACTION + 25;
    private static final int CS_GET_SESSION_CHARS = IBinder.FIRST_CALL_TRANSACTION + 26;

    // One UI 7 (AP3A / host_camera_a15.txt) ICameraDeviceUser transaction codes
    private static final int DU_DISCONNECT = IBinder.FIRST_CALL_TRANSACTION + 0;
    private static final int DU_SUBMIT_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int DU_SUBMIT_REQUEST_LIST = IBinder.FIRST_CALL_TRANSACTION + 2;
    private static final int DU_CANCEL_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 3;
    private static final int DU_BEGIN_CONFIGURE = IBinder.FIRST_CALL_TRANSACTION + 4;
    private static final int DU_END_CONFIGURE = IBinder.FIRST_CALL_TRANSACTION + 5;
    private static final int DU_IS_SESSION_CFG_SUPPORTED = IBinder.FIRST_CALL_TRANSACTION + 6;
    private static final int DU_DELETE_STREAM = IBinder.FIRST_CALL_TRANSACTION + 7;
    private static final int DU_CREATE_STREAM = IBinder.FIRST_CALL_TRANSACTION + 8;
    private static final int DU_CREATE_INPUT_STREAM = IBinder.FIRST_CALL_TRANSACTION + 9;
    // +10 is Samsung setParameters on One UI 7
    private static final int DU_GET_INPUT_SURFACE = IBinder.FIRST_CALL_TRANSACTION + 11;
    private static final int DU_CREATE_DEFAULT_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 12;
    private static final int DU_GET_CAMERA_INFO = IBinder.FIRST_CALL_TRANSACTION + 13;
    private static final int DU_WAIT_UNTIL_IDLE = IBinder.FIRST_CALL_TRANSACTION + 14;
    private static final int DU_FLUSH = IBinder.FIRST_CALL_TRANSACTION + 15;
    private static final int DU_PREPARE = IBinder.FIRST_CALL_TRANSACTION + 16;
    private static final int DU_TEAR_DOWN = IBinder.FIRST_CALL_TRANSACTION + 17;
    private static final int DU_PREPARE2 = IBinder.FIRST_CALL_TRANSACTION + 18;
    private static final int DU_UPDATE_OUTPUT_CFG = IBinder.FIRST_CALL_TRANSACTION + 19;
    private static final int DU_FINALIZE_OUTPUT_CFGS = IBinder.FIRST_CALL_TRANSACTION + 20;
    private static final int DU_SET_AUDIO_RESTRICTION = IBinder.FIRST_CALL_TRANSACTION + 21;
    private static final int DU_GET_AUDIO_RESTRICTION = IBinder.FIRST_CALL_TRANSACTION + 22;
    private static final int DU_SWITCH_TO_OFFLINE = IBinder.FIRST_CALL_TRANSACTION + 23;

    private OneOSCameraA15Bridge() {}

    public static ICameraService wrap(IBinder remote) {
        if (remote == null) return null;
        return new A15CameraServiceProxy(remote);
    }

    private static int rotationOverride(CameraCompatibilityInfo info) {
        if (info == null || !CameraCompatibilityInfo.isCameraCompatModeActive(info)) {
            return 0;
        }
        return info.shouldOverrideSensorOrientation() ? 1 : 2;
    }

    private static int attrDeviceId(AttributionSourceState attr) {
        return attr != null ? attr.deviceId : 0;
    }

    private static int attrUid(AttributionSourceState attr) {
        if (attr == null || attr.uid == ICameraService.USE_CALLING_UID
                || attr.uid == android.os.Process.myUid()) {
            return ICameraService.USE_CALLING_UID;
        }
        return attr.uid;
    }

    private static int attrPid(AttributionSourceState attr) {
        if (attr == null || attr.pid == ICameraService.USE_CALLING_PID
                || attr.pid == android.os.Process.myPid()
                || attr.uid == android.os.Process.myUid()) {
            return ICameraService.USE_CALLING_PID;
        }
        return attr.pid;
    }

    private static String attrPkg(AttributionSourceState attr) {
        return (attr != null && attr.packageName != null) ? attr.packageName : "";
    }

    private static String attrTag(AttributionSourceState attr) {
        return attr != null ? attr.attributionTag : null;
    }

    private static final class A15ListenerBinder extends Binder {
        private final ICameraServiceListener mTarget;

        A15ListenerBinder(ICameraServiceListener target) {
            mTarget = target;
            attachInterface(null, DESC_LISTENER);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_LISTENER);
                return true;
            }
            switch (code) {
                case IBinder.FIRST_CALL_TRANSACTION + 0: {
                    data.enforceInterface(DESC_LISTENER);
                    int status = data.readInt();
                    String cameraId = data.readString();
                    int deviceId = data.readInt();
                    mTarget.onStatusChanged(status, cameraId, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 1: {
                    data.enforceInterface(DESC_LISTENER);
                    int status = data.readInt();
                    String cameraId = data.readString();
                    String physicalId = data.readString();
                    int deviceId = data.readInt();
                    mTarget.onPhysicalCameraStatusChanged(status, cameraId, physicalId, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 2: {
                    data.enforceInterface(DESC_LISTENER);
                    int status = data.readInt();
                    String cameraId = data.readString();
                    int deviceId = data.readInt();
                    mTarget.onTorchStatusChanged(status, cameraId, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 3: {
                    data.enforceInterface(DESC_LISTENER);
                    String cameraId = data.readString();
                    int strength = data.readInt();
                    int deviceId = data.readInt();
                    mTarget.onTorchStrengthLevelChanged(cameraId, strength, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 4: {
                    data.enforceInterface(DESC_LISTENER);
                    mTarget.onCameraAccessPrioritiesChanged();
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 5: {
                    data.enforceInterface(DESC_LISTENER);
                    String cameraId = data.readString();
                    String clientPkg = data.readString();
                    int deviceId = data.readInt();
                    mTarget.onCameraOpened(cameraId, clientPkg, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 6: {
                    data.enforceInterface(DESC_LISTENER);
                    String cameraId = data.readString();
                    int deviceId = data.readInt();
                    mTarget.onCameraClosed(cameraId, deviceId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 7: {
                    data.enforceInterface(DESC_LISTENER);
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }
    }

    private static final class A15CallbacksBinder extends Binder {
        private final ICameraDeviceCallbacks mTarget;

        A15CallbacksBinder(ICameraDeviceCallbacks target) {
            mTarget = target;
            attachInterface(null, DESC_CALLBACKS);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESC_CALLBACKS);
                return true;
            }
            switch (code) {
                case IBinder.FIRST_CALL_TRANSACTION + 0: {
                    data.enforceInterface(DESC_CALLBACKS);
                    int errorCode = data.readInt();
                    CaptureResultExtras extras = data.readTypedObject(CaptureResultExtras.CREATOR);
                    mTarget.onDeviceError(errorCode, extras);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 1: {
                    data.enforceInterface(DESC_CALLBACKS);
                    mTarget.onDeviceIdle();
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 2: {
                    data.enforceInterface(DESC_CALLBACKS);
                    CaptureResultExtras extras = data.readTypedObject(CaptureResultExtras.CREATOR);
                    long timestamp = data.readLong();
                    mTarget.onCaptureStarted(extras, timestamp);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 3: {
                    data.enforceInterface(DESC_CALLBACKS);
                    CameraMetadataNative nativeMeta = data.readTypedObject(CameraMetadataNative.CREATOR);
                    CaptureResultExtras extras = data.readTypedObject(CaptureResultExtras.CREATOR);
                    PhysicalCaptureResultInfo[] physicals =
                            data.createTypedArray(PhysicalCaptureResultInfo.CREATOR);
                    CameraMetadataInfo info = CameraMetadataInfo.metadata(
                            nativeMeta != null ? nativeMeta : new CameraMetadataNative());
                    mTarget.onResultReceived(info, extras, physicals);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 4: {
                    data.enforceInterface(DESC_CALLBACKS);
                    int streamId = data.readInt();
                    mTarget.onPrepared(streamId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 5: {
                    data.enforceInterface(DESC_CALLBACKS);
                    long lastFrame = data.readLong();
                    int reqId = data.readInt();
                    mTarget.onRepeatingRequestError(lastFrame, reqId);
                    return true;
                }
                case IBinder.FIRST_CALL_TRANSACTION + 6: {
                    data.enforceInterface(DESC_CALLBACKS);
                    mTarget.onRequestQueueEmpty();
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }
    }

    private static final class A15CameraServiceProxy implements ICameraService {
        private final IBinder mRemote;
        private final IdentityHashMap<IBinder, IBinder> mListeners = new IdentityHashMap<>();

        A15CameraServiceProxy(IBinder remote) {
            mRemote = remote;
        }

        @Override
        public IBinder asBinder() {
            return mRemote;
        }

        @Override
        public int getNumberOfCameras(int type, AttributionSourceState clientAttribution,
                int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeInt(type);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_GET_NUMBER_OF_CAMERAS, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraInfo getCameraInfo(int cameraId, CameraCompatibilityInfo compatInfo,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeInt(cameraId);
                data.writeInt(rotationOverride(compatInfo));
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_GET_CAMERA_INFO, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraInfo.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public ICamera connect(ICameraClient client, int cameraId, int targetSdkVersion,
                CameraCompatibilityInfo compatInfo, boolean forceSlowJpegMode,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeStrongInterface(client);
                data.writeInt(cameraId);
                data.writeString(attrPkg(clientAttribution));
                data.writeInt(attrUid(clientAttribution));
                data.writeInt(attrPid(clientAttribution));
                data.writeInt(targetSdkVersion);
                data.writeInt(rotationOverride(compatInfo));
                data.writeBoolean(forceSlowJpegMode);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_CONNECT, data, reply, 0);
                reply.readException();
                return ICamera.Stub.asInterface(reply.readStrongBinder());
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public ICameraDeviceUser connectDevice(ICameraDeviceCallbacks callbacks, String cameraId,
                int oomScoreOffset, int targetSdkVersion, CameraCompatibilityInfo compatInfo,
                AttributionSourceState clientAttribution, int devicePolicy, boolean sharedMode)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeStrongBinder(callbacks != null ? new A15CallbacksBinder(callbacks) : null);
                data.writeString(cameraId);
                data.writeString(attrPkg(clientAttribution));
                data.writeString(attrTag(clientAttribution));
                data.writeInt(attrUid(clientAttribution));
                data.writeInt(oomScoreOffset);
                data.writeInt(targetSdkVersion);
                data.writeInt(rotationOverride(compatInfo));
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_CONNECT_DEVICE, data, reply, 0);
                reply.readException();
                IBinder devBinder = reply.readStrongBinder();
                return devBinder != null ? new A15CameraDeviceUserProxy(devBinder) : null;
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraStatus[] addListener(ICameraServiceListener listener) throws RemoteException {
            IBinder wrapped = null;
            if (listener != null) {
                synchronized (mListeners) {
                    IBinder key = listener.asBinder();
                    wrapped = mListeners.get(key);
                    if (wrapped == null) {
                        wrapped = new A15ListenerBinder(listener);
                        mListeners.put(key, wrapped);
                    }
                }
            }
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeStrongBinder(wrapped);
                mRemote.transact(CS_ADD_LISTENER, data, reply, 0);
                reply.readException();
                return reply.createTypedArray(CameraStatus.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public ConcurrentCameraIdCombination[] getConcurrentCameraIds() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                mRemote.transact(CS_GET_CONCURRENT_IDS, data, reply, 0);
                reply.readException();
                return reply.createTypedArray(ConcurrentCameraIdCombination.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public boolean isConcurrentSessionConfigurationSupported(
                CameraIdAndSessionConfiguration[] sessions, int targetSdkVersion,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeTypedArray(sessions, 0);
                data.writeInt(targetSdkVersion);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_IS_CONCURRENT_SUPPORTED, data, reply, 0);
                reply.readException();
                return reply.readBoolean();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void injectSessionParams(String cameraId, CameraMetadataNative sessionParams)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeTypedObject(sessionParams, 0);
                mRemote.transact(CS_INJECT_SESSION_PARAMS, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void removeListener(ICameraServiceListener listener) throws RemoteException {
            IBinder wrapped = null;
            if (listener != null) {
                synchronized (mListeners) {
                    wrapped = mListeners.remove(listener.asBinder());
                }
                if (wrapped == null) {
                    wrapped = listener.asBinder();
                }
            }
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeStrongBinder(wrapped);
                mRemote.transact(CS_REMOVE_LISTENER, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraMetadataNative getCameraCharacteristics(String cameraId, int targetSdkVersion,
                CameraCompatibilityInfo compatInfo, AttributionSourceState clientAttribution,
                int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(targetSdkVersion);
                data.writeInt(rotationOverride(compatInfo));
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_GET_CAMERA_CHARACTERISTICS, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraMetadataNative.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public VendorTagDescriptor getCameraVendorTagDescriptor() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                mRemote.transact(CS_GET_VENDOR_TAG_DESC, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(VendorTagDescriptor.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public VendorTagDescriptorCache getCameraVendorTagCache() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                mRemote.transact(CS_GET_VENDOR_TAG_CACHE, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(VendorTagDescriptorCache.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public String getLegacyParameters(int cameraId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeInt(cameraId);
                mRemote.transact(CS_GET_LEGACY_PARAMETERS, data, reply, 0);
                reply.readException();
                return reply.readString();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public boolean isHiddenPhysicalCamera(String cameraId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                mRemote.transact(CS_IS_HIDDEN_PHYSICAL, data, reply, 0);
                reply.readException();
                return reply.readBoolean();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public ICameraInjectionSession injectCamera(String packageName, String internalCamId,
                String externalCamId, ICameraInjectionCallback cb) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(packageName);
                data.writeString(internalCamId);
                data.writeString(externalCamId);
                data.writeStrongInterface(cb);
                mRemote.transact(CS_INJECT_CAMERA, data, reply, 0);
                reply.readException();
                return ICameraInjectionSession.Stub.asInterface(reply.readStrongBinder());
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void setTorchMode(String cameraId, boolean enabled, IBinder clientBinder,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeBoolean(enabled);
                data.writeStrongBinder(clientBinder);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_SET_TORCH_MODE, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void turnOnTorchWithStrengthLevel(String cameraId, int strengthLevel,
                IBinder clientBinder, AttributionSourceState clientAttribution, int devicePolicy)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(strengthLevel);
                data.writeStrongBinder(clientBinder);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_TURN_ON_TORCH_STRENGTH, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public int getTorchStrengthLevel(String cameraId, AttributionSourceState clientAttribution,
                int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_GET_TORCH_STRENGTH, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void notifySystemEvent(int eventId, int[] args) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeInt(eventId);
                data.writeIntArray(args);
                mRemote.transact(CS_NOTIFY_SYSTEM_EVENT, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }

        @Override
        public void notifyDisplayConfigurationChange() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                mRemote.transact(CS_NOTIFY_DISPLAY_CFG, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }

        @Override
        public void notifyDeviceStateChange(long newState) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeLong(newState);
                mRemote.transact(CS_NOTIFY_DEVICE_STATE, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }

        @Override
        public String reportExtensionSessionStats(CameraExtensionSessionStats stats)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeTypedObject(stats, 0);
                mRemote.transact(CS_REPORT_EXT_STATS, data, reply, 0);
                reply.readException();
                return reply.readString();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraMetadataNative createDefaultRequest(String cameraId, int templateId,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(templateId);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_CREATE_DEFAULT_REQUEST, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraMetadataNative.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public boolean isSessionConfigurationWithParametersSupported(String cameraId,
                int targetSdkVersion, SessionConfiguration sessionConfiguration,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(targetSdkVersion);
                data.writeTypedObject(sessionConfiguration, 0);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_IS_SESSION_CFG_SUPPORTED, data, reply, 0);
                reply.readException();
                return reply.readBoolean();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraMetadataNative getSessionCharacteristics(String cameraId, int targetSdkVersion,
                CameraCompatibilityInfo compatInfo, SessionConfiguration sessionConfiguration,
                AttributionSourceState clientAttribution, int devicePolicy) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_SERVICE);
                data.writeString(cameraId);
                data.writeInt(targetSdkVersion);
                data.writeInt(rotationOverride(compatInfo));
                data.writeTypedObject(sessionConfiguration, 0);
                data.writeInt(attrDeviceId(clientAttribution));
                data.writeInt(devicePolicy);
                mRemote.transact(CS_GET_SESSION_CHARS, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraMetadataNative.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void warmUp(String cameraId, AttributionSourceState clientAttribution,
                int devicePolicy) {
            // One UI 7 (AP3A) cameraserver has no warmUp()
        }
    }

    private static final class A15CameraDeviceUserProxy implements ICameraDeviceUser {
        private final IBinder mRemote;

        A15CameraDeviceUserProxy(IBinder remote) {
            mRemote = remote;
        }

        @Override
        public IBinder asBinder() {
            return mRemote;
        }

        @Override
        public void disconnect() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_DISCONNECT, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public SubmitInfo submitRequest(CaptureRequest request, boolean streaming)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeTypedObject(request, 0);
                data.writeBoolean(streaming);
                mRemote.transact(DU_SUBMIT_REQUEST, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(SubmitInfo.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public SubmitInfo submitRequestList(CaptureRequest[] requestList, boolean streaming)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeTypedArray(requestList, 0);
                data.writeBoolean(streaming);
                mRemote.transact(DU_SUBMIT_REQUEST_LIST, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(SubmitInfo.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public SubmitInfo startStreaming(int[] streamIdxArray, int[] surfaceIdxArray)
                throws RemoteException {
            throw new RemoteException("startStreaming not supported on One UI 7");
        }

        @Override
        public long cancelRequest(int requestId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(requestId);
                mRemote.transact(DU_CANCEL_REQUEST, data, reply, 0);
                reply.readException();
                return reply.readLong();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void beginConfigure() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_BEGIN_CONFIGURE, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public int[] endConfigure(int operatingMode, CameraMetadataNative sessionParams,
                long startTimeMs) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(operatingMode);
                data.writeTypedObject(sessionParams, 0);
                data.writeLong(startTimeMs);
                mRemote.transact(DU_END_CONFIGURE, data, reply, 0);
                reply.readException();
                return reply.createIntArray();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public boolean isSessionConfigurationSupported(SessionConfiguration sessionConfiguration)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeTypedObject(sessionConfiguration, 0);
                mRemote.transact(DU_IS_SESSION_CFG_SUPPORTED, data, reply, 0);
                reply.readException();
                return reply.readBoolean();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void deleteStream(int streamId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(streamId);
                mRemote.transact(DU_DELETE_STREAM, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public OutputAndInputStreamIds configureStreams(
                SessionConfigurationAndStreamIds req)
                throws RemoteException {
            beginConfigure();
            if (req.deletedInputStreamId >= 0) {
                deleteStream(req.deletedInputStreamId);
            }
            int inputStreamId = -1;
            SessionConfiguration sc = req.sessionConfigurationDelta;
            if (sc != null && sc.getInputConfiguration() != null) {
                InputConfiguration ic = sc.getInputConfiguration();
                inputStreamId = createInputStream(
                        ic.getWidth(), ic.getHeight(), ic.getFormat(), ic.isMultiResolution());
            }
            if (req.deletedStreamIds != null) {
                for (int id : req.deletedStreamIds) {
                    deleteStream(id);
                }
            }
            List<OutputConfiguration> outs = sc != null ? sc.getOutputConfigurations() : null;
            int n = outs != null ? outs.size() : 0;
            int[] outIds = new int[n];
            for (int i = 0; i < n; i++) {
                outIds[i] = createStream(outs.get(i));
            }
            CaptureRequest sp = sc != null ? sc.getSessionParameters() : null;
            int opMode = sc != null ? sc.getSessionType() : 0;
            int[] offlineIds = endConfigure(opMode,
                    sp != null ? sp.getNativeCopy() : null, req.createSessionTime);
            OutputAndInputStreamIds res = new OutputAndInputStreamIds();
            res.outputStreamIds = outIds;
            res.inputStreamId = inputStreamId;
            res.offlineStreamIds = offlineIds != null ? offlineIds : new int[0];
            return res;
        }

        @Override
        public int createStream(OutputConfiguration outputConfiguration) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeTypedObject(outputConfiguration, 0);
                mRemote.transact(DU_CREATE_STREAM, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public int createInputStream(int width, int height, int format, boolean isMultiResolution)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(width);
                data.writeInt(height);
                data.writeInt(format);
                data.writeBoolean(isMultiResolution);
                mRemote.transact(DU_CREATE_INPUT_STREAM, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public Surface getInputSurface() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_GET_INPUT_SURFACE, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(Surface.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraMetadataNative createDefaultRequest(int templateId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(templateId);
                mRemote.transact(DU_CREATE_DEFAULT_REQUEST, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraMetadataNative.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public CameraMetadataNative getCameraInfo() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_GET_CAMERA_INFO, data, reply, 0);
                reply.readException();
                return reply.readTypedObject(CameraMetadataNative.CREATOR);
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void waitUntilIdle() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_WAIT_UNTIL_IDLE, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public long flush() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_FLUSH, data, reply, 0);
                reply.readException();
                return reply.readLong();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void prepare(int streamId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(streamId);
                mRemote.transact(DU_PREPARE, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void tearDown(int streamId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(streamId);
                mRemote.transact(DU_TEAR_DOWN, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void prepare2(int maxCount, int streamId) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(maxCount);
                data.writeInt(streamId);
                mRemote.transact(DU_PREPARE2, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void updateOutputConfiguration(int streamId, OutputConfiguration outputConfiguration)
                throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(streamId);
                data.writeTypedObject(outputConfiguration, 0);
                mRemote.transact(DU_UPDATE_OUTPUT_CFG, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public void finalizeOutputConfigurations(int streamId,
                OutputConfiguration outputConfiguration) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(streamId);
                data.writeTypedObject(outputConfiguration, 0);
                mRemote.transact(DU_FINALIZE_OUTPUT_CFGS, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public MQDescriptor<Byte, Byte> getCaptureResultMetadataQueue() {
            return null;
        }

        @Override
        public void setCameraAudioRestriction(int mode) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeInt(mode);
                mRemote.transact(DU_SET_AUDIO_RESTRICTION, data, reply, 0);
                reply.readException();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public int getGlobalAudioRestriction() throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                mRemote.transact(DU_GET_AUDIO_RESTRICTION, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public ICameraOfflineSession switchToOffline(ICameraDeviceCallbacks callbacks,
                int[] offlineOutputIds) throws RemoteException {
            Parcel data = Parcel.obtain(mRemote);
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_DEVICE);
                data.writeStrongBinder(callbacks != null ? new A15CallbacksBinder(callbacks) : null);
                data.writeIntArray(offlineOutputIds);
                mRemote.transact(DU_SWITCH_TO_OFFLINE, data, reply, 0);
                reply.readException();
                return ICameraOfflineSession.Stub.asInterface(reply.readStrongBinder());
            } finally {
                reply.recycle();
                data.recycle();
            }
        }

        @Override
        public boolean isPrimaryClient() {
            return true;
        }

        @Override
        public void updateOutputConfigurations(int[] streamIds,
                OutputConfiguration[] configurations) throws RemoteException {
            for (int i = 0; i < streamIds.length; i++) {
                updateOutputConfiguration(streamIds[i], configurations[i]);
            }
        }
    }

    public static android.util.IntArray makeMirrorModes(OutputConfiguration cfg, int mirrorMode) {
        int[] modes = new int[cfg.getSurfaces().size()];
        java.util.Arrays.fill(modes, mirrorMode);
        return android.util.IntArray.wrap(modes);
    }

    public static boolean isNonZero(long v) {
        return v != 0L;
    }
}
