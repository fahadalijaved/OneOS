package com.android.server.soundtrigger;

import android.hardware.soundtrigger.SoundTrigger;
import android.media.permission.Identity;
import android.os.SystemProperties;
import java.util.ArrayList;
import java.util.List;

/**
 * Pixel's Now Playing on a phone whose sound-trigger HAL refuses Google's music detector (OneOS,
 * Pixel 18 on the A36: Qualcomm's HAL answers LOAD_MODEL with INTERNAL_ERROR). Android System
 * Intelligence (and the Now Playing app) take the first module SoundTriggerService lists, after
 * SoundTriggerManager has dropped every module whose model arch is "injection" (the framework's
 * fake module). While oneos.ambient_st is 1 (set by OneOS when its OneOSAmbientTrigger helper,
 * the fake module's injection client, runs) the fake module is listed first for them under the arch
 * "oneos-injection", so the detector loads there and the helper reports music to it.
 * SoundTriggerService.listUnderlyingModuleProperties passes its list through here, so the attach
 * check (newSoundTriggerHelper: the client's module must be in the list) sees the same copy.
 * Everyone else, and these apps without the helper, get the list unchanged.
 */
public final class OneOSSoundTriggerOrder {
    static final String ARCH = "oneos-injection";

    private OneOSSoundTriggerOrder() {}

    public static List<SoundTrigger.ModuleProperties> order(List<SoundTrigger.ModuleProperties> list, Identity id) {
        try {
            if (list == null || list.isEmpty() || id == null
                    || !("com.google.android.as".equals(id.packageName)
                         || "com.google.android.apps.pixel.nowplaying".equals(id.packageName))
                    || !"1".equals(SystemProperties.get("oneos.ambient_st", "0"))) {
                return list;
            }
            for (int i = 0; i < list.size(); i++) {
                SoundTrigger.ModuleProperties m = list.get(i);
                if (m != null && "injection".equals(m.getSupportedModelArch())) {
                    ArrayList<SoundTrigger.ModuleProperties> out = new ArrayList<>(list);
                    out.remove(i);
                    out.add(0, new SoundTrigger.ModuleProperties(m.getId(), m.getImplementor(), m.getDescription(),
                            m.getUuid() == null ? null : m.getUuid().toString(), m.getVersion(), ARCH,
                            m.getMaxSoundModels(), m.getMaxKeyphrases(), m.getMaxUsers(), m.getRecognitionModes(),
                            m.isCaptureTransitionSupported(), m.getMaxBufferMillis(), m.isConcurrentCaptureSupported(),
                            m.getPowerConsumptionMw(), m.isTriggerReturnedInEvent(), m.getAudioCapabilities()));
                    return out;
                }
            }
        } catch (Throwable t) {
            // The list as the framework made it.
        }
        return list;
    }
}
