package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.InstalldTableFormat
import com.fahadali.oneos.core.model.PackageSet
import com.fahadali.oneos.core.model.PackageSets
import com.fahadali.oneos.core.model.PhoneProfile
import com.fahadali.oneos.core.model.Profiles
import com.fahadali.oneos.core.model.SessionEnv
import com.fahadali.oneos.core.model.ShaList
import com.fahadali.oneos.core.model.StageMarker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * oneos_root.sh and its launcher under dash and busybox ash (AA23), and mksh
 * when there is one (TestShell), against a
 * fake root folder (FakeRoot): the whole preparation, and the refusals, each
 * of which must leave the stage exactly as it was.
 */
@RunWith(ParallelMethods::class)
class StageScriptTest {
    private val shells = TestShell.available()

    private fun eachShell(script: ByteArray = Shipped.rootScript.readBytes(), block: (FakeRoot) -> Unit) {
        assumeTrue("no dash or busybox on this machine", shells.isNotEmpty())
        for (s in shells) {
            FakeRoot(s, script).use { fr ->
                try {
                    block(fr)
                } catch (e: AssertionError) {
                    throw AssertionError("[${s.name}] ${e.message}", e)
                }
            }
        }
    }

    /** Prepares a stage the way PrepareJob does, with small stand-ins for every file: [imageId] (default the profile's first) and its set. */
    // The profile's first image: the Find X9 Ultra IN build on the S Ultra since 0.4.51 (the CN build retired).
    private class Stager(
        val fr: FakeRoot,
        val profile: PhoneProfile = Profiles.S_ULTRA_8850,
        val imageId: String = profile.choices.first().imageId,
    ) {
        val set: PackageSet = PackageSets.byId(profile.choice(imageId)!!.packageSetId)!!
        val files: Map<String, ByteArray> = (RootScript.SCRIPTS + set.names).associateWith { n ->
            when (n) {
                "host_installd.txt" -> Shipped.installdFixture.readBytes()
                "guest_props.sh" -> "echo \"fake guest_props \$1\"\nexit \${FAKE_RC:-0}\n".toByteArray()
                else -> "$n stand-in\n".toByteArray()
            }
        }
        val raw = ByteArray(70_000) { (it % 251).toByte() }

        init {
            fr.env["ONEOS_TEST_RAW"] = "${raw.size} ${Hashes.sha256(raw)}"
        }

        val code = "4"

        fun begin(mode: String = "new", setId: String = set.id) = fr.run(RootScript.Verb.BEGIN, mode, profile.id, imageId, setId, code)

        fun receive(name: String, bytes: ByteArray = files.getValue(name), sha: String = Hashes.sha256(bytes), send: ByteArray = bytes) =
            fr.run(RootScript.Verb.RECEIVE, name, bytes.size.toString(), sha, stdin = send)

        fun receiveRaw() = fr.run(RootScript.Verb.RECEIVE, "system.raw", raw.size.toString(), Hashes.sha256(raw), stdin = raw)

        fun table(fingerprint: String = fr.props.getValue("ro.build.fingerprint")): FakeRoot.Run {
            val t = InstalldTableFormat.write(
                fingerprint, "/system/framework/framework.jar", Hashes.sha256(fr.frameworkJar),
                InstalldTableFormat.parseLegacy(Shipped.installdFixture.readText()),
            ).toByteArray()
            return fr.run(RootScript.Verb.TABLE, t.size.toString(), stdin = t)
        }

        fun env(text: String = SessionEnv.generate(profile)): FakeRoot.Run {
            val b = text.toByteArray()
            return fr.run(RootScript.Verb.ENV, b.size.toString(), stdin = b)
        }

        fun finish(setId: String = set.id) = fr.run(RootScript.Verb.FINISH, profile.id, imageId, setId, code)

        fun launch(
            mode: String = "session", hideGms: String = "0", code: String = this.code,
            heatCap: String = "1", secIms: String = "0", edmStub: String = "0", verboseBoot: String = "0",
            fullLogs: String? = null, shareFiles: String? = null,
        ) = fr.run(
            RootScript.Verb.LAUNCH, mode, code, "0123456789abcdef", hideGms, heatCap, secIms, edmStub, verboseBoot,
            *listOfNotNull(fullLogs ?: shareFiles?.let { "1" }, shareFiles).toTypedArray(),
        )

        fun prepare(mode: String = "new") {
            ok(begin(mode))
            for (n in files.keys) ok(receive(n))
            ok(receiveRaw())
            ok(table())
            ok(env())
            ok(finish())
        }

        fun ok(r: FakeRoot.Run) {
            assertEquals("expected success:\n$r", 0, r.exit)
            assertNotNull("no @@OK:\n$r", r.reply.ok)
        }
    }

    private fun refused(r: FakeRoot.Run, part: String) {
        assertEquals("expected a refusal:\n$r", RootScript.EXIT_REFUSED, r.exit)
        assertTrue("refusal '${r.reply.refused}' should mention '$part'\n$r", r.reply.refused.orEmpty().contains(part))
    }

    @Test
    fun fullPreparationThenLaunchChecksPass() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val stage = fr.stage
        // files.sha256: every script and set file, sha256sum layout, not system.raw.
        val sums = ShaList.parse(File(stage, "files.sha256").readText())
        assertTrue(sums.problems.isEmpty())
        assertEquals((RootScript.SCRIPTS + s.set.names).toSet(), sums.entries.keys)
        for ((n, b) in s.files) assertEquals(n, Hashes.sha256(b), sums.entries[n])
        // The marker is exactly what the app parses.
        val m = StageMarker.parse(File(stage, StageMarker.FILE_NAME).readText())
        assertNotNull(m)
        assertEquals(s.profile.id, m!!.profileId)
        assertEquals(s.imageId, m.imageId)
        assertEquals(s.set.id, m.setId)
        assertEquals(4, m.versionCode)
        // system.raw.id: size, sha256, identity.
        val id = File(stage, "system.raw.id").readText().trim().split(' ')
        assertEquals(listOf(s.raw.size.toString(), Hashes.sha256(s.raw)), id.take(2))
        assertEquals(3, id.size)
        // Modes: scripts and surfaceflinger executable, the rest 0644; stage and bin 0755.
        assertEquals("755", fr.mode(stage))
        assertEquals("755", fr.mode(File(stage, "bin")))
        assertEquals("755", fr.mode(File(stage, "oneos_switch.sh")))
        assertEquals("755", fr.mode(File(stage, "surfaceflinger_patched")))
        assertEquals("644", fr.mode(File(stage, "services_patched.jar")))
        assertEquals("644", fr.mode(File(stage, "session.env")))
        assertFalse(File(stage, "incoming/plan").exists())
        assertEquals(SessionEnv.generate(s.profile), File(stage, "session.env").readText())
        // Launch: every check passes, then the test root refuses before anything starts.
        val l = s.launch()
        refused(l, "test root: every launch check passed")
        assertEquals(SessionEnv.generate(s.profile), File(stage, "session.env").readText())
        assertFalse(File(stage, "session/current.json").exists())
        assertFalse(File(stage, "takeover_app.log").exists())
    }

    @Test
    fun launchSpaceThresholdFollowsStagedData() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val gib = 1024L * 1024L * 1024L
        fr.freeBytes(6L * gib - 4096L)
        refused(s.launch(), "less than 6 GiB free on /data")
        fr.freeBytes(6L * gib)
        refused(s.launch(), "test root: every launch check passed")

        val sysDir = File(fr.stage, "data/system").apply { mkdirs() }
        val pkgFile = File(sysDir, "packages.xml")
        val realPkg = File(fr.root, "real_packages.xml").apply { writeText("<packages/>\n") }
        java.nio.file.Files.createSymbolicLink(pkgFile.toPath(), realPkg.toPath())
        fr.freeBytes(2L * gib)
        refused(s.launch(), "less than 6 GiB free on /data")
        java.nio.file.Files.delete(pkgFile.toPath())

        pkgFile.writeText("<packages/>\n")
        fr.freeBytes(2L * gib - 4096L)
        refused(s.launch(), "less than 2 GiB free on /data")
        fr.freeBytes(2L * gib)
        refused(s.launch(), "test root: every launch check passed")
    }

    @Test
    fun foldProfileGetsItsGridAndFoldSettings() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val s = Stager(fr, Profiles.F8U)
        s.prepare()
        assertTrue(File(fr.stage, "OneOSWallpapersFoldGrid.apk").isFile)
        refused(s.launch("dry"), "test root")
        // The S Ultra's settings are refused for the Fold profile.
        ok(s.begin("keep"))
        val bar = SessionEnv.generate(Profiles.F8U).replace("ONEOS_GUEST_FORM=fold", "ONEOS_GUEST_FORM=phone")
        refused(s.env(bar), "ONEOS_GUEST_FORM=phone")
    }

    @Test
    fun launchRefusesWhatChangedAfterPreparing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        File(fr.stage, "art_payload.img").appendText("x")
        refused(s.launch(), "art_payload.img changed")
        File(fr.stage, "art_payload.img").writeBytes(s.files.getValue("art_payload.img"))
        // A leftover the scripts would bind (another system's jar; the IN set has its own framework_patched.jar).
        File(fr.stage, "oneos-telephony.jar").writeText("old")
        refused(s.launch(), "oneos-telephony.jar")
        File(fr.stage, "oneos-telephony.jar").delete()
        // Another app build, another phone, a lock-free but drained battery, the old switcher, no keys.
        refused(s.launch(code = "5"), "prepare again")
        fr.props["ro.product.device"] = "pa3q"
        fr.writeProps()
        refused(s.launch(), "codename pa3q")
        fr.props["ro.product.device"] = "m3q"
        fr.writeProps()
        fr.battery("12", "Discharging", "300")
        refused(s.launch(), "battery")
        fr.battery("12", "Charging", "300")
        File(fr.root, "old_switcher").writeText("")
        refused(s.launch(), "old switcher")
        File(fr.root, "old_switcher").delete()
        File(fr.root, "no_keys").writeText("")
        refused(s.launch(), "Volume Up")
        File(fr.root, "no_keys").delete()
        // An unfinished session must be restored first.
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        refused(s.launch(), "restore One UI's settings")
        File(fr.stage, "persist_session.active").delete()
        // A One UI update: another fingerprint than the table's.
        fr.props["ro.build.fingerprint"] = "samsung/m3qxxx/m3q:17/NEWER:user/release-keys"
        fr.writeProps()
        refused(s.launch(), "not for this One UI build")
    }

    @Test
    fun appDataIsolationIsNotABridge() = eachShell { fr ->
        // The root script runs in the app's mount namespace, where Android's app
        // data isolation puts tmpfs on /data/data, /data/user and /data/user_de.
        // 0.3.0 on the Fold refused a cleanly rebooted phone with "still bridged".
        val s = Stager(fr)
        s.prepare()
        fr.mountinfo(emptyList(), self = listOf("data", "user", "user_de").map { "${fr.root.path}/data/$it" })
        ok(s.begin("keep"))
        // The same mounts in init's table are a real bridge.
        fr.mountinfo(listOf("${fr.root.path}/data/user"))
        refused(s.begin("keep"), "still bridged")
    }

    @Test
    fun refusalsChangeNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val before = fr.snapshot()
        // Something mounted in the stage (a running session).
        fr.mountinfo(listOf("${fr.stage.path}/rootfs"))
        refused(s.begin("keep"), "mounted in the stage")
        refused(s.launch(), "mounted in the stage")
        // A host /data tree still bridged.
        fr.mountinfo(listOf("${fr.root.path}/data/app"))
        refused(s.begin("keep"), "still bridged")
        // The image on a loop device.
        fr.mountinfo(emptyList())
        File(fr.root, "sys/block/loop0/loop/backing_file").writeText("${fr.stage.path}/system.raw\n")
        refused(s.begin("keep"), "loop device")
        File(fr.root, "sys/block/loop0/loop/backing_file").delete()
        // Unknown session.env keys and the ones that would turn the way back off.
        assertEquals(before, fr.snapshot())
        ok(s.begin("keep"))
        val good = SessionEnv.generate(s.profile)
        for (bad in listOf(
            good + "ONEOS_RETURN_MAX=0\n",
            good + "ONEOS_RETURN_KEYS=0\n",
            good + "ONEOS_TUNNEL_SERVER=1.2.3.4\n",
            good + "ONEOS_SOMETHING=1\n",
            good.replace("ONEOS_LOGCAT=1\n", ""),
            good + "ONEOS_RECORD=0\n",
            good.replace("ONEOS_PROFILE=s-ultra-8850", "ONEOS_PROFILE=f8u"),
            good.replace("\n", "\r\n"),
            good.removeSuffix("\n"),
            good + "ONEOS_APP=1; reboot\n",
        )) {
            val r = s.env(bad)
            assertEquals("should refuse:\n$bad\n$r", RootScript.EXIT_REFUSED, r.exit)
            assertFalse(File(fr.stage, "incoming/session.env.part").exists())
        }
        // An installd table for another One UI build.
        ok(s.receive("host_installd.txt"))
        refused(s.table("samsung/other/m3q:17/X:user/release-keys"), "not for this One UI build")
        // A file that is not in the set, and one that is too short or wrong.
        // 0.4.24: framework_patched.jar is a Pixel set file now; a name no set carries.
        assertTrue(RootScript.problems(RootScript.Verb.RECEIVE, listOf("framework_other_patched.jar", "1", "a".repeat(64))).isNotEmpty())
        refused(s.receive("OneOSWallpapersFoldGrid.apk", "x".toByteArray()), "not a file of x9u-in-1105-sultra")
        val b = s.files.getValue("art_payload.img")
        refused(s.receive("art_payload.img", b, send = b.copyOf(b.size - 3)), "arrived with")
        assertFalse(File(fr.stage, "incoming/art_payload.img.part").exists())
        refused(s.receive("art_payload.img", b, sha = Hashes.sha256("other")), "does not match its SHA-256")
        assertFalse(File(fr.stage, "incoming/art_payload.img.part").exists())
        refused(fr.run(RootScript.Verb.RECEIVE, "system.raw", "5", "a".repeat(64), stdin = "abcde".toByteArray()), "not the coloros17-findx9u-in-1105 image")
        // finish before everything arrived.
        refused(s.finish(), "was not received")
    }

    private fun ok(r: FakeRoot.Run) {
        assertEquals("expected success:\n$r", 0, r.exit)
    }

    /** An old stage as begin aside leaves it: a ColorOS install with guest data and a marker. */
    private fun oldStage(fr: FakeRoot, name: String, image: String = "coloros17-findn6"): File {
        val d = File(fr.root, "data/local/tmp/$name")
        File(d, "data/system").mkdirs()
        File(d, "data/system/packages.xml").writeText("<packages/>")
        File(d, "system.raw").writeBytes(ByteArray(9000) { 1 })
        File(d, ".oneos_stage").writeText(StageMarker(4, "f8u", image, "n6-f8u", 1792000000L).toJson())
        return d
    }

    @Test
    fun oldStagesAreListedWithTheirImageAndState() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        oldStage(fr, "oneos.old-1792000000")
        File(fr.root, "data/local/tmp/oneos.old-1792000001-77").mkdirs()
        File(fr.root, "data/local/tmp/oneos.other").mkdirs() // not ours: never listed
        File(fr.root, "data/local/tmp/oneos_logs").mkdirs()
        val r = fr.run(RootScript.Verb.OLD_LIST)
        ok(r)
        val rows = r.reply.results.filter { it.startsWith("old ") }.map { it.split(" ") }.associateBy { it[1] }
        assertEquals(setOf("oneos.old-1792000000", "oneos.old-1792000001-77"), rows.keys)
        val a = rows.getValue("oneos.old-1792000000")
        assertEquals(listOf("coloros17-findn6", "1", "0"), a.subList(3, 6))
        assertTrue(a[2].toLong() > 0)
        assertEquals(listOf("unknown", "0", "0"), rows.getValue("oneos.old-1792000001-77").subList(3, 6))
    }

    @Test
    fun purgeRefusesEveryUnsafeCaseAndChangesNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val old = oldStage(fr, "oneos.old-1792000000")
        val name = old.name
        var before = fr.snapshot()
        fun purgeRefused(part: String) {
            refused(fr.run(RootScript.Verb.PURGE, name), part)
            assertEquals(before, fr.snapshot())
        }
        // Mounted under it: in init's table, only in another process's table, or a table root cannot read.
        fr.mountinfo(listOf("${old.path}/data"))
        purgeRefused("mounted")
        fr.mountinfo(emptyList())
        val other = File(fr.root, "proc/4242").apply { mkdirs() }
        File(other, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n31 22 0:41 / ${old.path}/data/user rw - f2fs /dev/x rw\n")
        purgeRefused("mounted")
        File(other, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n")
        FakeRoot.exec(listOf("chmod", "000", File(other, "mountinfo").path))
        purgeRefused("unreadable")
        FakeRoot.exec(listOf("chmod", "644", File(other, "mountinfo").path))
        // A loop device on its image.
        File(fr.root, "sys/block/loop0/loop/backing_file").writeText("${old.path}/system.raw\n")
        purgeRefused("loop device")
        File(fr.root, "sys/block/loop0/loop/backing_file").delete()
        // A host /data tree still bridged.
        fr.mountinfo(listOf("${fr.root.path}/data/app"))
        purgeRefused("still bridged")
        fr.mountinfo(emptyList())
        // A session of this boot.
        File(old, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        before = fr.snapshot()
        purgeRefused("this boot")
        File(old, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        val before2 = fr.snapshot()
        // A link with an old stage's name, and a name that is not there.
        val link = File(fr.root, "data/local/tmp/oneos.old-1792000005")
        java.nio.file.Files.createSymbolicLink(link.toPath(), fr.stage.toPath())
        refused(fr.run(RootScript.Verb.PURGE, link.name), "root-owned folder")
        refused(fr.run(RootScript.Verb.PURGE, "oneos.old-1792000009"), "root-owned folder")
        refused(fr.run(RootScript.Verb.PURGE, "lineage_stage.old-1792000009"), "root-owned folder")
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
        link.delete()
        assertEquals(before2, fr.snapshot())
    }

    @Test
    fun purgeDeletesOnlyThatOldStage() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val keep = oldStage(fr, "oneos.old-1792000000")
        val gone = oldStage(fr, "oneos.old-1792000100-12")
        File(gone, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        // 0.4.13: a session earlier in this boot that returned in place leaves the return watcher's
        // record; that alone does not keep it (nothing mounted, no loop device, nothing bridged).
        File(gone, "return_keys").mkdirs()
        File(gone, "return_keys/boot").writeText("11111111-2222-3333-4444-555555555555\n")
        // A link inside points at the active stage: deleting must not follow it.
        java.nio.file.Files.createSymbolicLink(File(gone, "data/stage_link").toPath(), fr.stage.toPath())
        val stageBefore = FakeRoot.exec(listOf("find", fr.stage.path, "-printf", "%P %y %s\\n")).lines().sorted()
        val r = fr.run(RootScript.Verb.PURGE, gone.name)
        ok(r)
        assertTrue(r.toString(), r.reply.results.any { it.startsWith("purged ${gone.name} ") })
        assertFalse(gone.exists())
        assertTrue(File(keep, "data/system/packages.xml").isFile)
        assertEquals(stageBefore, FakeRoot.exec(listOf("find", fr.stage.path, "-printf", "%P %y %s\\n")).lines().sorted())
        // No trash left behind; a trash folder from an interrupted purge can be finished.
        val tmp = File(fr.root, "data/local/tmp")
        assertTrue(tmp.list()!!.none { it.startsWith("oneos.trash-") })
        val trash = File(tmp, "oneos.trash-1792000200").apply { File(this, "x").mkdirs() }
        ok(fr.run(RootScript.Verb.PURGE, trash.name))
        assertFalse(trash.exists())
    }

    /** 0.4.25: remove deletes the stage, every copy, the log capture and the helper files, and nothing else. */
    @Test
    fun removeDeletesEverythingOursAndNothingElse() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val tmp = File(fr.root, "data/local/tmp")
        val a = oldStage(fr, "oneos.old-1792000000")
        oldStage(fr, "oneos.old-1792000100-12")
        File(tmp, "oneos.trash-1792000200").apply { File(this, "x").mkdirs() }
        File(tmp, "oneos_logs/head").mkdirs()
        File(tmp, "oneos_logs/boot.log").writeText("log\n")
        val helpers = listOf("adb_watchdog.sh", "adb_watchdog.log", "ims_watchdog.sh", "ims_watchdog.log", "ui_activator.log", "restore_app.log")
        for (h in helpers) File(tmp, h).writeText("x\n")
        // Not ours: kept, also through links inside what is deleted.
        val tunnel = File(tmp, "oneos_tunnel").apply { mkdirs(); File(this, "key").writeText("k\n") }
        File(tmp, "oneos.other").mkdirs()
        File(tmp, "lineage_backups/b").mkdirs()
        File(tmp, "notes.txt").writeText("n\n")
        java.nio.file.Files.createSymbolicLink(File(fr.stage, "tunnel_link").toPath(), tunnel.toPath())
        java.nio.file.Files.createSymbolicLink(File(a, "data/tunnel_link").toPath(), tunnel.toPath())

        val r = fr.run(RootScript.Verb.REMOVE)
        ok(r)
        assertTrue(r.toString(), r.reply.results.any { it.startsWith("removed ") })
        assertFalse(fr.stage.exists())
        assertEquals(
            setOf("oneos_tunnel", "oneos.other", "lineage_backups", "notes.txt"),
            tmp.list()!!.toSet(),
        )
        assertEquals("k\n", File(tunnel, "key").readText())
        assertTrue(File(tmp, "lineage_backups/b").isDirectory)
    }

    @Test
    fun keepFilesRecordsOnlyIdenticalStageFilesAndFinishStillChecksThem() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        fun list(entries: Map<String, ByteArray>) = entries.entries.joinToString("") { (n, b) -> "${Hashes.sha256(b)}  $n\n" }.toByteArray()
        fun keepFiles(b: ByteArray) = fr.run(RootScript.Verb.KEEP_FILES, b.size.toString(), stdin = b)
        fun kept(r: FakeRoot.Run) = r.reply.results.filter { it.startsWith("kept ") }.map { it.removePrefix("kept ") }.toSet()
        fun keepRaw() = fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw))

        // An untouched stage: every file kept, nothing sent again, finish passes.
        s.ok(s.begin("keep"))
        val all = keepFiles(list(s.files))
        s.ok(all)
        assertEquals(s.files.keys, kept(all))
        s.ok(keepRaw()); s.ok(s.table()); s.ok(s.env()); s.ok(s.finish())

        // A file changed since: not kept, and finish refuses until it is received again.
        s.ok(s.begin("keep"))
        val changed = s.files.keys.first { !it.endsWith(".sh") && it != "host_installd.txt" }
        File(fr.stage, changed).writeText("changed since\n")
        val r = keepFiles(list(s.files))
        s.ok(r)
        assertEquals(s.files.keys - changed, kept(r))
        s.ok(keepRaw()); s.ok(s.table()); s.ok(s.env())
        refused(s.finish(), "$changed was not received")
        s.ok(s.receive(changed))
        s.ok(s.finish())

        // Only the plan's own names, as sha256sum lines.
        s.ok(s.begin("keep"))
        refused(keepFiles("${"a".repeat(64)}  ../x.jar\n".toByteArray()), "names")
        refused(keepFiles("${"a".repeat(64)}  not_in_this_set.jar\n".toByteArray()), "is not a file of")
        refused(keepFiles("nothex  ${s.files.keys.first()}\n".toByteArray()), "sha256sum lines")
        assertTrue(RootScript.problems(RootScript.Verb.KEEP_FILES, listOf("99999999999999999999")).isNotEmpty())
    }

    @Test
    fun selfUpdateTakesOnlyTheAppsCheckedDownload() = eachShell { fr ->
        val apk = "PK\u0003\u0004 not really an APK\n".repeat(100).toByteArray()
        val sha = Hashes.sha256(apk)
        val n = apk.size.toString()
        // Before any prepare: no stage at all. The launcher installs the script like begin.
        refused(fr.run(RootScript.Verb.SELFUPDATE, n, sha, "58"), "not in the app's files")
        assertTrue(File(fr.stage, "bin/oneos_root.sh").isFile)
        val src = File(fr.root, "data/user/0/com.fahadali.oneos/files/oneos-update/OneOS.apk").apply { parentFile.mkdirs(); writeBytes(apk) }
        refused(fr.run(RootScript.Verb.SELFUPDATE, (apk.size + 1).toString(), sha, "58"), "of ${apk.size + 1} bytes")
        refused(fr.run(RootScript.Verb.SELFUPDATE, n, "0".repeat(64), "58"), "SHA-256")
        assertFalse(File(fr.stage, "update/OneOS-58.apk").exists())
        // Everything checked: the test root stops before pm.
        refused(fr.run(RootScript.Verb.SELFUPDATE, n, sha, "58"), "test root: the update was checked")
        assertEquals(sha, Hashes.sha256(File(fr.stage, "update/OneOS-58.apk").readBytes()))
        // A link instead of the download is refused.
        src.delete()
        java.nio.file.Files.createSymbolicLink(src.toPath(), File(fr.root, "data/local/tmp/oneos/bin/oneos_root.sh").toPath())
        refused(fr.run(RootScript.Verb.SELFUPDATE, n, sha, "58"), "not in the app's files")
        assertTrue(RootScript.problems(RootScript.Verb.SELFUPDATE, listOf(n, sha, "../x")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.SELFUPDATE, listOf(n, sha)).isNotEmpty())
    }

    @Test
    fun removeRefusesEveryUnsafeCaseAndChangesNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val tmp = File(fr.root, "data/local/tmp")
        val old = oldStage(fr, "oneos.old-1792000000")
        File(tmp, "oneos_logs").mkdirs()
        val before = fr.snapshot()
        fun removeRefused(part: String) {
            refused(fr.run(RootScript.Verb.REMOVE), part)
            assertEquals(before, fr.snapshot())
        }
        // Mounted in the stage, in a copy or in the log folder.
        fr.mountinfo(listOf("${fr.stage.path}/rootfs"))
        removeRefused("mounted")
        fr.mountinfo(listOf("${old.path}/data"))
        removeRefused("mounted")
        fr.mountinfo(listOf("${tmp.path}/oneos_logs/x"))
        removeRefused("mounted")
        fr.mountinfo(emptyList())
        // A loop device on the staged image.
        File(fr.root, "sys/block/loop0/loop/backing_file").writeText("${fr.stage.path}/system.raw\n")
        removeRefused("loop device")
        File(fr.root, "sys/block/loop0/loop/backing_file").delete()
        // A host /data tree still bridged.
        fr.mountinfo(listOf("${fr.root.path}/data/app"))
        removeRefused("still bridged")
        fr.mountinfo(emptyList())
        // A session running now, or one that never returned.
        File(fr.stage, "guest_props.boot").writeText("11111111-2222-3333-4444-555555555555\n")
        refused(fr.run(RootScript.Verb.REMOVE), "session running")
        File(fr.stage, "guest_props.boot").delete()
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        refused(fr.run(RootScript.Verb.REMOVE), "never returned")
        File(fr.stage, "persist_session.active").delete()
        assertEquals(before, fr.snapshot())
        // No arguments.
        assertTrue(RootScript.problems(RootScript.Verb.REMOVE, listOf("x")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.REMOVE, emptyList()))
    }

    private fun stageFiles(fr: FakeRoot) =
        FakeRoot.exec(listOf("find", fr.stage.path, "-printf", "%P %y\\n")).lines().filter { it.isNotBlank() && !it.startsWith(" ") }.sorted()

    /** 0.5.09: remove-system deletes the system set up now and leaves a stage with only the root script. */
    @Test
    fun removeSystemDeletesOnlyTheSystemSetUpNow() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val old = oldStage(fr, "oneos.old-1792000000")
        val tmp = File(fr.root, "data/local/tmp")
        File(tmp, "oneos_logs").mkdirs()
        File(tmp, "oneos_logs/boot.log").writeText("log\n")
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
        val r = fr.run(RootScript.Verb.REMOVE_SYSTEM)
        ok(r)
        assertTrue(r.toString(), r.reply.results.any { it.startsWith("purged ") })
        assertEquals(listOf("bin d", "bin/oneos_root.sh f"), stageFiles(fr))
        assertFalse(File(fr.stage, ".oneos_stage").exists())
        assertFalse(File(fr.stage, "data").exists())
        assertTrue(File(old, "data/system/packages.xml").isFile)
        assertEquals("log\n", File(tmp, "oneos_logs/boot.log").readText())
        assertEquals(setOf("oneos", "oneos.old-1792000000", "oneos_logs"), tmp.list()!!.filter { !it.startsWith("oneos.trash") }.toSet())
    }

    @Test
    fun removeSystemRefusesEveryUnsafeCaseAndChangesNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        oldStage(fr, "oneos.old-1792000000")
        val before = fr.snapshot()
        fun refusedUnchanged(part: String) {
            refused(fr.run(RootScript.Verb.REMOVE_SYSTEM), part)
            assertEquals(before, fr.snapshot())
        }
        val boot = "11111111-2222-3333-4444-555555555555"
        // Running now.
        File(fr.stage, "guest_props.boot").writeText("$boot\n")
        val running = fr.snapshot()
        refused(fr.run(RootScript.Verb.REMOVE_SYSTEM), "session")
        assertEquals(running, fr.snapshot())
        File(fr.stage, "guest_props.boot").delete()
        // Never returned.
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        val never = fr.snapshot()
        refused(fr.run(RootScript.Verb.REMOVE_SYSTEM), "never returned")
        assertEquals(never, fr.snapshot())
        File(fr.stage, "persist_session.active").delete()
        // Ran since the phone started (this boot's id in the record, nothing running).
        File(fr.stage, "guest_props.boot").writeText("boot=$boot\n")
        val ran = fr.snapshot()
        refused(fr.run(RootScript.Verb.REMOVE_SYSTEM), "restart the phone")
        assertEquals(ran, fr.snapshot())
        File(fr.stage, "guest_props.boot").delete()
        // Mounted.
        fr.mountinfo(listOf("${fr.stage.path}/rootfs"))
        refusedUnchanged("mounted")
        fr.mountinfo(emptyList())
        // No marker: no system is set up.
        File(fr.stage, ".oneos_stage").delete()
        val noMarker = fr.snapshot()
        refused(fr.run(RootScript.Verb.REMOVE_SYSTEM), "no system is set up")
        assertEquals(noMarker, fr.snapshot())
        assertTrue(RootScript.problems(RootScript.Verb.REMOVE_SYSTEM, listOf("x")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.REMOVE_SYSTEM, emptyList()))
    }

    /** 0.5.09: reset-data deletes only the stage's data folder; the system stays set up and starts like new. */
    @Test
    fun resetDataDeletesOnlyTheStagesData() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val old = oldStage(fr, "oneos.old-1792000000")
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("<packages/>")
        val outside = File(fr.stage, "bin/oneos_root.sh").readBytes()
        val r = fr.run(RootScript.Verb.RESET_DATA)
        ok(r)
        assertTrue(r.toString(), r.reply.results.any { it.startsWith("purged ") && !it.startsWith("purged none") })
        assertFalse(File(fr.stage, "data").exists())
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
        assertArrayEquals(outside, File(fr.stage, "bin/oneos_root.sh").readBytes())
        assertTrue(File(old, "data/system/packages.xml").isFile)
        // No data folder: nothing to remove.
        val again = fr.run(RootScript.Verb.RESET_DATA)
        ok(again)
        assertTrue(again.toString(), again.reply.results.contains("purged none 0"))
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
    }

    @Test
    fun resetDataRefusesAndChangesNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("<packages/>")
        val before = fr.snapshot()
        File(fr.stage, "guest_props.boot").writeText("11111111-2222-3333-4444-555555555555\n")
        refused(fr.run(RootScript.Verb.RESET_DATA), "session")
        File(fr.stage, "guest_props.boot").delete()
        assertEquals(before, fr.snapshot())
        // data is a link: refused, and where it points is untouched.
        val target = File(fr.root, "data/local/tmp/oneos_target").apply { mkdirs(); File(this, "keep").writeText("k\n") }
        File(fr.stage, "data").deleteRecursively()
        java.nio.file.Files.createSymbolicLink(File(fr.stage, "data").toPath(), target.toPath())
        refused(fr.run(RootScript.Verb.RESET_DATA), "link")
        assertEquals("k\n", File(target, "keep").readText())
        assertTrue(java.nio.file.Files.isSymbolicLink(File(fr.stage, "data").toPath()))
        assertTrue(RootScript.problems(RootScript.Verb.RESET_DATA, listOf("x")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.RESET_DATA, emptyList()))
    }

    /** 0.4.10: restore puts a set-aside stage back and keeps the one set up now as another old copy. */
    @Test
    fun restoreSwapsTheStageWithASetAsideCopy() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val markerBefore = File(fr.stage, ".oneos_stage").readText()
        val old = oldStage(fr, "oneos.old-1792000000", image = Images.ID_PIXEL_YOGI)
        File(old, "bin").mkdirs()
        FakeRoot.exec(listOf("chmod", "755", old.path, File(old, "bin").path))
        val oldMarker = File(old, ".oneos_stage").readText()
        // A session earlier in this boot that returned does not stop it (purge would refuse it).
        File(fr.stage, "return_keys").mkdirs()
        File(fr.stage, "return_keys/boot").writeText("11111111-2222-3333-4444-555555555555\n")
        val r = fr.run(RootScript.Verb.RESTORE, old.name)
        ok(r)
        val aside = OldStages.setAsideBy(r.reply.results, old.name)
        assertTrue(r.toString(), aside != null && aside.startsWith("oneos.old-"))
        assertEquals(oldMarker, File(fr.stage, ".oneos_stage").readText())
        assertTrue(File(fr.stage, "data/system/packages.xml").isFile)
        assertFalse(old.exists())
        assertEquals(markerBefore, File(fr.root, "data/local/tmp/$aside/.oneos_stage").readText())
        // And back the same way.
        ok(fr.run(RootScript.Verb.RESTORE, aside!!))
        assertEquals(markerBefore, File(fr.stage, ".oneos_stage").readText())
    }

    @Test
    fun restoreRefusesEveryUnsafeCaseAndChangesNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val old = oldStage(fr, "oneos.old-1792000000")
        File(old, "bin").mkdirs()
        FakeRoot.exec(listOf("chmod", "755", old.path, File(old, "bin").path))
        var before = fr.snapshot()
        fun restoreRefused(name: String, part: String) {
            refused(fr.run(RootScript.Verb.RESTORE, name), part)
            assertEquals(before, fr.snapshot())
        }
        // Mounted under the copy or under the stage.
        fr.mountinfo(listOf("${old.path}/data"))
        restoreRefused(old.name, "mounted")
        fr.mountinfo(listOf("${fr.stage.path}/rootfs"))
        restoreRefused(old.name, "mounted")
        fr.mountinfo(emptyList())
        // A loop device on a file in either.
        File(fr.root, "sys/block/loop0/loop/backing_file").writeText("${fr.stage.path}/system.raw\n")
        restoreRefused(old.name, "loop device")
        File(fr.root, "sys/block/loop0/loop/backing_file").delete()
        // A host /data tree still bridged.
        fr.mountinfo(listOf("${fr.root.path}/data/app"))
        restoreRefused(old.name, "still bridged")
        fr.mountinfo(emptyList())
        // A session that never returned, in the copy or in the stage; one running now.
        File(old, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        before = fr.snapshot()
        restoreRefused(old.name, "never returned")
        File(old, "persist_session.active").delete()
        File(fr.stage, "guest_props.boot").writeText("11111111-2222-3333-4444-555555555555")
        before = fr.snapshot()
        restoreRefused(old.name, "session running")
        File(fr.stage, "guest_props.boot").delete()
        before = fr.snapshot()
        // Not a set-aside copy: a stopped delete, a folder without a marker, a name that is not there.
        val trash = File(fr.root, "data/local/tmp/oneos.trash-1792000200").apply { mkdirs() }
        before = fr.snapshot()
        assertTrue(RootScript.problems(RootScript.Verb.RESTORE, listOf(trash.name)).isNotEmpty())
        File(old, "bin").delete()
        before = fr.snapshot()
        restoreRefused(old.name, "no bin folder")
        File(old, "bin").mkdirs()
        FakeRoot.exec(listOf("chmod", "775", File(old, "bin").path))
        before = fr.snapshot()
        restoreRefused(old.name, "writable by others")
        FakeRoot.exec(listOf("chmod", "755", File(old, "bin").path))
        File(old, ".oneos_stage").delete()
        before = fr.snapshot()
        restoreRefused(old.name, "no stage marker")
        restoreRefused("oneos.old-1792000009", "no stage marker")
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
    }

    @Test
    fun purgeTakesOnlyOldStageNames() {
        for (bad in listOf(
            "oneos", "oneos.old-", "oneos.old-x", "oneos.old-1/..", "../oneos.old-1", "/data/local/tmp/oneos.old-1",
            "oneos.old-1-", "oneos.old-1-2-3", "oneos.new-1", "oneos_logs", "oneos.old-1.x",
            "lineage_stage", "lineage_stage.old-", "lineage_stage.old-x", "lineage_stage.old-1/..", "../lineage_stage.old-1",
            "/data/local/tmp/lineage_stage.old-1", "lineage_stage.old-1-", "lineage_stage.old-1-2-3", "lineage_stage.new-1",
        )) {
            assertTrue(bad, RootScript.problems(RootScript.Verb.PURGE, listOf(bad)).isNotEmpty())
        }
        // Their names up to 0.3.6 too, until the script renames them.
        for (good in listOf(
            "oneos.old-1792758413", "oneos.old-1792758413-4242", "oneos.trash-1792758413",
            "lineage_stage.old-1792758413", "lineage_stage.old-1792758413-4242", "lineage_stage.trash-1792758413",
        )) {
            assertEquals(good, emptyList<String>(), RootScript.problems(RootScript.Verb.PURGE, listOf(good)))
        }
        assertTrue(RootScript.problems(RootScript.Verb.PURGE, emptyList()).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.OLD_LIST, listOf("x")).isNotEmpty())
    }

    @Test
    fun foreignWorldWritableStageIsMovedAsideNeverDeleted() = eachShell { fr ->
        // OneLineage's stage on the S26 Ultra, at its own path (lineage_stage): 0777, its
        // own scripts, a LineageOS guest. The first verb renames it to the OneOS stage.
        val st = fr.legacy.apply { mkdirs() }
        File(st, "switch_to_lineage.sh").writeText("old")
        File(st, "7zz").writeText("tool")
        File(st, "data/system").mkdirs()
        File(st, "data/system/packages.xml").writeText("<packages><package name=\"org.lineageos.updater\"/></packages>")
        File(st, "persist_session.active").writeText("format=1\n")
        FakeRoot.exec(listOf("chmod", "0777", st.path))
        val s = Stager(fr)
        refused(s.begin("new"), "not empty")
        assertFalse(fr.legacy.exists())
        assertEquals("old", File(fr.stage, "switch_to_lineage.sh").readText())
        refused(s.begin("keep"), "LineageOS")
        val r = s.begin("aside")
        ok(r)
        val moved = fr.root.resolve("data/local/tmp").listFiles()!!.single { it.name.startsWith("oneos.old-") }
        assertEquals("tool", File(moved, "7zz").readText())
        assertTrue(File(moved, "data/system/packages.xml").isFile)
        assertTrue(File(moved, "persist_session.active").isFile)
        // The new stage holds only the root script, its plan and nothing of the old one.
        assertEquals(listOf("bin", "incoming"), fr.stage.list()!!.sorted())
        assertEquals(fr.scriptSha, Hashes.sha256(File(fr.stage, "bin/oneos_root.sh")))
        assertEquals("755", fr.mode(fr.stage))
        // And it prepares.
        for (n in s.files.keys) ok(s.receive(n))
        ok(s.receiveRaw())
        ok(s.table())
        ok(s.env())
        ok(s.finish())
    }

    @Test
    fun keepAdoptsAColorOsStageAndMovesLeftoversToTheAttic() = eachShell { fr ->
        // The owner's Fold: a stage scripts/deploy-phone.sh made (no marker), a ColorOS guest, the N6 image.
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val s = Stager(fr, Profiles.F8U)
        val st = fr.stage.apply { mkdirs() }
        File(st, "data/system").mkdirs()
        File(st, "data/system/packages.xml").writeText("com.oplus.launcher com.coloros.gallery3d")
        File(st, "data/takeover.log").writeText("guest log")
        File(st, "system.raw").writeBytes(s.raw)
        File(st, "miui-services_patched.jar").writeText("old run") // 0.4.37: the N6 set has its own framework_patched.jar
        File(st, "tethering_payload.img").writeText("never mounted")
        File(st, "auto_return.log").writeText("old session\n")
        File(st, "persist_session.active").writeText("format=2\nboot_id=x\n")
        File(st, "persist_props.snapshot").writeText("persist.sys.locale=en-US\n")
        ok(s.begin("keep"))
        // Another stage's persist snapshot is never trusted: in the attic, not deleted.
        assertFalse(File(st, "persist_session.active").exists())
        val attic = File(st, "attic").listFiles()!!.single()
        assertTrue(File(attic, "persist_props.snapshot").isFile)
        // Image already on the phone: root hashes it, the .gz is skipped.
        val kr = fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw))
        ok(kr)
        for (n in s.files.keys) ok(s.receive(n))
        ok(s.table())
        ok(s.env())
        ok(s.finish())
        // Guest data untouched; leftovers the scripts would bind are in the attic; logs stay.
        assertEquals("guest log", File(st, "data/takeover.log").readText())
        assertFalse(File(st, "miui-services_patched.jar").exists())
        assertFalse(File(st, "tethering_payload.img").exists())
        assertTrue(File(st, "auto_return.log").isFile)
        val attics = File(st, "attic").walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertTrue(attics.containsAll(listOf("miui-services_patched.jar", "tethering_payload.img", "persist_props.snapshot")))
        assertTrue(File(st, "system.raw").isFile)
    }

    @Test
    fun setupVerbsWaitForAStartingSession() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val bootId = "11111111-2222-3333-4444-555555555555"
        val cj = File(fr.stage, "session/current.json").apply { parentFile.mkdirs() }
        fun write(mode: String, boot: String) = cj.writeText("{\n  \"schema\": \"oneos.session/1\",\n  \"mode\": \"$mode\",\n  \"boot\": \"$boot\",\n  \"versionCode\": 1\n}\n")
        // Launched in this boot a moment ago, before guest_props.sh wrote its snapshot: no setup verb,
        // not even one of a setup that began before (an earlier app's keep-raw).
        s.ok(s.begin("keep"))
        write("session", bootId)
        refused(fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw)), "a session is starting or running")
        refused(s.begin("keep"), "a session is starting or running")
        assertTrue(File(fr.stage, "system.raw").exists())
        // An older launch, a dry run, or another boot's session: as before.
        cj.setLastModified(System.currentTimeMillis() - 10 * 60_000L)
        s.ok(s.begin("keep"))
        write("dry", bootId)
        s.ok(s.begin("keep"))
        write("session", "99999999-0000-0000-0000-000000000000")
        s.ok(s.begin("keep"))
        cj.delete()
    }

    @Test
    fun oneVerbAtATime() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val lock = File(fr.stage, "bin/.lock")
        // Another oneos_root.sh still running (an earlier app's keep-raw): no second verb.
        val pid = "424242"
        File(fr.root, "proc/$pid").mkdirs()
        File(fr.root, "proc/$pid/cmdline").writeText("sh\u0000/data/local/tmp/oneos/bin/oneos_root.sh\u0000keep-raw\u0000")
        lock.writeText("$pid\n")
        refused(s.begin("keep"), "another OneOS step is still running")
        refused(fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw)), "another OneOS step is still running")
        assertTrue(File(fr.stage, "system.raw").exists())
        // Its process gone: the lock is stale and taken over; each verb leaves no lock behind.
        File(fr.root, "proc/$pid").deleteRecursively()
        s.ok(s.begin("keep"))
        assertFalse(lock.exists())
    }

    @Test
    fun keepRawMovesAWrongImageToTheAttic() = eachShell { fr ->
        val s = Stager(fr)
        val st = fr.stage.apply { mkdirs() }
        File(st, "system.raw").writeBytes(s.raw.copyOf().also { it[100] = 9 })
        ok(s.begin("keep"))
        refused(fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw)), "moved to the attic")
        assertFalse(File(st, "system.raw").exists())
        assertTrue(File(st, "attic").walkTopDown().any { it.name == "system.raw" })
    }

    @Test
    fun launcherRunsOnlyThePinnedRootOwnedScript() = eachShell { fr ->
        val s = Stager(fr)
        // Nothing installed: only begin may install, from stdin, checked against the pin.
        refused(s.finish(), "not in the stage")
        refused(fr.run(RootScript.Verb.BEGIN, "new", s.profile.id, s.imageId, s.set.id, "4", stdin = "echo hacked\n".toByteArray()), "did not arrive intact")
        assertFalse(File(fr.stage, "bin/oneos_root.sh").exists())
        ok(s.begin())
        // A changed installed copy is never run (recover installs the pinned one only into a stage with a marker).
        File(fr.stage, "bin/oneos_root.sh").appendText("\necho changed\n")
        refused(s.finish(), "or it changed")
        refused(fr.run(RootScript.Verb.RECOVER), "nothing to restore")
        assertTrue(File(fr.stage, "bin/oneos_root.sh").readText().endsWith("echo changed\n"))
        ok(s.begin("keep"))
        assertEquals(fr.scriptSha, Hashes.sha256(File(fr.stage, "bin/oneos_root.sh")))
        // A bin that is not root's folder (a link) is moved aside, never followed.
        val other = File(fr.root, "elsewhere").apply { mkdirs() }
        File(fr.stage, "bin").renameTo(File(fr.root, "oldbin"))
        java.nio.file.Files.createSymbolicLink(File(fr.stage, "bin").toPath(), other.toPath())
        ok(s.begin("keep"))
        assertTrue(other.list()!!.isEmpty())
        assertTrue(fr.stage.list()!!.any { it.startsWith("bin.old-") })
        // A stage that is a link is refused, its target untouched.
        fr.stage.renameTo(File(fr.root, "realstage"))
        java.nio.file.Files.createSymbolicLink(fr.stage.toPath(), other.toPath())
        refused(s.begin("aside"), "is not a folder")
        assertTrue(other.list()!!.isEmpty())
    }

    @Test
    fun recoverRunsOnlyThePreparedGuestProps() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        ok(fr.run(RootScript.Verb.RECOVER))
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        val r = fr.run(RootScript.Verb.RECOVER)
        ok(r)
        assertTrue(r.toString(), r.out.contains("fake guest_props recover"))
        fr.env["FAKE_RC"] = "3"
        refused(fr.run(RootScript.Verb.RECOVER), "may still be running")
        fr.env.remove("FAKE_RC")
        File(fr.stage, "guest_props.sh").appendText("# changed\n")
        refused(fr.run(RootScript.Verb.RECOVER), "not the prepared one")
    }

    /**
     * 0.3.7: the Pixel 11 Fold image on the Fold with its own set: every file a Pixel session uses, in the
     * modes scripts/deploy-phone.sh gives them, and the launch checks pass. Its Google services are presented
     * by the session, so no launch may hide them.
     */
    @Test
    fun pixelImageWithItsSetOnTheFold() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val s = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        assertEquals(PackageSets.PIXEL_F8U, s.set)
        s.prepare()
        val stage = fr.stage
        val sums = ShaList.parse(File(stage, "files.sha256").readText()).entries
        assertEquals((RootScript.SCRIPTS + PackageSets.PIXEL_F8U.names).toSet(), sums.keys)
        for (n in listOf("vold_patched", "service.incremental_patched.so", "oneos-telephony.jar", "oneos-telephony.sha256", "OneOSPhoneInjection.apk",
            "OneOSPixelStatusBar.apk", PackageSets.GUEST_APP, PackageSets.GMS_PAYLOAD, PackageSets.CELLBROADCAST, "telephonycore_payload.img")) {
            assertTrue(n, File(stage, n).isFile)
        }
        for (n in listOf("surfaceflinger_patched", "oplus-services_patched.jar", PackageSets.WALLPAPER_GRID_RRO, PackageSets.TETHERING)) {
            assertFalse(n, File(stage, n).exists())
        }
        // Modes: vold_patched executable like the scripts (guest_prepare.sh binds it over the guest's vold), the rest 0644.
        assertEquals("755", fr.mode(File(stage, "vold_patched")))
        assertEquals("755", fr.mode(File(stage, "guest_prepare.sh")))
        for (n in listOf("service.incremental_patched.so", "services_patched.jar", "guards.txt", "oneos-telephony.jar", "oneos-telephony.sha256", PackageSets.GUEST_APP, PackageSets.GMS_PAYLOAD)) {
            assertEquals(n, "644", fr.mode(File(stage, n)))
        }
        for (f in PackageSets.PIXEL_F8U.files) assertEquals(f.name, f.mode.removePrefix("0"), fr.mode(File(stage, f.name)))
        val m = StageMarker.parse(File(stage, StageMarker.FILE_NAME).readText())!!
        assertEquals(StageMarker(4, "f8u", "pixel11fold-yogi", "pixel-f8u", m.createdEpoch), m)
        assertEquals(SessionEnv.generate(Profiles.F8U), File(stage, "session.env").readText())
        assertTrue(File(stage, "session.env").readLines().containsAll(listOf("ONEOS_GUEST_FORM=fold", "ONEOS_GUEST_HIDE_GMS=0")))
        // system.raw.id: the Pixel image's record (the test root's stand-in bytes).
        assertEquals(listOf(s.raw.size.toString(), Hashes.sha256(s.raw)), File(stage, "system.raw.id").readText().trim().split(' ').take(2))
        refused(s.launch(), "test root: every launch check passed")
        refused(s.launch("dry"), "test root")
        // Hiding Google services: refused by launch and env, and the refused launch changes nothing.
        val before = fr.snapshot()
        refused(s.launch(hideGms = "1"), "pixel11fold-yogi has no Google services a session may hide")
        assertEquals(before, fr.snapshot())
        ok(s.begin("keep"))
        refused(s.env(SessionEnv.generate(s.profile).replace("ONEOS_GUEST_HIDE_GMS=0", "ONEOS_GUEST_HIDE_GMS=1")), "hides Google services, but pixel11fold-yogi has none a session may hide")
        assertFalse(File(stage, "incoming/session.env.part").exists())
        // A changed guarded binary or a changed injection check is refused at launch.
        s.prepare("keep")
        for (n in listOf("vold_patched", "oneos-telephony.sha256")) {
            File(stage, n).appendText("x")
            refused(s.launch(), "$n changed")
            File(stage, n).writeBytes(s.files.getValue(n))
        }
        refused(s.launch(), "test root: every launch check passed")
    }

    /**
     * 0.5.10: the first Find X9 Ultra IN build is retired for its 1105 build. A stage whose ColorOS data that build made
     * may be kept when its phone is set up with the 1105 build (as an update would), and for no other image.
     */
    @Test
    fun aRetiredFindX9UInStageKeepsItsDataForThe1105BuildOnly() = eachShell { fr ->
        val s = Stager(fr, Profiles.S_ULTRA_8850, Images.ID_FIND_X9U_IN_1105)
        assertEquals(PackageSets.X9U_IN_1105_SULTRA, s.set)
        s.prepare()
        val marker = File(fr.stage, StageMarker.FILE_NAME)
        val m = StageMarker.parse(marker.readText())!!
        // The stage as the retired build left it, with its ColorOS guest data.
        marker.writeText(StageMarker(4, "s-ultra-8850", Images.ID_FIND_X9U_IN, PackageSets.ID_X9U_IN_SULTRA, m.createdEpoch).toJson())
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("com.oplus.launcher com.coloros.gallery3d")
        // Another image of the same phone: refused, the stage is unchanged.
        val kodiak = Stager(fr, Profiles.S_ULTRA_8850, Images.ID_PIXEL_KODIAK)
        val before = fr.snapshot()
        refused(kodiak.begin("keep"), "guest data is from coloros17-findx9u-in, not pixel11pro-kodiak")
        assertEquals(before, fr.snapshot())
        // The other way round (1105 data for the retired build) is never kept: the pair is not taken by the phone at all,
        // and no other image's data moves to 1105 either.
        marker.writeText(StageMarker(4, "s-ultra-8850", Images.ID_PIXEL_KODIAK, PackageSets.ID_PIXEL_SULTRA, m.createdEpoch).toJson())
        refused(s.begin("keep"), "guest data is from pixel11pro-kodiak, not coloros17-findx9u-in-1105")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-ultra-8850", Images.ID_FIND_X9U_IN, PackageSets.ID_X9U_IN_SULTRA, "4"), "does not run coloros17-findx9u-in")
        // Back to the retired build's own marker: now the 1105 build keeps it.
        marker.writeText(StageMarker(4, "s-ultra-8850", Images.ID_FIND_X9U_IN, PackageSets.ID_X9U_IN_SULTRA, m.createdEpoch).toJson())
        // The 1105 build: kept.
        ok(s.begin("keep"))
        assertTrue(File(fr.stage, "data/system/packages.xml").isFile)
    }

    /**
     * Switching the Fold's stage between the ColorOS and the Pixel set (keep, no guest data yet): finish moves
     * every file the new set does not carry to the attic, so guest_prepare.sh can never use another set's
     * vold_patched, oneos-telephony.* or OneOSGuest.apk, or ColorOS's surfaceflinger_patched and oplus jars.
     */
    @Test
    fun switchingTheFoldBetweenColorOsAndPixelLeavesNoOtherSetsFiles() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val n6 = Stager(fr, Profiles.F8U)
        val pixel = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        val onlyN6 = PackageSets.N6_F8U.names - PackageSets.PIXEL_F8U.names.toSet()
        val onlyPixel = PackageSets.PIXEL_F8U.names - PackageSets.N6_F8U.names.toSet()
        assertTrue(onlyN6.containsAll(listOf("surfaceflinger_patched", "oplus-services_patched.jar", PackageSets.WALLPAPER_GRID_RRO)))
        assertTrue(onlyPixel.containsAll(listOf("oneos-telephony.jar", "oneos-telephony.sha256", "OneOSPixelStatusBar.apk", PackageSets.GMS_PAYLOAD)))
        // Both sets carry the guest vold as gvld and the in-guest app since 0.4.8 (each its own vold build).
        assertTrue(listOf("vold_patched", "service.incremental_patched.so", PackageSets.GUEST_APP).none { it in onlyN6 || it in onlyPixel })
        fun attic() = File(fr.stage, "attic").walkTopDown().filter { it.isFile }.map { it.name }.toSet()

        n6.prepare()
        refused(n6.launch(), "test root: every launch check passed")
        // To the Pixel set: the Find N6 image, its files and its marker go; nothing of them stays where the scripts look.
        pixel.prepare("keep")
        for (n in onlyN6) assertFalse(n, File(fr.stage, n).exists())
        assertTrue(attic().containsAll(onlyN6))
        assertEquals(StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!.setId, PackageSets.ID_PIXEL_F8U)
        refused(pixel.launch(), "test root: every launch check passed")
        // And back to ColorOS.
        n6.prepare("keep")
        for (n in onlyPixel) assertFalse(n, File(fr.stage, n).exists())
        assertTrue(attic().containsAll(onlyPixel))
        refused(n6.launch(), "test root: every launch check passed")
        // A Pixel file put back after finish (not root's own doing) is refused at launch, the .sha256 too.
        for (n in onlyPixel) {
            File(fr.stage, n).writeText("left\n")
            refused(n6.launch(), "$n is in the stage but was not prepared")
            File(fr.stage, n).delete()
        }
        refused(n6.launch(), "test root: every launch check passed")
        // The watchdog feeder guest_prepare.sh wrote, still running after an in-place return, is not a leftover.
        File(fr.stage, "oneos_wdog_feeder.sh").writeText("while true; do sleep 2; done\n")
        refused(n6.launch(), "test root: every launch check passed")
        File(fr.stage, "oneos_wdog_feeder.sh").delete()
        // Once the Pixel system has guest data, keeping it for the Find N6 image is refused; moved aside it stays whole.
        pixel.prepare("keep")
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("com.google.android.gms com.google.android.apps.nexuslauncher")
        val before = fr.snapshot()
        refused(n6.begin("keep"), "guest data is from pixel11fold-yogi, not coloros17-findn6")
        assertEquals(before, fr.snapshot())
        ok(n6.begin("aside"))
        val old = fr.root.resolve("data/local/tmp").listFiles()!!.single { it.name.startsWith("oneos.old-") }
        assertTrue(File(old, "data/system/packages.xml").isFile)
        assertTrue(File(old, "vold_patched").isFile)
    }

    /** 0.3.4: the Galaxy S25 (SM-S931, pa1q, SM8750) takes the S Ultra sets under its own profile, and only on itself. */
    @Test
    fun galaxyS25TakesTheSUltraSets() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-S931B"
        fr.props["ro.product.device"] = "pa1q"
        fr.props["ro.soc.model"] = "SM8750"
        fr.writeProps()
        val s = Stager(fr, Profiles.S_8750)
        assertEquals(PackageSets.X9U_IN_1105_SULTRA, s.set)
        s.prepare()
        val m = StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!
        assertEquals(StageMarker(4, "s-8750", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, m.createdEpoch), m)
        assertEquals(SessionEnv.generate(Profiles.S_8750), File(fr.stage, "session.env").readText())
        refused(s.launch(), "test root: every launch check passed")
        // The same stage on an S25 Ultra, or on an S25 with another codename: refused.
        fr.props["ro.product.model"] = "SM-S938B"
        fr.writeProps()
        refused(s.launch(), "is not a SM-S931")
        fr.props["ro.product.model"] = "SM-S931B"
        fr.props["ro.product.device"] = "pa3q"
        fr.writeProps()
        refused(s.launch(), "codename pa3q, profile s-8750 is pa1q")
        // Its pairs are exactly the S Ultra's: never the Fold's Find N6 or Pixel image; the IN build
        // (0.3.3-0.3.6, again from 0.4.11) with its own set only.
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-8750", Images.ID_PIXEL_YOGI, PackageSets.ID_PIXEL_F8U, "4"), "does not run pixel11fold-yogi")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-8750", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_PIXEL9_SULTRA, "4"), "pixel9-sultra is not the file set of coloros17-findx9u-in")
        assertEquals(PackageSets.X9U_IN_1105_SULTRA, Stager(fr, Profiles.S_8750, Images.ID_FIND_X9U_IN_1105).set)
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-8750", Images.ID_FIND_N6, PackageSets.ID_N6_F8U, "4"), "does not run coloros17-findn6")
    }

    /** 0.4.8: the Galaxy Z Fold7 (SM-F966, q7q, SM8750) takes the Find N6 image with the Fold's set, and only on itself. */
    @Test
    fun galaxyZFold7TakesTheFindN6Set() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F966B"
        fr.props["ro.product.device"] = "q7q"
        fr.props["ro.soc.model"] = "SM8750"
        fr.writeProps()
        val s = Stager(fr, Profiles.FOLD7)
        assertEquals(PackageSets.N6_F8U, s.set)
        s.prepare()
        val m = StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!
        assertEquals(StageMarker(4, "f7", Images.ID_FIND_N6, PackageSets.ID_N6_F8U, m.createdEpoch), m)
        assertEquals(SessionEnv.generate(Profiles.FOLD7), File(fr.stage, "session.env").readText())
        refused(s.launch(), "test root: every launch check passed")
        // The same stage on a Fold8 Ultra: refused.
        fr.props["ro.product.model"] = "SM-F976B"
        fr.writeProps()
        refused(s.launch(), "is not a SM-F966")
        // Never the Pixel image (it needs SVE) nor the S Ultras' Find X9 Ultra image.
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "f7", Images.ID_PIXEL_YOGI, PackageSets.ID_PIXEL_F8U, "4"), "does not run pixel11fold-yogi")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "f7", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, "4"), "does not run coloros17-findx9u-in")
    }

    /** 0.4.10: the Galaxy S25+ (SM-S936, pa2q, SM8750) takes the S25's Find X9 Ultra set, never a Pixel or Fold image. */
    @Test
    fun galaxyS25PlusTakesTheSUltraSet() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-S936B"
        fr.props["ro.product.device"] = "pa2q"
        fr.props["ro.soc.model"] = "SM8750"
        fr.writeProps()
        val s = Stager(fr, Profiles.S_PLUS_8750)
        assertEquals(PackageSets.X9U_IN_1105_SULTRA, s.set)
        s.prepare()
        val m = StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!
        assertEquals(StageMarker(4, "s-plus-8750", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, m.createdEpoch), m)
        refused(s.launch(), "test root: every launch check passed")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-plus-8750", Images.ID_PIXEL_KODIAK, PackageSets.ID_PIXEL_SULTRA, "4"), "does not run pixel11pro-kodiak")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "s-plus-8750", Images.ID_FIND_N6, PackageSets.ID_N6_F8U, "4"), "does not run coloros17-findn6")
    }

    /** 0.4.10: the Galaxy Z Fold8 (SM-F971, h8q, SM8850) takes the Fold's two images, the Find N6 one (n6-global-f8 since pull request #37), and only on itself. */
    @Test
    fun galaxyZFold8TakesTheFoldSets() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F971B"
        fr.props["ro.product.device"] = "h8q"
        fr.props["ro.soc.model"] = "SM8850"
        fr.writeProps()
        val n6 = Stager(fr, Profiles.FOLD8)
        // 0.4.38: the Find N6 global image with the Folds' set (n6-f8 was the CN build's);
        // pull request #37: its own set, n6-f8u's files and the patch channels' addon archive.
        assertEquals(PackageSets.N6_GLOBAL_F8, n6.set)
        n6.prepare()
        val marker = StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!
        assertEquals(listOf("f8", PackageSets.N6_GLOBAL_F8.id), listOf(marker.profileId, marker.setId))
        for (name in PackageSets.N6_GLOBAL_F8.names) assertTrue(name, File(fr.stage, name).isFile)
        refused(n6.launch(), "test root: every launch check passed")
        val pixel = Stager(fr, Profiles.FOLD8, Images.ID_PIXEL_YOGI)
        assertEquals(PackageSets.PIXEL_F8, pixel.set)
        // On a Fold8 Ultra: refused.
        fr.props["ro.product.model"] = "SM-F976B"
        fr.writeProps()
        refused(n6.launch(), "is not a SM-F971")
        refused(fr.run(RootScript.Verb.BEGIN, "keep", "f8", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, "4"), "does not run coloros17-findx9u-in")
    }

    @Test
    fun galaxyZFold8StagesTheOneUi95Payloads() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F971B"
        fr.props["ro.product.device"] = "h8q"
        fr.props["ro.soc.model"] = "SM8850"
        fr.writeProps()
        val oneUi = Stager(fr, Profiles.FOLD8, Images.ID_ONEUI95)
        // 0.5.35: the Fold8's own One UI 9.5 set, with Josh's Fold8 files (pull request #328).
        assertEquals(PackageSets.ONEUI95_F8, oneUi.set)
        oneUi.prepare()
        val stageFiles = File(fr.stage, "files.sha256").readText()
        for (name in oneUi.set.names) {
            assertArrayEquals(name, oneUi.files.getValue(name), File(fr.stage, name).readBytes())
            assertTrue(name, stageFiles.lineSequence().any { it.endsWith("  $name") })
        }
    }

    /**
     * 0.4.11: the Galaxy S26 (SM-S942 and the Japanese SC-51G, m1q, SM8850)
     * takes the S Ultra's two sets; the S24 Ultra (SM-S928, e3q, SM8650), S23
     * (SM-S911, dm1q) and S23+ (SM-S916, dm2q, SM8550) take the X9U set only.
     */
    @Test
    fun galaxyS26S24UltraAndS23sTakeTheSUltraSets() {
        for ((p, model) in listOf(
            Profiles.S_8850 to "SM-S942B",
            Profiles.S_8850_JP to "SC-51G",
            Profiles.S_ULTRA_8650 to "SM-S928B",
            Profiles.S_8550 to "SM-S911B",
            Profiles.S_PLUS_8550 to "SM-S916U",
            Profiles.S_PLUS_8850 to "SM-S947U",
            // 0.4.17: the Exynos S26+ and Z Flip7 (root compares ro.soc.model as Android reports it).
            Profiles.S_PLUS_9965 to "SM-S947B",
            // 0.4.52: the Exynos Galaxy S26.
            Profiles.S_9965 to "SM-S942B",
            Profiles.FLIP7 to "SM-F766U",
            // 0.4.29: the Galaxy A57.
            Profiles.A57 to "SM-A576B",
            // 0.4.31: the Galaxy A56.
            Profiles.A56 to "SM-A566B",
            Profiles.FLIP5 to "SM-F731B",
            // 0.4.35: the Galaxy Z Flip8 and A36.
            Profiles.FLIP8 to "SM-F776B",
            Profiles.A36 to "SM-A366B",
        )) {
            eachShell { fr ->
                fr.props["ro.product.model"] = model
                fr.props["ro.product.device"] = p.codename
                fr.props["ro.soc.model"] = p.socModel
                fr.writeProps()
                val s = Stager(fr, p)
                assertEquals(p.id, PackageSets.X9U_IN_1105_SULTRA, s.set)
                assertEquals(p.id, PackageSets.X9U_IN_1105_SULTRA, Stager(fr, p, Images.ID_FIND_X9U_IN_1105).set)
                if (p.choice(Images.ID_PIXEL_KODIAK) != null) {
                    assertEquals(p.id, PackageSets.PIXEL_SULTRA, Stager(fr, p, Images.ID_PIXEL_KODIAK).set)
                } else {
                    refused(fr.run(RootScript.Verb.BEGIN, "keep", p.id, Images.ID_PIXEL_KODIAK, PackageSets.ID_PIXEL_SULTRA, "4"), "does not run pixel11pro-kodiak")
                }
                refused(fr.run(RootScript.Verb.BEGIN, "keep", p.id, Images.ID_FIND_N6, PackageSets.ID_N6_F8U, "4"), "does not run coloros17-findn6")
                s.prepare()
                val m = StageMarker.parse(File(fr.stage, StageMarker.FILE_NAME).readText())!!
                assertEquals(StageMarker(4, p.id, Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, m.createdEpoch), m)
                refused(s.launch(), "test root: every launch check passed")
            }
        }
    }

    /** The CN builds have no Google services: neither env nor launch may hide them, and a refused launch changes nothing.
     *  HyperOS (Xiaomi 18 Fold, CN) since 0.4.51, when the CN Find X9 Ultra build was retired. */
    @Test
    fun googleServicesCannotBeHiddenOnACnImage() = eachShell { fr ->
        val s = Stager(fr, Profiles.S_ULTRA_8850, Images.ID_HYPEROS_LHASA)
        s.prepare()
        val before = fr.snapshot()
        val env = File(fr.stage, "session.env").readText()
        refused(s.launch(hideGms = "1"), "hyperos-lhasa has no Google services a session may hide")
        assertEquals(before, fr.snapshot())
        assertEquals(env, File(fr.stage, "session.env").readText())
        ok(s.begin("keep"))
        refused(s.env(SessionEnv.generate(s.profile).replace("ONEOS_GUEST_HIDE_GMS=0", "ONEOS_GUEST_HIDE_GMS=1")), "hides Google services, but hyperos-lhasa has none a session may hide")
        assertFalse(File(fr.stage, "incoming/session.env.part").exists())
    }

    /** The staged image decides the set: root refuses any other set, at begin, finish, receive and launch (fail closed). */
    @Test
    fun aSetThatIsNotTheImagesIsRefused() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val s = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        // begin: a ColorOS set with the Pixel image on the Fold; an image the phone does not take.
        refused(s.begin(setId = PackageSets.ID_N6_F8U), "n6-f8u is not the file set of pixel11fold-yogi on f8u")
        refused(s.begin(setId = PackageSets.ID_X9U_IN_1105_SULTRA), "is not the file set")
        refused(fr.run(RootScript.Verb.BEGIN, "new", "s-ultra-8850", Images.ID_PIXEL_YOGI, PackageSets.ID_PIXEL_F8U, "4"), "does not run pixel11fold-yogi")
        refused(fr.run(RootScript.Verb.BEGIN, "new", "f8u", Images.ID_FIND_X9U_IN_1105, PackageSets.ID_X9U_IN_1105_SULTRA, "4"), "does not run coloros17-findx9u-in")
        refused(fr.run(RootScript.Verb.BEGIN, "new", "f8u", "coloros17-findx9u-in", "x9u-in-f8u", "4"), "does not run coloros17-findx9u-in")
        assertFalse(File(fr.stage, "incoming/plan").exists())
        // finish with another set than begin's.
        ok(s.begin())
        refused(s.finish(PackageSets.ID_N6_F8U), "finish does not match the plan")
        // A file of another set, either way.
        refused(s.receive("surfaceflinger_patched", "x".toByteArray()), "not a file of pixel-f8u")
        val n6 = Stager(fr, Profiles.F8U)
        ok(n6.begin("keep"))
        refused(n6.receive("OneOSPhoneInjection.apk", "x".toByteArray()), "not a file of n6-f8u")
        refused(n6.receive("oneos-telephony.sha256", "x".toByteArray()), "not a file of n6-f8u")
        // A plan that pairs the image with another set (not root's own doing) is not used.
        File(fr.stage, "incoming/plan").writeText("f8u pixel11fold-yogi n6-f8u 4 1\n")
        refused(n6.receive("art_payload.img"), "the plan is not well formed")
        // launch: a marker naming another set with the Pixel image, or no set (0.3.2), is refused.
        s.prepare("keep")
        refused(s.launch(), "test root")
        val mk = File(fr.stage, StageMarker.FILE_NAME)
        for (bad in listOf(
            StageMarker(4, "f8u", Images.ID_PIXEL_YOGI, PackageSets.ID_N6_F8U, 1),
            StageMarker(4, "f8u", Images.ID_PIXEL_YOGI, PackageSets.ID_X9U_IN_1105_SULTRA, 1),
            StageMarker(4, "f8u", Images.ID_PIXEL_YOGI, null, 1),
        )) {
            mk.writeText(bad.toJson())
            refused(s.launch(), "not its file set for f8u")
        }
        // A stage the IN build left (0.3.3-0.3.6): this build does not switch it.
        mk.writeText(StageMarker(4, "f8u", "coloros17-findx9u-in", "x9u-in-f8u", 1).toJson())
        refused(s.launch(), "not its file set for f8u")
    }

    /** A 0.3.2 stage (oneos.stage/1, no set) stays OneOS's: an unfinished session is restored first, never trusted away. */
    @Test
    fun anOlderStageIsStillOursForKeepAndRecover() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        File(fr.stage, StageMarker.FILE_NAME).writeText(StageMarker(4, s.profile.id, s.imageId, null, 1_792_000_000).toJson())
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        refused(s.begin("keep"), "restore One UI's settings first")
        assertTrue(File(fr.stage, "persist_session.active").isFile)
        val r = fr.run(RootScript.Verb.RECOVER)
        ok(r)
        assertTrue(r.toString(), r.out.contains("fake guest_props recover"))
        File(fr.stage, "persist_session.active").delete()
        refused(s.launch(), "no file set")
        ok(s.begin("keep"))
    }

    /**
     * 0.3.2's oneos_root.sh is not 0.3.3's pin: an unfinished 0.3.2 session
     * must still be restorable after the update (Prepare and Switch BLOCK until
     * it is), so recover installs the pinned script into OneOS's stage first.
     */
    @Test
    fun anOlderBuildsUnfinishedSessionIsStillRestored() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        File(fr.stage, StageMarker.FILE_NAME).writeText(StageMarker(6, s.profile.id, s.imageId, null, 1_792_000_000).toJson())
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        val bin = File(fr.stage, "bin/oneos_root.sh")
        bin.writeText("# an older build's oneos_root.sh\nexit 9\n")
        refused(s.launch(), "or it changed")
        val r = fr.run(RootScript.Verb.RECOVER)
        ok(r)
        assertTrue(r.toString(), r.out.contains("fake guest_props recover"))
        assertEquals(fr.scriptSha, Hashes.sha256(bin))
        assertEquals("755", fr.mode(bin))
        // No marker, or a bin that is not root's folder alone: nothing is installed, nothing changes.
        bin.writeText("exit 9\n")
        val mk = File(fr.stage, StageMarker.FILE_NAME)
        val away = File(fr.root, "marker")
        assertTrue(mk.renameTo(away))
        val before = fr.snapshot()
        refused(fr.run(RootScript.Verb.RECOVER), "nothing to restore")
        assertEquals(before, fr.snapshot())
        assertTrue(away.renameTo(mk))
        FakeRoot.exec(listOf("chmod", "0777", File(fr.stage, "bin").path))
        refused(fr.run(RootScript.Verb.RECOVER), "nothing to restore")
        assertEquals("exit 9\n", bin.readText())
    }

    /**
     * 0.3.3: a phone takes two images, and the stage's guest data stays with
     * the one that made it. Keep with another image is refused before any
     * change (from the marker, or from the plan of a preparation that did not
     * finish); moved aside, the data stays with the old stage. 0.3.7: the
     * Fold's Find N6 data, then the Pixel image.
     */
    @Test
    fun keepRefusesAnotherImagesGuestData() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val n6 = Stager(fr, Profiles.F8U)
        val pixel = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        n6.prepare()
        // Prepared but never switched: no guest data, so the other image may keep the stage.
        ok(pixel.begin("keep"))
        n6.prepare("keep")
        // The owner's Find N6 data.
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("com.oplus.launcher com.coloros.gallery3d")
        val before = fr.snapshot()
        refused(pixel.begin("keep"), "guest data is from coloros17-findn6, not pixel11fold-yogi")
        assertEquals(before, fr.snapshot())
        // The marker in the attic (a preparation that stopped): its plan says whose data it is.
        ok(n6.begin("keep"))
        assertFalse(File(fr.stage, StageMarker.FILE_NAME).exists())
        val partial = fr.snapshot()
        refused(pixel.begin("keep"), "guest data is from coloros17-findn6")
        assertEquals(partial, fr.snapshot())
        ok(pixel.begin("aside"))
        assertFalse(File(fr.stage, "data").exists())
        val old = fr.root.resolve("data/local/tmp").listFiles()!!.single { it.name.startsWith("oneos.old-") }
        assertTrue(File(old, "data/system/packages.xml").isFile)
        // The new stage prepares the Pixel image from nothing.
        for (n in pixel.files.keys) ok(pixel.receive(n))
        ok(pixel.receiveRaw())
        ok(pixel.table())
        ok(pixel.env())
        ok(pixel.finish())
        refused(pixel.launch(), "test root: every launch check passed")
    }

    /**
     * 0.3.7: guest data stays with its own system on a stage OneOS did not prepare too (scripts/deploy-phone.sh:
     * no marker, no plan): its ColorOS data is never kept for the Pixel image, nor its Pixel data (Pixel's
     * launcher, no ColorOS package) for a ColorOS image; each refusal changes nothing, and aside keeps it whole.
     * Its own system may keep it. A marker that names an image its data is not from is refused the same way.
     */
    @Test
    fun keepRefusesAnotherSystemsDataOnAStageOneOsDidNotPrepare() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val n6 = Stager(fr, Profiles.F8U)
        val pixel = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        val st = fr.stage
        fun foreignStage(packages: String) {
            st.deleteRecursively()
            File(st, "data/system").mkdirs()
            File(st, "data/system/packages.xml").writeText(packages)
            File(st, "system.raw").writeBytes(pixel.raw)
            File(st, "auto_return.log").writeText("old session\n")
        }
        // Refused, and (once the launcher has put the root script in bin, as the first begin does) nothing changes.
        fun refusedUnchanged(r: () -> FakeRoot.Run, part: String) {
            refused(r(), part)
            val before = fr.snapshot()
            refused(r(), part)
            assertEquals(before, fr.snapshot())
        }
        // The deploy-phone.sh ColorOS stage, then the Pixel image: refused; its own image keeps it.
        foreignStage("com.oplus.launcher com.coloros.gallery3d com.google.android.gms")
        refusedUnchanged({ pixel.begin("keep") }, "another system's guest data (coloros), not pixel11fold-yogi's")
        ok(n6.begin("keep"))
        // The Fold's deploy-phone.sh Pixel stage (runs 41-44): refused for the Find N6 image, kept for the Pixel image.
        foreignStage("com.google.android.gms com.google.android.apps.nexuslauncher")
        refusedUnchanged({ n6.begin("keep") }, "another system's guest data (pixel), not coloros17-findn6's")
        ok(pixel.begin("keep"))
        assertEquals("com.google.android.gms com.google.android.apps.nexuslauncher", File(st, "data/system/packages.xml").readText())
        // Pixel data on a stage whose marker names the Find N6 image (deploy-phone.sh over an app stage without --fresh).
        assertTrue(File(st, "data").renameTo(File(fr.root, "pixel-data")))
        n6.prepare("keep")
        assertTrue(File(fr.root, "pixel-data").renameTo(File(st, "data")))
        refusedUnchanged({ n6.begin("keep") }, "another system's guest data (pixel), not coloros17-findn6's")
        // LineageOS data names the image it is refused for.
        foreignStage("org.lineageos.updater")
        refusedUnchanged({ n6.begin("keep") }, "the stage holds LineageOS data, not coloros17-findn6's")
        // Moved aside, the data stays whole with the old stage.
        foreignStage("com.google.android.apps.nexuslauncher")
        ok(n6.begin("aside"))
        assertFalse(File(st, "data").exists())
        val old = fr.root.resolve("data/local/tmp").listFiles()!!.filter { it.name.startsWith("oneos.old-") }
        assertTrue(old.any { File(it, "data/system/packages.xml").readText() == "com.google.android.apps.nexuslauncher" })
    }

    /** recover's reply says what a Pixel session's restore puts back: the language only (guest_props.sh recover). */
    @Test
    fun recoverAfterAPixelSessionSaysWhatItRestored() = eachShell { fr ->
        fr.props["ro.product.model"] = "SM-F976B"
        fr.props["ro.product.device"] = "q8q"
        fr.writeProps()
        val pixel = Stager(fr, Profiles.F8U, Images.ID_PIXEL_YOGI)
        pixel.prepare()
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        val r = fr.run(RootScript.Verb.RECOVER)
        pixel.ok(r)
        assertEquals("recover restored the language only (other settings the session saved stay)", r.reply.ok)
        // A ColorOS stage's reply is as before (the stand-in guest_props.sh leaves the marker; the real one deletes it).
        File(fr.stage, "persist_session.active").delete()
        val n6 = Stager(fr, Profiles.F8U)
        n6.prepare("keep")
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        assertEquals("recover restored", fr.run(RootScript.Verb.RECOVER).reply.ok)
    }

    /**
     * The path a hideable image takes (ImageRef.gmsHideable; none in 0.3.7, so the shipped IMAGES_GMS is empty):
     * a copy of the script with the Find X9 Ultra image in IMAGES_GMS, under its own pin. env accepts
     * ONEOS_GUEST_HIDE_GMS=1, and launch writes this launch's choice into session.env after every check.
     */
    @Test
    fun aHideableImagesLaunchWritesItsGoogleServicesChoice() {
        // 0.4.11: the Find X9 Ultra IN build; 0.4.33: Nothing OS too (its GmsCore is an ordinary priv-app,
        // not an APEX its sessions present). IMAGES_GMS is root's copy of ImageRef.gmsHideable.
        assertEquals(
            Images.ALL.filter { it.gmsHideable }.joinToString(" ") { it.id },
            Shipped.rootScriptText.substringAfter("\nIMAGES_GMS=\"").substringBefore("\"\n"),
        )
        eachShell { fr ->
            val s = Stager(fr, Profiles.S_ULTRA_8850, Images.ID_FIND_X9U_IN_1105)
            assertEquals(PackageSets.X9U_IN_1105_SULTRA, s.set)
            s.prepare()
            val env = File(fr.stage, "session.env")
            assertTrue(env.readLines().contains("ONEOS_GUEST_HIDE_GMS=0"))
            refused(s.launch(hideGms = "1"), "test root: every launch check passed")
            assertTrue(env.readLines().contains("ONEOS_GUEST_HIDE_GMS=1"))
            assertEquals(env.readLines().size, SessionEnv.generate(s.profile).lines().filter { it.isNotEmpty() }.size)
            refused(s.launch(hideGms = "0"), "test root: every launch check passed")
            assertEquals(SessionEnv.generate(s.profile), env.readText())
            // 0.4.20: the Samsung IMS choice the same way, on any image; nothing else of the file moves.
            refused(s.launch(secIms = "1"), "test root: every launch check passed")
            assertEquals(SessionEnv.generate(s.profile).replace("ONEOS_GUEST_SEC_IMS=0", "ONEOS_GUEST_SEC_IMS=1"), env.readText())
            // 0.4.32: the Knox edm stub choice the same way.
            refused(s.launch(edmStub = "1"), "test root: every launch check passed")
            assertEquals(SessionEnv.generate(s.profile).replace("ONEOS_GUEST_EDM_STUB=0", "ONEOS_GUEST_EDM_STUB=1"), env.readText())
            refused(s.launch(), "test root: every launch check passed")
            assertEquals(SessionEnv.generate(s.profile), env.readText())
            // env accepts the 1 for that image (Prepare writes 0; a launch decides).
            ok(s.begin("keep"))
            s.ok(s.env(SessionEnv.generate(s.profile).replace("ONEOS_GUEST_HIDE_GMS=0", "ONEOS_GUEST_HIDE_GMS=1")))
        }
    }

    /**
     * 0.4.23, Cool down when hot (Advanced): Prepare writes ONEOS_HEAT_CAP=1, a launch writes its own
     * choice after every check, env takes 0 or 1 and nothing else, and launch needs the word.
     */
    @Test
    fun aLaunchWritesItsHeatCap() {
        eachShell { fr ->
            val s = Stager(fr)
            s.prepare()
            val env = File(fr.stage, "session.env")
            assertTrue(env.readLines().contains("ONEOS_HEAT_CAP=1"))
            refused(s.launch(heatCap = "0"), "test root: every launch check passed")
            assertTrue(env.readLines().contains("ONEOS_HEAT_CAP=0"))
            assertEquals(SessionEnv.generate(s.profile).replace("ONEOS_HEAT_CAP=1", "ONEOS_HEAT_CAP=0"), env.readText())
            refused(s.launch(heatCap = "1"), "test root: every launch check passed")
            assertEquals(SessionEnv.generate(s.profile), env.readText())
            // The launcher never builds a launch without the word (RootScript.problems, tested below).
            assertTrue(runCatching { fr.run(RootScript.Verb.LAUNCH, "session", s.code, "0123456789abcdef", "0") }.isFailure)
            ok(s.begin("keep"))
            s.ok(s.env(SessionEnv.generate(s.profile).replace("ONEOS_HEAT_CAP=1", "ONEOS_HEAT_CAP=0")))
            ok(s.begin("keep"))
            refused(s.env(SessionEnv.generate(s.profile).replace("ONEOS_HEAT_CAP=1", "ONEOS_HEAT_CAP=2")), "ONEOS_HEAT_CAP=2")
        }
    }

    // --- The names up to 0.3.6 (lineage_stage, lineage_stage.old-*): migrate_legacy ---

    /**
     * A stage 0.3.6 prepared, at the old path: the session scripts under their
     * old names, that build's root script in its bin, ColorOS data and a log.
     */
    private fun legacyStage(fr: FakeRoot, s: Stager): File {
        s.prepare()
        File(fr.stage, "data/system").mkdirs()
        File(fr.stage, "data/system/packages.xml").writeText("com.oplus.launcher com.coloros.gallery3d")
        File(fr.stage, "auto_return.log").writeText("0.3.6 session\n")
        for ((now, before) in OLD_SCRIPT_NAMES) assertTrue(File(fr.stage, now).renameTo(File(fr.stage, before)))
        assertTrue(fr.stage.renameTo(fr.legacy))
        File(fr.legacy, "bin/oneos_root.sh").writeText("# 0.3.6's oneos_root.sh\nexit 9\n")
        return fr.legacy
    }

    private val OLD_SCRIPT_NAMES = mapOf(
        "oneos_switch.sh" to "switch_to_lineage.sh",
        "guest_prepare.sh" to "master_prepare.sh",
        "guest_start.sh" to "master_inner.sh",
    )

    private fun legacyCopy(fr: FakeRoot, name: String): File = oldStage(fr, name)

    @Test
    fun anOldStageIsRenamedAndPreparesAgainWithItsData() = eachShell { fr ->
        val s = Stager(fr)
        legacyStage(fr, s)
        val copy = legacyCopy(fr, "lineage_stage.old-1792000000")
        val trash = File(fr.root, "data/local/tmp/lineage_stage.trash-1792000200").apply { File(this, "x").mkdirs() }
        File(fr.root, "data/local/tmp/lineage_stage.other").mkdirs() // not an old stage: never touched
        // The update's first root command: an older build's script is never run, the pinned one is installed in the old stage first.
        val r = s.begin("keep")
        ok(r)
        assertTrue(r.toString(), r.reply.infos.any { it.contains("renamed the stage") })
        assertFalse(fr.legacy.exists())
        assertEquals(fr.scriptSha, Hashes.sha256(File(fr.stage, "bin/oneos_root.sh")))
        // The guest data, the image and the logs came along.
        assertEquals("com.oplus.launcher com.coloros.gallery3d", File(fr.stage, "data/system/packages.xml").readText())
        assertEquals(s.raw.size.toLong(), File(fr.stage, "system.raw").length())
        assertTrue(File(fr.stage, "auto_return.log").isFile)
        // The copies, same suffix; nothing else.
        val tmp = File(fr.root, "data/local/tmp")
        assertFalse(copy.exists())
        assertTrue(File(tmp, "oneos.old-1792000000/data/system/packages.xml").isFile)
        assertFalse(trash.exists())
        assertTrue(File(tmp, "oneos.trash-1792000200/x").isDirectory)
        assertTrue(File(tmp, "lineage_stage.other").isDirectory)
        // And it prepares again with the new script names (the old ones go to the attic at finish).
        ok(fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw)))
        for (n in s.files.keys) ok(s.receive(n))
        ok(s.table())
        ok(s.env())
        ok(s.finish())
        for (before in OLD_SCRIPT_NAMES.values) {
            assertFalse(before, File(fr.stage, before).exists())
            assertTrue(before, File(fr.stage, "attic").walkTopDown().any { it.name == before })
        }
        refused(s.launch(), "test root: every launch check passed")
        // Nothing more to rename: the next verbs say nothing about it.
        assertTrue(fr.run(RootScript.Verb.OLD_LIST).reply.infos.none { it.contains("renamed") })
    }

    @Test
    fun anOldStageMovedAsideOnItsFirstVerbKeepsTheRootScript() = eachShell { fr ->
        // begin aside straight from the old stage: the new stage's bin gets the running script (SELF after the rename).
        val s = Stager(fr)
        legacyStage(fr, s)
        ok(s.begin("aside"))
        assertFalse(fr.legacy.exists())
        assertEquals(listOf("bin", "incoming"), fr.stage.list()!!.sorted())
        assertEquals(fr.scriptSha, Hashes.sha256(File(fr.stage, "bin/oneos_root.sh")))
        val moved = File(fr.root, "data/local/tmp").listFiles()!!.single { it.name.startsWith("oneos.old-") }
        assertTrue(File(moved, "data/system/packages.xml").isFile)
        // An unfinished 0.3.6 session is restored from the renamed stage (recover installs the pinned script first).
        val fr2 = s
        fr2.prepare("keep")
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=old\n")
        assertTrue(fr.stage.renameTo(fr.legacy))
        File(fr.legacy, "bin/oneos_root.sh").writeText("exit 9\n")
        val rec = fr.run(RootScript.Verb.RECOVER)
        ok(rec)
        assertTrue(rec.toString(), rec.out.contains("fake guest_props recover"))
        assertFalse(fr.legacy.exists())
        assertTrue(File(fr.stage, "persist_session.active").isFile)
    }

    @Test
    fun aBusyOldStageIsNotRenamedAndOnlyTheOldCopyVerbsGoOn() = eachShell { fr ->
        val s = Stager(fr)
        legacyStage(fr, s)
        val copy = legacyCopy(fr, "lineage_stage.old-1792000000")
        val busyCopy = legacyCopy(fr, "lineage_stage.old-1792000100")
        // Mounted in a namespace of its own (pid 4343): every verb leaves its name as it is.
        val holder = File(fr.root, "proc/4343").apply { mkdirs() }
        File(holder, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n31 22 0:41 / ${busyCopy.path}/data rw - f2fs /dev/x rw\n")
        val tmp = File(fr.root, "data/local/tmp")
        fun stays(r: FakeRoot.Run, part: String) {
            refused(r, part)
            assertTrue(fr.legacy.isDirectory)
            assertFalse(fr.stage.exists())
        }
        // Mounted under it, with 0.3.6's script in bin: the launcher refuses before it installs anything.
        fr.mountinfo(listOf("${fr.legacy.path}/rootfs"))
        stays(s.begin("keep"), "mounted in the stage")
        assertTrue(File(fr.legacy, "bin/oneos_root.sh").readText().endsWith("exit 9\n"))
        // With this build's script there (installed by an earlier verb), the script's own checks: init's table,
        // or only another process's (a guest namespace that is still around).
        File(fr.legacy, "bin/oneos_root.sh").writeBytes(fr.script)
        stays(s.begin("keep"), "cannot be renamed")
        stays(s.begin("keep"), "something is mounted")
        stays(s.launch(), "restart the phone first")
        stays(fr.run(RootScript.Verb.RECOVER), "cannot be renamed")
        fr.mountinfo(emptyList())
        val other = File(fr.root, "proc/4242").apply { mkdirs() }
        File(other, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n31 22 0:41 / ${fr.legacy.path}/data/user rw - f2fs /dev/x rw\n")
        val before = fr.snapshot()
        stays(s.begin("keep"), "something is mounted")
        assertEquals(before, fr.snapshot())
        File(other, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n")
        // Its image on a loop device.
        File(fr.root, "sys/block/loop0/loop/backing_file").writeText("${fr.legacy.path}/system.raw\n")
        stays(s.begin("keep"), "loop device")
        File(fr.root, "sys/block/loop0/loop/backing_file").delete()
        // A session of this boot (running, or never restarted since).
        File(fr.legacy, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        stays(s.begin("keep"), "session in this boot")
        // Meanwhile the old copies: listed from the old stage, the idle copy renamed (by the first verb the script ran),
        // the busy one under its old name.
        val r = fr.run(RootScript.Verb.OLD_LIST)
        ok(r)
        assertTrue(r.toString(), r.reply.infos.any { it.contains("stays at") })
        assertFalse(copy.exists())
        assertTrue(busyCopy.isDirectory)
        val rows = r.reply.results.filter { it.startsWith("old ") }.map { it.split(" ") }.associateBy { it[1] }
        assertEquals(setOf("oneos.old-1792000000", "lineage_stage.old-1792000100"), rows.keys)
        assertEquals("1", rows.getValue("lineage_stage.old-1792000100")[5])
        // purge under the name the list showed, also once the copy is renamed after the list.
        refused(fr.run(RootScript.Verb.PURGE, "lineage_stage.old-1792000100"), "mounted")
        File(holder, "mountinfo").writeText("22 1 253:0 / / rw - ext4 /dev/root rw\n")
        val p = fr.run(RootScript.Verb.PURGE, "lineage_stage.old-1792000100")
        ok(p)
        assertTrue(p.toString(), p.reply.results.any { it.startsWith("purged lineage_stage.old-1792000100 ") })
        assertFalse(busyCopy.exists())
        assertFalse(File(tmp, "oneos.old-1792000100").exists())
        assertTrue(File(tmp, "oneos.old-1792000000").isDirectory)
        assertTrue(fr.legacy.isDirectory)
        // After a restart (another boot): renamed by the next verb.
        File(fr.root, "proc/sys/kernel/random/boot_id").writeText("99999999-2222-3333-4444-555555555555\n")
        refused(s.launch(), "restore One UI's settings first")
        assertFalse(fr.legacy.exists())
        assertTrue(File(fr.stage, "persist_session.active").isFile)
    }

    @Test
    fun anOldAndANewStageTogetherAreRefused() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val old = fr.legacy.apply { File(this, "data/system").mkdirs() }
        File(old, "data/system/packages.xml").writeText("com.oplus.launcher")
        val copy = legacyCopy(fr, "lineage_stage.old-1792000000")
        val before = fr.snapshot()
        for (r in listOf(s.begin("keep"), s.launch(), s.env(), fr.run(RootScript.Verb.RECOVER))) {
            refused(r, "both")
            assertTrue(r.toString(), r.reply.refused!!.contains("/data/local/tmp/lineage_stage"))
        }
        // The copy was renamed by the first of them; the stages are as they were.
        assertFalse(copy.exists())
        assertEquals(
            before.replace("lineage_stage.old-1792000000", "oneos.old-1792000000").lines().sorted(),
            fr.snapshot().lines().sorted(),
        )
        // The old copies can still be listed and deleted.
        val r = fr.run(RootScript.Verb.OLD_LIST)
        ok(r)
        assertTrue(r.reply.infos.any { it.contains("both") })
        assertEquals(listOf("old oneos.old-1792000000"), r.reply.results.map { it.split(" ").take(2).joinToString(" ") })
        ok(fr.run(RootScript.Verb.PURGE, "oneos.old-1792000000"))
        assertTrue(File(old, "data/system/packages.xml").isFile)
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
    }

    @Test
    fun oldCopiesKeepTheirNameWhenTheNewOneIsTaken() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val tmp = File(fr.root, "data/local/tmp")
        val a = legacyCopy(fr, "lineage_stage.old-1792000001-77")
        val taken = legacyCopy(fr, "lineage_stage.old-1792000002")
        val there = File(tmp, "oneos.old-1792000002").apply { mkdirs() }
        // A link with an old copy's name is never followed or renamed.
        val link = File(tmp, "lineage_stage.old-1792000003")
        java.nio.file.Files.createSymbolicLink(link.toPath(), fr.stage.toPath())
        val r = fr.run(RootScript.Verb.OLD_LIST)
        ok(r)
        assertTrue(File(tmp, "oneos.old-1792000001-77/data/system/packages.xml").isFile)
        assertFalse(a.exists())
        assertTrue(taken.isDirectory)
        assertTrue(there.isDirectory)
        assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
        assertFalse(File(tmp, "oneos.old-1792000003").exists())
        assertEquals(
            setOf("oneos.old-1792000001-77", "oneos.old-1792000002", "lineage_stage.old-1792000002"),
            r.reply.results.filter { it.startsWith("old ") }.map { it.split(" ")[1] }.toSet(),
        )
    }

    @Test
    fun anOldPathThatIsALinkIsNeverUsed() = eachShell { fr ->
        val other = File(fr.root, "elsewhere").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(fr.legacy.toPath(), other.toPath())
        val s = Stager(fr)
        ok(s.begin())
        assertTrue(File(fr.stage, "bin/oneos_root.sh").isFile)
        assertTrue(java.nio.file.Files.isSymbolicLink(fr.legacy.toPath()))
        assertTrue(other.list()!!.isEmpty())
    }

    @Test
    fun fullLogsChoiceIsWrittenOnlyAfterLaunchChecks() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val env = File(fr.stage, "session.env")
        assertTrue(env.readLines().contains("ONEOS_FULL_LOGS=1"))
        refused(s.launch(fullLogs = "0"), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_FULL_LOGS=0"))
        // The 8-word launch (no fullLogs) still means on.
        refused(s.launch(), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_FULL_LOGS=1"))
        refused(s.launch(fullLogs = "1"), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_FULL_LOGS=1"))
        val before = env.readText()
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { s.launch(fullLogs = "2") }
        assertEquals(before, env.readText())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "2")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "0")).isEmpty())
    }

    @Test
    fun shareFilesChoiceIsWrittenOnlyAfterLaunchChecks() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val env = File(fr.stage, "session.env")
        assertTrue(env.readLines().contains("ONEOS_SHARE_FILES=0"))
        refused(s.launch(shareFiles = "1"), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_SHARE_FILES=1"))
        // The shorter launches (no shareFiles) still mean off.
        refused(s.launch(), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_SHARE_FILES=0"))
        val before = env.readText()
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { s.launch(shareFiles = "2") }
        assertEquals(before, env.readText())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "1", "2")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "1", "1")).isEmpty())
    }

    @Test
    fun launchCscFeatureMaskIsZeroTo31() {
        val base = listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "1", "0", "1", "0")
        for (ok in listOf("0", "5", "31")) assertTrue(ok, RootScript.problems(RootScript.Verb.LAUNCH, base + ok).isEmpty())
        for (bad in listOf("32", "-1", "07", "x", "")) assertTrue(bad, RootScript.problems(RootScript.Verb.LAUNCH, base + bad).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, base + "31" + "0").isNotEmpty())
    }

    /** 12-20: launch's 14th argument, the fix state for the in-guest agent (guest_agent.sh); root checks the app's pattern. */
    @Test
    fun launchFixStateIsTheAppsPattern() {
        val base = listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "0", "1", "0", "1", "0", "31")
        val longest = "1:s:100:9007199254740992:9007199254740992:" + List(64) { "9007199254740992" }.joinToString(",") + ":0"
        for (ok in listOf("1:s:1:0:0:-:0", "1:t:100:12:11:3,5,9:1", longest)) {
            assertTrue(ok.take(40), RootScript.problems(RootScript.Verb.LAUNCH, base + ok).isEmpty())
        }
        assertEquals(1131, longest.length)
        val bad = listOf(
            "", "0", "1:s:0:0:0:-:0", "1:s:101:0:0:-:0", "1:x:5:0:0:-:0", "1:s:5:01:0:-:0", "1:s:5:0:0::0", "1:s:5:0:0:-:2",
            "2:s:5:0:0:-:0", "1:s:5:0:0:-:0:", "1:s:5:0:0:,:0", "1:s:5:0:0:1;id:0", "1:s:5:0:0:1 2:0", longest.replace(":0", ",1:0"),
        )
        for (b in bad) assertTrue(b.take(40), RootScript.problems(RootScript.Verb.LAUNCH, base + b).isNotEmpty())
        // One pattern: the app's token (LiveGate, what LaunchJob passes), this check and root's is_fix_state.
        assertEquals(com.fahadali.oneos.core.model.LiveGate.PATTERN, RootScript.HOTFIX_TOKEN.pattern)
        val shPattern = RootScript.HOTFIX_TOKEN.pattern.removePrefix("^").removeSuffix("$")
        assertTrue(Shipped.rootScript.readText().contains("grep -Eqx '$shPattern'"))
        val rendered = com.fahadali.oneos.core.model.LiveGate(true, 57, 12, 11, (1L..70L).toSet(), false).render()
        assertTrue(rendered, RootScript.problems(RootScript.Verb.LAUNCH, base + rendered).isEmpty())
        // Only the 14th argument may have ':' and ','.
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, base.dropLast(1) + "1:s:1:0:0:-:0").isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, base + "1:s:1:0:0:-:0" + "0").isNotEmpty())
    }

    @Test
    fun launchFixStateIsCheckedByRootToo() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val base = listOf("session", s.code, "0123456789abcdef", "0", "1", "0", "0", "0", "1", "0", "1", "0", "31")
        refused(fr.run(RootScript.Verb.LAUNCH, *(base + "1:t:57:12:11:3,5:0").toTypedArray()), "test root: every launch check passed")
        val good = "1:s:5:0:0:-:0"
        val text = RootScript.launcher(RootScript.Verb.LAUNCH, base + good, fr.scriptSha, fr.script.size.toLong(), fr.layout)
        for (bad in listOf("1:s:0:0:0:-:0", "1:s:5:0:0:-:0:", "1:s:5:01:0:-:0", "1:x:5:0:0:-:0")) {
            val r = fr.sh(text.replace(" $good\n", " $bad\n"))
            assertEquals("$bad: $r", RootScript.EXIT_USAGE, r.exit)
        }
        // Nothing for the agent is written by a launch that stops at a check.
        assertFalse(File(fr.stage, "session/hotfix.env").exists())
        assertFalse(File(fr.stage, "session/host_apk").exists())
    }

    @Test
    fun mediaChipChoiceIsScopedToOneUi95() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val launch = listOf("session", s.code, "0123456789abcdef", "0", "1", "0", "0", "0", "1", "0")
        val verb = RootScript.Verb.LAUNCH
        assertTrue(RootScript.problems(verb, launch + "2").isNotEmpty())
        refused(fr.run(verb, *(launch + "0").toTypedArray()), "the media chip option is unavailable")
        refused(fr.run(verb, *(launch + "1").toTypedArray()), "test root: every launch check passed")

        Stager(fr, Profiles.S_ULTRA_8850, Images.ID_ONEUI95).prepare("aside")
        refused(fr.run(verb, *(launch + "0").toTypedArray()), "test root: every launch check passed")
        refused(fr.run(verb, *launch.toTypedArray()), "test root: every launch check passed")

        fr.props["ro.product.model"] = "SM-F971B"
        fr.props["ro.product.device"] = "h8q"
        fr.props["ro.soc.model"] = "SM8850"
        fr.writeProps()
        Stager(fr, Profiles.FOLD8, Images.ID_ONEUI95).prepare("aside")
        refused(fr.run(verb, *(launch + "0").toTypedArray()), "test root: every launch check passed")
    }

    @Test
    fun nowPlayingChoiceIsScopedToPixel18() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val launch = listOf("session", s.code, "0123456789abcdef", "0", "1", "0", "0", "0", "1", "0", "1")
        val verb = RootScript.Verb.LAUNCH
        assertTrue(RootScript.problems(verb, launch + "2").isNotEmpty())
        // 0.5.77: a 13th argument is the One UI 9.5 CSC feature mask (0..31); a 14th is refused.
        assertTrue(RootScript.problems(verb, launch + "1" + "0").isEmpty())
        assertTrue(RootScript.problems(verb, launch + "1" + "0" + "0").isNotEmpty())
        assertTrue(RootScript.problems(verb, launch + "1").isEmpty())
        refused(fr.run(verb, *(launch + "1").toTypedArray()), "the Now Playing option is unavailable")
        refused(fr.run(verb, *(launch + "0").toTypedArray()), "test root: every launch check passed")
        refused(fr.run(verb, *launch.toTypedArray()), "test root: every launch check passed")

        fr.props["ro.product.model"] = "SM-A366B"
        fr.props["ro.product.device"] = "a36xq"
        fr.props["ro.soc.model"] = "SM6475"
        fr.writeProps()
        Stager(fr, Profiles.A36, Images.ID_PIXEL18_PANTHER).prepare("aside")
        refused(fr.run(verb, *(launch + "1").toTypedArray()), "test root: every launch check passed")
    }

    @Test
    fun verboseBootChoiceIsWrittenOnlyAfterLaunchChecks() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val env = File(fr.stage, "session.env")
        refused(s.launch(verboseBoot = "1"), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_VERBOSE_BOOT=1"))
        refused(s.launch(), "test root: every launch check passed")
        assertTrue(env.readLines().contains("ONEOS_VERBOSE_BOOT=0"))
        val before = env.readText()
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { s.launch(verboseBoot = "2") }
        assertEquals(before, env.readText())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "0", "1;reboot")).isNotEmpty())
    }

    @Test
    fun interruptedUpdateRetainsItsIdentityAndDataThroughRepeatedRetries() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val guestData = File(fr.stage, "data/kept-apps").apply { parentFile.mkdirs(); writeText("user apps and settings") }
        val origin = File(fr.stage, ".oneos_stage").readText()
        s.ok(s.begin("keep"))
        assertEquals(origin, File(fr.stage, ".oneos_update").readText())
        assertFalse(File(fr.stage, ".oneos_stage").exists())
        refused(s.launch(), "update did not finish")
        // Each verb uses a fresh shell, like retrying after process death or reboot.
        s.ok(s.begin("keep"))
        assertEquals(origin, File(fr.stage, ".oneos_update").readText())
        assertEquals("user apps and settings", guestData.readText())
        for (name in s.files.keys) s.ok(s.receive(name))
        val rawIdentity = File(fr.stage, "system.raw").let { java.nio.file.Files.getAttribute(it.toPath(), "unix:ino") }
        s.ok(fr.run(RootScript.Verb.KEEP_RAW, s.raw.size.toString(), Hashes.sha256(s.raw)))
        assertEquals(rawIdentity, java.nio.file.Files.getAttribute(File(fr.stage, "system.raw").toPath(), "unix:ino"))
        s.ok(s.table())
        s.ok(s.env())
        s.ok(s.finish())
        assertFalse(File(fr.stage, ".oneos_update").exists())
        assertTrue(File(fr.stage, ".oneos_stage").isFile)
        assertEquals("user apps and settings", guestData.readText())
        refused(s.launch(), "test root: every launch check passed")
    }

    private fun bring(fr: FakeRoot, vararg lines: String): FakeRoot.Run {
        val b = lines.joinToString("") { "$it\n" }.toByteArray()
        return fr.run(RootScript.Verb.BRING_COLLECT, b.size.toString(), stdin = b)
    }

    /** Bring apps (0.4.75): the chosen apps' APKs and One UI data are copied into the stage; One UI's are only read. */
    @Test
    fun bringCopiesTheChosenAppsIntoTheStageAndLeavesOneUiAlone() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val chat = "org.example.chat"
        fr.hostApp(chat, listOf("base.apk", "split_config.arm64_v8a.apk"))
        File(fr.hostCe(chat), "shared_prefs").mkdirs()
        File(fr.hostCe(chat), "shared_prefs/login.xml").writeText("signed in")
        File(fr.hostCe(chat), ".hidden").writeText("dot file")
        File(fr.hostCe(chat), "cache").mkdirs()
        File(fr.hostCe(chat), "cache/big").writeText("not worth bringing")
        File(fr.hostCe(chat), "code_cache").mkdirs()
        File(fr.hostDe(chat), "device.db").writeText("device protected")
        fr.hostApp("org.example.other")
        File(fr.hostCe("org.example.other"), "untouched").writeText("not chosen")
        val host = File(fr.root, "proc/1/root")
        val hostBefore = fr.listing(host) + fr.listing(File(fr.root, "data/app"))
        val beside = fr.stage.parentFile.list()!!.sorted()

        val r = bring(fr, chat, "org.example.gone")
        s.ok(r)
        assertEquals("1", r.reply.ok!!.substringAfter("bring-collect "))
        assertTrue("$r", r.reply.results.any { it.startsWith("brought $chat ") })
        assertTrue("$r", r.reply.infos.any { it.contains("org.example.gone: not an installed user app") })
        val dir = File(fr.stage, "data/oneos_bring")
        assertEquals("700", fr.mode(dir))
        assertFalse(File(dir, "selected.list").exists())
        assertFalse(File(dir, ".incoming").exists())
        // The copy's marks: when it began, and when it was whole with the APK it was made from.
        assertTrue(File(dir, "$chat/since").readText().trim().matches(Regex("[0-9]{9,11}")))
        val stampLines = File(dir, "$chat/stamp").readLines()
        assertEquals(2, stampLines.size)
        assertTrue(stampLines[0].matches(Regex("[0-9]{9,11}")))
        assertTrue(stampLines[1].endsWith("/data/app/~~fake/$chat-1/base.apk"))
        assertEquals("$chat base.apk\n", File(dir, "$chat/apk/base.apk").readText())
        assertTrue(File(dir, "$chat/apk/split_config.arm64_v8a.apk").isFile)
        assertEquals("signed in", File(dir, "$chat/ce/shared_prefs/login.xml").readText())
        assertEquals("dot file", File(dir, "$chat/ce/.hidden").readText())
        assertEquals("device protected", File(dir, "$chat/de/device.db").readText())
        assertFalse(File(dir, "$chat/ce/cache").exists())
        assertFalse(File(dir, "$chat/ce/code_cache").exists())
        assertFalse(File(dir, "org.example.other").exists())
        assertFalse(File(dir, "org.example.gone").exists())
        assertFalse(File(fr.stage, "incoming/bring.part").exists())
        assertEquals("One UI's side changed", hostBefore, fr.listing(host) + fr.listing(File(fr.root, "data/app")))

        // A second Bring adds to the first (build 104): the app brought before stays as it is.
        File(fr.hostCe("org.example.other"), "untouched").writeText("chosen now")
        val chatBefore = fr.listing(File(dir, chat))
        s.ok(bring(fr, "org.example.other", "org.example.other"))
        assertEquals(chatBefore, fr.listing(File(dir, chat)))
        assertEquals("chosen now", File(dir, "org.example.other/ce/untouched").readText())
        assertEquals(beside, fr.stage.parentFile.list()!!.sorted())
        // Bringing an app again replaces its copy: the newer data is there, what One UI dropped
        // is gone, the guest's marks of the old copy too; no old copy stays beside the stage.
        File(dir, "$chat/applied").writeText(stampLines[0] + "\n")
        File(fr.hostCe(chat), "shared_prefs/login.xml").writeText("signed in again")
        assertTrue(File(fr.hostCe(chat), ".hidden").delete())
        val again = bring(fr, chat)
        s.ok(again)
        assertEquals("1", again.reply.ok!!.substringAfter("bring-collect "))
        assertEquals("signed in again", File(dir, "$chat/ce/shared_prefs/login.xml").readText())
        assertFalse(File(dir, "$chat/ce/.hidden").exists())
        assertFalse(File(dir, "$chat/applied").exists())
        assertEquals("chosen now", File(dir, "org.example.other/ce/untouched").readText())
        assertFalse(File(dir, ".incoming").exists())
        assertEquals(beside, fr.stage.parentFile.list()!!.sorted())
        // What a run that was cut short left of its copy is cleared by the next one; the copy that waits stays whole.
        File(dir, ".incoming/ce").mkdirs()
        File(dir, ".incoming/ce/half").writeText("half a copy")
        File(dir, ".incoming/since").writeText("1\n")
        java.nio.file.Files.setPosixFilePermissions(File(dir, ".incoming").toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        s.ok(bring(fr, "org.example.gone"))
        assertFalse(File(dir, ".incoming").exists())
        assertEquals("signed in again", File(dir, "$chat/ce/shared_prefs/login.xml").readText())

        // Remove brought apps: the folder goes, nothing else in the stage does.
        File(fr.stage, "data/kept-apps").writeText("the guest's own data")
        s.ok(fr.run(RootScript.Verb.BRING_CLEAR))
        assertFalse(dir.exists())
        assertEquals("the guest's own data", File(fr.stage, "data/kept-apps").readText())
        assertEquals(beside, fr.stage.parentFile.list()!!.sorted())
        s.ok(fr.run(RootScript.Verb.BRING_CLEAR))
        refused(s.launch(), "test root: every launch check passed")
    }

    private fun catalogLine(pkg: String, label: String = "Chat", icon: String = "iVBORw0KGgo=") = "$pkg\t$label\t$icon"

    private fun catalog(fr: FakeRoot, vararg lines: String): FakeRoot.Run {
        val b = lines.joinToString("") { "$it\n" }.toByteArray()
        return fr.run(RootScript.Verb.BRING_CATALOG, b.size.toString(), stdin = b)
    }

    /** bring-forget: the copy goes (and partials beside it), the package is recorded once, nothing else moves. */
    @Test
    fun bringForgetRemovesTheCopyAndRecordsIt() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val chat = "org.example.chat"
        val other = "org.example.other"
        fr.hostApp(chat)
        fr.hostApp(other)
        File(fr.hostCe(chat), "login").writeText("in")
        s.ok(bring(fr, chat, other))
        val dir = File(fr.stage, "data/oneos_bring")
        File(dir, ".$chat-partial").mkdirs()
        java.nio.file.Files.setPosixFilePermissions(File(dir, ".$chat-partial").toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        val beside = fr.stage.parentFile.list()!!.sorted()
        val hostBefore = fr.listing(File(fr.root, "proc/1/root")) + fr.listing(File(fr.root, "data/app"))
        val r = fr.run(RootScript.Verb.BRING_FORGET, chat)
        s.ok(r)
        assertTrue("$r", r.reply.results.any { it.startsWith("forgot $chat ") })
        assertEquals("bring-forget", r.reply.ok)
        assertFalse(File(dir, chat).exists())
        assertFalse(File(dir, ".$chat-partial").exists())
        assertTrue(File(dir, "$other/apk/base.apk").isFile)
        assertEquals("$chat\n", File(dir, ".forget").readText())
        assertEquals("600", fr.mode(File(dir, ".forget")))
        assertEquals(beside, fr.stage.parentFile.list()!!.sorted())
        assertEquals(hostBefore, fr.listing(File(fr.root, "proc/1/root")) + fr.listing(File(fr.root, "data/app")))
        // Again (no copy left) and another: no duplicates, still recorded.
        s.ok(fr.run(RootScript.Verb.BRING_FORGET, chat))
        s.ok(fr.run(RootScript.Verb.BRING_FORGET, "org.example.never"))
        assertEquals("org.example.never\n$chat\n".lines().filter { it.isNotEmpty() }.sorted(), File(dir, ".forget").readLines())
        assertTrue(File(dir, "$other/apk/base.apk").isFile)
        // A bad name is refused before anything is touched; so is a stage with a session.
        val before = fr.snapshot()
        for (bad in listOf("../x", "chat", "a.b/c", ".hidden.x", "a..b", "x.y;id")) {
            assertTrue(bad, RootScript.problems(RootScript.Verb.BRING_FORGET, listOf(bad)).isNotEmpty())
            // Only what the launcher could carry reaches the script (a ';' never does): its own check refuses the rest.
            if (bad.none { it == ';' }) {
                val rb = fr.runUnchecked(RootScript.Verb.BRING_FORGET, chat, bad)
                assertEquals("$bad: $rb", RootScript.EXIT_USAGE, rb.exit)
            }
        }
        assertEquals(before, fr.snapshot())
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        refused(fr.run(RootScript.Verb.BRING_FORGET, other), "a session is starting or running")
        assertTrue(File(dir, "$other/apk/base.apk").isFile)
    }

    /** debloat (0.5.32): a good list is written whole (root's, 0644); an empty one removes it; a bad line writes nothing. */
    @Test
    fun debloatWritesTheListOrNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val list = File(fr.stage, "debloat.list")
        fun send(text: String) = text.toByteArray().let { fr.run(RootScript.Verb.DEBLOAT, it.size.toString(), stdin = it) }
        val good = "org.example.ads\t/system/app/Ads\norg.example.cloud\t/my_product/apps_extension/X/SimSwitchFirstTime/app/Cloud_v1.2\n"
        val r = send(good)
        s.ok(r)
        assertEquals("debloat 2", r.reply.ok)
        assertEquals(good, list.readText())
        assertEquals("644", fr.mode(list))
        assertFalse(File(fr.stage, "incoming/debloat.part").exists())
        assertFalse(File(fr.stage, "debloat.new").exists())
        // Bad lines: nothing is replaced.
        for (bad in listOf(
            "org.example.ads\t/product/overlay\n",
            "org.example.ads\t/my_product/priv-app\n",
            "org.example.ads\t/system/app/../priv-app/X\n",
            "org.example.ads\tsystem/app/Ads\n",
            "notapackage\t/system/app/Ads\n",
            "org.example.ads /system/app/Ads\n",
            "org.example.ads\t/system/app/Ads\textra\n",
            "org.example.ads\t/system/app/Ads\n\norg.example.b\t/system/app/B\n",
            (1..601).joinToString("") { "org.example.a$it\t/system/app/A$it\n" },
        )) {
            val rb = send(bad)
            assertEquals("expected a refusal for [$bad]:\n$rb", RootScript.EXIT_REFUSED, rb.exit)
            assertEquals(good, list.readText())
            assertFalse(File(fr.stage, "incoming/debloat.part").exists())
        }
        assertTrue(RootScript.problems(RootScript.Verb.DEBLOAT, listOf("x")).isNotEmpty())
        assertEquals(RootScript.EXIT_USAGE, fr.run(RootScript.Verb.DEBLOAT, "262145", stdin = ByteArray(0)).exit)
        // Restore all: an empty list removes the file.
        val empty = send("")
        s.ok(empty)
        assertEquals("debloat 0", empty.reply.ok)
        assertFalse(list.exists())
        s.ok(send(good))
        // A running session refuses it and keeps the list.
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        refused(send(""), "a session is starting or running")
        assertEquals(good, list.readText())
    }

    /** bring-catalog: a good catalog is written whole; a bad line writes nothing; a session refuses it. */
    @Test
    fun bringCatalogWritesTheCatalogOrNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val dir = File(fr.stage, "data/oneos_bring_catalog")
        val good = arrayOf(catalogLine("org.example.chat", "Chat é"), catalogLine("org.example.other", "Other", "AAAA/+=="))
        val r = catalog(fr, *good)
        s.ok(r)
        assertEquals("2", r.reply.ok!!.substringAfter("bring-catalog "))
        assertEquals(good.joinToString("") { it + "\n" }, File(dir, "catalog.tsv").readText())
        assertEquals("755", fr.mode(dir))
        assertEquals("644", fr.mode(File(dir, "catalog.tsv")))
        assertFalse(File(dir, "catalog.new").exists())
        assertFalse(File(fr.stage, "incoming/catalog.part").exists())
        // Bad lines: nothing is replaced.
        val before = File(dir, "catalog.tsv").readText()
        val bads = listOf(
            catalogLine("org.example.chat") + "\n" + catalogLine("not a package"),
            catalogLine("org.example.chat") + "\n" + catalogLine("../x.y"),
            "org.example.chat\tNo icon",
            catalogLine("org.example.chat", "Bell\u0007"),
            catalogLine("org.example.chat", ""),
            catalogLine("org.example.chat", "Chat", "not base64!"),
            catalogLine("org.example.chat", "Chat", ""),
            catalogLine("org.example.chat") + "\n" + catalogLine("org.example.chat"),
            catalogLine("org.example.chat") + "\n\n" + catalogLine("org.example.other"),
            (1..401).joinToString("\n") { catalogLine("org.example.app$it") },
        )
        for (b in bads) {
            val bytes = (b + "\n").toByteArray()
            val rb = fr.run(RootScript.Verb.BRING_CATALOG, bytes.size.toString(), stdin = bytes)
            assertEquals("expected a refusal for [$b]:\n$rb", RootScript.EXIT_REFUSED, rb.exit)
            assertEquals(before, File(dir, "catalog.tsv").readText())
            assertFalse(File(dir, "catalog.new").exists())
            assertFalse(File(fr.stage, "incoming/catalog.part").exists())
        }
        // Too big, and a session.
        assertTrue(RootScript.problems(RootScript.Verb.BRING_CATALOG, listOf("x")).isNotEmpty())
        val big = fr.run(RootScript.Verb.BRING_CATALOG, "4194305", stdin = ByteArray(0))
        assertEquals(RootScript.EXIT_USAGE, big.exit)
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        refused(catalog(fr, *good), "a session is starting or running")
        assertEquals(before, File(dir, "catalog.tsv").readText())
    }

    /** bring-add: only while a session runs, only for a package of the catalog that is an installed user app. */
    @Test
    fun bringAddNeedsARunningSessionAndACatalogApp() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val chat = "org.example.chat"
        val other = "org.example.other"
        fr.hostApp(chat)
        fr.hostApp(other)
        File(fr.hostCe(chat), "login").writeText("in")
        s.ok(catalog(fr, catalogLine(chat), catalogLine("org.example.gone")))
        val dir = File(fr.stage, "data/oneos_bring")
        // No session: refused, nothing copied (a snapshot of another boot is no session).
        refused(fr.run(RootScript.Verb.BRING_ADD, chat), "no session of this system is running")
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=99999999-0000-0000-0000-000000000000\n")
        refused(fr.run(RootScript.Verb.BRING_ADD, chat), "no session of this system is running")
        assertFalse(File(dir, chat).exists())
        // A session of this boot.
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        refused(fr.run(RootScript.Verb.BRING_ADD, other), "is not in the catalog")
        refused(fr.run(RootScript.Verb.BRING_ADD, "org.example.gone"), "was not brought: not an installed user app")
        assertTrue(RootScript.problems(RootScript.Verb.BRING_ADD, listOf("../x")).isNotEmpty())
        assertFalse(File(dir, other).exists())
        val hostBefore = fr.listing(File(fr.root, "proc/1/root")) + fr.listing(File(fr.root, "data/app"))
        val r = fr.run(RootScript.Verb.BRING_ADD, chat)
        s.ok(r)
        assertEquals("1", r.reply.ok!!.substringAfter("bring-add "))
        assertTrue("$r", r.reply.results.any { it.startsWith("brought $chat ") })
        assertEquals("in", File(dir, "$chat/ce/login").readText())
        assertTrue(File(dir, "$chat/stamp").isFile)
        assertFalse(File(dir, ".incoming").exists())
        assertEquals(hostBefore, fr.listing(File(fr.root, "proc/1/root")) + fr.listing(File(fr.root, "data/app")))
        // Asked again while the session runs: the old copy is moved aside (not deleted, not refused), the new one is in place.
        File(fr.hostCe(chat), "login").writeText("in again")
        s.ok(fr.run(RootScript.Verb.BRING_ADD, chat))
        assertEquals("in again", File(dir, "$chat/ce/login").readText())
        assertEquals(1, File(dir, ".aside").list()!!.size)
        // The guest down: the next bring-collect clears what was moved aside.
        File(fr.stage, "persist_session.active").delete()
        s.ok(bring(fr, "org.example.gone"))
        assertFalse(File(dir, ".aside").exists())
        assertEquals("in again", File(dir, "$chat/ce/login").readText())
    }

    /** 0.5.31: while a session runs the bridges cover One UI's folders; bring-add reads One UI's own through the switch's read-only view. */
    @Test
    fun bringAddDuringASessionReadsOneUiThroughTheView() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val chat = "org.example.chat"
        s.ok(catalog(fr, catalogLine(chat)))
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        File(fr.stage, "guest_mntns").writeText("mnt:[4026535178]\n")
        // Without the view (an older switch): the bridged folders are the guest's, and the app is not there.
        refused(fr.run(RootScript.Verb.BRING_ADD, chat), "was not brought: not an installed user app")
        val v = File(fr.root, "mnt/oneos_oneui")
        File(v, "app/~~ab==/$chat-xy==").mkdirs()
        File(v, "app/~~ab==/$chat-xy==/base.apk").writeText("apk")
        File(v, "data/$chat").mkdirs()
        File(v, "data/$chat/login").writeText("from One UI")
        File(v, "user_de/0/$chat").mkdirs()
        val before = fr.listing(v)
        val r = fr.run(RootScript.Verb.BRING_ADD, chat)
        s.ok(r)
        val dir = File(fr.stage, "data/oneos_bring")
        assertEquals("from One UI", File(dir, "$chat/ce/login").readText())
        assertTrue(File(dir, "$chat/apk/base.apk").isFile || File(dir, "$chat/apk").list()!!.isNotEmpty())
        assertEquals(before, fr.listing(v))
    }

    /** bring-status (build 104): read only; what waits, what the guest did with it, and what is newer on One UI. */
    @Test
    fun bringStatusTellsWhatBecameOfEachCopyAndWhatIsNewer() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        fun status(): FakeRoot.Run = fr.run(RootScript.Verb.BRING_STATUS).also { s.ok(it) }
        fun apps(r: FakeRoot.Run) = r.reply.results.filter { it.startsWith("app ") }.sorted()
        // Nothing brought yet.
        assertEquals("0", status().reply.ok!!.substringAfter("bring-status "))
        val chat = "org.example.chat"
        val other = "org.example.other"
        fr.hostApp(chat)
        fr.hostApp(other)
        File(fr.hostCe(chat), "databases").mkdirs()
        File(fr.hostCe(chat), "databases/msgs.db").writeText("messages")
        File(fr.hostCe(chat), "cache").mkdirs()
        File(fr.hostDe(other), "device.db").writeText("device protected")
        s.ok(bring(fr, chat, other))
        val dir = File(fr.stage, "data/oneos_bring")
        val chatStamp = File(dir, "$chat/stamp").readLines()[0]
        val otherStamp = File(dir, "$other/stamp").readLines()[0]
        val host = File(fr.root, "proc/1/root")
        val before = fr.snapshot()
        val hostBefore = fr.listing(host)
        var r = status()
        assertEquals("2", r.reply.ok!!.substringAfter("bring-status "))
        assertEquals(listOf("app $chat $chatStamp waiting same", "app $other $otherStamp waiting same"), apps(r))
        // Read only: nothing in the stage, beside it or on One UI's side changed.
        assertEquals(before, fr.snapshot())
        assertEquals(hostBefore, fr.listing(host))

        // One UI wrote to the cache only: still the same. Then to its data: newer.
        Thread.sleep(1100) // busybox find compares whole seconds
        File(fr.hostCe(chat), "cache/thumb").writeText("a thumbnail")
        assertEquals(listOf("app $chat $chatStamp waiting same", "app $other $otherStamp waiting same"), apps(status()))
        File(fr.hostCe(chat), "databases/msgs.db").writeText("more messages")
        File(fr.hostDe(other), "device.db").writeText("device protected, changed")
        r = status()
        assertEquals("$r", listOf("app $chat $chatStamp waiting data", "app $other $otherStamp waiting data"), apps(r))

        // The guest's marks: installed; failed with the installer's reason, plain characters only.
        File(dir, "$chat/applied").writeText("$chatStamp\n")
        File(dir, "$other/failed").writeText("$otherStamp 7000 Failure INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match \$(id) `id` @@OK x\n")
        r = status()
        assertEquals(listOf("app $chat $chatStamp installed data", "app $other $otherStamp failed data"), apps(r))
        val why = r.reply.results.single { it.startsWith("why ") }
        assertTrue(why, why.startsWith("why $other 7000 Failure INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match"))
        assertFalse(why, why.contains("$") || why.contains("`") || why.contains("@"))
        // Marks of an older copy do not count for this one.
        File(dir, "$chat/applied").writeText("12345\n")
        File(dir, "$other/failed").writeText("12345 old reason\n")
        assertEquals(listOf("app $chat $chatStamp waiting data", "app $other $otherStamp waiting data"), apps(status()))
        File(dir, "$chat/applied").writeText("$chatStamp\n")
        assertTrue(File(dir, "$other/failed").delete())

        // The app was updated on One UI (pm names another APK), or is gone from it.
        val pmPaths = File(fr.root, "pm_paths")
        val paths = pmPaths.readText()
        pmPaths.writeText(paths.replace("$chat-1/base.apk", "$chat-2/base.apk").lines().filterNot { it.startsWith("$other ") }.joinToString("\n"))
        assertEquals(listOf("app $chat $chatStamp installed app", "app $other $otherStamp waiting gone"), apps(status()))
        pmPaths.writeText(paths)

        // A copy of build 102 (no marks): date 0, counted as newer. An unfinished copy and foreign names: not listed.
        val legacy = "org.example.legacy"
        fr.hostApp(legacy)
        File(dir, "$legacy/apk").mkdirs()
        File(dir, "$legacy/apk/base.apk").writeText("apk")
        File(dir, "org.example.half/apk").mkdirs()
        File(dir, "org.example.half/since").writeText("1\n")
        File(dir, "notapackage").mkdirs()
        File(dir, "selected.list").writeText("$legacy\n")
        r = status()
        assertEquals("3", r.reply.ok!!.substringAfter("bring-status "))
        assertTrue("$r", apps(r).contains("app $legacy 0 waiting data"))
        assertTrue("$r", apps(r).none { it.contains("half") || it.contains("notapackage") })
        // Applied in the guest (the restore script deletes the copy and leaves its mark).
        File(dir, "$legacy/applied").writeText("0\n")
        assertTrue(File(dir, "$legacy/apk").deleteRecursively())
        assertTrue("$r", apps(status()).contains("app $legacy 0 installed data"))

        // The end of the guest's own log, plain characters only.
        File(fr.stage, "data/oneos_bring.log").writeText((1..60).joinToString("") { "[11-10 07:30:$it] $chat: line $it \$(id) @@OK\n" })
        r = status()
        val logLines = r.reply.infos.filter { it.startsWith("log ") }
        assertEquals(40, logLines.size)
        assertTrue(logLines.last(), logLines.last().contains("$chat: line 60"))
        assertTrue(logLines.none { it.contains("$") || it.contains("@") })
        assertNotNull(r.reply.ok)
        assertTrue(RootScript.problems(RootScript.Verb.BRING_STATUS, listOf("x")).isNotEmpty())
        refused(s.launch(), "test root: every launch check passed")
    }

    @Test
    fun bringRefusalsChangeNothing() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val chat = "org.example.chat"
        fr.hostApp(chat)
        File(fr.hostCe(chat), "login").writeText("signed in")
        s.ok(bring(fr, chat))
        val before = fr.snapshot()
        // A list that is not package names, one to a line: nothing is copied, the last Bring stays.
        for (line in listOf("../x", "org.example.chat/../..", "org.example.chat extra", "noDots", ".org.example", "org..example", "org.example;id")) {
            refused(bring(fr, chat, line), "the list names")
            assertEquals("after '$line'", before, fr.snapshot())
        }
        // Fewer bytes than announced.
        refused(fr.run(RootScript.Verb.BRING_COLLECT, "60000", stdin = "$chat\n".toByteArray()), "incomplete")
        assertEquals(before, fr.snapshot())
        // A session running (something mounted in the stage).
        fr.mountinfo(listOf("${fr.stage.path}/rootfs"))
        refused(bring(fr, chat), "mounted in the stage")
        refused(fr.run(RootScript.Verb.BRING_CLEAR), "mounted in the stage")
        fr.mountinfo(emptyList())
        assertEquals(before, fr.snapshot())
        // The stage's data folder as a link (to One UI's, say): never followed.
        val data = File(fr.stage, "data")
        val aside = File(fr.stage, "data.real")
        assertTrue(data.renameTo(aside))
        val elsewhere = File(fr.root, "elsewhere").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(data.toPath(), elsewhere.toPath())
        refused(bring(fr, chat), "is a link")
        assertEquals(emptyList<String>(), elsewhere.list()!!.toList())
        java.nio.file.Files.delete(data.toPath())
        assertTrue(aside.renameTo(data))
        assertEquals(before, fr.snapshot())
        // No system set up.
        assertTrue(File(fr.stage, ".oneos_stage").delete())
        refused(bring(fr, chat), "no system is set up")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { fr.run(RootScript.Verb.BRING_COLLECT, "1;reboot") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { fr.run(RootScript.Verb.BRING_CLEAR, "x") }
    }

    @Test
    fun bringCopiesSystemApksOfflineAndFromTheHostSnapshot() = eachShell { fr ->
        val stager = Stager(fr)
        stager.prepare()
        val pkg = "org.example.systemapp"
        val updated = "org.example.updated"
        val privileged = "org.example.privileged"
        val path = "/system/priv-app/Example/Example.apk"
        val updatedPath = "/data/app/~~token==/$updated-token==/base.apk"
        File(fr.root, path).apply { parentFile.mkdirs(); writeText("host base") }
        File(fr.root, "/system/priv-app/Example/split_config.apk").writeText("host split")
        val rows = File(fr.root, "pm_system").apply {
            writeText("package:$path=$pkg uid:12345\npackage:$path=$privileged uid:1000\npackage:$updatedPath=$updated uid:12346\n")
        }
        val staged = File(fr.stage, "data/oneos_bring")
        File(fr.root, updatedPath).apply { parentFile.mkdirs(); writeText("host update before handoff") }
        fr.hostCe(pkg).apply { mkdirs(); resolve("settings").writeText("host system data") }
        val collected = bring(fr, pkg, privileged)
        stager.ok(collected)
        assertEquals("bring-collect 1", collected.reply.ok)
        assertEquals("host base", File(staged, "$pkg/apk/Example.apk").readText())
        assertEquals("host split", File(staged, "$pkg/apk/split_config.apk").readText())
        assertFalse(File(staged, "$pkg/ce").exists())
        assertTrue(File(staged, "$pkg/system").isFile)
        assertFalse(File(staged, privileged).exists())
        stager.ok(catalog(fr, "$pkg\tSystem App\t-\tsystem", "$updated\tUpdated App\t-\tsystem"))
        assertEquals("600", fr.mode(File(fr.stage, "bring-system-apps")))

        // After handoff the running package manager cannot resolve host packages.
        assertTrue(rows.delete())
        File(fr.stage, "persist_session.active").writeText("format=2\nboot_id=11111111-2222-3333-4444-555555555555\n")
        val view = File(fr.root, "mnt/oneos_oneui")
        File(view, "data").mkdirs()
        File(view, updatedPath.removePrefix("/data/")).apply { parentFile.mkdirs(); writeText("host view update") }
        File(fr.root, updatedPath).writeText("guest update")
        stager.ok(fr.run(RootScript.Verb.BRING_ADD, pkg))
        stager.ok(fr.run(RootScript.Verb.BRING_ADD, updated))
        assertEquals("host view update", File(staged, "$updated/apk/base.apk").readText())
        assertFalse(File(staged, "$updated/ce").exists())
    }

    /** An unverified system path, a link, or a path that climbs cannot be brought. */
    @Test
    fun bringSkipsWhatIsNotAnInstalledUserApp() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val pmPaths = File(fr.root, "pm_paths")
        File(fr.root, "system/app/Sys").mkdirs()
        File(fr.root, "system/app/Sys/Sys.apk").writeText("system app")
        pmPaths.appendText("org.example.sys ${fr.root.path}/system/app/Sys/Sys.apk\n")
        pmPaths.appendText("org.example.climb ${fr.root.path}/data/app/../../system/app/Sys/Sys.apk\n")
        val linked = File(fr.root, "data/app/~~fake/org.example.link-1").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(linked, "base.apk").toPath(), File(fr.root, "system/app/Sys/Sys.apk").toPath())
        pmPaths.appendText("org.example.link ${linked.path}/base.apk\n")
        val r = bring(fr, "org.example.sys", "org.example.climb", "org.example.link")
        s.ok(r)
        assertEquals("0", r.reply.ok!!.substringAfter("bring-collect "))
        assertEquals(3, r.reply.infos.count { it.contains("not an installed user app") })
        assertTrue(r.reply.results.none { it.startsWith("brought ") })
        val dir = File(fr.stage, "data/oneos_bring")
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun argumentsAreCheckedBeforeTheLauncherIsBuilt() {
        assertTrue(RootScript.problems(RootScript.Verb.RECEIVE, listOf("../x", "1", "a".repeat(64))).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.RECEIVE, listOf("services_patched.jar", "1;reboot", "a".repeat(64))).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.BEGIN, listOf("wipe", "f8u", "coloros17-findn6", "n6-f8u", "4")).isNotEmpty())
        // 0.3.3: begin and finish name the set, launch carries hideGms (0 or 1).
        assertTrue(RootScript.problems(RootScript.Verb.BEGIN, listOf("new", "f8u", "coloros17-findn6", "4")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.FINISH, listOf("f8u", "coloros17-findn6", "4")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.FINISH, listOf("f8u", "coloros17-findn6", "n6-f8u", "4")))
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "\$(id)", "0", "1", "0", "0")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "2", "1", "0", "0")).isNotEmpty())
        // 0.4.23: launch carries the heat cap too (0 or 1); 0.4.25: and secIms; 0.4.32: and edmStub. All needed.
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "2", "0", "0")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "2", "0")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "0", "2")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.LAUNCH, listOf("dry", "4", "0123456789abcdef", "1", "0", "0", "0")))
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.LAUNCH, listOf("session", "4", "0123456789abcdef", "0", "1", "1", "1")))
        assertTrue(RootScript.problems(RootScript.Verb.RECOVER, listOf("x")).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.KEEP_RAW, listOf("10385141760", "a".repeat(64))))
        // Rendered, the arguments are one plain `set --` line.
        val l = RootScript.launcher(RootScript.Verb.BEGIN, listOf("new", "f8u", "coloros17-findn6", "n6-f8u", "4"), "a".repeat(64), 100)
        assertTrue(l.lines().contains("set -- begin new f8u coloros17-findn6 n6-f8u 4"))
        assertFalse(Regex("@[A-Z]+@").containsMatchIn(l))
        assertTrue(l.lines().containsAll(listOf("S=/data/local/tmp/oneos", "L=/data/local/tmp/lineage_stage")))
    }

    /** 0.5.10: an app's kernel tool (libtimer.so) is turned off only while it runs, and back on only when OneOS turned it off. */
    @Test
    fun toolAppOffAndOnTouchOnlyTheRunningToolsApp() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val pkg = "com.roottimer.app"
        val log = File(fr.root, "pm_log")
        refused(fr.run(RootScript.Verb.TOOL_APP, "off", pkg), "runs no kernel tool")
        refused(fr.run(RootScript.Verb.TOOL_APP, "on", pkg), "did not turn")
        assertFalse(log.exists())
        val proc = File(fr.root, "proc/4242").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(proc, "exe").toPath(), File("/data/app/~~ab==/$pkg-xy==/lib/arm64/libtimer.so").toPath())
        // 0.5.19: the program file itself (so nothing outside the app can start it while the app is off).
        val lib = File(fr.root, "data/app/~~ab==/$pkg-xy==/lib/arm64/libtimer.so").apply { parentFile.mkdirs(); writeText("tool") }
        java.nio.file.Files.setPosixFilePermissions(lib.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
        // Another app's tool running is not this one's.
        refused(fr.run(RootScript.Verb.TOOL_APP, "off", "com.other.app"), "runs no kernel tool")
        ok(fr.run(RootScript.Verb.TOOL_APP, "off", pkg))
        assertEquals("disable-user --user 0 $pkg\n", log.readText())
        assertEquals("---------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(lib.toPath())))
        assertEquals("$pkg 755 /data/app/~~ab==/$pkg-xy==/lib/arm64/libtimer.so\n", File(fr.stage, "tool_app_files").readText())
        assertEquals("$pkg\n", File(fr.stage, "tool_apps").readText())
        val list = fr.run(RootScript.Verb.TOOL_APP, "list")
        ok(list)
        assertEquals(listOf("tool_app $pkg"), list.reply.results)
        ok(fr.run(RootScript.Verb.TOOL_APP, "on", pkg))
        assertEquals("disable-user --user 0 $pkg\nenable --user 0 $pkg\n", log.readText())
        assertEquals("", File(fr.stage, "tool_apps").readText())
        assertEquals("rwxr-xr-x", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(lib.toPath())))
        assertEquals("", File(fr.stage, "tool_app_files").readText())
        refused(fr.run(RootScript.Verb.TOOL_APP, "on", pkg), "did not turn")
        assertTrue(RootScript.problems(RootScript.Verb.TOOL_APP, listOf("off", "x; rm -rf /")).isNotEmpty())
        assertTrue(RootScript.problems(RootScript.Verb.TOOL_APP, listOf("wipe", pkg)).isNotEmpty())
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.TOOL_APP, listOf("off", pkg)))
        assertEquals(emptyList<String>(), RootScript.problems(RootScript.Verb.TOOL_APP, listOf("list")))
    }

    /**
     * Tester builds (-Poneos.a17OnA16=true: app/build.gradle.kts ships this script with ONEOS_A17_ON_A16=1): One UI 9.5
     * on a phone still on One UI 8 (SDK 36), whose set reads the installd codes at runtime (RUNTIME_CODES). The
     * shipped script refuses the pair; the tester copy prepares and launches it with One UI 8.0's and 8.5's tables,
     * and still refuses another Android 17 system on that phone.
     */
    @Test
    fun oneUi95OnOneUi8OnlyInTheTesterScript() {
        val shipped = Shipped.rootScript.readBytes()
        val testerScript = Shipped.rootScriptText.replace("\nONEOS_A17_ON_A16=0\n", "\nONEOS_A17_ON_A16=1\n").toByteArray()
        assertFalse(shipped.contentEquals(testerScript))
        val tester = Profiles.withOneUi95OnA16(Profiles.STABLE)
        val patches = Shipped.installdFixture.parentFile
        val a85 = File(patches, "host_installd_a16.txt").readText()
        val runtimeCodes = Regex("""(?m)^RUNTIME_CODES="([^"]*)"$""").find(Shipped.rootScriptText)!!.groupValues[1]
        fun phone(fr: FakeRoot, model: String, device: String, soc: String) {
            fr.props["ro.product.model"] = model
            fr.props["ro.product.device"] = device
            fr.props["ro.soc.model"] = soc
            fr.props["ro.build.version.sdk"] = "36"
            fr.writeProps()
        }
        /** Stages [s] with a guards.txt that has RUNTIME_CODES and the phone table [installd]; the verb results. */
        fun stage(fr: FakeRoot, s: Stager, installd: String): List<FakeRoot.Run> {
            val out = mutableListOf(s.begin())
            for (n in s.files.keys) {
                out += if (n == "guards.txt") s.receive(n, "# a set's guards\n$runtimeCodes\n".toByteArray()) else s.receive(n)
            }
            out += s.receiveRaw()
            val t = InstalldTableFormat.write(
                fr.props.getValue("ro.build.fingerprint"), "/system/framework/framework.jar", Hashes.sha256(fr.frameworkJar),
                InstalldTableFormat.parseLegacy(installd),
            ).toByteArray()
            out += fr.run(RootScript.Verb.TABLE, t.size.toString(), stdin = t)
            out += s.env()
            out += s.finish()
            return out
        }
        val s22u = tester.first { it.id == Profiles.S_ULTRA_8450.id }
        // The shipped script: the S22 Ultra does not run One UI 9.5.
        eachShell(shipped) { fr ->
            phone(fr, "SM-S908B", "b0q", "SM8450")
            refused(Stager(fr, s22u, Images.ID_ONEUI95).begin(), "does not run")
        }
        // One UI 8.0's table (S22 Ultra, BP2A), core/model's test fixture.
        val a80 = File("../model/src/test/resources/host_installd_oneui80.txt").readText()
        for (installd in listOf(a85, a80)) eachShell(testerScript) { fr ->
            phone(fr, "SM-S908B", "b0q", "SM8450")
            val s = Stager(fr, s22u, Images.ID_ONEUI95)
            for (r in stage(fr, s, installd)) s.ok(r)
            refused(s.launch(), "test root: every launch check passed")
            // On a One UI 9 phone (SDK 37) the One UI 8 set is not its file set (0.5.57: root routes oneui95-a16 to SDK 36
            // phones only): refused before the installd check, as in every build.
            fr.props["ro.build.version.sdk"] = "37"
            fr.writeProps()
            refused(s.launch(), "not its file set")
        }
        // The Galaxy A56 on One UI 8.5 in the tester build: One UI 9.5 launches, its usual Android 17 system does not.
        eachShell(testerScript) { fr ->
            phone(fr, "SM-A566B", "a56x", "s5e8855")
            val color = Stager(fr, Profiles.A56)
            val runs = stage(fr, color, a85)
            for (r in runs.dropLast(3)) color.ok(r)
            refused(runs[runs.size - 3], "installd table differs")
        }
        eachShell(testerScript) { fr ->
            phone(fr, "SM-A566B", "a56x", "s5e8855")
            val color = Stager(fr, Profiles.A56)
            for (r in stage(fr, color, File(patches, "host_installd.txt").readText())) color.ok(r)
            refused(color.launch(), "Android SDK 36, the image is 37")
        }
        // 0.5.51's ColorOS testing APK: ColorOS 17 on an S22 Ultra held on One UI 8 takes One UI 8.0's and 8.5's tables
        // (tester abhera, 11-26: refused "installd table differs" at Get app installs ready).
        val s22uColor = Profiles.withColorOsOnA16(tester).first { it.id == Profiles.S_ULTRA_8450.id }
        for (installd in listOf(a85, a80)) eachShell(testerScript) { fr ->
            phone(fr, "SM-S908B", "b0q", "SM8450")
            val s = Stager(fr, s22uColor, Images.ID_FIND_X9U_IN_1105)
            for (r in stage(fr, s, installd)) s.ok(r)
            refused(s.launch(), "test root: every launch check passed")
        }
        // 0.5.57's Evolution X testing APK (-Poneos.aospOnA16=true: ONEOS_AOSP_ON_A16=1 too): Evolution X with evox-a16 on
        // the S22 Ultra held on One UI 8 prepares and launches with One UI 8.0's and 8.5's tables; the a17OnA16-only copy
        // refuses it.
        val aospScript = Shipped.rootScriptText.replace("\nONEOS_A17_ON_A16=0\n", "\nONEOS_A17_ON_A16=1\n")
            .replace("\nONEOS_AOSP_ON_A16=0\n", "\nONEOS_AOSP_ON_A16=1\n").toByteArray()
        val s22uEvox = Profiles.withAospOnA16(tester).first { it.id == Profiles.S_ULTRA_8450.id }
        assertEquals(PackageSets.ID_EVOX_A16, s22uEvox.choice(Images.ID_EVOX_GARNET)?.packageSetId)
        for (installd in listOf(a85, a80)) eachShell(aospScript) { fr ->
            phone(fr, "SM-S908B", "b0q", "SM8450")
            val s = Stager(fr, s22uEvox, Images.ID_EVOX_GARNET)
            for (r in stage(fr, s, installd)) s.ok(r)
            refused(s.launch(), "test root: every launch check passed")
        }
        // 0.5.69 (owner 12-11): every One UI 8 build (ONEOS_A17_ON_A16=1 alone) routes it too.
        for (installd in listOf(a85, a80)) eachShell(testerScript) { fr ->
            phone(fr, "SM-S908B", "b0q", "SM8450")
            val s = Stager(fr, s22uEvox, Images.ID_EVOX_GARNET)
            for (r in stage(fr, s, installd)) s.ok(r)
            refused(s.launch(), "test root: every launch check passed")
        }
    }

    @Test
    fun runtimePatchedCachesPassLaunchAndAreDeletedInsteadOfAttic() = eachShell { fr ->
        val s = Stager(fr)
        s.prepare()
        val caches = listOf(
            "oneos_Settings_patched.apk",
            "oneos_services_patched.jar",
            "surfaceflinger_unirender",
            ".surfaceflinger_unirender.src",
            "rf_patch_sys64_libstagefright_framecapture_utils.so",
            "rf_patch_sys64_libstagefright_framecapture_utils.so.src",
            "liboplus-uah-client_patched.so",
        )
        for (name in caches) {
            File(fr.stage, name).writeText("cache-$name\n")
        }
        refused(s.launch(), "test root: every launch check passed")

        // Foreign leftovers must still be refused on launch.
        for (foreign in listOf("oneos-telephony.jar", "miui-services_patched.jar")) {
            val ff = File(fr.stage, foreign)
            ff.writeText("old\n")
            refused(s.launch(), foreign)
            ff.delete()
        }

        // On keep+finish, runtime-patched caches are deleted directly rather than archived to attic/,
        // while unknown leftovers still move to attic/.
        val foreign = File(fr.stage, "miui-services_patched.jar").apply { writeText("old\n") }
        s.prepare(mode = "keep")
        assertFalse(foreign.exists())
        for (name in caches) {
            assertFalse("$name should be deleted on finish", File(fr.stage, name).exists())
        }
        val atticEntries = File(fr.stage, "attic").listFiles()?.flatMap { d ->
            d.listFiles()?.map { it.name }.orEmpty()
        }.orEmpty()
        assertTrue("foreign leftover should be archived to attic", atticEntries.contains("miui-services_patched.jar"))
        for (name in caches) {
            assertFalse("$name must not be archived to attic", atticEntries.contains(name))
        }
    }
}
