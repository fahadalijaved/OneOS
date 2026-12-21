package com.fahadali.oneos.session

import android.content.Context
import android.os.Build
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosSystem
import com.fahadali.oneos.core.root.OneiosStatus

/**
 * The user's explicit Gunyah opt-in ([OneiosSystem.ENGINE_GUNYAH]). Gunyah is very experimental and buggy right now,
 * so it is never selected automatically by default on any phone ([OneiosSystem.engineFor]).
 */
object OneiosGunyahPrefs {
    private const val PREFS = "oneios_gunyah"
    private const val KEY_CHOICE = "choice"
    private const val KEY_ALPHA_ACCEPTED = "alpha_accepted"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** True: Gunyah picked. False: another engine picked. Null: no pick yet. */
    fun choice(ctx: Context): Boolean? = when (prefs(ctx).getString(KEY_CHOICE, null)) {
        "gunyah" -> true
        "conf" -> false
        else -> null
    }

    fun pickGunyah(ctx: Context) = prefs(ctx).edit().putString(KEY_CHOICE, "gunyah").apply()

    fun pickConfEngine(ctx: Context) = prefs(ctx).edit().putString(KEY_CHOICE, "conf").apply()

    /** The engine a switch on this phone uses, given the `xnuhost.conf` engine [confEngine]. */
    fun engine(ctx: Context, status: OneiosStatus?, confEngine: OneiosEngine? = status?.engine): OneiosEngine =
        if (OneiosJob.automaticProfile) OneiosEngine.IKERNEL
        else OneiosSystem.engineFor(Build.MODEL, confEngine ?: OneiosEngine.XNU, choice(ctx), status?.gunyahReady == true)

    /** The one-time alpha disclaimer is still to be accepted: Gunyah is not tested on this phone. */
    fun needsDisclaimer(ctx: Context): Boolean =
        OneiosSystem.gunyahNeedsDisclaimer(Build.MODEL, prefs(ctx).getBoolean(KEY_ALPHA_ACCEPTED, false))

    fun acceptDisclaimer(ctx: Context) = prefs(ctx).edit().putBoolean(KEY_ALPHA_ACCEPTED, true).apply()

    /** Gunyah is tested on this phone (the Galaxy S25). */
    fun testedHere(): Boolean = OneiosSystem.gunyahTestedOn(Build.MODEL)

    /** The real switch still checks runtime integrity, battery, and the way back to One UI. */
    fun readyToCheck(ctx: Context, status: OneiosStatus?): Boolean =
        status != null && status.gunyahReady && status.runtime?.placeholder == false &&
            !status.sessionOpen && !status.checking && engine(ctx, status) == OneiosEngine.GUNYAH
}
