package com.fahadali.oneos.core.model

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Not a check: the data dump scripts/site/gen-site.py reads (scripts/site/dump-model.sh runs it). It does nothing unless
 * ONEOS_SITE_DUMP names the output file. The profiles are the ones a normal release build switches: Experimental flags
 * as app/build.gradle.kts sets them by default (One UI 8 phones get One UI 9.5, ColorOS 17, Pixel 18 and Nothing OS 5),
 * host SDK unknown, so every pair any phone is offered is listed.
 */
class SiteDumpTest {
    private fun q(s: String?): String =
        if (s == null) "null" else "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    @Test
    fun dump() {
        val out = System.getenv("ONEOS_SITE_DUMP")
        assumeTrue(!out.isNullOrBlank())
        Experimental.a17OnA16 = true
        Experimental.colorOsOnA16 = true
        Experimental.aospOnA16 = false
        Experimental.hostSdk = 0
        val sb = StringBuilder()
        sb.append("{\n \"images\": [\n")
        sb.append(Images.ALL.joinToString(",\n") { i ->
            "  {\"id\":${q(i.id)},\"name\":${q(i.name)},\"variant\":${q(i.variant)},\"displayName\":${q(i.displayName)}," +
                "\"blurb\":${q(i.blurb)},\"family\":${q(i.family.name)},\"sdk\":${i.sdk},\"buildId\":${q(i.buildId)},\"testedOn\":${q(i.testedOn)},\"googleServices\":${i.googleServices}}"
        })
        sb.append("\n ],\n \"profiles\": [\n")
        sb.append(Profiles.BUILT_IN.joinToString(",\n") { p ->
            val ch = p.choices.joinToString(",") { c ->
                val img = Images.byId(c.imageId)
                "{\"imageId\":${q(c.imageId)},\"setId\":${q(c.packageSetId)},\"tested\":${c.tested},\"system\":${q(img?.name)},\"variant\":${q(img?.variant)}}"
            }
            "  {\"id\":${q(p.id)},\"label\":${q(p.label)},\"modelPrefix\":${q(p.modelPrefix)},\"codename\":${q(p.codename)}," +
                "\"soc\":${q(p.socModel)},\"form\":${q(p.form.name)},\"enabled\":${p.enabled},\"notes\":[${p.notes.joinToString(",") { q(it.reason ?: it.id) }}]," +
                "\"choices\":[$ch]}"
        })
        sb.append("\n ]\n}\n")
        File(out!!).writeText(sb.toString())
    }
}
