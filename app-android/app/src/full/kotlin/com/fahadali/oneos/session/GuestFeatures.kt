package com.fahadali.oneos.session

import android.content.Context
import androidx.annotation.StringRes
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.PhoneProfile

/** Feature choices belong to a guest image and are resolved again for each launch. */
object GuestFeatures {
    enum class Flag(val key: String, @StringRes val label: Int, val defaultEnabled: Boolean, val cscBit: Int = 0) {
        MEDIA_CHIP("media_chip", R.string.system_feature_dynamic_island_player, true),
        /**
         * 0.5.57 (owner: "a non gms option for lineage ... like degoogled OS"): Google apps in the system or not. LineageOS
         * has none of its own: OneOS lays One UI's over it at every start (guest_google.sh), and off leaves them out for
         * good (the launch's hide-Google-services path, ONEOS_GUEST_HIDE_GMS=1), so it runs degoogled. Offered for every
         * system whose Google services can be hidden.
         */
        GOOGLE_APPS("google_apps", R.string.system_feature_google_apps, true),
        /**
         * 12-06 (owner: "now playing part we will add as a flag. So if a user wants it, they can use it"): Pixel's
         * Now Playing at system level on the Pixel 18 image, through the framework's fake sound-trigger module
         * (ONEOS_GUEST_NOW_PLAYING=1, the switch's UI activator). Off by default.
         */
        NOW_PLAYING("now_playing", R.string.system_feature_now_playing, false),
        /**
         * 12-17 (owner: "gather all the CSC features that can be enabled and add them under flags list"): features other
         * countries' CSCs have, set in the guest's copy of the phone's own CSC (guest_prepare.sh, OneOSCsc.dex). On by
         * default; [cscBit] is the feature's bit in the launch's CSC mask (oneos_root.sh, ONEOS_GUEST_CSC_*).
         */
        CSC_RECORDING("csc_recording", R.string.system_feature_csc_recording, true, 1),
        /** Google's Scam detection; guest_props.sh also gives Google's call service INS/India where Google leaves the country out. */
        CSC_SCAM("csc_scam", R.string.system_feature_csc_scam, true, 2),
        CSC_LIVE_TRANSLATE("csc_live_translate", R.string.system_feature_csc_live_translate, true, 4),
        CSC_TEXT_CALL("csc_text_call", R.string.system_feature_csc_text_call, true, 8),
        CSC_MSG_CATEGORIES("csc_msg_categories", R.string.system_feature_csc_msg_categories, true, 16),
    }

    private val CSC = Flag.entries.filter { it.cscBit != 0 }

    data class LaunchOptions(
        val mediaChip: Boolean,
        val hideGoogleApps: Boolean = false,
        val nowPlaying: Boolean = false,
        val cscMask: Int = CSC_ALL,
    )

    /** Every CSC feature on: the launch's CSC mask when the system offers none of them. */
    const val CSC_ALL = 31

    fun forSystem(profile: PhoneProfile?, imageId: String): List<Flag> {
        if (profile?.choice(imageId) == null) return emptyList()
        val out = mutableListOf<Flag>()
        if (imageId == Images.ID_ONEUI95) out += Flag.MEDIA_CHIP
        if (Images.byId(imageId)?.gmsHideable == true) out += Flag.GOOGLE_APPS
        if (imageId == Images.ID_PIXEL18_PANTHER) out += Flag.NOW_PLAYING
        if (imageId == Images.ID_ONEUI95) out += CSC
        return out
    }

    fun enabled(ctx: Context, imageId: String, flag: Flag): Boolean =
        SessionPrefs.p(ctx).getBoolean(prefKey(imageId, flag), flag.defaultEnabled)

    fun setEnabled(ctx: Context, imageId: String, flag: Flag, enabled: Boolean) {
        SessionPrefs.p(ctx).edit().putBoolean(prefKey(imageId, flag), enabled).apply()
    }

    fun optionsForLaunch(ctx: Context, profile: PhoneProfile, imageId: String): LaunchOptions {
        val mediaChip = Flag.MEDIA_CHIP
        val offered = forSystem(profile, imageId)
        return LaunchOptions(
            mediaChip = mediaChip !in offered || enabled(ctx, imageId, mediaChip),
            hideGoogleApps = Flag.GOOGLE_APPS in offered && !enabled(ctx, imageId, Flag.GOOGLE_APPS),
            nowPlaying = Flag.NOW_PLAYING in offered && enabled(ctx, imageId, Flag.NOW_PLAYING),
            cscMask = CSC.filter { it !in offered || enabled(ctx, imageId, it) }.sumOf { it.cscBit },
        )
    }

    private fun prefKey(imageId: String, flag: Flag) = "guest_feature|$imageId|${flag.key}"
}
