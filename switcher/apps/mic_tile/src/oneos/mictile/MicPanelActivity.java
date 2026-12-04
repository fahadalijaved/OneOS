package oneos.mictile;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The tile's long-press panel: a sheet at the bottom of the screen with one row of mode buttons per kind of call
 * and what the helper last did. A tap on a button sets that kind's mode at once; the helper applies it to a
 * running call within a second and its report here follows. Shown over the lock screen, so it is reachable from
 * the control centre during a call.
 */
public final class MicPanelActivity extends Activity {
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override public void onChange(boolean self, Uri uri) {
            refresh();
        }
    };
    private final Runnable mTick = new Runnable() {
        @Override public void run() {
            refresh();
            mHandler.postDelayed(this, 1000);
        }
    };
    private TextView[] mVoip, mCall;
    private TextView mVoipTitle, mCallTitle, mStatus;
    private int mAccent;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // A fixed blue: a system's own accent can be a pale tint (HyperOS: white text on light pink).
        mAccent = 0xff2f7cf6;
        boolean night = (getResources().getConfiguration().uiMode & 0x30) == 0x20;
        int bg = night ? 0xff1c1c1e : 0xfff7f7f7;
        int fg = night ? Color.WHITE : 0xff111111;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, p, p, p);
        GradientDrawable sheet = new GradientDrawable();
        sheet.setColor(bg);
        sheet.setCornerRadius(dp(28));
        root.setBackground(sheet);

        TextView title = text("Call mic mode", 20, fg, true);
        root.addView(title);
        mStatus = text("", 14, fg & 0xb3ffffff | 0xb3000000, false);
        mStatus.setPadding(0, dp(4), 0, dp(12));
        root.addView(mStatus);

        mVoipTitle = text("Internet calls", 14, fg, true);
        root.addView(mVoipTitle);
        mVoip = row(root, MicModes.VOIP, new int[] {MicModes.STANDARD, MicModes.FOCUS, MicModes.WIDE}, fg);
        mCallTitle = text("Cellular calls", 14, fg, true);
        mCallTitle.setPadding(0, dp(14), 0, 0);
        root.addView(mCallTitle);
        mCall = row(root, MicModes.CALL, new int[] {MicModes.STANDARD, MicModes.FOCUS}, fg);

        TextView hint = text("Standard: the phone's usual call processing. Voice focus: your voice, with the "
                + "surroundings turned down. Wide spectrum: everything around you. The control centre tile steps "
                + "through them for the call that is running.", 12, fg & 0x99ffffff | 0x99000000, false);
        hint.setPadding(0, dp(14), 0, 0);
        root.addView(hint);

        setContentView(root);
        Window w = getWindow();
        w.setBackgroundDrawable(new GradientDrawable());
        w.setGravity(Gravity.BOTTOM);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.y = dp(24);
        lp.horizontalMargin = 0;
        w.setAttributes(lp);
        w.getDecorView().setPadding(dp(12), 0, dp(12), 0);
        setFinishOnTouchOutside(true);
    }

    @Override protected void onResume() {
        super.onResume();
        for (String key : new String[] {MicModes.VOIP, MicModes.CALL}) {
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(key), false, mObserver);
        }
        mHandler.post(mTick);
    }

    @Override protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mObserver);
        mHandler.removeCallbacks(mTick);
    }

    private TextView[] row(LinearLayout root, final String key, int[] modes, int fg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        TextView[] out = new TextView[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];
            TextView b = text(MicModes.name(mode), 14, fg, false);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(6), dp(14), dp(6), dp(14));
            b.setTag(mode);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!MicModes.set(MicPanelActivity.this, key, mode)) {
                        mStatus.setText("No permission to change the mode (the session grants it at start)");
                    }
                    refresh();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) {
                lp.leftMargin = dp(8);
            }
            row.addView(b, lp);
            out[i] = b;
        }
        root.addView(row);
        return out;
    }

    private void refresh() {
        int audio = MicModes.audioMode(this);
        mark(mVoip, MicModes.get(this, MicModes.VOIP));
        mark(mCall, MicModes.get(this, MicModes.CALL));
        mVoipTitle.setText(audio == AudioManager.MODE_IN_COMMUNICATION ? "Internet calls  •  in this call"
                : audio == AudioManager.MODE_IN_CALL ? "Internet calls  •  not this call" : "Internet calls");
        mCallTitle.setText(audio == AudioManager.MODE_IN_CALL ? "Cellular calls  •  in this call"
                : audio == AudioManager.MODE_IN_COMMUNICATION ? "Cellular calls  •  not this call" : "Cellular calls");
        mStatus.setText(MicModes.status(this));
        // During a call the other kind's row changes nothing now: greyed and not tappable until the call ends.
        enable(mVoipTitle, mVoip, audio != AudioManager.MODE_IN_CALL);
        enable(mCallTitle, mCall, audio != AudioManager.MODE_IN_COMMUNICATION);
    }

    private static void enable(TextView title, TextView[] buttons, boolean on) {
        title.setAlpha(on ? 1f : 0.35f);
        for (TextView b : buttons) {
            b.setEnabled(on);
            b.setClickable(on);
            b.setAlpha(on ? 1f : 0.35f);
        }
    }

    private void mark(TextView[] buttons, int current) {
        for (TextView b : buttons) {
            boolean on = (Integer) b.getTag() == current;
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(16));
            d.setColor(on ? mAccent : 0x1f808080);
            b.setBackground(d);
            b.setTextColor(on ? Color.WHITE : mStatus.getTextColors().getDefaultColor() | 0xff000000);
            b.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            b.setBackgroundTintList((ColorStateList) null);
        }
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
