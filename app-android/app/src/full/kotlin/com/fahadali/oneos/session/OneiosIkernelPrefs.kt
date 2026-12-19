package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosIkernelPrompt

/**
 * Persists the user's one-time response to the `iKernel (Alpha — Recommended)` discovery prompt, plus a pending
 * activation flag when a new user (or a user on an older runtime without `bin/ikernel`) chooses iKernel before a
 * compatible runtime is staged.
 */
object OneiosIkernelPrefs {
    private const val PREFS = "oneios_ikernel_prompt"
    private const val KEY_CHOICE = "choice"
    private const val KEY_PENDING = "pending_ikernel"
    private const val KEY_LATEST = "pending_latest"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun savedChoice(ctx: Context): OneiosIkernelPrompt.Choice? =
        OneiosIkernelPrompt.Choice.parseOrNull(prefs(ctx).getString(KEY_CHOICE, null))

    fun pendingIkernel(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_PENDING, false)

    /** A new install picked iOS 27.3: OneiosAuto starts that update once the 24B156 image is made and iKernel is on. */
    fun pendingLatest(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_LATEST, false)

    fun setPendingLatest(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_LATEST, on).apply()

    /** User tapped "Try iKernel (Recommended)". */
    fun recordTryIkernel(ctx: Context, appliedImmediately: Boolean) {
        prefs(ctx).edit()
            .putString(KEY_CHOICE, OneiosIkernelPrompt.Choice.TRY_IKERNEL.word)
            .putBoolean(KEY_PENDING, !appliedImmediately)
            .apply()
    }

    /** User tapped "Keep Hosted XNU" / "Use Hosted XNU" or dismissed the prompt. */
    fun recordKeepXnu(ctx: Context) {
        prefs(ctx).edit()
            .putString(KEY_CHOICE, OneiosIkernelPrompt.Choice.KEEP_XNU.word)
            .putBoolean(KEY_PENDING, false)
            .putBoolean(KEY_LATEST, false)
            .apply()
    }

    fun clearPending(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_PENDING, false).apply()
    }

    /** Keeps prompt state aligned whenever the user explicitly switches engines in Settings / Switches. */
    fun onEngineSet(ctx: Context, engine: OneiosEngine) {
        when (engine) {
            OneiosEngine.IKERNEL -> recordTryIkernel(ctx, appliedImmediately = true)
            OneiosEngine.XNU -> recordKeepXnu(ctx)
            OneiosEngine.GUNYAH -> Unit
        }
    }
}
