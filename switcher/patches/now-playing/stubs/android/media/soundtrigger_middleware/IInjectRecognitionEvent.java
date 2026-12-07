package android.media.soundtrigger_middleware;
public interface IInjectRecognitionEvent extends android.os.IInterface {
    void triggerRecognitionEvent(byte[] data, android.media.soundtrigger.PhraseRecognitionExtra[] extras) throws android.os.RemoteException;
    void triggerAbortRecognition() throws android.os.RemoteException;
}
