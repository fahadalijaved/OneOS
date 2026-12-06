package oneos;

import android.media.soundtrigger.PhraseRecognitionExtra;
import android.media.soundtrigger.Phrase;
import android.media.soundtrigger.RecognitionConfig;
import android.media.soundtrigger.SoundModel;
import android.media.soundtrigger_middleware.IInjectGlobalEvent;
import android.media.soundtrigger_middleware.IInjectModelEvent;
import android.media.soundtrigger_middleware.IInjectRecognitionEvent;
import android.media.soundtrigger_middleware.ISoundTriggerInjection;
import android.os.IBinder;
import android.os.Looper;
import android.os.Handler;
import android.os.ServiceManager;
import android.os.SystemProperties;
import com.android.internal.app.ISoundTriggerService;
import java.util.HashMap;
import java.util.Map;

/**
 * Stands in for Pixel's audio DSP for Now Playing (OneOS). Attached to the framework's fake
 * sound-trigger module as its injection client: when Android System Intelligence starts
 * recognition on Google's music detector (loaded there, see OneOSSoundTriggerOrder in
 * services.jar), it reports a detection after oneos.ambient_interval seconds (default 60). ASI
 * then records from the hotword mic and matches the song itself, and restarts recognition, which
 * starts the next interval. Run as root in the guest: app_process /system/bin oneos.OneOSAmbientTrigger
 */
public final class OneOSAmbientTrigger extends ISoundTriggerInjection.Stub {
    static final String MUSIC = "9f6ad62a-1f0b-11e7-87c5-40a8f03d3f15";
    final Handler h;
    final Map<IBinder, String> models = new HashMap<>();
    final Map<IBinder, Runnable> pending = new HashMap<>();

    OneOSAmbientTrigger(Handler h) { this.h = h; }

    static void log(String s) { System.out.println(s); System.out.flush(); }

    public static void main(String[] a) throws Exception {
        Looper.prepareMainLooper();
        OneOSAmbientTrigger t = new OneOSAmbientTrigger(new Handler(Looper.getMainLooper()));
        IBinder b = ServiceManager.waitForService("soundtrigger");
        ISoundTriggerService.Stub.asInterface(b).attachInjection(t);
        b.linkToDeath(() -> { log("system_server gone: exit"); System.exit(0); }, 0);
        log("attached to the fake sound-trigger module");
        Looper.loop();
    }

    @Override public void registerGlobalEventInjection(IInjectGlobalEvent g) {}
    @Override public void onRestarted(IInjectGlobalEvent g) { log("fake module restarted"); }
    @Override public void onFrameworkDetached(IInjectGlobalEvent g) { log("framework detached"); }
    @Override public void onClientAttached(IBinder token, IInjectGlobalEvent g) { log("client attached"); }
    @Override public void onClientDetached(IBinder token) { log("client detached"); }
    @Override public void onParamSet(int p, int v, IInjectModelEvent me) {}
    @Override public void onPreempted() { log("preempted"); }

    @Override public void onSoundModelLoaded(SoundModel m, Phrase[] p, IInjectModelEvent me, IInjectGlobalEvent g) {
        String uuid = m == null ? null : m.uuid;
        h.post(() -> models.put(me.asBinder(), uuid));
        log("model loaded: " + uuid);
    }

    @Override public void onSoundModelUnloaded(IInjectModelEvent me) {
        h.post(() -> models.remove(me.asBinder()));
        log("model unloaded");
    }

    @Override public void onRecognitionStarted(int session, RecognitionConfig c, IInjectRecognitionEvent re, IInjectModelEvent me) {
        h.post(() -> {
            String uuid = models.get(me.asBinder());
            log("recognition started: " + uuid + " session " + session);
            // The load notice can be lost: the fake module passes the model on from another thread, after the
            // framework may have closed the model's data (FakeSoundTriggerHal "Callback dispatch threw ... Bad file
            // descriptor"; owner, A36 12-06: no song found until Now Playing was turned off and on). Only Google's
            // apps get this module (OneOSSoundTriggerOrder), so a model it never named is taken as the music detector.
            if (uuid != null && !MUSIC.equals(uuid)) return;
            int secs = Math.max(15, SystemProperties.getInt("oneos.ambient_interval", 60));
            Runnable fire = () -> {
                pending.remove(re.asBinder());
                try {
                    re.triggerRecognitionEvent(new byte[0], null);
                    log("music reported");
                } catch (Exception e) {
                    log("report failed: " + e);
                }
            };
            pending.put(re.asBinder(), fire);
            h.postDelayed(fire, secs * 1000L);
        });
    }

    @Override public void onRecognitionStopped(IInjectRecognitionEvent re) {
        h.post(() -> {
            Runnable r = pending.remove(re.asBinder());
            if (r != null) h.removeCallbacks(r);
            log("recognition stopped");
        });
    }
}
