package android.media.soundtrigger_middleware;
import android.media.soundtrigger.*;
public interface ISoundTriggerInjection extends android.os.IInterface {
    void registerGlobalEventInjection(IInjectGlobalEvent g) throws android.os.RemoteException;
    void onRestarted(IInjectGlobalEvent g) throws android.os.RemoteException;
    void onFrameworkDetached(IInjectGlobalEvent g) throws android.os.RemoteException;
    void onClientAttached(android.os.IBinder t, IInjectGlobalEvent g) throws android.os.RemoteException;
    void onClientDetached(android.os.IBinder t) throws android.os.RemoteException;
    void onSoundModelLoaded(SoundModel m, Phrase[] p, IInjectModelEvent me, IInjectGlobalEvent g) throws android.os.RemoteException;
    void onParamSet(int param, int value, IInjectModelEvent me) throws android.os.RemoteException;
    void onRecognitionStarted(int session, RecognitionConfig c, IInjectRecognitionEvent re, IInjectModelEvent me) throws android.os.RemoteException;
    void onRecognitionStopped(IInjectRecognitionEvent re) throws android.os.RemoteException;
    void onSoundModelUnloaded(IInjectModelEvent me) throws android.os.RemoteException;
    void onPreempted() throws android.os.RemoteException;
    abstract class Stub extends android.os.Binder implements ISoundTriggerInjection {
        public android.os.IBinder asBinder() { return this; }
    }
}
