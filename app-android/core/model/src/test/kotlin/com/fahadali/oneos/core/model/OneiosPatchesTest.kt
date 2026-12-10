package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the staged set carries of the FairPlay, Apple ID shim and SAPD pieces (OneiosPatches): root's `patches`
 * lines (`@@RESULT patch <id> <state> <detail>` and `@@RESULT patches <applied> <missing> <unknown>`) parse into
 * the items in the tool's order, an answer that is not the contract's is left out, and every item names the one
 * action that puts it in.
 */
class OneiosPatchesTest {
    /** Root's answer for a set with the kernel patches, the settings and the boot add-on in, the rest missing. */
    private val results = listOf(
        "patch kernel applied series 0001-0118",
        "patch kernel-fairplay applied series 0118",
        "patch kernel-service-addon applied series 0124",
        "patch kernel-sapd-inject applied series 0126",
        "patch kernel-appleid-compat applied series 0127",
        "patch addon missing",
        "patch shim-appleid missing",
        "patch shim-activation missing",
        "patch shim-location missing",
        "patch shim-fairplay missing",
        "patch sapd-service missing",
        "patch sapd-mescal missing",
        "patch sapd-assets missing",
        "patch corefp-kit missing",
        "patch conf applied xnuhost.conf",
        "patch boot applied kernel.kc.gpuaddon",
        "patches 7 9 0",
    )

    @Test
    fun theItemsComeInTheToolsOrderWithItsCounts() {
        val r = OneiosPatches.parse(results)!!
        assertEquals(OneiosPatches.IDS, r.items.map { it.id })
        assertEquals(16, OneiosPatches.IDS.size)
        assertEquals(7, r.applied)
        assertEquals(9, r.missing)
        assertEquals(0, r.unknown)
        assertEquals("7 applied, 9 missing, 0 unknown", r.line)
        assertFalse(r.complete)
        assertEquals(OneiosPatches.State.APPLIED, r.item("kernel")!!.state)
        assertEquals("series 0118", r.item("kernel-fairplay")!!.detail)
        assertEquals(OneiosPatches.State.MISSING, r.item("addon")!!.state)
        assertEquals("", r.item("addon")!!.detail)
        assertNull(r.item("no-such-piece"))
        // The actions that would put a missing piece in, in the tools' order.
        assertEquals(
            listOf(OneiosPatches.Action.ADDON_MERGE, OneiosPatches.Action.SAPD, OneiosPatches.Action.COREFP),
            r.actions(),
        )
    }

    @Test
    fun everythingAppliedIsCompleteAndOffersNothing() {
        val all = OneiosPatches.IDS.map { "patch $it applied" } + "patches 16 0 0"
        val r = OneiosPatches.parse(all)!!
        assertTrue(r.complete)
        assertEquals(emptyList<OneiosPatches.Action>(), r.actions())
        assertEquals("16 applied, 0 missing, 0 unknown", r.line)
    }

    @Test
    fun anAnswerThatIsNotTheContractsIsLeftOut() {
        // An id this OneOS does not know, a state that is not one of the three, a line that is not a patch.
        val r = OneiosPatches.parse(
            listOf(
                "patch kernel applied",
                "patch kernel-fairplay maybe",
                "patch something-new applied",
                "patch",
                "patch sapd-assets unknown the kit's index names no file",
                "patches 1 0 1",
            ),
        )!!
        assertEquals(listOf("kernel", "sapd-assets"), r.items.map { it.id })
        assertEquals(OneiosPatches.State.UNKNOWN, r.item("sapd-assets")!!.state)
        assertEquals("the kit's index names no file", r.item("sapd-assets")!!.detail)
        assertEquals(1, r.applied)
        assertEquals(0, r.missing)
        assertEquals(1, r.unknown)
        // Without a counts line the items' own counts are used.
        val counted = OneiosPatches.parse(listOf("patch kernel applied", "patch addon missing", "patch conf unknown"))!!
        assertEquals(listOf(1, 1, 1), listOf(counted.applied, counted.missing, counted.unknown))
        // No item at all: nothing to show (a refusal, or an answer this OneOS does not know).
        assertNull(OneiosPatches.parse(emptyList()))
        assertNull(OneiosPatches.parse(listOf("patches 0 0 0")))
        assertNull(OneiosPatches.parse(listOf("corefp placed 2 files")))
    }

    @Test
    fun everyPieceNamesTheOneActionThatPutsItIn() {
        for (id in OneiosPatches.IDS) {
            val action = OneiosPatches.actionOf(id)
            when (id) {
                "conf", "boot" -> assertEquals(id, OneiosPatches.Action.NONE, action)
                "corefp-kit" -> assertEquals(id, OneiosPatches.Action.COREFP, action)
                else -> assertTrue(id, action != OneiosPatches.Action.NONE)
            }
        }
        assertEquals(OneiosPatches.Action.KERNEL_UPDATE, OneiosPatches.actionOf("kernel"))
        assertEquals(OneiosPatches.Action.KERNEL_UPDATE, OneiosPatches.actionOf("kernel-sapd-inject"))
        assertEquals(OneiosPatches.Action.ADDON_MERGE, OneiosPatches.actionOf("addon"))
        assertEquals(OneiosPatches.Action.ADDON_MERGE, OneiosPatches.actionOf("shim-appleid"))
        assertEquals(OneiosPatches.Action.SAPD, OneiosPatches.actionOf("sapd-mescal"))
        assertEquals(OneiosPatches.Action.NONE, OneiosPatches.actionOf("something-new"))
    }
}
