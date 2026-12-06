package com.android.internal.app;
public interface ISoundTriggerService extends android.os.IInterface {
    void attachInjection(android.media.soundtrigger_middleware.ISoundTriggerInjection i) throws android.os.RemoteException;
    abstract class Stub extends android.os.Binder implements ISoundTriggerService {
        public static ISoundTriggerService asInterface(android.os.IBinder b) { return null; }
    }
}
