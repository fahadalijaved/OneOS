package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * app/src/main/res/values/strings_model.xml holds the English copies of the texts that live in this
 * (resource-free) module, so the app can translate them (app: ModelText). The copies must be the
 * model's current text: this fails when one differs or is missing. On a change the new file is written to
 * build/strings_model.xml: copy it over the checked-in one.
 */
class ModelStringsTest {
    private val resourceFile = File("../../app/src/main/res/values/strings_model.xml")

    /** Texts that carry values: the resource is a template (`%1$s`) the model's texts must all match. */
    private val vendorTemplate = "This phone has vendor API %1\$s and kernel %2\$s; the other systems' display path has only run on " +
        "vendor API 202504 (Snapdragon 8 Elite Gen 5)."
    private val ackTemplate = "I understand %1\$s will most likely not start on this phone, and I'll share the session logs after"

    private fun key(id: String) = id.lowercase().replace(Regex("[^a-z0-9_]"), "_")

    /** Resource name to the English text (or template) the model has now. */
    private fun expected(): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (image in Images.ALL) out["image_desc_" + key(image.id)] = image.blurb
        val notes = LinkedHashMap<String, Finding>()
        for (p in Profiles.BUILT_IN) for (n in p.notes) notes.putIfAbsent(n.id, n)
        for ((id, f) in notes) {
            val base = "profile_note_" + key(id)
            out[base + "_title"] = f.title
            out[base + "_detail"] = if (id == Profiles.ID_NOTE_OLDER_VENDOR) vendorTemplate else f.detail
        }
        out["profile_note_expect_no_start_ack"] = ackTemplate
        return out
    }

    @Test
    fun everyTemplateFitsEveryTextOfTheModel() {
        val want = expected()
        for (p in Profiles.BUILT_IN) for (n in p.notes) {
            val base = "profile_note_" + key(n.id)
            assertNotNull("${p.id}: ${n.id} title", TextTemplate.extract(want.getValue(base + "_title"), n.title))
            assertNotNull("${p.id}: ${n.id} detail", TextTemplate.extract(want.getValue(base + "_detail"), n.detail))
        }
        for (system in listOf("Pixel 11 Fold", Images.OTHER_SYSTEM)) {
            assertEquals(listOf(system), TextTemplate.extract(ackTemplate, Profiles.expectNoStartAck(system)))
        }
        val vendor = Profiles.BUILT_IN.flatMap { it.notes }.first { it.id == Profiles.ID_NOTE_OLDER_VENDOR }
        assertEquals(2, TextTemplate.extract(vendorTemplate, vendor.detail)?.size)
    }

    @Test
    fun stringsModelXmlHoldsTheModelsCurrentEnglish() {
        val want = expected()
        val have = if (resourceFile.isFile) read(resourceFile) else emptyMap()
        if (have != want) {
            File("build/strings_model.xml").apply { parentFile.mkdirs() }.writeText(write(want))
        }
        val problems = buildList {
            for ((name, text) in want) {
                when {
                    name !in have -> add("missing: $name")
                    have.getValue(name) != text -> add("differs: $name\n  model: $text\n  xml:   ${have.getValue(name)}")
                }
            }
            for (name in have.keys) if (name !in want) add("not in the model any more: $name")
        }
        assertTrue(
            "strings_model.xml is out of date; copy core/model/build/strings_model.xml over app/src/main/res/values/strings_model.xml\n" +
                problems.joinToString("\n"),
            problems.isEmpty(),
        )
    }

    private fun read(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            out[node.attributes.getNamedItem("name").nodeValue] = unescape(node.textContent)
        }
        return out
    }

    /** Android's string resource rules for what these texts use: backslash escapes and a quoted whole text. */
    private fun unescape(raw: String): String {
        val s = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) raw.substring(1, raw.length - 1) else raw
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val e = s[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'u' -> { sb.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> sb.append(e)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun escape(text: String): String {
        val sb = StringBuilder()
        for ((i, c) in text.withIndex()) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '@', '?' -> sb.append(if (i == 0) "\\$c" else c.toString())
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun write(entries: Map<String, String>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n")
        append("    <!-- English copies of the texts in core/model (Images.blurb, the phones' notes). Looked up by ModelText;\n")
        append("         ModelStringsTest keeps them equal to the model. Translate in values-<lang>/strings_model.xml. -->\n")
        for ((name, text) in entries) append("    <string name=\"$name\">${escape(text)}</string>\n")
        append("</resources>\n")
    }
}
