package android.hardware.soundtrigger;
public class SoundTrigger {
    public static final class ModuleProperties {
        public ModuleProperties(int id, String implementor, String description, String uuid, int version,
                String supportedModelArch, int maxSoundModels, int maxKeyphrases, int maxUsers, int recognitionModes,
                boolean supportsCaptureTransition, int maxBufferMs, boolean supportsConcurrentCapture,
                int powerConsumptionMw, boolean returnsTriggerInEvent, int audioCapabilities) {}
        public int getId() { return 0; }
        public String getImplementor() { return null; }
        public String getDescription() { return null; }
        public java.util.UUID getUuid() { return null; }
        public int getVersion() { return 0; }
        public String getSupportedModelArch() { return null; }
        public int getMaxSoundModels() { return 0; }
        public int getMaxKeyphrases() { return 0; }
        public int getMaxUsers() { return 0; }
        public int getRecognitionModes() { return 0; }
        public boolean isCaptureTransitionSupported() { return false; }
        public int getMaxBufferMillis() { return 0; }
        public boolean isConcurrentCaptureSupported() { return false; }
        public int getPowerConsumptionMw() { return 0; }
        public boolean isTriggerReturnedInEvent() { return false; }
        public int getAudioCapabilities() { return 0; }
    }
}
