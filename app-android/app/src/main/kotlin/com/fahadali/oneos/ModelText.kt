package com.fahadali.oneos

import android.content.Context
import android.content.res.Configuration
import com.fahadali.oneos.core.model.Finding
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.TextTemplate
import java.util.Locale

/**
 * Translated versions of the English texts that live in core/model (pure Kotlin, no Android resources):
 * the systems' one-line descriptions and the phones' notes. A text is looked up as a string resource named
 * from a stable key (strings_model.xml holds the English copies); when the resource is missing, or its
 * template does not fit the model's text, the model's own English is returned unchanged.
 * ModelStringsTest (core/model) keeps strings_model.xml equal to the model.
 */
object ModelText {
    /** `image_desc_` + the image id, every character outside a-z0-9_ turned into `_`. */
    fun imageDescription(ctx: Context, image: ImageRef): String =
        lookup(ctx, "image_desc_" + key(image.id), image.blurb)

    /** A phone note (or any finding with a `profile_note_` resource): the same finding with its title and detail translated. */
    fun finding(ctx: Context, f: Finding): Finding {
        val base = "profile_note_" + key(f.id)
        val title = lookup(ctx, base + "_title", f.title)
        val detail = lookup(ctx, base + "_detail", f.detail)
        return if (title == f.title && detail == f.detail) f else f.copy(title = title, detail = detail)
    }

    /** [finding] with the application context, for code without a screen. */
    fun finding(f: Finding): Finding = finding(AppText.context(), f)

    /** The Switch tick of the "will most likely not start" note ([Profiles.expectNoStartAck]); other texts pass through. */
    fun ack(ctx: Context, text: String): String = lookup(ctx, "profile_note_expect_no_start_ack", text)

    internal fun key(id: String): String = id.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_]"), "_")

    internal fun lookup(ctx: Context, name: String, english: String): String {
        if (english.isEmpty()) return english
        val res = ctx.resources
        val id = res.getIdentifier(name, "string", ctx.packageName)
        if (id == 0) return english
        val localized = res.getString(id)
        // Without arguments the resource is the whole text. With them, the English template (the default
        // resources) tells which parts of the model's text are the arguments.
        val template = englishResources(ctx).getString(id)
        val args = TextTemplate.extract(template, english) ?: return english
        if (args.isEmpty()) return localized
        return runCatching { res.getString(id, *args.toTypedArray()) }.getOrDefault(english)
    }

    private fun englishResources(ctx: Context): android.content.res.Resources {
        val conf = Configuration(ctx.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        return ctx.createConfigurationContext(conf).resources
    }
}
