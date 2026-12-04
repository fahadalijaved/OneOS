package oneos.mictile;

import android.database.ContentObserver;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * The control centre tile. One tap goes to the next mode (Standard, Voice focus, Wide spectrum; cellular calls
 * have the first two): for the kind of call that is running, or for both kinds when there is no call. The tile
 * is lit for every mode but Standard. A long press opens the panel ({@link MicPanelActivity}) with one row per
 * kind of call and the helper's report.
 */
public final class MicTileService extends TileService {
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override public void onChange(boolean self, Uri uri) {
            refresh();
        }
    };
    private final AudioManager.OnModeChangedListener mModeListener = mode -> refresh();
    private boolean mListening;

    @Override public void onStartListening() {
        if (!mListening) {
            mListening = true;
            for (String key : new String[] {MicModes.VOIP, MicModes.CALL}) {
                getContentResolver().registerContentObserver(Settings.Global.getUriFor(key), false, mObserver);
            }
            try {
                getSystemService(AudioManager.class).addOnModeChangedListener(getMainExecutor(), mModeListener);
            } catch (Throwable t) {
                // the tile still follows the settings
            }
        }
        refresh();
    }

    @Override public void onStopListening() {
        if (mListening) {
            mListening = false;
            getContentResolver().unregisterContentObserver(mObserver);
            try {
                getSystemService(AudioManager.class).removeOnModeChangedListener(mModeListener);
            } catch (Throwable t) {
                // never added
            }
        }
    }

    @Override public void onClick() {
        String key = MicModes.keyInUse(MicModes.audioMode(this));
        boolean ok;
        if (key != null) {
            ok = MicModes.set(this, key, MicModes.next(key, MicModes.get(this, key)));
        } else {
            // No call: both kinds follow the internet calls' mode (cellular has no Wide spectrum: Voice focus).
            int next = MicModes.next(MicModes.VOIP, MicModes.get(this, MicModes.VOIP));
            ok = MicModes.set(this, MicModes.VOIP, next) & MicModes.set(this, MicModes.CALL, next);
        }
        if (!ok) {
            Tile t = getQsTile();
            if (t != null) {
                t.setState(Tile.STATE_UNAVAILABLE);
                t.setSubtitle("No permission to change it");
                t.updateTile();
            }
            return;
        }
        refresh();
    }

    private void refresh() {
        Tile t = getQsTile();
        if (t == null) {
            return;
        }
        String key = MicModes.keyInUse(MicModes.audioMode(this));
        int voip = MicModes.get(this, MicModes.VOIP);
        int call = MicModes.get(this, MicModes.CALL);
        // No call: one name when both kinds agree (Wide spectrum with cellular on Voice focus counts as agreeing).
        int shown = key != null ? MicModes.get(this, key)
                : MicModes.clamp(MicModes.CALL, voip) == call ? voip : -1;
        t.setState(shown == MicModes.STANDARD ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.setLabel(shown < 0 ? "Mic: mixed" : "Mic: " + MicModes.name(shown));
        String sub;
        if (key == null) {
            sub = shown < 0 ? "Internet " + MicModes.name(voip) + ", cellular " + MicModes.name(call) : "For calls";
        } else {
            sub = key.equals(MicModes.VOIP) ? "Internet call" : "Cellular call";
        }
        t.setSubtitle(sub);
        t.setContentDescription("Call mic mode, " + (shown < 0 ? "mixed" : MicModes.name(shown)));
        t.updateTile();
    }
}
