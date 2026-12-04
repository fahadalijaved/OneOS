import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Looper;

/** Experiment: a silent voice-communication track, to keep the HAL's VoIP playback stream active. args[0]: seconds. */
public final class OneOSVoipRx {
    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        at.getMethod("systemMain").invoke(null);
        int rate = 48000;
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min, 9600))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        System.out.println("track state " + t.getState() + " session " + t.getAudioSessionId() + " routed " + t.getRoutedDevice());
        t.play();
        byte[] zeros = new byte[9600];
        long end = System.nanoTime() + seconds * 1000000000L;
        while (System.nanoTime() < end) {
            t.write(zeros, 0, zeros.length);
        }
        System.out.println("done, routed " + t.getRoutedDevice());
        t.stop();
        t.release();
        System.exit(0);
    }
}
