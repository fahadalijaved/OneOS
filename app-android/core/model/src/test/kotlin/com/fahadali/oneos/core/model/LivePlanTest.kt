package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The host CLI's pure parts (docs/guest-live-spec.md 3.3): the launch's fix state, the agent's state file, the launch
 * record, its arguments, and the plan for a fix offered while the other system runs.
 */
class LivePlanTest {
    private val stage = LivePlan.STAGE
    private val p1 = "1".repeat(64)
    private val p2 = "2".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val d = "d".repeat(64)
    private val e = "e".repeat(64)
    private val g = "9".repeat(64)
    private val n1 = "3".repeat(64)
    private val n2 = "4".repeat(64)
    private val n3 = "5".repeat(64)
    private val n4 = "6".repeat(64)
    private val ng = "7".repeat(64)

    // ---------------------------------------------------------------- hotfix.env

    @Test
    fun gateRoundTripsAndMatchesRootsPattern() {
        val gate = LiveGate(testing = true, bucket = 42, highest = 7, staged = 5, bad = setOf(6, 3), optOut = false)
        val line = gate.render()
        assertEquals("1:t:42:7:5:3,6:0", line)
        assertTrue(Regex(LiveGate.PATTERN).matches(line))
        assertEquals(gate, LiveGate.parse(line))
        val none = LiveGate(testing = false, bucket = 100, highest = 0, staged = 0, bad = emptySet(), optOut = true)
        assertEquals("1:s:100:0:0:-:1", none.render())
        assertEquals(none, LiveGate.parse(none.render() + "\n"))
        // Only the newest bad serials go, so the argument stays within root's check.
        val many = LiveGate(false, 1, 1, 0, (1L..200L).toSet(), false).render()
        assertTrue(Regex(LiveGate.PATTERN).matches(many))
        assertEquals((137L..200L).toSet(), LiveGate.parse(many)!!.bad)
        for (bad in listOf(null, "", "2:s:1:0:0:-:0", "1:x:1:0:0:-:0", "1:s:0:0:0:-:0", "1:s:101:0:0:-:0", "1:s:01:0:0:-:0",
            "1:s:1:0:0::0", "1:s:1:0:0:-:2", "1:s:1:0:0:-:0;reboot", "1:s:1:0:0:0:0", "1:s:1:00:0:-:0")) {
            assertNull("$bad", LiveGate.parse(bad))
        }
    }

    // ---------------------------------------------------------------- state.json, current.json

    @Test
    fun liveStateIsReadLeniently() {
        val s = LiveState.parse(
            """{"v": 1, "bad": [{"serial": 7, "reason": "systemui crash loop"}, {"serial": "8"}, {"serial": 0}, 5],
               "applied": [{"serial": 9, "at": 1766230000, "scope": "systemui", "names": ["SystemUI_patched.apk", "../x"]},
                           {"serial": 10, "scope": "sometimes"},
                           {"serial": 11, "at": 1766230100, "scope": "systemui", "names": ["SystemUI_patched.apk"], "off": 1766230200}],
               "highest": 99}""",
        )
        assertEquals(mapOf(7L to "systemui crash loop"), s.bad)
        assertEquals(
            listOf(
                LiveState.Applied(9, 1766230000, "systemui", listOf("SystemUI_patched.apk")),
                LiveState.Applied(11, 1766230100, "systemui", listOf("SystemUI_patched.apk"), off = 1766230200),
            ),
            s.applied,
        )
        assertEquals(LiveState.EMPTY, LiveState.parse(null))
        assertEquals(LiveState.EMPTY, LiveState.parse("{"))
        assertEquals(LiveState.EMPTY, LiveState.parse("""{"v": 2, "bad": [{"serial": 7}]}"""))
        assertEquals(LiveState.EMPTY, LiveState.parse(" ".repeat(LiveState.MAX_BYTES + 1)))
    }

    @Test
    fun sessionRecordReadsTheRootScriptsLaunchRecord() {
        val json = """
            {
              "schema": "oneos.session/1",
              "session": "0123456789abcdef",
              "mode": "session",
              "epoch": 1766230000,
              "boot": "x",
              "versionCode": 222,
              "profile": "a36",
              "image": "helloui17-a36",
              "set": "helloui17",
              "hideGms": 0,
              "secIms": 0,
              "edmStub": 1,
              "files": "$a",
              "table": "$b"
            }
        """.trimIndent()
        assertEquals(SessionRecord("0123456789abcdef", 222, "a36", "helloui17-a36", "helloui17"), SessionRecord.parse(json))
        assertNull(SessionRecord.parse(json.replace("0123456789abcdef", "../x")))
        assertNull(SessionRecord.parse(json.replace("\"set\": \"helloui17\"", "\"set\": \"\"")))
        assertNull(SessionRecord.parse("not json"))
        assertNull(SessionRecord.parse(null))
    }

    // ---------------------------------------------------------------- arguments

    @Test
    fun cliArguments() {
        assertEquals(LiveCommand.Logs(false, 3, "$stage/tmp/guest_agent"), LiveCli.parse(arrayOf("logs", "short", "3", "$stage/tmp/guest_agent")))
        assertEquals(LiveCommand.Logs(true, 999, "/x"), LiveCli.parse(arrayOf("logs", "full", "999", "/x")))
        assertEquals(LiveCommand.Ingest("$stage/data/oneos_guest_agent", "$stage/live/in"), LiveCli.parse(arrayOf("ingest", "$stage/data/oneos_guest_agent", "$stage/live/in")))
        assertEquals(LiveCommand.Plan("$stage/live/in/envelope.json", "$stage/live/in"), LiveCli.parse(arrayOf("plan", "$stage/live/in/envelope.json", "$stage/live/in")))
        val refused = listOf(
            emptyArray<String>(), arrayOf("apply"), arrayOf("logs"), arrayOf("logs", "short", "1"), arrayOf("logs", "short", "1", "/x", "extra"),
            arrayOf("logs", "medium", "1", "/x"), arrayOf("logs", "short", "0", "/x"), arrayOf("logs", "short", "1000", "/x"),
            arrayOf("logs", "short", "-1", "/x"), arrayOf("logs", "short", "1x", "/x"), arrayOf("logs", "short", "1", "x"),
            arrayOf("logs", "short", "1", "/"), arrayOf("logs", "short", "1", "/a/../b"), arrayOf("logs", "short", "1", "/a//b"),
            arrayOf("logs", "short", "1", "/a/./b"), arrayOf("logs", "short", "1", "/a b"), arrayOf("logs", "short", "1", "/a;reboot"),
            arrayOf("logs", "short", "1", "/a/\$(id)"), arrayOf("ingest", "/a"), arrayOf("plan", "/a", "b"),
        )
        for (args in refused) {
            try {
                LiveCli.parse(args)
                fail("accepted ${args.toList()}")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    // ---------------------------------------------------------------- mountinfo

    private fun mi(root: String, mp: String) = "36 30 254:45 $root $mp ro,relatime shared:1 - f2fs /dev/block/dm-45 rw"

    @Test
    fun mountinfoAndLocate() {
        val text = listOf(
            mi("/local/tmp/oneos/SystemUI_patched.apk", "$stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk"),
            mi("/local/tmp/oneos/a\\040b.so", "$stage/rootfs/system/lib64/a\\040b.so"),
            mi("/local/tmp/oneos/twice.so", "$stage/rootfs/system/lib64/twice.so"),
            mi("/local/tmp/oneos/twice.so", "$stage/rootfs/system/lib/twice.so"),
            mi("/local/tmp/oneos/outside.so", "/system/lib64/outside.so"),
            "short line",
        ).joinToString("\n")
        val mounts = LivePlan.mounts(text)
        assertEquals(LivePlan.Mount("/local/tmp/oneos/a b.so", "$stage/rootfs/system/lib64/a b.so"), mounts[1])
        val exists = { p: String -> p == "$stage/data/guest_start.sh" }
        val (t, _) = LivePlan.locate("SystemUI_patched.apk", stage, mounts, exists)
        assertEquals(LivePlan.Target(LivePlan.Kind.BIND, "$stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk", "/system_ext/priv-app/SystemUI/SystemUI.apk"), t)
        assertEquals(LivePlan.Target(LivePlan.Kind.COPY, "$stage/data/guest_start.sh", "/data/guest_start.sh"), LivePlan.locate("guest_start.sh", stage, mounts, exists).first)
        // A file bound twice (both under the guest's root, same name) is replaced at both.
        assertEquals(
            LivePlan.Target(LivePlan.Kind.BIND, listOf("$stage/rootfs/system/lib64/twice.so", "$stage/rootfs/system/lib/twice.so"), listOf("/system/lib64/twice.so", "/system/lib/twice.so")),
            LivePlan.locate("twice.so", stage, mounts, exists).first,
        )
        for (n in listOf("guest_runtime.sh", "a b.so", "outside.so", "nothing.apk")) {
            val (none, why) = LivePlan.locate(n, stage, mounts, exists)
            assertNull(n, none)
            assertTrue(n, !why.isNullOrBlank())
        }
    }

    @Test
    fun severalPlacesOfOneFile() {
        val sui = "/local/tmp/oneos/SystemUIMoto_patched.apk"
        val a1 = "$stage/rootfs/system/system_ext/priv-app/SystemUI/SystemUI.apk"
        val a2 = "$stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk"
        val yes = { _: String -> true }
        fun locate(vararg lines: String) = LivePlan.locate("SystemUIMoto_patched.apk", stage, LivePlan.mounts(lines.joinToString("\n")), yes)
        // Hello UI 17 on the A36: init's mountinfo has the staged SystemUI bound at both.
        val (t, why) = locate(mi(sui, a1), mi(sui, a2))
        assertNull(why)
        assertEquals(listOf(a1, a2), t!!.paths)
        assertEquals(listOf("/system/system_ext/priv-app/SystemUI/SystemUI.apk", "/system_ext/priv-app/SystemUI/SystemUI.apk"), t.guestPaths)
        // A live layer of ours over a place (the fix applied now) is fine; the same point twice is one place.
        assertEquals(2, locate(mi(sui, a1), mi(sui, a2), mi("/local/tmp/oneos/live/files/$a", a2), mi(sui, a1)).first!!.paths.size)
        // Something else mounted over one place: not ours to cover.
        assertEquals("another file is mounted over it", locate(mi(sui, a1), mi(sui, a2), mi("/local/tmp/oneos/Other.apk", a2)).second)
        // One unusual path refuses the file.
        assertEquals("its target path is unusual", locate(mi(sui, a1), mi(sui, "$stage/rootfs/system_ext/priv-app/a\\040b/SystemUI.apk")).second)
        assertEquals("its target path is unusual", locate(mi(sui, a1), mi(sui, "$stage/rootfs/system_ext/../x/SystemUI.apk")).second)
        // Another file name at one place.
        assertEquals("it is bound under different file names", locate(mi(sui, a1), mi(sui, "$stage/rootfs/system_ext/priv-app/SystemUI/Other.apk")).second)
        // At most four places.
        val five = (1..5).map { mi(sui, "$stage/rootfs/p$it/SystemUI.apk") }.toTypedArray()
        assertEquals(4, locate(*five.take(4).toTypedArray()).first!!.paths.size)
        assertEquals("it is bound in 5 places, more than ${LivePlan.MAX_POINTS}", locate(*five).second)
    }

    // ---------------------------------------------------------------- the plan

    private val set = PackageSet(
        "testset", "testimage", "out/x",
        listOf(
            PackageFile("services_patched.jar", FileRole.GUARD_JAR),
            PackageFile("guards.txt", FileRole.GUARDS),
            PackageFile("SystemUI_patched.apk", FileRole.GUEST_FIX),
            PackageFile("Settings_patched.apk", FileRole.GUEST_FIX),
        ),
        emptyList(), 1,
    )
    private val apkScripts = linkedMapOf("guest_start.sh" to a, "guest_manager.apk" to b, "oneos_switch.sh" to c, "host_installd.txt" to d)
    private val apkSet = linkedMapOf("services_patched.jar" to a, "guards.txt" to g, "SystemUI_patched.apk" to b, "Settings_patched.apk" to c)
    private val staged = apkScripts + apkSet
    private val mounts = LivePlan.mounts(
        listOf(
            mi("/local/tmp/oneos/SystemUI_patched.apk", "$stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk"),
            mi("/local/tmp/oneos/Settings_patched.apk", "$stage/rootfs/system_ext/priv-app/Settings/Settings.apk"),
            mi("/local/tmp/oneos/services_patched.jar", "$stage/rootfs/system/framework/services.jar"),
        ).joinToString("\n"),
    )

    private fun f(sha: String) = HotfixFile(sha, 100)

    private fun hotfix(
        serial: Long = 8,
        channel: String = "stable",
        scripts: Map<String, HotfixFile> = mapOf("guest_start.sh" to f(n1), "guest_manager.apk" to f(n2), "oneos_switch.sh" to f(n3)),
        setFiles: Map<String, HotfixFile> = mapOf("SystemUI_patched.apk" to f(n4)),
        live: HotfixLive? = HotfixLive(
            mapOf(
                Hotfixes.SCRIPTS to mapOf("guest_start.sh" to "soft", "guest_manager.apk" to "app:com.fahadali.oneos.guest", "oneos_switch.sh" to "soft"),
                "testset" to mapOf("SystemUI_patched.apk" to "systemui"),
            ),
            listOf(LiveOp("prop", "systemui", linkedMapOf("name" to "persist.sys.x", "value" to "1"))),
            emptyList(),
        ),
        rollout: Int = 100,
        profiles: List<String> = emptyList(),
        scriptsBase: String = p1,
    ) = Hotfix(
        222, channel, serial, "2026-12-20T12:00:00Z", "Moto: fingerprint", rollout, profiles,
        if (scripts.isEmpty()) null else HotfixBlock(scriptsBase, scripts),
        if (setFiles.isEmpty()) emptyMap() else mapOf("testset" to HotfixBlock(p2, setFiles)),
        listOf("hf"), live,
    )

    private fun input(
        h: Hotfix = hotfix(),
        gate: LiveGate? = LiveGate(testing = false, bucket = 50, highest = 7, staged = 6, bad = emptySet(), optOut = false),
        session: SessionRecord? = SessionRecord("0123456789abcdef", 222, "a36", "testimage", "testset"),
        stateBad: Map<Long, String> = emptyMap(),
        have: (String, String, Long, LivePlan.Target) -> String? = { _, _, _, _ -> null },
        manifestSame: (String, String) -> Boolean? = { _, _ -> true },
        guards: String? = null,
        versionCode: Int = 222,
        copyIs: (String, String) -> Boolean = { _, _ -> true },
    ) = LivePlan.Input(
        envelope = h, versionCode = versionCode, gate = gate, session = session,
        scriptsPin = p1, apkScripts = apkScripts, setPin = p2, apkSet = apkSet,
        staged = staged, stateBad = stateBad, mounts = mounts, stage = stage,
        exists = { it == "$stage/data/guest_start.sh" || it == "$stage/oem/app/OneOSGuest/OneOSGuest.apk" },
        have = have, manifestSame = manifestSame, guardsText = { if (it == ng) guards else null },
        guarded = { if (it == "testset") setOf("services_patched.jar") else emptySet() },
        setNames = { if (it == "testset") set.names.toSet() else null },
        setById = { if (it == "testset") set else null },
        copyIs = copyIs,
    )

    @Test
    fun planOfAFixWithLiveParts() {
        val plan = LivePlan.plan(input())
        assertEquals(
            listOf(
                "S 8 stable ${java.util.Base64.getEncoder().encodeToString("Moto: fingerprint".toByteArray())}",
                "A soft 3 1",
                "F scripts guest_start.sh $n1 soft copy $stage/data/guest_start.sh",
                "F scripts guest_manager.apk $n2 app:com.fahadali.oneos.guest copy $stage/oem/app/OneOSGuest/OneOSGuest.apk",
                "F testset SystemUI_patched.apk $n4 systemui bind $stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk",
                "N oneos_switch.sh next it never changes while the system runs",
            ),
            plan.lines().dropLast(1),
        )
        assertTrue(plan.lines().last().startsWith("O prop systemui next "))
    }

    @Test
    fun aFileBoundTwiceIsOneFileWithAnFLinePerPlace() {
        val a1 = "$stage/rootfs/system/system_ext/priv-app/SystemUI/SystemUI.apk"
        val a2 = "$stage/rootfs/system_ext/priv-app/SystemUI/SystemUI.apk"
        val twice = LivePlan.mounts(
            listOf(mi("/local/tmp/oneos/SystemUI_patched.apk", a1), mi("/local/tmp/oneos/SystemUI_patched.apk", a2)).joinToString("\n"),
        )
        val h = hotfix(scripts = emptyMap(), live = HotfixLive(mapOf("testset" to mapOf("SystemUI_patched.apk" to "systemui")), emptyList(), emptyList()))
        val base = input(h)
        val seen = mutableListOf<LivePlan.Target>()
        val i = LivePlan.Input(
            envelope = base.envelope, versionCode = base.versionCode, gate = base.gate, session = base.session,
            scriptsPin = base.scriptsPin, apkScripts = base.apkScripts, setPin = base.setPin, apkSet = base.apkSet,
            staged = base.staged, stateBad = base.stateBad, mounts = twice, stage = stage, exists = base.exists,
            have = { _, _, _, t -> seen += t; null }, manifestSame = base.manifestSame, guardsText = base.guardsText,
            guarded = base.guarded, setNames = base.setNames, setById = base.setById,
        )
        val plan = LivePlan.plan(i)
        assertEquals(1, plan.files.size)
        assertEquals(listOf(a1, a2), seen.single().paths)
        assertEquals(
            listOf(
                "A systemui 1 0",
                "F testset SystemUI_patched.apk $n4 systemui bind $a1",
                "F testset SystemUI_patched.apk $n4 systemui bind $a2",
            ),
            plan.lines().drop(1),
        )
        // A manifest change at either place needs the soft restart, for the one file.
        val soft = LivePlan.plan(
            LivePlan.Input(
                envelope = base.envelope, versionCode = base.versionCode, gate = base.gate, session = base.session,
                scriptsPin = base.scriptsPin, apkScripts = base.apkScripts, setPin = base.setPin, apkSet = base.apkSet,
                staged = base.staged, stateBad = base.stateBad, mounts = twice, stage = stage, exists = base.exists,
                have = base.have, manifestSame = { _, _ -> false }, guardsText = base.guardsText,
                guarded = base.guarded, setNames = base.setNames, setById = base.setById,
            ),
        )
        assertEquals(listOf("A soft 1 0"), soft.lines().filter { it.startsWith("A ") })
        assertEquals(2, soft.lines().count { it.startsWith("F ") && it.split(' ')[4] == "soft" })
    }

    @Test
    fun theRestartIsTheHighestScopeOfTheLiveFiles() {
        val appOnly = hotfix(
            scripts = mapOf("guest_manager.apk" to f(n2)),
            setFiles = mapOf("Settings_patched.apk" to f(n4)),
            live = HotfixLive(
                mapOf(Hotfixes.SCRIPTS to mapOf("guest_manager.apk" to "app:com.fahadali.oneos.guest"), "testset" to mapOf("Settings_patched.apk" to "app:com.android.settings")),
                emptyList(), emptyList(),
            ),
        )
        val plan = LivePlan.plan(input(appOnly))
        assertEquals("app:com.android.settings,com.fahadali.oneos.guest", plan.scope.token)
        assertEquals("A app:com.android.settings,com.fahadali.oneos.guest 2 0", plan.lines()[1])
        // Nothing live: none, and the agent restarts nothing.
        val none = LivePlan.plan(input(hotfix(live = null)))
        assertEquals("A none 0 4", none.lines()[1])
    }

    @Test
    fun aCopyMadeFromAnotherFileIsForTheNextStart() {
        // One UI 9.5 sets stage their own OneOSGuest.apk, copied where guest_manager.apk's copy would be.
        val plan = LivePlan.plan(input(copyIs = { path, sha -> !(path.endsWith("/OneOSGuest.apk") && sha == b) }))
        assertEquals(listOf("guest_start.sh", "SystemUI_patched.apk"), plan.files.map { it.name })
        assertTrue(hasNext(plan, "guest_manager.apk", "its copy in this session is another file"))
    }

    @Test
    fun filesTheFixDoesNotApplyLiveAreForTheNextStart() {
        val plan = LivePlan.plan(input(hotfix(live = null)))
        assertTrue(plan.files.isEmpty())
        assertEquals(listOf("guest_start.sh", "guest_manager.apk", "oneos_switch.sh", "SystemUI_patched.apk"), plan.next.map { it.name })
        assertTrue(plan.ops.isEmpty())
    }

    @Test
    fun anApkWhoseManifestChangedNeedsTheSoftRestart() {
        val plan = LivePlan.plan(input(manifestSame = { _, _ -> false }))
        assertEquals(listOf("soft", "soft", "soft"), plan.files.map { it.scope.token })
    }

    @Test
    fun missingOrUnsoundBytesGoToTheNextStart() {
        val plan = LivePlan.plan(input(have = { name, _, _, _ -> if (name == "guest_start.sh") "the script does not parse" else null }))
        assertEquals(listOf("guest_manager.apk", "SystemUI_patched.apk"), plan.files.map { it.name })
        assertTrue(hasNext(plan, "guest_start.sh", "the script does not parse"))
    }

    private fun hasNext(plan: LivePlan.Plan, name: String, reason: String) = plan.next.any { it.name == name && it.reason == reason }

    @Test
    fun guardedJarOnlyWithMatchingGuards() {
        val setFiles = mapOf("services_patched.jar" to f(n1), "guards.txt" to f(ng))
        val live = HotfixLive(mapOf("testset" to mapOf("services_patched.jar" to "soft", "guards.txt" to "soft")), emptyList(), emptyList())
        val h = hotfix(scripts = emptyMap(), setFiles = setFiles, live = live)
        val matching = LivePlan.plan(input(h, guards = "$n1  services_patched.jar\n"))
        assertEquals(listOf("services_patched.jar"), matching.files.map { it.name })
        assertEquals("soft", matching.files.single().scope.token)
        assertTrue(hasNext(matching, "guards.txt", "it never changes while the system runs"))
        val stale = LivePlan.plan(input(h, guards = "$a  services_patched.jar\n"))
        assertTrue(stale.files.isEmpty())
        val missing = LivePlan.plan(input(h, guards = null))
        assertTrue(missing.files.isEmpty())
    }

    @Test
    fun alreadyStagedFilesAreLeftAlone() {
        val h = hotfix(scripts = mapOf("guest_start.sh" to f(a)), setFiles = emptyMap())
        val plan = LivePlan.plan(input(h))
        assertTrue(plan.files.isEmpty())
        assertTrue(plan.next.isEmpty())
    }

    private fun refused(reason: String, i: () -> LivePlan.Input) {
        try {
            LivePlan.plan(i())
            fail("expected a refusal mentioning '$reason'")
        } catch (e: IllegalArgumentException) {
            assertTrue("'${e.message}' should mention '$reason'", e.message.orEmpty().contains(reason))
        }
    }

    @Test
    fun theFixMustApplyToThisPhoneNow() {
        refused("no fix state") { input(gate = null) }
        refused("no launch record") { input(session = null) }
        refused("built-in files only") { input(gate = LiveGate(false, 50, 7, 6, emptySet(), optOut = true)) }
        refused("app build 221") { input(session = SessionRecord("0123456789abcdef", 221, "a36", "testimage", "testset")) }
        refused("hotfix is for app 222, this is 223") { input(versionCode = 223, session = SessionRecord("0123456789abcdef", 223, "a36", "testimage", "testset")) }
        refused("testing fixes") { input(hotfix(channel = "testing")) }
        refused("not newer than the staged") { input(hotfix(serial = 6)) }
        refused("older than the newest") { input(hotfix(serial = 8), gate = LiveGate(false, 50, 9, 6, emptySet(), false)) }
        refused("turned off on this phone") { input(gate = LiveGate(false, 50, 7, 6, setOf(8), false)) }
        refused("crash loop") { input(stateBad = mapOf(8L to "crash loop")) }
        refused("not rolled out") { input(hotfix(rollout = 10)) }
        refused("for a55 only") { input(hotfix(profiles = listOf("a55"))) }
        refused("another build") { input(hotfix(scriptsBase = "8".repeat(64))) }
        refused("cannot be changed by a hotfix") { input(hotfix(scripts = mapOf("host_installd.txt" to f(n1)))) }
        // A testing fix with testing on is fine.
        LivePlan.plan(input(hotfix(channel = "testing"), gate = LiveGate(true, 50, 7, 6, emptySet(), false)))
    }
}
