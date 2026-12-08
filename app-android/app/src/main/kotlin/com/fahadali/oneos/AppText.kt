package com.fahadali.oneos

import android.content.Context
import androidx.annotation.StringRes

/**
 * Strings for code that runs without a screen (background jobs, exceptions shown in the UI).
 * Set once from the application context; resources then follow the app's language.
 */
object AppText {
    @Volatile private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext ?: ctx
    }

    /** The application context, for lookups that need resources by name ([ModelText]). */
    fun context(): Context = checkNotNull(app) { "AppText is not initialised" }

    fun get(@StringRes id: Int, vararg args: Any?): String {
        val c = checkNotNull(app) { "AppText is not initialised" }
        return if (args.isEmpty()) c.getString(id) else c.getString(id, *args)
    }

    fun plural(@androidx.annotation.PluralsRes id: Int, count: Int, vararg args: Any?): String {
        val c = checkNotNull(app) { "AppText is not initialised" }
        return c.resources.getQuantityString(id, count, *args)
    }
}
