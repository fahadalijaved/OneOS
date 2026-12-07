package com.fahadali.oneos.session

import android.content.Context
import androidx.annotation.StringRes
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.PhoneProfile

/** Feature choices belong to a guest image and are resolved again for each launch. */
object GuestFeatures {
    enum class Flag(val key: String, @StringRes val label: Int, val defaultEnabled: Boolean) {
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
    }

    data class LaunchOptions(val mediaChip: Boolean, val hideGoogleApps: Boolean = false, val nowPlaying: Boolean = false)

    fun forSystem(profile: PhoneProfile?, imageId: String): List<Flag> {
        if (profile?.choice(imageId) == null) return emptyList()
        val out = mutableListOf<Flag>()
        if (imageId == Images.ID_ONEUI95) out += Flag.MEDIA_CHIP
        if (Images.byId(imageId)?.gmsHideable == true) out += Flag.GOOGLE_APPS
        if (imageId == Images.ID_PIXEL18_PANTHER) out += Flag.NOW_PLAYING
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
        )
    }

    private fun prefKey(imageId: String, flag: Flag) = "guest_feature|$imageId|${flag.key}"
}
