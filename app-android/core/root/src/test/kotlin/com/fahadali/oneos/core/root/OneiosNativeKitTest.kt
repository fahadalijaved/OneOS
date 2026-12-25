package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosPatches
import com.fahadali.oneos.core.root.OneiosRoot.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OneiosNativeKitTest {
    private val installed = OneiosStatus.parse(
        listOf(
            "runtime 0.1.110 1 bin/xnuhost 1 0", "image 1 27.3 24C69 18900000000",
            "engine ikernel 1 1", "session none never",
        ),
    )

    private fun report(vararg changes: Pair<String, String>) = OneiosPatches.IDS.map { id ->
        "patch $id ${changes.toMap()[id] ?: "applied"} test"
    }

    // Both reports come from the 24C69 scan before any kit has been staged.
    private val noAddon = report(
        "addon" to "missing", "sapd-service" to "unknown", "sapd-mescal" to "unknown", "sapd-assets" to "unknown",
    )
    private val gpuOnly = report("sapd-service" to "missing", "sapd-mescal" to "missing", "sapd-assets" to "unknown")

    @Test
    fun phoneBuiltImageUsesTheVerifiedStageAndNeverRewritesTheImage() {
        for (build in listOf("24B156", "24C69")) for (before in listOf(noAddon, gpuOnly)) {
            val status = installed.copy(image = installed.image!!.copy(build = build))
            val calls = mutableListOf<Verb>()
            val line = OneiosNativeKit.ensure(status) { verb, args ->
                calls += verb
                when (verb) {
                    Verb.PATCHES -> {
                        assertTrue(args.isEmpty())
                        if (calls.size == 1) before else report()
                    }
                    Verb.SAPD_KIT -> {
                        assertEquals(listOf(OneiosRoot.SAPD_KIT_DIR), args)
                        listOf("kit placed 14 files in sapd-kit")
                    }
                    else -> error("unexpected $verb")
                }
            }
            assertEquals("kit placed 14 files in sapd-kit", line)
            assertEquals(listOf(Verb.PATCHES, Verb.SAPD_KIT, Verb.PATCHES), calls)
        }
    }

    @Test
    fun noWritesOutsideStoppedSupportedNativeInstalls() {
        for (st in listOf(
            installed.copy(image = null), installed.copy(runtime = null), installed.copy(checking = true),
            installed.copy(runtime = installed.runtime!!.copy(placeholder = true)),
            installed.copy(engine = OneiosEngine.XNU), installed.copy(engine = OneiosEngine.GUNYAH),
            installed.copy(image = installed.image!!.copy(build = "20F66")),
            installed.copy(ikernelAvailable = false), installed.copy(ikernelGpuHostAvailable = false),
            installed.copy(sessionOpen = true),
        )) {
            assertNull(OneiosNativeKit.ensure(st) { verb, _ -> error("unexpected $verb") })
        }
    }

    @Test
    fun existingPartialDisabledAndIndeterminateSourcesSurvive() {
        for (before in listOf(
            report(), report("sapd-assets" to "missing"), report("sapd-service" to "missing"),
            gpuOnly.map { it.replace("conf applied", "conf missing") },
            gpuOnly.map { it.replace("conf applied", "conf unknown") },
            noAddon.map { it.replace("addon missing", "addon unknown") },
        )) {
            assertNull(OneiosNativeKit.ensure(installed) { verb, _ ->
                assertEquals(Verb.PATCHES, verb)
                before
            })
        }
    }

    @Test
    fun badInventoryRefusalAndFailedVerificationNeverClaimSuccess() {
        for ((before, fetched, after) in listOf(
            Triple(noAddon.dropLast(1), emptyList(), report()),
            Triple(noAddon, listOf("kit none unavailable"), report()),
            Triple(noAddon, emptyList(), report()),
            Triple(gpuOnly, listOf("kit placed 14 files in sapd-kit"), report("sapd-assets" to "missing")),
        )) {
            var reads = 0
            val result = runCatching {
                OneiosNativeKit.ensure(installed) { verb, _ ->
                    when (verb) {
                        Verb.PATCHES -> if (reads++ == 0) before else after
                        Verb.SAPD_KIT -> fetched
                        else -> error("unexpected $verb")
                    }
                }
            }
            assertTrue(result.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun staleKitMissingAnisettedTriggersAtomicReplace() {
        val stale = OneiosPatches.IDS.map { id ->
            if (id == "sapd-service") "patch sapd-service missing sapd-kit/oneios-anisetted is missing (refresh the SAPD kit for Apple ID)"
            else "patch $id applied test"
        }
        val calls = mutableListOf<Pair<Verb, List<String>>>()
        val line = OneiosNativeKit.ensure(installed) { verb, args ->
            calls += verb to args
            when (verb) {
                Verb.PATCHES -> if (calls.size == 1) stale else report()
                Verb.SAPD_KIT -> listOf("kit placed 15 files in sapd-kit")
                else -> error("unexpected $verb")
            }
        }
        assertEquals("kit placed 15 files in sapd-kit", line)
        assertEquals(
            listOf(
                Verb.PATCHES to emptyList(),
                Verb.SAPD_KIT to listOf(OneiosRoot.SAPD_KIT_DIR, "replace"),
                Verb.PATCHES to emptyList(),
            ),
            calls,
        )
    }
}
