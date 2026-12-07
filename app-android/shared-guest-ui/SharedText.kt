package com.fahadali.oneos.shared

import android.content.Context

/**
 * A string from the app or guest manager resources by name. This source folder is compiled into both
 * modules, each with its own R class, so shared code looks the shared strings up by name; both modules
 * define the same names (strings_module_shared.xml).
 */
internal fun Context.sharedText(name: String, vararg args: Any?): String {
    val id = resources.getIdentifier(name, "string", packageName)
    return when {
        id == 0 -> name
        args.isEmpty() -> getString(id)
        else -> getString(id, *args)
    }
}
