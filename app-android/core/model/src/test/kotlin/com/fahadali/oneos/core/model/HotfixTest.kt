package com.fahadali.oneos.core.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** The hotfix channel's core (docs/hotfix-spec.md) with a throwaway keypair: never the real keys. */
class HotfixTest {
    private companion object {
        fun keyPair(curve: String = "secp256r1"): KeyPair =
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

        val PAIR: KeyPair = keyPair()
        val OTHER: KeyPair = keyPair()
        val KEYS = mapOf("k1" to PAIR.public)

        val SCRIPTS_PIN = "1".repeat(64)
        val SET_PIN = "2".repeat(64)
        val A = "a".repeat(64)
        val B = "b".repeat(64)
        val C = "c".repeat(64)
        val D = "d".repeat(64)

        val SCRIPT_NAMES = setOf("guest_prepare.sh", "oneos_switch.sh", "host_installd.txt", "host_installd_a16.txt", "oneos_root.sh")
        val APK_SCRIPTS = linkedMapOf("guest_prepare.sh" to A, "oneos_switch.sh" to B, "host_installd.txt" to C, "host_installd_a16.txt" to D)
        val SET_NAMES = setOf("services_patched.jar", "framework_patched.jar", "guards.txt", "OneOSPixelStatusBar.apk")
        val APK_SET = linkedMapOf("services_patched.jar" to A, "framework_patched.jar" to B, "guards.txt" to C, "OneOSPixelStatusBar.apk" to D)
        val SETS: (String) -> Set<String>? = { if (it == "helloui17") SET_NAMES else null }
        val GUARDED: (String) -> Set<String> = { if (it == "helloui17") setOf("services_patched.jar") else emptySet() }
    }

    private fun file(sha: String, bytes: Long = 1234) = linkedMapOf("sha256" to sha, "bytes" to bytes)

    private fun payload(
        schema: Any? = 1,
        app: Any? = 222,
        channel: Any? = "testing",
        serial: Any? = 5,
        issued: Any? = "2026-12-20T12:00:00Z",
        notes: Any? = "Moto: fingerprint and face unlock",
        rollout: Any? = 100,
        profiles: List<String> = emptyList(),
        scripts: Map<String, Any?>? = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("guest_prepare.sh" to file("e".repeat(64)))),
        sets: Map<String, Any?>? = null,
        sources: List<String> = listOf("gh:fahadalijaved/OneOS-files:hotfix-files", "hf", "sf"),
        extra: Map<String, Any?> = emptyMap(),
    ): String {
        val m = linkedMapOf<String, Any?>("schema" to schema, "app" to app, "channel" to channel, "serial" to serial,
            "issued" to issued, "notes" to notes, "rollout" to rollout, "profiles" to profiles)
        if (scripts != null) m["scripts"] = scripts
        if (sets != null) m["sets"] = sets
        m["sources"] = sources
        m.putAll(extra)
        return Json.write(m)
    }

    private fun sign(bytes: ByteArray, pair: KeyPair = PAIR): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(bytes); sign() }

    private fun envelope(payload: String, key: String = "k1", pair: KeyPair = PAIR, tamper: (ByteArray) -> ByteArray = { it }): ByteArray {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val sig = sign(bytes, pair)
        val b64 = Base64.getEncoder()
        return """{"key": "$key", "payload": "${b64.encodeToString(tamper(bytes))}", "sig": "${b64.encodeToString(sig)}"}""".toByteArray()
    }

    private fun open(payload: String = payload()): Hotfix = Hotfixes.open(envelope(payload), KEYS)

    private fun refused(reason: String, block: () -> Unit) {
        try {
            block()
            fail("expected a refusal mentioning '$reason'")
        } catch (e: IllegalArgumentException) {
            assertTrue("'${e.message}' should mention '$reason'", e.message.orEmpty().contains(reason))
        }
    }

    private fun check(h: Hotfix, versionCode: Int = 222) = Hotfixes.check(h, versionCode, SCRIPT_NAMES, SETS, GUARDED)

    private fun problems(versionCode: Int = 222, payload: String = payload()) = check(open(payload), versionCode)

    @Test
    fun aGoodSignatureOpensAndParses() {
        val h = open()
        assertEquals(222, h.app)
        assertEquals("testing", h.channel)
        assertEquals(5L, h.serial)
        assertEquals("2026-12-20T12:00:00Z", h.issued)
        assertEquals("Moto: fingerprint and face unlock", h.notes)
        assertEquals(100, h.rollout)
        assertEquals(emptyList<String>(), h.profiles)
        assertEquals(HotfixBlock(SCRIPTS_PIN, mapOf("guest_prepare.sh" to HotfixFile("e".repeat(64), 1234))), h.scripts)
        assertEquals(emptyMap<String, HotfixBlock>(), h.sets)
        assertEquals(listOf("gh:fahadalijaved/OneOS-files:hotfix-files", "hf", "sf"), h.sources)
        assertTrue(!h.empty)
        assertEquals(emptyList<String>(), check(h))
    }

    @Test
    fun aTamperedPayloadIsRefused() {
        refused("does not verify") {
            Hotfixes.open(envelope(payload()) { b -> b.copyOf().also { it[it.indexOf('5'.code.toByte())] = '9'.code.toByte() } }, KEYS)
        }
        // The signature itself altered.
        val env = String(envelope(payload()))
        val sig = Regex("\"sig\": \"([^\"]+)\"").find(env)!!.groupValues[1]
        val bad = Base64.getDecoder().decode(sig).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        refused("does not verify") {
            Hotfixes.open(env.replace(sig, Base64.getEncoder().encodeToString(bad)).toByteArray(), KEYS)
        }
        refused("not base64") { Hotfixes.open(env.replace(sig, "%%%").toByteArray(), KEYS) }
    }

    @Test
    fun anUnknownOrWrongKeyIsRefused() {
        refused("unknown key k2") { Hotfixes.open(envelope(payload(), key = "k2"), KEYS) }
        // Signed by a key the app does not hold, under the app's key id.
        refused("does not verify") { Hotfixes.open(envelope(payload(), pair = OTHER), KEYS) }
        // No keys at all (the APK before the real keys are pasted): nothing opens.
        refused("unknown key k1") { Hotfixes.open(envelope(payload()), emptyMap()) }
        refused("key id is malformed") { Hotfixes.open(envelope(payload(), key = "K 1"), KEYS) }
        // The backup key works once the APK carries it.
        assertEquals(5L, Hotfixes.open(envelope(payload(), key = "k2", pair = OTHER), KEYS + ("k2" to OTHER.public)).serial)
    }

    @Test
    fun anotherVersionCodeIsRefused() {
        assertEquals(listOf("hotfix is for app 222, this is 223"), problems(versionCode = 223))
        refused("app 0 is out of range") { open(payload(app = 0)) }
    }

    @Test
    fun serialSchemaChannelRolloutAndTimeAreChecked() {
        assertTrue(problems(payload = payload(serial = 0)).single().contains("serial 0"))
        // hotfix.py's cap: a huge serial signed with a leaked key must not leave no room for the revert above it.
        assertTrue(problems(payload = payload(serial = Long.MAX_VALUE)).single().contains("out of range"))
        assertTrue(problems(payload = payload(serial = Hotfixes.MAX_SERIAL)).single().contains("out of range"))
        assertEquals(emptyList<String>(), problems(payload = payload(serial = Hotfixes.MAX_SERIAL - 1)))
        assertTrue(problems(payload = payload(channel = "beta")).single().contains("channel 'beta'"))
        assertTrue(problems(payload = payload(rollout = 0)).single().contains("rollout 0"))
        assertTrue(problems(payload = payload(rollout = 101)).single().contains("rollout 101"))
        assertEquals(emptyList<String>(), problems(payload = payload(rollout = 1, channel = "stable")))
        assertTrue(problems(payload = payload(issued = "yesterday")).single().contains("issue time"))
        refused("schema 2 is not supported") { open(payload(schema = 2)) }
        refused("has no schema") { open(payload(schema = null).replace("\"schema\": null,", "")) }
        refused("serial is not an integer") { open(payload(serial = "5")) }
    }

    @Test
    fun profilesAreChecked() {
        val h = open(payload(profiles = listOf("a36", "f8")))
        assertEquals(listOf("a36", "f8"), h.profiles)
        assertEquals(emptyList<String>(), check(h))
        assertTrue(problems(payload = payload(profiles = listOf("A36 ;rm"))).single().contains("profile"))
        assertTrue(problems(payload = payload(profiles = listOf("a36", "a36"))).single().contains("twice"))
    }

    @Test
    fun sizesAreChecked() {
        fun scripts(bytes: Long) = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("guest_prepare.sh" to file(A, bytes)))
        assertTrue(problems(payload = payload(scripts = scripts(0))).single().contains("size 0"))
        assertTrue(problems(payload = payload(scripts = scripts(268_435_457))).single().contains("out of range"))
        assertEquals(emptyList<String>(), problems(payload = payload(scripts = scripts(268_435_456))))
        // The envelope is capped before anything is parsed.
        refused("too large") { Hotfixes.open(ByteArray(256 * 1024 + 1) { ' '.code.toByte() }, KEYS) }
    }

    @Test
    fun hashesAndBasesAreChecked() {
        val badSha = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("guest_prepare.sh" to file("E".repeat(64))))
        assertTrue(problems(payload = payload(scripts = badSha)).single().contains("no valid sha256"))
        val badBase = linkedMapOf("base" to "pin", "files" to linkedMapOf("guest_prepare.sh" to file(A)))
        assertTrue(problems(payload = payload(scripts = badBase)).single().contains("base is not a sha256"))
    }

    @Test
    fun notesAreCapped() {
        assertEquals(emptyList<String>(), problems(payload = payload(notes = "n".repeat(300))))
        assertTrue(problems(payload = payload(notes = "n".repeat(301))).single().contains("longer than 300"))
        assertTrue(problems(payload = payload(notes = "line one\nline two")).single().contains("control characters"))
        assertEquals(emptyList<String>(), problems(payload = payload(notes = "")))
    }

    @Test
    fun onlyOwnSourcesAreAllowed() {
        for (ok in listOf("hf", "sf", "gh:hotfix-files", "gh:fahadalijaved/OneOS-files:hotfix-files"))
            assertTrue(ok, Hotfixes.validSource(ok))
        for (bad in listOf("1AbCdEfGhIjKlMnOpQrStUvWxYz012345", "gh:thatjoshguy67/OneOS-files:fold8-experimental",
            "gh:fahadalijaved/OneOS-files:Hotfix", "gh:a:b:c", "gh:", "https://example.com/x", "", "gh:../x"))
            assertTrue(bad, !Hotfixes.validSource(bad))
        assertTrue(problems(payload = payload(sources = listOf("hf", "1AbCdEfGhIjKlMnOpQrStUvWxYz012345"))).single().contains("not allowed"))
        assertTrue(problems(payload = payload(sources = listOf("hf", "hf"))).single().contains("twice"))
        assertTrue(problems(payload = payload(sources = emptyList())).single().contains("names no source"))
        // A revert downloads nothing, so it needs no source.
        assertEquals(emptyList<String>(), problems(payload = payload(scripts = null, sources = emptyList())))
    }

    @Test
    fun theInstalldTablesAndTheRootScriptAreNeverHotfixed() {
        for (name in listOf("host_installd.txt", "host_installd_a16.txt", "oneos_root.sh")) {
            val s = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf(name to file(A)))
            val h = open(payload(scripts = s))
            assertTrue(name, check(h).single().contains("$name cannot be changed by a hotfix"))
            val apk = APK_SCRIPTS + ("oneos_root.sh" to B)
            assertNull(name, Hotfixes.effective(h, Hotfixes.SCRIPTS, SCRIPTS_PIN, apk))
        }
        assertTrue(Hotfixes.forbidden("host_installd_a17.txt"))
        assertTrue(!Hotfixes.forbidden("guest_prepare.sh"))
        // Not in a set either.
        val inSet = linkedMapOf("helloui17" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf("oneos_root.sh" to file(A))))
        assertTrue(problems(payload = payload(scripts = null, sets = inSet)).any { it.contains("cannot be changed") })
    }

    @Test
    fun unknownNamesAndSetsAreRefused() {
        val s = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("evil.sh" to file(A)))
        val h = open(payload(scripts = s))
        assertTrue(check(h).single().contains("evil.sh is not in this app's list"))
        assertNull(Hotfixes.effective(h, Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS))

        val noSet = linkedMapOf("other-set" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf("guards.txt" to file(A))))
        assertTrue(problems(payload = payload(sets = noSet)).single().contains("set other-set, which this app does not have"))
        val badId = linkedMapOf("Bad Id" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf("guards.txt" to file(A))))
        assertTrue(problems(payload = payload(sets = badId)).single().contains("malformed"))
        val unknownInSet = linkedMapOf("helloui17" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf("guest_prepare.sh" to file(A))))
        assertTrue(problems(payload = payload(sets = unknownInSet)).single().contains("guest_prepare.sh is not in this app's list"))
    }

    @Test
    fun theEffectiveListReplacesOnlyTheChangedNames() {
        val h = open()
        val eff = Hotfixes.effective(h, Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS)!!
        assertEquals(APK_SCRIPTS.keys.toList(), eff.keys.toList())
        assertEquals("e".repeat(64), eff["guest_prepare.sh"])
        assertEquals(B, eff["oneos_switch.sh"])
        // No block for this set.
        assertNull(Hotfixes.effective(h, "helloui17", SET_PIN, APK_SET))
        // The same content as the APK: no change.
        val same = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("guest_prepare.sh" to file(A)))
        assertNull(Hotfixes.effective(open(payload(scripts = same)), Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS))
    }

    @Test
    fun aBlockForAnotherBuildIsIgnored() {
        val h = open()
        assertNull(Hotfixes.effective(h, Hotfixes.SCRIPTS, "9".repeat(64), APK_SCRIPTS))
        // Still structurally fine: a test APK simply keeps its own files.
        assertEquals(emptyList<String>(), check(h))
    }

    @Test
    fun anEmptyManifestIsARevert() {
        val h = open(payload(serial = 6, scripts = null, sources = emptyList(), notes = "Back to the built-in files"))
        assertTrue(h.empty)
        assertEquals(emptyList<String>(), check(h))
        assertNull(Hotfixes.effective(h, Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS))
        assertNull(Hotfixes.effective(h, "helloui17", SET_PIN, APK_SET))
        // An empty block is a revert of that list only.
        val emptyBlock = open(payload(scripts = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf<String, Any?>())))
        assertTrue(!emptyBlock.empty)
        assertEquals(emptyList<String>(), check(emptyBlock))
        assertNull(Hotfixes.effective(emptyBlock, Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS))
    }

    @Test
    fun aGuardedFileChangesOnlyWithGuards() {
        val alone = linkedMapOf("helloui17" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf(
            "services_patched.jar" to file("e".repeat(64)))))
        assertTrue(problems(payload = payload(scripts = null, sets = alone)).single().contains("services_patched.jar changed without a new guards.txt"))

        val both = linkedMapOf("helloui17" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf(
            "services_patched.jar" to file("e".repeat(64), 30_000_000), "guards.txt" to file("f".repeat(64), 300),
            "framework_patched.jar" to file("0".repeat(64), 40_000_000))))
        val h = open(payload(sets = both))
        assertEquals(emptyList<String>(), check(h))
        val eff = Hotfixes.effective(h, "helloui17", SET_PIN, APK_SET)!!
        assertEquals(mapOf("services_patched.jar" to "e".repeat(64), "framework_patched.jar" to "0".repeat(64),
            "guards.txt" to "f".repeat(64), "OneOSPixelStatusBar.apk" to D), eff)
        assertEquals(HotfixFile("e".repeat(64), 30_000_000), h.sets.getValue("helloui17").files["services_patched.jar"])
        // The scripts block in the same manifest applies on its own.
        assertEquals("e".repeat(64), Hotfixes.effective(h, Hotfixes.SCRIPTS, SCRIPTS_PIN, APK_SCRIPTS)!!["guest_prepare.sh"])

        // guards.txt alone (its comment lines) is fine.
        val guardsOnly = linkedMapOf("helloui17" to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf("guards.txt" to file("f".repeat(64)))))
        assertEquals(emptyList<String>(), problems(payload = payload(scripts = null, sets = guardsOnly)))
    }

    @Test
    fun theDefaultGuardRuleReadsTheRealSets() {
        val set = PackageSets.ALL.first { s -> s.file(Hotfixes.GUARDS) != null && s.files.any { it.role in PackageFile.GUARDED } }
        val jar = set.files.first { it.role in PackageFile.GUARDED }.name
        val sets = linkedMapOf(set.id to linkedMapOf("base" to SET_PIN, "files" to linkedMapOf(jar to file("e".repeat(64)))))
        val h = open(payload(scripts = null, sets = sets))
        val p = Hotfixes.check(h, 222, SCRIPT_NAMES, { id -> PackageSets.byId(id)?.names?.toSet() })
        assertTrue(p.toString(), p.single().contains("$jar changed without a new guards.txt"))
    }

    @Test
    fun theManifestJsonIsStrict() {
        refused("repeated") { open(payload().replace("\"serial\": 5,", "\"serial\": 5, \"serial\": 6,")) }
        refused("unknown keys: minApp") { open(payload(extra = mapOf("minApp" to 1))) }
        refused("only integers") { open(payload().replace("\"serial\": 5", "\"serial\": 5.5")) }
        refused("trailing data") { open(payload() + "x") }
        refused("unknown keys: url") {
            open(payload(scripts = linkedMapOf("base" to SCRIPTS_PIN, "files" to linkedMapOf("guest_prepare.sh" to
                linkedMapOf("sha256" to A, "bytes" to 1, "url" to "https://example.com")))))
        }
        refused("has no files") { open(payload(scripts = linkedMapOf("base" to SCRIPTS_PIN))) }
        refused("not a JSON object") { Hotfixes.open(envelope("[1, 2]"), KEYS) }
        refused("envelope has unknown keys") { Hotfixes.open("""{"key":"k1","payload":"","sig":"","x":1}""".toByteArray(), KEYS) }
        // Escapes decode to the same text the server wrote.
        assertEquals("café \"fix\"", open(payload().replace("Moto: fingerprint and face unlock", "caf\\u00e9 \\\"fix\\\"")).notes)
    }

    @Test
    fun theRolloutBucketIsStableAndEven() {
        // Pinned so scripts/hotfix.py (sha256, first four bytes big-endian, % 100 + 1) can compute the same buckets.
        assertEquals(31, Hotfixes.bucket("install-1"))
        assertEquals(70, Hotfixes.bucket("a36-test"))
        assertEquals(Hotfixes.bucket("install-1"), Hotfixes.bucket("install-1"))
        val counts = IntArray(101)
        repeat(20_000) { counts[Hotfixes.bucket("id-$it")]++ }
        assertEquals(0, counts[0])
        for (b in 1..100) assertTrue("bucket $b had ${counts[b]}", counts[b] in 120..300)
        assertTrue(Hotfixes.bucket("") in 1..100)
    }

    @Test
    fun theShippedKeysAreP256() {
        // Empty until the real keys are pasted; whatever is pasted must parse as P-256.
        for ((id, key) in HotfixKeys.ALL) {
            assertTrue(id, id == "k1" || id == "k2")
            assertEquals(id, "EC", key.algorithm)
        }
        assertEquals(HotfixKeys.ALL.size, listOf(HotfixKeys.K1_SPKI_B64, HotfixKeys.K2_SPKI_B64).count { it.isNotEmpty() })
        val spki = Base64.getEncoder().encodeToString(PAIR.public.encoded)
        assertArrayEquals(PAIR.public.encoded, HotfixKeys.publicKey(spki).encoded)
        refused("not base64") { HotfixKeys.publicKey("not base64!") }
        refused("not an EC public key") { HotfixKeys.publicKey(Base64.getEncoder().encodeToString(ByteArray(40))) }
        refused("not P-256") { HotfixKeys.publicKey(Base64.getEncoder().encodeToString(keyPair("secp384r1").public.encoded)) }
    }
}
