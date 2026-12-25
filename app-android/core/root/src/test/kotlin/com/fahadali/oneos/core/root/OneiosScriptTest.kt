package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.OneiosCheckOutcome
import com.fahadali.oneos.core.model.OneiosChecks
import com.fahadali.oneos.core.model.OneiosConf
import com.fahadali.oneos.core.model.OneiosConfLint
import com.fahadali.oneos.core.model.OneiosEndKind
import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.model.OneiosLogs
import com.fahadali.oneos.core.model.OneiosToolFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The OneiOS root script (`oneios_root.sh`), its launcher, runtime script
 * installation, preflight wiring, kernel updates, switches (`conf`), hardware
 * checks, session logs and boot screen staging, run under the machine's shells
 * against a fake root folder (`ONEIOS_TEST_ROOT`): nothing is started there,
 * and the script refuses the test root as uid 0.
 *
 * `oneios_switch.sh` and `oneios_return.sh` ship inside OneiOS's runtime
 * package (`scripts/`); these tests use lightweight stand-ins for them.
 */
class OneiosScriptTest {
    private val rootScript = File(Shipped.fullAssets, OneiosRoot.ASSET)

    /** OneOS's boot screen, which the iOS switch shows too: staged in the iOS stage's bin/. */
    private val bootScreenFiles = OneiosRoot.BOOT_SCREEN_FILES.map { File(Shipped.switcherAssets, it) }

    private val shells: List<String> =
        // busybox is not a shell by its own name ("busybox sh"): the others are run as <shell> -c.
        (listOf("/bin/sh") + TestShell.available().filterNot { it.appletsFirst }.map { it.path }).filter { File(it).canExecute() }.distinct()

    private val roots = mutableListOf<File>()
    private val started = mutableListOf<Process>()

    @After
    fun cleanUp() {
        // Whatever a fake getevent or a hanging stand-in still waits for ends, then every script a test left running.
        roots.forEach { r -> runCatching { File(r, "events/stop").createNewFile(); File(r, "behave/unhang").createNewFile() } }
        started.forEach { p ->
            // Process.descendants() by name: the tests compile against Android's java.lang.Process, which has none.
            runCatching {
                val handle = Class.forName("java.lang.ProcessHandle").getMethod("destroyForcibly")
                (Process::class.java.getMethod("descendants").invoke(p) as java.util.stream.Stream<*>).forEach { handle.invoke(it) }
            }
            p.destroyForcibly()
        }
        roots.forEach { it.deleteRecursively() }
    }

    private fun await(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            assertTrue("timed out waiting for: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    private inner class Fake(val sh: String) {
        val root: File = Files.createTempDirectory("oneios-fakeroot").toFile().also { roots += it }
        val stage = File(root, "data/local/tmp/oneios")
        private val uid = run("id", "-u")
        private val gid = run("id", "-g")
        val layout = OneiosRoot.Layout(stage.path, sh, File(root, "proc").path, uid, "$uid:$gid")
        private val script = rootScript.readBytes()

        init {
            File(root, "data/local/tmp").mkdirs()
            for (d in listOf("proc/1", "proc/self", "proc/sys/kernel/random")) File(root, d).mkdirs()
            val mounts = "1 0 8:1 / / rw - ext4 /dev/root rw\n"
            File(root, "proc/1/mountinfo").writeText(mounts)
            File(root, "proc/self/mountinfo").writeText(mounts)
            File(root, "proc/sys/kernel/random/boot_id").writeText("boot-1\n")
        }

        private fun run(vararg cmd: String): String =
            ProcessBuilder(*cmd).redirectErrorStream(true).start().let { p -> p.inputStream.readBytes().toString(Charsets.UTF_8).trim().also { p.waitFor() } }

        inner class Out(val exit: Int, val text: String) {
            val reply = RootReply().also { r -> text.lines().forEach { r.accept(it) } }
            val status: OneiosStatus get() = OneiosStatus.parse(reply.results)
        }

        fun verb(verb: OneiosRoot.Verb, args: List<String> = emptyList(), data: ByteArray? = null, env: Map<String, String> = emptyMap()): Out {
            val cmd = OneiosRoot.launcher(verb, args, Hashes.sha256(script), script.size.toLong(), layout)
            val pb = ProcessBuilder(sh, "-c", cmd).redirectErrorStream(true)
            pb.environment()["ONEIOS_TEST_ROOT"] = root.path
            HostTools.into(pb.environment())
            pb.environment().putAll(env)
            val p = pb.start()
            val input = when (verb.stdin) {
                OneiosRoot.Stdin.SCRIPT -> script
                OneiosRoot.Stdin.DATA -> data!!
                OneiosRoot.Stdin.NONE -> null
            }
            val writer = Thread {
                runCatching { p.outputStream.use { o -> input?.let { o.write(it) } } }
            }.also { it.start() }
            val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
            writer.join()
            return Out(p.waitFor(), text)
        }

        fun receive(kind: String, path: String, bytes: ByteArray, mode: String = "0644", sha: String = Hashes.sha256(bytes)) =
            verb(OneiosRoot.Verb.RECEIVE, listOf(kind, path, bytes.size.toString(), sha, mode), bytes)

        fun scripts() {
            for ((name, b) in listOf("oneios_switch.sh" to STANDIN_SWITCH, "oneios_return.sh" to STANDIN_RETURN)) {
                assertOk(verb(OneiosRoot.Verb.SCRIPT, listOf(name, b.size.toString(), Hashes.sha256(b)), b))
            }
            for (f in bootScreenFiles) {
                val b = f.readBytes()
                assertOk(verb(OneiosRoot.Verb.SCRIPT, listOf(f.name, b.size.toString(), Hashes.sha256(b)), b))
            }
        }

        fun runtime(withXnuhost: Boolean = true, abi: Int = 1, formats: String = "1", placeholder: Boolean = false): Out {
            assertOk(verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
            assertOk(receive("runtime", "runtime.json", "{}".toByteArray()))
            assertOk(receive("runtime", "bin/stub", ByteArray(100) { 1 }, "0755"))
            if (withXnuhost) assertOk(receive("runtime", "bin/xnuhost", ELF, "0755"))
            return verb(OneiosRoot.Verb.FINISH, listOf("runtime", if (withXnuhost) "3" else "2", "0.1.0", abi.toString(), "bin/xnuhost", formats, if (placeholder) "1" else "0", "none", "none", "none"))
        }

        fun image(format: Int = 1): Out {
            assertOk(verb(OneiosRoot.Verb.BEGIN, listOf("image")))
            assertOk(receive("image", "manifest.json", "{}".toByteArray()))
            assertOk(receive("image", "os.img", ByteArray(5000) { it.toByte() }))
            assertOk(receive("image", "overlay/kernel.kc", "kc".toByteArray()))
            return verb(OneiosRoot.Verb.FINISH, listOf("image", "3", format.toString(), "27.0.1", "24A446"))
        }

        /** What xnuhost and the switch share (ready, return.request, the log). */
        val session = File(stage, "session")

        /** The way back's own folder: the state, the baseline, the pids, the keys. */
        val control = File(stage, "control")

        fun file(path: String) = File(root, path)
        fun lines(path: String): List<String> = file(path).takeIf { it.isFile }?.readLines().orEmpty()
    }

    private fun assertOk(o: Fake.Out) = assertTrue(o.text, o.exit == 0 && o.reply.ok != null)

    private fun assertRefused(o: Fake.Out, part: String) {
        assertEquals(o.text, 2, o.exit)
        assertTrue("'${o.reply.refused}' lacks '$part'", o.reply.refused.orEmpty().contains(part))
    }

    private fun each(body: (Fake) -> Unit) {
        assumeTrue("no shell to run the scripts under", shells.isNotEmpty())
        for (sh in shells) body(Fake(sh))
    }

    @Test
    fun statusOnAPhoneWithoutAStageMakesNone() = each { f ->
        val o = f.verb(OneiosRoot.Verb.STATUS)
        assertOk(o)
        assertFalse(o.status.staged)
        assertFalse(f.stage.exists())
        assertOk(f.verb(OneiosRoot.Verb.REMOVE))
        assertFalse(f.stage.exists())
    }

    @Test
    fun onlyBeginStatusAndRemoveInstallTheScript() = each { f ->
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "not in the stage")
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "3", "1", "27.0.1", "24A446")), "not in the stage")
        assertFalse(f.stage.exists())
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertTrue(File(f.stage, "bin/oneios_root.sh").isFile)
        assertEquals(Hashes.sha256(rootScript.readBytes()), Hashes.sha256(File(f.stage, "bin/oneios_root.sh").readBytes()))
    }

    /** Until a runtime with xnuhost is staged, the switch refuses with one line that says so. */
    @Test
    fun withoutARuntimeTheSwitchRefusesWithTheReason() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        f.scripts()
        assertOk(f.image())
        val s = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(s.staged)
        assertEquals(null, s.runtime)
        assertEquals("27.0.1", s.image?.version)
        assertEquals("24A446", s.image?.build)
        assertEquals(5004L, s.image?.bytes)
        assertFalse(s.ready)
        assertTrue(s.notReady, s.notReady!!.contains("no OneiOS runtime is staged") && s.notReady!!.contains("xnuhost"))
        assertFalse(s.notReady!!.contains("\n"))
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "no OneiOS runtime is staged")
    }

    @Test
    fun aRuntimeWithoutXnuhostCannotBeStaged() = each { f ->
        assertRefused(f.runtime(withXnuhost = false), "the runtime has no bin/xnuhost")
        assertFalse(File(f.stage, "runtime").exists())
        assertFalse(File(f.stage, "runtime.conf").exists())
    }

    @Test
    fun aStagedPairPassesTheStageChecksAndNothingStarts() = each { f ->
        assertOk(f.runtime())
        f.scripts()
        var s = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(OneiosStatus.Runtime("0.1.0", "1", "bin/xnuhost", "1", placeholder = false), s.runtime)
        assertTrue(s.notReady, s.notReady!!.contains("no iOS image set is staged"))
        assertOk(f.image())
        s = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(s.notReady.orEmpty(), s.ready)
        assertFalse(s.sessionOpen)
        // The test root never starts a session.
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "nothing was started")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "0")), "experimental tick")
        // The Android takeover's word goes the same way (the session mode is the preflight's: --mode-check below).
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover")), "nothing was started")
        // Back to One UI with no open session does nothing.
        val back = f.verb(OneiosRoot.Verb.RETURN)
        assertOk(back)
        assertEquals("return nothing", back.reply.ok)
        // An open session of this boot: the test root starts nothing, and staging is refused.
        File(f.stage, "control").mkdirs()
        File(f.stage, "control/boot").writeText("boot-1\n")
        File(f.stage, "control/state").writeText("running\n")
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.sessionOpen)
        assertRefused(f.verb(OneiosRoot.Verb.RETURN), "a session is open")
        assertRefused(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")), "an iOS session is running")
        assertRefused(f.verb(OneiosRoot.Verb.REMOVE), "an iOS session is running")
        File(f.stage, "control").deleteRecursively()
        // What root recorded: every file with its hash, the manifest included.
        assertEquals(
            setOf("runtime.json", "bin/stub", "bin/xnuhost"),
            File(f.stage, "runtime.sha256").readLines().map { it.substringAfter("  ") }.toSet(),
        )
        assertOk(f.verb(OneiosRoot.Verb.REMOVE))
        assertFalse(f.stage.exists())
    }

    /**
     * `finish runtime` installs `scripts/oneios_switch.sh` and `scripts/oneios_return.sh` from the staged runtime
     * into `$STAGE/` (mode 0700), `status` stays strictly read-only, `switch` re-syncs missing scripts and refuses
     * tampered or symlinked runtime copies, and preflight steps/refusals flow through both `status` and `switch`.
     */
    @Test
    fun finishRuntimeInstallsSessionScriptsAndRefusesTamperedCopies() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "scripts/oneios_switch.sh", STANDIN_SWITCH, "0755"))
        assertOk(f.receive("runtime", "scripts/oneios_return.sh", STANDIN_RETURN, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.0", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        val sw = File(f.stage, "oneios_switch.sh")
        val rt = File(f.stage, "oneios_return.sh")
        assertTrue(sw.isFile && rt.isFile)
        assertTrue(sw.readBytes().contentEquals(STANDIN_SWITCH))
        assertTrue(rt.readBytes().contentEquals(STANDIN_RETURN))
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(sw.toPath())))
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(rt.toPath())))

        // Preflight steps and refusals flow through status and switch.
        assertOk(f.image())
        val stOk = f.verb(OneiosRoot.Verb.STATUS)
        assertOk(stOk)
        assertTrue(stOk.text, stOk.text.contains("@@STEP stage"))
        assertTrue(stOk.status.notReady.orEmpty(), stOk.status.ready)
        val refuseFlag = File(f.stage, "preflight.refuse").apply { writeText("custom preflight failure\n") }
        val stRef = f.verb(OneiosRoot.Verb.STATUS)
        assertFalse(stRef.status.ready)
        assertEquals("custom preflight failure", stRef.status.notReady)
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "custom preflight failure")
        refuseFlag.delete()
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)

        // status stays strictly read-only if a top-level script is missing; switch re-installs it from runtime/scripts/.
        assertTrue(sw.delete())
        val stMissing = f.verb(OneiosRoot.Verb.STATUS)
        assertFalse(stMissing.status.ready)
        assertFalse("do_status must remain read-only", sw.exists())
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "nothing was started")
        assertTrue(sw.isFile && sw.readBytes().contentEquals(STANDIN_SWITCH))
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(sw.toPath())))

        // Tampering with runtime/scripts/oneios_switch.sh is refused and never overwrites $STAGE/oneios_switch.sh.
        val rtSw = File(f.stage, "runtime/scripts/oneios_switch.sh")
        rtSw.appendText("# tampered\n")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "runtime/scripts/oneios_switch.sh does not match its SHA-256")
        assertTrue(sw.readBytes().contentEquals(STANDIN_SWITCH))

        // Replacing runtime/scripts/oneios_return.sh with a symlink is refused and never overwrites $STAGE/oneios_return.sh.
        rtSw.writeBytes(STANDIN_SWITCH)
        val rtRet = File(f.stage, "runtime/scripts/oneios_return.sh")
        val target = f.file("symlink-target").apply { writeText("#!/bin/sh\necho bad\n") }
        assertTrue(rtRet.delete())
        Files.createSymbolicLink(rtRet.toPath(), target.toPath())
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "runtime/scripts/oneios_return.sh is missing or not root's")
        assertTrue(rt.readBytes().contentEquals(STANDIN_RETURN))
    }

    @Test
    fun receiveChecksSizeHashAndPath() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertRefused(f.receive("image", "os.img", ByteArray(10), sha = "0".repeat(64)), "did not arrive intact")
        assertFalse(File(f.stage, "image.new/os.img").exists())
        assertFalse(File(f.stage, "image.new/os.img.part").exists())
        val short = f.verb(OneiosRoot.Verb.RECEIVE, listOf("image", "os.img", "20", Hashes.sha256(ByteArray(10)), "0644"), ByteArray(10))
        assertRefused(short, "10 of 20 bytes")
        assertOk(f.receive("image", "os.img", ByteArray(10)))
        assertRefused(f.receive("image", "os.img", ByteArray(10)), "already received")
        // A finish that does not match what was received.
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "3", "1", "27.0.1", "24A446")), "1 of 3 files")
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "2", "1", "27.0.1", "24A446")), "1 of 2 files")
        assertOk(f.receive("image", "a/b/c.bin", ByteArray(3)))
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "2", "1", "27.0.1", "24A446")), "manifest.json was not received")
        // Nothing is staged without a begin.
        assertRefused(f.receive("runtime", "bin/xnuhost", ELF, "0755"), "begin first")
    }

    /**
     * Kernel updates (docs/oneios.md, "Kernel updates"): `kbinput` stages the
     * prelink inputs, `finish kernel` activates the phone-built collection
     * atomically (hashes, lists, manifest, configs, receipt), and the old set
     * stays as the fallback (`restore kernel`). A swapped binary with stale
     * hashes or configs is impossible: root rewrites every one of them before
     * the set counts as staged, and any half-state fails the preflight.
     */
    @Test
    fun kernelUpdatesSwapHashesConfigsAndKeepAFallback() = each { f ->
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val xnu = ByteArray(100) { it.toByte() }
        val xnuSha = Hashes.sha256(xnu)
        // A runtime that carries a kernel.
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "3", "0.1.0", "1", "bin/xnuhost", "1", "0", bid, xnuSha, "xnu-12377.121.6")))
        assertEquals(bid, f.verb(OneiosRoot.Verb.STATUS).status.runtimeKernel!!.buildId)
        // An image set with a kernel collection.
        val kc1 = ByteArray(5000) { (it % 251).toByte() }
        val kc1Sha = Hashes.sha256(kc1)
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifestWithKc(kc1.size, kc1Sha)))
        assertOk(f.receive("image", "kernel.kc", kc1, "0644"))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
        assertOk(f.receive("image", "os.img", ByteArray(100)))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", "27.0.1", "24A446")))
        // No fallback kept yet: restoring refuses and changes nothing.
        assertRefused(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")), "no previous kernel set")
        assertEquals("$kc1Sha  kernel.kc", shaLine(File(f.stage, "image.sha256"), "kernel.kc"))
        // Runtime-bundled pairing table (rtkb) and the user's kernelcache.
        runtimeKb(f, "24A446", "3".repeat(64))
        assertTrue(runCatching { f.verb(OneiosRoot.Verb.KBINPUT, listOf("xnu.macho", "10", "a".repeat(64)), ByteArray(10)) }.isFailure)
        val kcIn = ByteArray(300) { (it * 3).toByte() }
        val kcInSha = Hashes.sha256(kcIn)
        assertOk(f.verb(OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", kcIn.size.toString(), kcInSha), kcIn))
        val stKb = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(1, stKb.kb.inputs)
        assertEquals("3".repeat(64), stKb.runtimeKbs["24A446"]?.kernelcacheSha256)
        // A phone-built kernel from this xnu and this kernelcache.
        val kc2 = ByteArray(6000) { (it % 251).toByte() }
        val kc2Sha = Hashes.sha256(kc2)
        makeKernelOut(f, kc2, xnuSha, kcInSha)
        // A refused activation changes nothing and leaves no stray files behind.
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", "0".repeat(64), bid)), "the built kernel.kc is not ${"0".repeat(64)}")
        assertEquals(kc1Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals("$kc1Sha  kernel.kc", shaLine(File(f.stage, "image.sha256"), "kernel.kc"))
        assertFalse(File(f.stage, "image").list()!!.any { it.endsWith(".new") || it.endsWith(".new2") || it.endsWith(".new3") })
        // A collection paired from another xnu is not activated either.
        val kc3 = ByteArray(6000) { (it % 241).toByte() }
        makeKernelOut(f, kc3, "0".repeat(64), kcInSha)
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc3), bid)), "not from this runtime's xnu")
        makeKernelOut(f, kc2, xnuSha, kcInSha)
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid)))
        // The swap: the files, every hash and list, the configs, and the receipt.
        assertEquals(kc2Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals("$kc2Sha  kernel.kc", shaLine(File(f.stage, "image.sha256"), "kernel.kc"))
        assertEquals("${Hashes.sha256(File(f.stage, "image/manifest.json").readBytes())}  manifest.json", shaLine(File(f.stage, "image.sha256"), "manifest.json"))
        assertTrue(File(f.stage, "image/manifest.json").readText().contains("\"sha256\": \"$kc2Sha\""))
        assertEquals(bid, File(f.stage, "image.conf").readLines().first { it.startsWith("kernel_build_id=") }.substringAfter('='))
        assertEquals(kc2Sha, File(f.stage, "image.conf").readLines().first { it.startsWith("kernel_kc_sha256=") }.substringAfter('='))
        val st = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(bid, st.imageKernel!!.buildId)
        assertEquals(kc2Sha, st.imageKernel.kcSha256)
        assertTrue(st.imageKernel.hasFallback)
        val receipt = File(f.stage, "logs").list()!!.single { it.startsWith("update-") && it.endsWith(".log") }
        assertTrue(File(f.stage, "logs/$receipt").readText().contains("from: kernel.kc $kc1Sha"))
        // The fallback restores everything, with its own receipt.
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertEquals(kc1Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals("$kc1Sha  kernel.kc", shaLine(File(f.stage, "image.sha256"), "kernel.kc"))
        assertTrue(File(f.stage, "image/manifest.json").readText().contains("\"sha256\": \"$kc1Sha\""))
        assertEquals(2, File(f.stage, "logs").list()!!.count { it.startsWith("update-") })
        val st2 = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals("unknown", st2.imageKernel!!.buildId)
        assertEquals(kc1Sha, st2.imageKernel.kcSha256)
        // Refused during a session: nothing changes.
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid)), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", "1", Hashes.sha256("a".toByteArray())), "a".toByteArray()), "session is running")
        assertEquals(kc1Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
    }

    /**
     * OneiOS issue 86: `finish kernel` used basic-regex `grep -v '^kernel_build_id=\|^kernel_kc_sha256='`, which
     * Android's toybox grep does not alternate on, so every second kernel update kept the old `kernel_build_id=`
     * above the new one and `status` (`conf` with `head -n 1`) kept reporting the old kernel forever. Now `finish
     * kernel` strips prior keys with `awk` (no `\|` in `oneios_root.sh`), and `conf`/`restore` read the last line so
     * phones with already-duplicated `image.conf` files recover immediately on `status`.
     */
    @Test
    fun aSecondKernelUpdateReplacesKernelBuildIdInImageConfAndHealsDuplicates() = each { f ->
        val scriptText = File(Shipped.fullAssets, "root/oneios_root.sh").readText()
        assertFalse(
            "oneios_root.sh must not use basic-regex \\| with grep (toybox ignores it)",
            scriptText.lines().any { l -> !l.trimStart().startsWith("#") && l.contains("grep ") && l.contains("\\|") },
        )
        val bid1 = "xnu-12377.121.6-ios-27.0.1-24A446-111111111111"
        val bid2 = "xnu-12377.121.6-ios-27.0.1-24A446-222222222222"
        val xnu = ByteArray(100) { it.toByte() }
        val xnuSha = Hashes.sha256(xnu)
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "3", "0.1.45", "1", "bin/xnuhost", "1", "0", bid2, xnuSha, "xnu-12377.121.6")))
        val kc1 = ByteArray(5000) { (it % 251).toByte() }
        val kc1Sha = Hashes.sha256(kc1)
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifestWithKc(kc1.size, kc1Sha)))
        assertOk(f.receive("image", "kernel.kc", kc1, "0644"))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
        assertOk(f.receive("image", "os.img", ByteArray(100)))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", "27.0.1", "24A446")))
        runtimeKb(f, "24A446", "3".repeat(64))
        val kcIn = ByteArray(300) { (it * 3).toByte() }
        val kcInSha = Hashes.sha256(kcIn)
        assertOk(f.verb(OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", kcIn.size.toString(), kcInSha), kcIn))

        // First activation: writes bid1.
        val kc2 = ByteArray(6000) { (it % 247).toByte() }
        val kc2Sha = Hashes.sha256(kc2)
        makeKernelOut(f, kc2, xnuSha, kcInSha)
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid1)))

        // Simulate a phone already stuck from 0.5.98/0.5.99 with duplicate kernel_build_id lines in image.conf:
        // status immediately reads the latest (last) entry.
        val imageConf = File(f.stage, "image.conf")
        imageConf.appendText("kernel_build_id=$bid2\nkernel_kc_sha256=${"c".repeat(64)}\n")
        assertEquals(bid2, f.verb(OneiosRoot.Verb.STATUS).status.imageKernel!!.buildId)

        // Second activation: strips all prior kernel_build_id / kernel_kc_sha256 lines and writes exactly one pair.
        val kc3 = ByteArray(6100) { (it % 241).toByte() }
        val kc3Sha = Hashes.sha256(kc3)
        makeKernelOut(f, kc3, xnuSha, kcInSha)
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc3Sha, bid2)))
        val lines = imageConf.readLines()
        assertEquals(listOf("kernel_build_id=$bid2"), lines.filter { it.startsWith("kernel_build_id=") })
        assertEquals(listOf("kernel_kc_sha256=$kc3Sha"), lines.filter { it.startsWith("kernel_kc_sha256=") })
        val st = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(bid2, st.imageKernel!!.buildId)
        assertEquals(kc3Sha, st.imageKernel.kcSha256)
    }

    /**
     * The Galaxy A56's GPU addon in Update the kernel (docs/oneios.md, "Kernel updates"): for an iOS 16.5 (20F66)
     * set, `finish kernel` runs the staged runtime's `oneios-tool image a56-gpu-place` after the kernel is
     * activated, and moves its kernel.kc.gpuaddon, owner-trust.json and manifest.json in with image.sha256 and
     * image.ids rewritten; the set then passes the switch's own preflight (every file listed, each id and sum
     * right). `restore kernel` puts owner-trust.json and the addon (or its absence) back, and a second update
     * replaces the addon. The tool is a stand-in (`resources/oneios/a56gpu-tool.sh`).
     */
    @Test
    fun anA56SetGetsTheRuntimesGpuAddonWithTheKernelAndRestoreTakesItBack() = each { f ->
        val (kc1, bid) = a56Stage(f, "20F66")
        val trust1 = File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()
        val kc2 = ByteArray(6000) { (it % 239).toByte() }
        val addon1 = gpuMode(f, "placed", 1)
        makeKernelOut(f, kc2, xnuShaOf(f), kcInShaOf(f))
        val o = f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc2), bid))
        assertOk(o)
        val asha = Hashes.sha256(addon1)
        val tsha = Hashes.sha256(File(f.file("a56gpu/trust").path).readBytes())
        assertEquals(o.text, listOf("a56-gpu placed kernel.kc.gpuaddon $asha (${addon1.size} bytes), owner-trust.json $tsha"), o.reply.results)
        assertTrue(o.text, o.text.lines().last { it.isNotBlank() }.startsWith("@@OK finish kernel $bid"))
        assertEquals(listOf("image a56-gpu-place --stage ${f.stage.path} --out ${f.stage.path}/make-kernel/out/a56gpu"), f.lines("a56gpu/calls"))
        // The kernel, the addon, owner-trust.json and the manifest that names both; the lists hold.
        assertEquals(Hashes.sha256(kc2), Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals(asha, Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
        assertEquals(tsha, Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()))
        val manifest = File(f.stage, "image/manifest.json").readText()
        assertTrue(manifest, manifest.contains("\"sha256\": \"${Hashes.sha256(kc2)}\"") && manifest.contains("\"sha256\": \"$tsha\""))
        assertSetHolds(f)
        assertFalse(File(f.stage, "make-kernel/out").exists())
        val receipt = File(f.stage, "logs").listFiles()!!.single { it.name.startsWith("update-") }
        assertTrue(receipt.readText(), receipt.readText().contains("a56 gpu: placed: kernel.kc.gpuaddon $asha"))
        // Restore: the kernel, owner-trust.json and no addon, as before the update.
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertEquals(Hashes.sha256(kc1), Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals(Hashes.sha256(trust1), Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()))
        assertFalse(File(f.stage, "image/kernel.kc.gpuaddon").exists())
        assertSetHolds(f)
        // A restore is restorable: the placed set comes back whole.
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertEquals(asha, Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
        assertEquals(tsha, Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()))
        assertSetHolds(f)
        // A second update replaces the addon; its restore puts the first one back.
        val kc3 = ByteArray(6100) { (it % 233).toByte() }
        val addon2 = gpuMode(f, "placed", 2)
        makeKernelOut(f, kc3, xnuShaOf(f), kcInShaOf(f))
        val o2 = f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc3), bid))
        assertOk(o2)
        assertTrue(o2.text, o2.reply.results.single().startsWith("a56-gpu placed kernel.kc.gpuaddon ${Hashes.sha256(addon2)} "))
        assertEquals(Hashes.sha256(addon2), Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
        assertEquals(1, File(f.stage, "image.sha256").readLines().count { it.endsWith("  kernel.kc.gpuaddon") })
        assertSetHolds(f)
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertEquals(asha, Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
        assertEquals(Hashes.sha256(kc2), Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertSetHolds(f)
    }

    /**
     * When the tool has nothing to place (`none`), is a runtime's from before the command, fails, or writes
     * something else, the kernel is activated as today and the set keeps its owner-trust.json and its addon (one
     * staged by `oneios-tool phone addon` here): the finish says why in its `a56-gpu` line, and the set holds.
     */
    @Test
    fun anA56SetWithNothingToPlaceOrAFailingToolKeepsItsAddonAndGetsTheKernel() = each { f ->
        val staged = "NGPUADD2".toByteArray() + ByteArray(500) { 7 }
        val (_, bid) = a56Stage(f, "20F66", addon = staged)
        val trust = Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes())
        val said = mapOf(
            "none" to "a56-gpu none the runtime carries no A56 plug-ins",
            "old" to "a56-gpu none this runtime's oneios-tool has no image a56-gpu-place (an older runtime): the session stays 2D",
            "error" to "a56-gpu skipped the plug-ins are for iPhone10,3 20F65, the set is 20F66",
            "crash" to "a56-gpu skipped oneios-tool image a56-gpu-place ended with status 101: thread 'main' panicked at crates/oneios-image/src/a56gpu.rs:1:1 (a56-gpu-place)",
            "stray" to "a56-gpu skipped oneios-tool left other files than kernel.kc.gpuaddon, owner-trust.json and manifest.json",
        )
        for ((i, mode) in said.keys.withIndex()) {
            val kc = ByteArray(6000 + i) { (it % 229).toByte() }
            gpuMode(f, mode, 3)
            makeKernelOut(f, kc, xnuShaOf(f), kcInShaOf(f))
            val o = f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc), bid))
            assertOk(o)
            assertEquals(mode, listOf(said[mode]), o.reply.results)
            assertEquals(mode, Hashes.sha256(kc), Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
            assertEquals(mode, Hashes.sha256(staged), Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
            assertEquals(mode, trust, Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()))
            assertSetHolds(f)
        }
        assertEquals(said.size, f.lines("a56gpu/calls").size)
        // The restore of the last one keeps the staged addon (the kept set had it).
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertEquals(Hashes.sha256(staged), Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
        assertSetHolds(f)
    }

    /** An iOS 27 (24A446) set never runs the tool: the finish is today's, with no `a56-gpu` line. */
    @Test
    fun anIos27SetNeverRunsTheGpuPlaceStep() = each { f ->
        val (_, bid) = a56Stage(f, "24A446")
        val before = File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()
        val kc = ByteArray(6000) { (it % 227).toByte() }
        gpuMode(f, "placed", 4)
        makeKernelOut(f, kc, xnuShaOf(f), kcInShaOf(f))
        val o = f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc), bid))
        assertOk(o)
        assertEquals(o.text, emptyList<String>(), o.reply.results)
        assertTrue(o.text, o.text.lines().none { it.contains("a56") || it.contains("A56") })
        assertFalse(f.file("a56gpu/calls").exists())
        assertFalse(File(f.stage, "image/kernel.kc.gpuaddon").exists())
        assertTrue(before.contentEquals(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes()))
        assertFalse(File(f.stage, "logs").listFiles()!!.single().readText().contains("a56 gpu"))
        assertSetHolds(f)
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        assertSetHolds(f)
    }

    /**
     * The FairPlay kit onto a staged image set (`corefp-place <apk>`, docs/corefp.md): the staged runtime's
     * `oneios-tool image corefp-place` is a stand-in (`resources/oneios/corefp-tool.sh`); root checks every
     * `@@COREFP file:` line, moves the files under `image/overlay/userland/corefp/`, and rewrites image.sha256,
     * image.ids and manifest.json, so the set passes the switch's own preflight. `none` says so and writes nothing;
     * an older tool, a stray file, or a line whose SHA-256 is not the file's is refused and leaves the set as it was.
     */
    @Test
    fun corefpPlacePutsTheKitIntoTheStagedSetAndTheSetStillHolds() = each { f ->
        corefpStage(f)
        val tool = OneiosScriptTest::class.java.getResourceAsStream("/oneios/corefp-tool.sh")!!.readBytes()
        val kc = ByteArray(500) { (it % 251).toByte() }
        val apk = File(f.root, "install/base.apk").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64) { 3 }) }
        // The stand-in's two .so files.
        f.file("corefp").mkdirs()
        for (name in listOf("libCore-first.so", "libCore-second.so")) {
            f.file("corefp/$name").writeBytes(ByteArray(200 + name.length) { (it * 7).toByte() })
        }
        f.file("corefp/mode").writeText("placed\n")

        val o = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(apk.path))
        assertOk(o)
        assertTrue(o.text, o.text.contains("@@RESULT corefp placed 2 files under overlay/userland/corefp"))
        assertEquals(listOf("image corefp-place --stage ${f.stage.path} --out ${f.stage.path}/cp/out --apk ${apk.path}"), f.lines("corefp/calls"))
        // The files are in the set, with the first .so's SHA-256 in the set's lists and its manifest.
        val first = File(f.stage, "image/overlay/userland/corefp/lib/arm64-v8a/libCore-first.so")
        assertTrue(o.text, first.isFile)
        val sha = Hashes.sha256(first.readBytes())
        assertTrue(f.file("data/local/tmp/oneios/image.sha256").readText().contains("$sha  overlay/userland/corefp/lib/arm64-v8a/libCore-first.so"))
        assertTrue(File(f.stage, "image/manifest.json").readText().contains("overlay/userland/corefp/lib/arm64-v8a/libCore-first.so"))
        assertSetHolds(f)
        assertFalse(File(f.stage, "cp").exists())

        // A package with no libCoreFP.so: `none`, nothing written.
        val before = f.file("data/local/tmp/oneios/image.sha256").readText()
        f.file("corefp/mode").writeText("none\n")
        val none = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(apk.path))
        assertOk(none)
        assertEquals(listOf("corefp none none of the 1 APKs holds lib/arm64-v8a/libCoreFP.so"), none.reply.results)
        assertEquals(before, f.file("data/local/tmp/oneios/image.sha256").readText())
        assertSetHolds(f)

        // Android 11+ Play Store split install under /data/app/~~<b64>=/com.apple.android.music-<b64>=/:
        // path validation allows `~` and `=`, multiple APKs are forwarded as `--apk ...`, and symlinks /
        // group- or world-writable APKs are refused.
        val splitDir = File(f.root, "data/app/~~A1b2C3d4E5f6G7h8I9j0==/com.apple.android.music-kLmNoPqRsTuVwXyZ0123==").apply { mkdirs() }
        val baseApk = File(splitDir, "base.apk").apply { writeBytes(ByteArray(64) { 4 }) }
        val arm64Split = File(splitDir, "split_config.arm64_v8a.apk").apply { writeBytes(ByteArray(64) { 5 }) }
        f.file("corefp/mode").writeText("placed\n")
        val fromSplit = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(arm64Split.path, baseApk.path))
        assertOk(fromSplit)
        assertTrue(fromSplit.text, fromSplit.text.contains("@@RESULT corefp placed 2 files under overlay/userland/corefp"))
        assertEquals(
            "image corefp-place --stage ${f.stage.path} --out ${f.stage.path}/cp/out --apk ${arm64Split.path} --apk ${baseApk.path}",
            f.lines("corefp/calls").last(),
        )
        assertSetHolds(f)

        val linkApk = File(splitDir, "link.apk")
        Files.createSymbolicLink(linkApk.toPath(), arm64Split.toPath())
        val symRefused = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(linkApk.path))
        assertEquals(2, symRefused.exit)
        assertTrue(symRefused.text, symRefused.reply.refused!!.contains("no installed Apple Music package"))

        val writableApk = File(splitDir, "writable.apk").apply { writeBytes(ByteArray(64) { 6 }) }
        ProcessBuilder("chmod", "0666", writableApk.path).start().waitFor()
        val writableRefused = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(writableApk.path))
        assertEquals(2, writableRefused.exit)
        assertTrue(writableRefused.text, writableRefused.reply.refused!!.contains("no installed Apple Music package"))

        // A fetched folder of the stage (from `corefetch`): `corefp-place` extracts from every .apk/.xapk inside
        // and removes the fetched folder once placed (never leaving the ~80 MB APK behind).
        val fetched = File(f.stage, "corefp-fetch").apply { mkdirs() }
        val fetchedXapk = File(fetched, "com.apple.android.music.xapk").apply { writeBytes("fake xapk".toByteArray()) }
        f.file("corefp/mode").writeText("placed\n")
        val fromDir = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(fetched.path))
        assertOk(fromDir)
        assertTrue(fromDir.text, fromDir.text.contains("@@RESULT corefp placed 2 files under overlay/userland/corefp"))
        assertEquals(
            "image corefp-place --stage ${f.stage.path} --out ${f.stage.path}/cp/out --apk ${fetchedXapk.path}",
            f.lines("corefp/calls").last(),
        )
        assertFalse("fetched folder removed after placing", fetched.exists())
        assertSetHolds(f)

        // A fetched folder that yields `none` is also cleaned up.
        fetched.mkdirs()
        fetchedXapk.writeBytes("fake xapk".toByteArray())
        f.file("corefp/mode").writeText("none\n")
        val dirNone = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(fetched.path))
        assertOk(dirNone)
        assertFalse("fetched folder removed after none", fetched.exists())
        assertSetHolds(f)

        // A stray file, a wrong SHA-256, an older tool, a failing tool: refused, the set as it was.
        for (mode in listOf("stray", "wrongsum", "old", "error")) {
            f.file("corefp/mode").writeText("$mode\n")
            val r = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(apk.path))
            assertEquals(mode, 2, r.exit)
            assertTrue(mode, r.reply.refused!!.isNotEmpty())
            assertEquals(mode, before, f.file("data/local/tmp/oneios/image.sha256").readText())
            assertSetHolds(f)
        }
    }

    /** A runtime with the corefp stand-in as bin/oneios-tool and an image set of 24A446 with a kernel.kc. */
    private fun corefpStage(f: Fake) {
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val xnu = ByteArray(100) { it.toByte() }
        val tool = OneiosScriptTest::class.java.getResourceAsStream("/oneios/corefp-tool.sh")!!.readBytes()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/oneios-tool", tool, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.0", "1", "bin/xnuhost", "1", "0", bid, Hashes.sha256(xnu), "xnu-12377.121.6")))
        val kc = ByteArray(500) { (it % 251).toByte() }
        val trust = "{\n  \"cdhashes\": []\n}\n".toByteArray()
        val manifest = """
            { "format": 1, "name": "oneios-image", "os": "iOS", "version": "27.0.1", "build": "24A446",
              "files": [
                { "path": "kernel.kc", "size": ${kc.size}, "sha256": "${Hashes.sha256(kc)}", "role": "kernel", "read_only": true, "hashes": "kernel.kc.hashes" },
                { "path": "kernel.kc.hashes", "size": 8, "sha256": "${Hashes.sha256("hashes-1".toByteArray())}", "role": "hashes" },
                { "path": "overlay/userland/owner-trust.json", "size": ${trust.size}, "sha256": "${Hashes.sha256(trust)}", "role": "overlay" }
              ] }
        """.trimIndent().toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifest))
        assertOk(f.receive("image", "kernel.kc", kc, "0644"))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
        assertOk(f.receive("image", "overlay/userland/owner-trust.json", trust, "0644"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", "27.0.1", "24A446")))
        f.scripts()
        assertSetHolds(f)
    }

    // --- The FairPlay, Apple ID shim and SAPD pieces (docs/oneios.md, "Patches") ----------------------

    /** A runtime with the patches stand-in as bin/oneios-tool and an image set of 24A446 with a kernel.kc and owner-trust.json. */
    private fun patchesStage(f: Fake) {
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val xnu = ByteArray(100) { it.toByte() }
        val tool = OneiosScriptTest::class.java.getResourceAsStream("/oneios/patches-tool.sh")!!.readBytes()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/oneios-tool", tool, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.0", "1", "bin/xnuhost", "1", "0", bid, Hashes.sha256(xnu), "xnu-12377.121.6")))
        val kc = ByteArray(500) { (it % 251).toByte() }
        val trust = "{\n  \"cdhashes\": []\n}\n".toByteArray()
        val manifest = """
            { "format": 1, "name": "oneios-image", "os": "iOS", "version": "27.0.1", "build": "24A446",
              "files": [
                { "path": "kernel.kc", "size": ${kc.size}, "sha256": "${Hashes.sha256(kc)}", "role": "kernel", "read_only": true, "hashes": "kernel.kc.hashes" },
                { "path": "kernel.kc.hashes", "size": 8, "sha256": "${Hashes.sha256("hashes-1".toByteArray())}", "role": "hashes" },
                { "path": "overlay/userland/owner-trust.json", "size": ${trust.size}, "sha256": "${Hashes.sha256(trust)}", "role": "overlay" }
              ] }
        """.trimIndent().toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifest))
        assertOk(f.receive("image", "kernel.kc", kc, "0644"))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
        assertOk(f.receive("image", "overlay/userland/owner-trust.json", trust, "0644"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", "27.0.1", "24A446")))
        f.scripts()
        assertSetHolds(f)
        for (name in listOf("patches", "addon", "sapd", "kit", "corefetch")) f.file(name).mkdirs()
    }

    /** The stand-in tool's mode for one of the four commands. */
    private fun patchesMode(f: Fake, name: String, mode: String) = f.file("$name/mode").writeText("$mode\n")

    /**
     * Root's read-only `patches` (docs/oneios.md, "Patches"): the staged runtime's `oneios-tool image patches
     * --stage STAGE` (a stand-in, `resources/oneios/patches-tool.sh`) names every piece; root checks the ids,
     * their order, the states and the counts, and answers one `@@RESULT patch <id> <state> <detail>` line per
     * item and `@@RESULT patches <applied> <missing> <unknown>`. It writes nothing, not even a scratch folder.
     * An older tool, a failing one, and an answer that is not the contract's are refused and change nothing.
     */
    @Test
    fun patchesListsThePiecesOfTheStagedSetAndWritesNothing() = each { f ->
        patchesStage(f)
        val before = snapshot(f)
        val o = f.verb(OneiosRoot.Verb.PATCHES)
        assertOk(o)
        assertEquals(listOf("image patches --stage ${f.stage.path}"), f.lines("patches/calls"))
        assertEquals("patches", o.reply.ok)
        assertEquals(
            listOf(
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
            ),
            o.reply.results,
        )
        assertEquals(before, snapshot(f))
        for ((mode, why) in listOf(
            "old" to "needs a newer runtime",
            "error" to "the patch list",
            "wrongorder" to "the patch list",
            "badstate" to "the patch list",
            "badcounts" to "the patch list",
        )) {
            patchesMode(f, "patches", mode)
            val r = f.verb(OneiosRoot.Verb.PATCHES)
            assertEquals(mode, 2, r.exit)
            assertTrue("$mode: ${r.reply.refused}", r.reply.refused.orEmpty().contains(why))
            assertEquals(mode, before, snapshot(f))
        }
    }

    /**
     * Root's `addon-merge` (docs/oneios.md, "Patches"): the staged runtime's `oneios-tool image addon-merge
     * --stage STAGE --out DIR` writes kernel.kc.gpuaddon, owner-trust.json and the set's manifest.json into
     * root's empty scratch folder; root checks every word of the placed line and every file, rewrites
     * image.sha256 and image.ids and moves the three files in, so the set passes the switch's own preflight.
     * `none` says so and writes nothing; a stray file, a wrong sum, an older tool and a failing tool are
     * refused and leave the set exactly as it was.
     */
    @Test
    fun addonMergePutsTheRuntimesAddonIntoTheStagedSetAndTheSetStillHolds() = each { f ->
        patchesStage(f)
        patchesMode(f, "addon", "placed")
        val sums = f.file("data/local/tmp/oneios/image.sha256")
        val before = sums.readText()
        val o = f.verb(OneiosRoot.Verb.ADDON_MERGE)
        assertOk(o)
        assertEquals(listOf("image addon-merge --stage ${f.stage.path} --out ${f.stage.path}/addon/out"), f.lines("addon/calls"))
        assertEquals("addon-merge", o.reply.ok)
        assertEquals(1, o.reply.results.size)
        assertTrue(o.text, o.reply.results.single().startsWith("addon placed kernel.kc.gpuaddon "))
        assertTrue(o.text, o.reply.results.single().endsWith(", owner-trust.json ${Hashes.sha256(File(f.stage, "image/overlay/userland/owner-trust.json").readBytes())}"))
        assertTrue(File(f.stage, "image/kernel.kc.gpuaddon").isFile)
        assertFalse(File(f.stage, "addon").exists())
        assertSetHolds(f)

        // Nothing for this set: `none`, nothing written.
        val placed = sums.readText()
        patchesMode(f, "addon", "none")
        val none = f.verb(OneiosRoot.Verb.ADDON_MERGE)
        assertOk(none)
        assertEquals(listOf("addon none the runtime carries no add-on for this set"), none.reply.results)
        assertEquals(placed, sums.readText())
        assertSetHolds(f)

        // A stray file, a wrong sum, an older tool, a failing tool: refused, the set as it was.
        val addon = Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes())
        for (mode in listOf("stray", "wrongsum", "old", "error")) {
            patchesMode(f, "addon", mode)
            val r = f.verb(OneiosRoot.Verb.ADDON_MERGE)
            assertEquals(mode, 2, r.exit)
            assertTrue("$mode: ${r.reply.refused}", r.reply.refused!!.isNotEmpty())
            assertEquals(mode, placed, sums.readText())
            assertEquals(mode, addon, Hashes.sha256(File(f.stage, "image/kernel.kc.gpuaddon").readBytes()))
            assertFalse(mode, File(f.stage, "addon").exists())
            assertSetHolds(f)
        }
    }

    /**
     * Root's `addon-merge --replace`: the flag reaches the tool (`image addon-merge --replace --stage STAGE
     * --out DIR`), for the app's retry when the set's sidecar holds stale members. Anything else is refused.
     */
    @Test
    fun addonMergeReplaceReachesTheTool() = each { f ->
        patchesStage(f)
        patchesMode(f, "addon", "placed")
        val o = f.verb(OneiosRoot.Verb.ADDON_MERGE, listOf("replace"))
        assertOk(o)
        assertEquals(
            listOf("image addon-merge --replace --stage ${f.stage.path} --out ${f.stage.path}/addon/out"),
            f.lines("addon/calls"),
        )
        assertEquals("addon-merge", o.reply.ok)
        assertSetHolds(f)
    }

    /**
     * Root's `sapd-kit <dir>` and `sapd-place <kitdir>` (docs/oneios.md, "Patches"): the staged runtime's
     * `oneios-tool sapd kit-fetch --out DIR` writes the kit into a folder of the stage and root checks every
     * `@@KIT file:` line against what the tool wrote; `sapd-place` then puts the same three files into the
     * image set as `addon-merge` does. A kit that cannot be fetched, a stray file, a wrong sum, an older tool
     * and a failing tool are refused, leave no half-fetched folder and leave the set exactly as it was.
     */
    @Test
    fun sapdKitIsFetchedCheckedAndPlacedIntoTheStagedSet() = each { f ->
        patchesStage(f)
        val kit = File(f.stage, "sapd-kit")
        val sums = f.file("data/local/tmp/oneios/image.sha256")
        val before = sums.readText()
        patchesMode(f, "kit", "placed")
        patchesMode(f, "sapd", "placed")
        // Nothing to place from: a folder that is not there.
        assertRefused(f.verb(OneiosRoot.Verb.SAPD_PLACE, listOf(kit.path)), "is not a kit folder")
        // The kit: every file line checked against the file.
        val k = f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path))
        assertOk(k)
        assertEquals(listOf("sapd kit-fetch --out ${kit.path}"), f.lines("kit/calls"))
        assertEquals(listOf("kit placed 2 files in sapd-kit"), k.reply.results)
        assertEquals("sapd-kit", k.reply.ok)
        assertEquals(setOf("sapd/sapd-service.bin", "sapd/mescal.bin"), kit.walkTopDown().filter { it.isFile }.map { it.relativeTo(kit).path }.toSet())
        assertFalse(File(f.stage, "sapdkit").exists())
        // A folder that already holds a kit is not fetched into again without `replace`.
        assertRefused(f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path)), "is not empty")
        // `sapd-kit <dir> replace` atomically swaps a fresh verified kit over an existing one, and keeps the
        // existing kit intact if the replacement fetch fails.
        File(kit, "stale.marker").writeText("old")
        patchesMode(f, "kit", "error")
        val failReplace = f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path, "replace"))
        assertEquals(2, failReplace.exit)
        assertTrue(File(kit, "stale.marker").isFile)
        assertFalse(File(f.stage, "sapdkit").exists())
        patchesMode(f, "kit", "placed")
        val okReplace = f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path, "replace"))
        assertOk(okReplace)
        assertEquals(listOf("kit placed 2 files in sapd-kit"), okReplace.reply.results)
        assertFalse(File(kit, "stale.marker").exists())
        assertEquals(setOf("sapd/sapd-service.bin", "sapd/mescal.bin"), kit.walkTopDown().filter { it.isFile }.map { it.relativeTo(kit).path }.toSet())
        assertFalse(File(f.stage, "sapdkit").exists())
        // Placed: the same three files as the add-on, the lists rewritten, the set holds.
        val o = f.verb(OneiosRoot.Verb.SAPD_PLACE, listOf(kit.path))
        assertOk(o)
        assertEquals(listOf("image sapd-place --stage ${f.stage.path} --out ${f.stage.path}/sapd/out --kit ${kit.path}"), f.lines("sapd/calls"))
        assertEquals("sapd-place", o.reply.ok)
        assertTrue(o.text, o.reply.results.single().startsWith("sapd placed kernel.kc.gpuaddon "))
        assertTrue(File(f.stage, "image/kernel.kc.gpuaddon").isFile)
        assertFalse(File(f.stage, "sapd").exists())
        assertSetHolds(f)
        val placed = sums.readText()

        // The kit's own refusals leave no half-fetched folder and no change of the set.
        for (mode in listOf("stray", "wrongsum", "old", "error")) {
            kit.deleteRecursively()
            patchesMode(f, "kit", mode)
            val r = f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path))
            assertEquals(mode, 2, r.exit)
            assertTrue("$mode: ${r.reply.refused}", r.reply.refused!!.isNotEmpty())
            assertFalse(mode, kit.exists())
            assertFalse(mode, File(f.stage, "sapdkit").exists())
            assertEquals(mode, placed, sums.readText())
            assertSetHolds(f)
        }
        // Nothing to fetch: `none`, nothing written, nothing placed.
        patchesMode(f, "kit", "none")
        val none = f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path))
        assertOk(none)
        assertEquals(listOf("kit none the kit's index names no file for this set"), none.reply.results)
        assertFalse(kit.exists())
        assertEquals(placed, sums.readText())

        // The placing verb's own refusals, with a kit there: the set as it was.
        patchesMode(f, "kit", "placed")
        assertOk(f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit.path)))
        for (mode in listOf("stray", "wrongsum", "old", "error")) {
            patchesMode(f, "sapd", mode)
            val r = f.verb(OneiosRoot.Verb.SAPD_PLACE, listOf(kit.path))
            assertEquals(mode, 2, r.exit)
            assertTrue("$mode: ${r.reply.refused}", r.reply.refused!!.isNotEmpty())
            assertFalse(mode, File(f.stage, "sapd").exists())
            assertEquals(mode, placed, sums.readText())
            assertSetHolds(f)
        }
        assertTrue(before != placed)
    }

    /**
     * Root's `corefetch <dir>` (the Apple Music fetch): the staged runtime's `oneios-tool corefp fetch
     * --out DIR` writes the APKs into a folder of the stage and root checks every `@@APKFET file:` line
     * against what the tool wrote. `none` says so and leaves no folder; a stray file, a wrong sum, an older
     * tool and a failing tool are refused and leave no half-fetched folder behind. Never during a session.
     */
    @Test
    fun corefetchIsFetchedCheckedIntoItsFolder() = each { f ->
        patchesStage(f)
        val dir = File(f.stage, "music-kit")
        patchesMode(f, "corefetch", "placed")
        // The fetch: every file line checked against the file.
        val o = f.verb(OneiosRoot.Verb.COREFETCH, listOf(dir.path))
        assertOk(o)
        assertEquals(listOf("corefp fetch --out ${dir.path}"), f.lines("corefetch/calls"))
        assertEquals(listOf("corefetch fetched 2 files in music-kit"), o.reply.results)
        assertEquals("corefetch", o.reply.ok)
        assertEquals(
            setOf("apks/apple-music.apk", "apks/apple-music-config.apk"),
            dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.toSet(),
        )
        assertFalse(File(f.stage, "corefetch").exists())
        // A folder that already holds a fetch is not fetched into again.
        assertRefused(f.verb(OneiosRoot.Verb.COREFETCH, listOf(dir.path)), "is not empty")
        // The fetch's own refusals leave no half-fetched folder behind.
        for (mode in listOf("stray", "wrongsum", "old", "error")) {
            dir.deleteRecursively()
            patchesMode(f, "corefetch", mode)
            val r = f.verb(OneiosRoot.Verb.COREFETCH, listOf(dir.path))
            assertEquals(mode, 2, r.exit)
            assertTrue("$mode: ${r.reply.refused}", r.reply.refused!!.isNotEmpty())
            assertFalse(mode, dir.exists())
            assertFalse(mode, File(f.stage, "corefetch").exists())
        }
        // Nothing to fetch: `none`, nothing written, no folder kept.
        patchesMode(f, "corefetch", "none")
        val none = f.verb(OneiosRoot.Verb.COREFETCH, listOf(dir.path))
        assertOk(none)
        assertEquals(listOf("corefetch none no Apple Music package on this phone holds an APK to fetch"), none.reply.results)
        assertEquals("corefetch", none.reply.ok)
        assertFalse(dir.exists())
        assertFalse(File(f.stage, "corefetch").exists())
        // Refused while an iOS session is open, and nothing is made.
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        assertRefused(f.verb(OneiosRoot.Verb.COREFETCH, listOf(dir.path)), "session is running")
        assertFalse(dir.exists())
        assertFalse(File(f.stage, "corefetch").exists())
    }

    /**
     * `corefp-place <dir>` on a fetched folder of the stage (carrying an .xapk or .apk from `corefetch`):
     * passes `--apk` for every .apk/.xapk file inside, places the FairPlay kit into the set, and removes the
     * fetched folder afterwards so no APK stays on disk.
     */
    @Test
    fun corefpPlaceAcceptsFetchedFolderAndCleansItUp() = each { f ->
        corefpStage(f)
        val dir = File(f.stage, "corefp-fetch").apply { mkdirs() }
        val xapk = File(dir, "com.apple.android.music.xapk").apply { writeBytes(ByteArray(32) { 1 }) }
        f.file("corefp").mkdirs()
        for (name in listOf("libCore-first.so", "libCore-second.so")) {
            f.file("corefp/$name").writeBytes(ByteArray(200 + name.length) { (it * 7).toByte() })
        }
        f.file("corefp/mode").writeText("placed\n")
        val o = f.verb(OneiosRoot.Verb.COREFP_PLACE, listOf(dir.path))
        assertOk(o)
        assertTrue(o.text, o.text.contains("@@RESULT corefp placed 2 files under overlay/userland/corefp"))
        assertEquals(
            listOf("image corefp-place --stage ${f.stage.path} --out ${f.stage.path}/cp/out --apk ${xapk.path}"),
            f.lines("corefp/calls"),
        )
        assertFalse("fetched folder is removed after placing", dir.exists())
        assertSetHolds(f)
    }

    /** All four verbs refuse while an iOS session is open, and change nothing. */
    @Test
    fun thePiecesVerbsRefuseDuringASession() = each { f ->
        patchesStage(f)
        val sums = f.file("data/local/tmp/oneios/image.sha256")
        val before = sums.readText()
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        val kit = File(f.stage, "sapd-kit").path
        assertRefused(f.verb(OneiosRoot.Verb.PATCHES), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.ADDON_MERGE), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.SAPD_KIT, listOf(kit)), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.SAPD_PLACE, listOf(kit)), "session is running")
        assertEquals(before, sums.readText())
        assertFalse(File(f.stage, "sapd-kit").exists())
        assertFalse(File(f.stage, "addon").exists())
        assertFalse(File(f.stage, "sapd").exists())
        assertFalse(File(f.stage, "sapdkit").exists())
    }

    /** Every verb of the launcher is dispatched by the script, and its usage line names it. */
    @Test
    fun everyVerbOfTheLauncherIsDispatchedByTheScript() {
        val text = rootScript.readText()
        val usage = text.lines().single { it.contains("oneios_root.sh status|begin|") }
        for (v in OneiosRoot.Verb.entries) {
            assertTrue(v.word, text.contains("\n    ${v.word}) do_"))
            assertTrue(v.word, Regex("(^|[ |\"])" + Regex.escape(v.word) + "([|\"])").containsMatchIn(usage))
        }
    }

    /**
     * Update the kernel's two root verbs (docs/oneios.md, "Kernel updates"): `kbcache` keeps the kernelcache the
     * tool fetched from Apple and decoded only when root's own hash of it is the pin, removes the downloaded IM4P,
     * and `status` then reports it (the cache a later update builds from without a download); `kbclean` removes
     * the update's work folder and never `kb/`. Both refuse during a session.
     */
    @Test
    fun theKernelUpdateKeepsOnlyThePinnedKernelcacheAndCleansItsWork() = each { f ->
        assertOk(f.runtime())
        val work = File(f.stage, "make-kernel")
        val kc = ByteArray(4096) { (it % 253).toByte() }
        val sha = Hashes.sha256(kc)
        fun plain(file: File, mode: String) = Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString(mode))
        fun fetched(bytes: ByteArray) {
            // As the tool leaves them: the IM4P and the fetch's record in inputs/, the decode beside them.
            File(work, "inputs").mkdirs()
            plain(work, "rwxr-xr-x"); plain(File(work, "inputs"), "rwxr-xr-x")
            File(work, "inputs/kernelcache.release.v54").writeBytes(ByteArray(64) { 9 })
            File(work, "inputs/inputs.json").writeText("{}")
            File(work, "kernelcache.macho").writeBytes(bytes)
            plain(File(work, "kernelcache.macho"), "rw-r--r--")
        }
        val kbcache = OneiosRoot.Verb.KBCACHE
        assertRefused(f.verb(kbcache, listOf("4096", sha)), "no kernelcache was fetched")
        // Not the pinned one, by its hash or its size: refused, deleted, nothing in kb/.
        fetched(kc)
        assertRefused(f.verb(kbcache, listOf("4096", "0".repeat(64))), "not the one the profile pins")
        assertFalse(File(work, "kernelcache.macho").exists())
        assertFalse(File(f.stage, "kb/kernelcache.macho").exists())
        fetched(kc)
        assertRefused(f.verb(kbcache, listOf("4095", sha)), "not the one the profile pins")
        assertFalse(File(work, "kernelcache.macho").exists())
        assertEquals(null, f.verb(OneiosRoot.Verb.STATUS).status.kb.kernelcacheSha256)
        // The pinned one: into kb/ and recorded, the IM4P gone; status reports it.
        fetched(kc)
        assertOk(f.verb(kbcache, listOf("4096", sha)))
        assertEquals(sha, Hashes.sha256(File(f.stage, "kb/kernelcache.macho").readBytes()))
        assertEquals(sha, File(f.stage, "kb/kernelcache.sha256").readText().trim())
        assertFalse(File(work, "inputs").exists())
        assertFalse(File(work, "kernelcache.macho").exists())
        assertEquals(sha, f.verb(OneiosRoot.Verb.STATUS).status.kb.kernelcacheSha256)
        // kbclean: a download's parts and a build that was not activated go; kb/ stays.
        File(work, "inputs").mkdirs()
        File(work, "inputs/kernelcache.release.v54.part").writeBytes(ByteArray(10))
        File(work, "out").mkdirs()
        assertOk(f.verb(OneiosRoot.Verb.KBCLEAN))
        assertFalse(work.exists())
        assertEquals(sha, Hashes.sha256(File(f.stage, "kb/kernelcache.macho").readBytes()))
        assertTrue(f.verb(OneiosRoot.Verb.KBCLEAN).reply.ok!!.contains("nothing"))
        // The runtime's list is untouched by either: the switch's check_list of runtime/ still passes.
        assertOk(f.verb(OneiosRoot.Verb.STATUS))
        // During a session: both refused, nothing changes.
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        fetched(kc)
        assertRefused(f.verb(kbcache, listOf("4096", sha)), "session is running")
        assertRefused(f.verb(OneiosRoot.Verb.KBCLEAN), "session is running")
        assertTrue(File(work, "kernelcache.macho").isFile)
    }

    /**
     * iOS 27.2.1 (24B156) beside 24A446 (docs/oneios.md, "iOS 27.2.1"): the pairing files go to `kb-24B156/` (root's
     * `kbinput ... kb-24B156`, a fixture name of its own), `status` reports them on a `kbset` line and leaves `kb/`'s
     * line as it was, `kbcache ... kb-24B156` keeps the fetched kernelcache there, and `finish kernel` with
     * `kb-24B156 kernel/24B156/xnu.macho` activates a kernel built from the runtime's 24B156 xnu and that kernelcache,
     * only over a 24B156 image set; without the two words it checks `kernel/xnu.macho` and `kb/`, as before.
     */
    @Test
    fun aSecondBuildsKernelUsesItsOwnKbAndXnu() = each { f ->
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val bid2 = "xnu-13432.42.3-ios-27.2.1-24B156-0123456789ab"
        val xnu = ByteArray(100) { it.toByte() }
        val xnu2 = ByteArray(120) { (it * 7).toByte() }
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "kernel/24B156/xnu.macho", xnu2, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.26", "1", "bin/xnuhost", "1", "0", bid, Hashes.sha256(xnu), "xnu-12377.121.6")))
        // A 24A446 set first: a 24B156 kernel must never be activated over it.
        val kc1 = ByteArray(5000) { (it % 251).toByte() }
        fun image(version: String, build: String) {
            assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
            assertOk(f.receive("image", "manifest.json", manifestWithKc(kc1.size, Hashes.sha256(kc1))))
            assertOk(f.receive("image", "kernel.kc", kc1, "0644"))
            assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
            assertOk(f.receive("image", "os.img", ByteArray(100)))
            assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", version, build)))
        }
        image("27.0.1", "24A446")
        // The 24B156 pairing files live inside the staged runtime (runtime/lib/kb/24B156/kb.json).
        val kcIn = ByteArray(300) { (it * 5).toByte() }
        val kcInSha = Hashes.sha256(kcIn)
        runtimeKb(f, "24B156", kcInSha)
        assertFalse(File(f.stage, "kb").exists())
        var st = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(OneiosStatus.Kb(null, 0), st.kb)
        assertEquals(kcInSha, st.runtimeKbs["24B156"]?.kernelcacheSha256)
        // Apple's 24B156 kernelcache as Update the kernel fetches and decodes it, kept in kb-24B156/ by kbcache.
        val work = File(f.stage, "make-kernel")
        File(work, "inputs").mkdirs()
        Files.setPosixFilePermissions(work.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"))
        File(work, "kernelcache.macho").writeBytes(kcIn)
        Files.setPosixFilePermissions(File(work, "kernelcache.macho").toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
        assertOk(f.verb(OneiosRoot.Verb.KBCACHE, listOf(kcIn.size.toString(), kcInSha, "kb-24B156")))
        assertEquals(kcInSha, Hashes.sha256(File(f.stage, "kb-24B156/kernelcache.macho").readBytes()))
        assertFalse(File(f.stage, "kb/kernelcache.macho").exists())
        st = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(null, st.kb.kernelcacheSha256)
        assertEquals(OneiosStatus.Kb(kcInSha, 1), st.kbOf("24B156"))
        // A kernel built from the 24B156 xnu and that kernelcache.
        val kc2 = ByteArray(6000) { (it % 239).toByte() }
        val kc2Sha = Hashes.sha256(kc2)
        makeKernelOut(f, kc2, Hashes.sha256(xnu2), kcInSha)
        assertRefused(
            f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid2, "kb-24B156", "kernel/24B156/xnu.macho")),
            "the staged image set is 24A446, not 24B156",
        )
        image("27.2.1", "24B156")
        // Without the two words: kernel/xnu.macho (24A446's) and kb/, which it was not built from.
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid2)), "not from this runtime's xnu.macho")
        // Another runtime path than the one it was built from is refused too.
        assertRefused(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid2, "kb-24B156", "kernel/24B157/xnu.macho")), "no kernel/24B157/xnu.macho")
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc2Sha, bid2, "kb-24B156", "kernel/24B156/xnu.macho")))
        assertEquals(kc2Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        assertEquals(bid2, File(f.stage, "image.conf").readLines().first { it.startsWith("kernel_build_id=") }.substringAfter('='))
        val receipt = File(f.stage, "logs").list()!!.single { it.startsWith("update-") && it.endsWith(".log") }
        val text = File(f.stage, "logs/$receipt").readText()
        assertTrue(text, text.contains("xnu: ${Hashes.sha256(xnu2)} (the staged runtime's kernel/24B156/xnu.macho)"))
        assertTrue(text, text.contains("kernelcache: $kcInSha (the staged Apple kernelcache, kb-24B156)"))
        // When 24B156 is the runtime's default kernel at `kernel/xnu.macho` (OneiOS v0.1.75+), `finish kernel`
        // accepts `kb-24B156 kernel/xnu.macho` too.
        val kc3 = ByteArray(6016) { (it % 233).toByte() }
        val kc3Sha = Hashes.sha256(kc3)
        val defaultXnuSha = Hashes.sha256(File(f.stage, "runtime/kernel/xnu.macho").readBytes())
        makeKernelOut(f, kc3, defaultXnuSha, kcInSha)
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", kc3Sha, bid2, "kb-24B156", "kernel/xnu.macho")))
        assertEquals(kc3Sha, Hashes.sha256(File(f.stage, "image/kernel.kc").readBytes()))
        // The 24A446 inputs are untouched by all of it.
        assertEquals(OneiosStatus.Kb(null, 0), f.verb(OneiosRoot.Verb.STATUS).status.kb)
    }

    /**
     * Update the kernel end to end against the real `oneios-tool serve` and this root script, with the network:
     * only when `ONEIOS_TOOL_SERVE` names a tool for this machine and `ONEIOS_PROFILE` OneiOS's
     * `profiles/ios-27.0.1-iPhone18,2.toml` (it downloads Apple's 23 MB kernelcache member from Apple):
     * `ONEIOS_TOOL_SERVE=.../oneios-tool ONEIOS_PROFILE=.../ios-27.0.1-iPhone18,2.toml ./gradlew :core:root:testDebugUnitTest
     * --tests '*OneiosScriptTest.theKernelUpdateFetchesFromApple*'`. The runtime here has no kernel, so the build
     * itself is refused (`not-found`); what is checked is everything before it: the exact requests, the decoded
     * SHA-256 against the app's kb.json pin, kb/ holding it, the IM4P gone, and a second run not downloading again.
     */
    @Test
    fun theKernelUpdateFetchesFromAppleDecodesAndCachesOnThePhone() {
        val tool = System.getenv("ONEIOS_TOOL_SERVE")?.let(::File)
        val profile = System.getenv("ONEIOS_PROFILE")?.let(::File)
        assumeTrue("ONEIOS_TOOL_SERVE and ONEIOS_PROFILE name no tool and profile", tool?.canExecute() == true && profile?.isFile == true)
        val f = Fake("/bin/sh")
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "lib/profiles/ios-27.0.1-iPhone18-2.toml", profile!!.readBytes()))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "3", "0.1.0", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        val kb = com.fahadali.oneos.core.model.OneiosKb("24A446", "iPhone18,2", "349c4692a6a85df0d396681f28d2d48dc04b95c6d60df0f94d84501e3d0c57e3", "lib/kb/24A446")
        runtimeKb(f, "24A446", kb.kernelcacheSha256)
        File(f.stage, "tool").mkdirs()
        fun once(): Pair<OneiosKernelUpdate.Outcome, List<String>> {
            val s = OneiosToolSession(
                "exec '${tool!!.path}' serve --stage '${f.stage.path}' --idle 120", launch = listOf("sh", "-c"),
                environment = mapOf("TMPDIR" to File(f.stage, "tool").path),
            )
            try {
                assertTrue(s.start() is OneiosToolSession.Start.Ready)
                val asked = mutableListOf<String>()
                val io = object : OneiosKernelUpdate.Io {
                    override fun tool(cmd: String, keys: Map<String, Any?>): com.fahadali.oneos.core.model.OneiosToolFlow {
                        asked += cmd
                        var v = com.fahadali.oneos.core.model.OneiosToolFlow()
                        val end = s.call(cmd, keys) { v = v.with(it) }
                        return if (end == null) v.lost(s.ended ?: "the tool ended") else v
                    }

                    override fun root(verb: OneiosRoot.Verb, args: List<String>, data: ByteArray?): String? {
                        asked += verb.word
                        val o = f.verb(verb, args, data)
                        return if (o.exit == 0 && o.reply.ok != null) null else o.reply.refused ?: o.reply.failed ?: o.text
                    }

                    override fun phase(phase: OneiosKernelUpdate.Phase) {}
                    override fun done(line: String) {}
                    override val stopped = false
                }
                val cached = f.verb(OneiosRoot.Verb.STATUS).status.kb.kernelcacheSha256
                return OneiosKernelUpdate(f.stage.path, kb, "kernel/xnu.macho").run(io, cached) to asked
            } finally {
                s.close()
            }
        }
        val (first, asked) = once()
        assertEquals(listOf("fetch", "im4p", "kbcache", "prelink", "kbclean"), asked)
        first as OneiosKernelUpdate.Outcome.Stopped
        assertEquals("prelink" to "not-found", first.step to first.code)
        assertEquals(kb.kernelcacheSha256, Hashes.sha256(File(f.stage, "kb/kernelcache.macho").readBytes()))
        assertEquals(78_135_296L, File(f.stage, "kb/kernelcache.macho").length())
        assertFalse(File(f.stage, "make-kernel").exists())
        // Again: the cached kernelcache is used, nothing is downloaded.
        val (_, again) = once()
        assertEquals(listOf("prelink", "kbclean"), again)
    }

    /**
     * Make iOS image end to end against the real `oneios-tool serve` and this root script, with no network: only when
     * `ONEIOS_TOOL_SERVE` names a tool for this machine that has `make-image` (OneiOS 42cf43b or newer):
     * `ONEIOS_TOOL_SERVE=.../oneios-tool ./gradlew :core:root:testDebugUnitTest --tests '*OneiosScriptTest.makeIOSImage*'`.
     * The runtime is staged by root's own verbs with a kernel and one stand-in profile in `lib/profiles/`, whose IPSW
     * (nothing of Apple's: OneiOS's tests/serve.rs `stand_in_ipsw`) `oneios-tool rangeserve` serves on 127.0.0.1; the
     * pairing files are this APK's own `assets/kb/`. [OneiosMakeImage] sends the app's exact requests:
     * 1. with the room short (the tool's `ONEIOS_SERVE_TEST_FREE`): `make-image` is refused `space` at `check`, with
     *    one `space` event, before anything is fetched or written;
     * 2. with room: the tool takes the app's keys and its defaults (the profile, the runtime's kernel, kb/), fetches
     *    every member from the profile's URL, and stops at `place` (the stand-in OS image is no APFS volume), so
     *    root's `finish` is not asked; it leaves `image.new` and both lists empty and no `make/build`, and keeps the
     *    fetched members in `make/inputs` for the next run.
     * What it does not reach (no stand-in can): the decryption, the volumes, the tweaks, the prelink, `finish image`.
     */
    @Test
    fun makeIOSImageRunsTheAppsRequestsAgainstTheRealTool() {
        val tool = System.getenv("ONEIOS_TOOL_SERVE")?.let(::File)
        assumeTrue("ONEIOS_TOOL_SERVE names no oneios-tool", tool?.canExecute() == true)
        val f = Fake("/bin/sh")
        val web = File(f.root, "web").apply { mkdirs() }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val (profile, sizes) = standInIpsw(web, "http://127.0.0.1:$port/stand-in.ipsw", osLen = 9000)
        val toolPath = tool!!.path
        started += ProcessBuilder(toolPath, "rangeserve", web.path, port.toString()).redirectErrorStream(true).redirectOutput(File(f.root, "rangeserve.log")).start()
        await("rangeserve on $port") { runCatching { java.net.Socket("127.0.0.1", port).close() }.isSuccess }
        // A runtime with a kernel, staged as the app stages one (root's begin, receive, finish with the kernel's facts).
        val xnu = ByteArray(4096) { (it * 7).toByte() }
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", """{"format": 1, "kernel": {"path": "kernel/xnu.macho"}}""".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu))
        assertOk(f.receive("runtime", "lib/profiles/test.toml", profile.toByteArray()))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.13", "1", "bin/xnuhost", "1", "0", "xnu-12377-test-aaaaaaaaaaaa", Hashes.sha256(xnu), "12377")))
        runtimeKb(f, "24A446", "349c4692a6a85df0d396681f28d2d48dc04b95c6d60df0f94d84501e3d0c57e3")
        File(f.stage, "tool").mkdirs()

        class Run(val env: Map<String, String>) : OneiosMakeImage.Io {
            val asked = mutableListOf<String>()
            var view = com.fahadali.oneos.core.model.OneiosToolFlow()
            val events = mutableListOf<com.fahadali.oneos.core.model.OneiosTool.Event>()
            private var s: OneiosToolSession? = null

            override fun status(): Result<OneiosStatus> = Result.success(f.verb(OneiosRoot.Verb.STATUS).also { asked += "status" }.status)
            override fun latestRuntime(unless: String?): OneiosMakeImage.Runtime = error("the staged runtime carries a kernel: no download")
            override fun root(verb: OneiosRoot.Verb, args: List<String>, data: ByteArray?): String? {
                asked += if (verb == OneiosRoot.Verb.KBINPUT) "kbinput" else verb.word
                val o = f.verb(verb, args, data)
                return if (o.exit == 0 && o.reply.ok != null) null else o.reply.refused ?: o.reply.failed ?: o.text
            }
            override fun openTool(): Result<List<String>> {
                asked += "tool"
                val t = OneiosToolSession(
                    "exec '$toolPath' serve --stage '${f.stage.path}' --idle 120 --thermal off", launch = listOf("sh", "-c"),
                    environment = mapOf("TMPDIR" to File(f.stage, "tool").path) + env,
                )
                s = t
                return when (val st = t.start()) {
                    is OneiosToolSession.Start.Ready -> Result.success(st.hello.cmds)
                    else -> Result.failure(IllegalStateException(st.toString()))
                }
            }
            override fun closeTool() {
                s?.close()
                s = null
            }
            override fun tool(cmd: String, keys: Map<String, Any?>): com.fahadali.oneos.core.model.OneiosToolFlow {
                asked += cmd
                val t = s!!
                view = com.fahadali.oneos.core.model.OneiosToolFlow()
                val end = t.call(cmd, keys) { e -> events += e; view = view.with(e) }
                return if (end == null) view.lost(t.ended ?: "the tool ended") else view
            }
            override fun phase(phase: OneiosMakeImage.Phase) {}
            override fun done(line: String) {}
            override val stopped = false
        }
        fun once(env: Map<String, String>): Pair<OneiosMakeImage.Outcome, Run> {
            val io = Run(env)
            try {
                return OneiosMakeImage(f.stage.path).run(io) to io
            } finally {
                io.closeTool()
            }
        }
        fun nothingLeft(what: String) {
            assertEquals(what, emptyList<String>(), File(f.stage, "image.new").list()!!.toList())
            assertEquals(what, 0L, File(f.stage, "image.new.sha256").length())
            assertEquals(what, 0L, File(f.stage, "image.new.ids").length())
            assertFalse(what, File(f.stage, "make/build").exists())
        }
        // A tool from before make-image (the v0.1.12 runtime's): nothing to test against.
        val probe = OneiosToolSession(
            "exec '$toolPath' serve --stage '${f.stage.path}' --idle 10 --thermal off", launch = listOf("sh", "-c"),
            environment = mapOf("TMPDIR" to File(f.stage, "tool").path),
        )
        val cmds = try {
            (probe.start() as? OneiosToolSession.Start.Ready)?.hello?.cmds.orEmpty()
        } finally {
            probe.close()
        }
        assumeTrue("this oneios-tool has no make-image (OneiOS 42cf43b or newer has)", com.fahadali.oneos.core.model.OneiosTool.Cmd.MAKE_IMAGE in cmds)

        // 1. The room short: refused at check, nothing fetched or written; root's finish not asked.
        val (short, a) = once(mapOf("ONEIOS_SERVE_TEST_FREE" to "1000"))
        short as OneiosMakeImage.Outcome.Stopped
        assertEquals("make-image" to "space", short.step to short.code)
        assertEquals(listOf("status", "begin", "tool", "make-image"), a.asked)
        assertEquals(1, a.events.count { it is com.fahadali.oneos.core.model.OneiosTool.Event.Space })
        assertEquals(1000L, short.free)
        assertTrue("${short.need}", (short.need ?: 0) > 1000)
        assertEquals("Not enough space", com.fahadali.oneos.core.model.OneiosPlain.makeImage(short.step, short.end, short.code, short.text, short.need, short.free).title)
        assertFalse(File(f.stage, "make/inputs").exists())
        nothingLeft("space")

        // 2. With room: the app's request is taken whole, every member fetched from the profile's URL, the stop at
        // place (the stand-in OS image is no APFS volume), everything written removed but the fetched members.
        val (failed, b) = once(emptyMap())
        failed as OneiosMakeImage.Outcome.Stopped
        assertEquals("make-image" to OneiosToolFlow.End.FAILED, failed.step to failed.end)
        assertTrue(failed.text!!, "is not a raw APFS image" in failed.text!!)
        assertFalse(b.asked.any { it == "finish" || it == "fetch" || it == "tweaks" })
        val start = b.events.filterIsInstance<com.fahadali.oneos.core.model.OneiosTool.Event.Start>().single()
        assertEquals(com.fahadali.oneos.core.model.OneiosTool.Cmd.MAKE_IMAGE, start.cmd)
        assertEquals(listOf("check", "directory", "download", "decrypt", "place"), start.steps.map { it.first }.take(5))
        assertTrue(start.steps.map { it.first }.containsAll(listOf("tweaks", "seed", "kernelcache", "kernel-audit", "kernel-stubs-check", "manifest", "verify", "lists")))
        assertEquals(listOf("check", "directory", "download", "decrypt", "place"), b.events.filterIsInstance<com.fahadali.oneos.core.model.OneiosTool.Event.Step>().map { it.step })
        assertEquals(1, b.events.count { it is com.fahadali.oneos.core.model.OneiosTool.Event.Space })
        nothingLeft("failure")
        for ((name, size) in sizes) assertEquals(name, size, File(f.stage, "make/inputs/$name").length())
        assertTrue(File(f.stage, "make/inputs/inputs.json").isFile)
        assertEquals("The image couldn't be made", com.fahadali.oneos.core.model.OneiosPlain.makeImage(failed.step, failed.end, failed.code, failed.text).title)
        // The staged runtime and kb/ are as they were; no image set was staged.
        assertEquals(null, f.verb(OneiosRoot.Verb.STATUS).status.image)
    }

    /**
     * A stand-in IPSW in [web] (`stand-in.ipsw`) and its profile, as OneiOS's tests/serve.rs `stand_in_ipsw` makes
     * them (no AEA): generated members, a BuildManifest with the build identity the profile asks for, every member's
     * size and CRC-32 pinned, the profile's URL [url]. Returns the profile's text and each file `fetch` writes (by
     * its name in INDIR) with its size.
     */
    private fun standInIpsw(web: File, url: String, osLen: Int): Pair<String, Map<String, Long>> {
        fun noise(n: Int, seed: Int) = ByteArray(n) { i -> ((i * 1103515245L + seed * 12345L) ushr 7).toByte() }
        val members = listOf(
            Triple("os", "001-00001-001.dmg", noise(osLen, 31)),
            Triple("systemos", "001-00002-001.dmg", noise(70_000, 32)),
            Triple("app", "001-00003-001.dmg", noise(32_768, 33)),
            Triple("trust-static", "Firmware/001-00001-001.dmg.trustcache", noise(100, 34)),
            Triple("trust-system", "Firmware/001-00002-001.dmg.trustcache", noise(100, 35)),
            Triple("trust-app", "Firmware/001-00003-001.dmg.trustcache", noise(100, 36)),
            Triple("roothash-os", "Firmware/001-00001-001.dmg.root_hash", noise(100, 37)),
            Triple("roothash-system", "Firmware/001-00002-001.dmg.root_hash", noise(100, 38)),
            Triple("roothash-app", "Firmware/001-00003-001.dmg.root_hash", noise(100, 39)),
            Triple("kernelcache", "kernelcache.release.t1", noise(4000, 40)),
            Triple("devicetree", "Firmware/all_flash/DeviceTree.t1ap.im4p", noise(200, 41)),
        )
        val components = listOf(
            "os" to "OS", "systemos" to "Cryptex1,SystemOS", "app" to "Cryptex1,AppOS", "trust-static" to "StaticTrustCache",
            "trust-system" to "Cryptex1,SystemTrustCache", "trust-app" to "Cryptex1,AppTrustCache", "roothash-os" to "SystemVolume",
            "roothash-system" to "Cryptex1,SystemVolume", "roothash-app" to "Cryptex1,AppVolume", "kernelcache" to "KernelCache", "devicetree" to "DeviceTree",
        )
        val manifest = components.joinToString("") { (role, name) ->
            "<key>$name</key><dict><key>Info</key><dict><key>Path</key><string>${members.first { it.first == role }.second}</string></dict></dict>"
        }
        val plist = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\"><dict><key>ProductVersion</key><string>0.0.1</string>" +
            "<key>ProductBuildVersion</key><string>0T1</string><key>SupportedProductTypes</key><array><string>iTest1,1</string></array>" +
            "<key>BuildIdentities</key><array><dict><key>ApChipID</key><string>0x1234</string><key>ApBoardID</key><string>0x02</string>" +
            "<key>Info</key><dict><key>DeviceClass</key><string>t1ap</string><key>RestoreBehavior</key><string>Erase</string></dict>" +
            "<key>Manifest</key><dict>$manifest</dict></dict></array></dict></plist>"
        val all = members + listOf(Triple("buildmanifest", "BuildManifest.plist", plist.toByteArray()), Triple("restore", "Restore.plist", "<plist/>".toByteArray()))
        fun crc(b: ByteArray) = java.util.zip.CRC32().apply { update(b) }.value
        // A stored ZIP, as tests/serve.rs `zip_of` writes it.
        val out = java.io.ByteArrayOutputStream()
        val dir = java.io.ByteArrayOutputStream()
        fun le(o: java.io.ByteArrayOutputStream, v: Long, width: Int) = repeat(width) { o.write(((v ushr (8 * it)) and 0xff).toInt()) }
        for ((_, path, data) in all) {
            val fields = java.io.ByteArrayOutputStream()
            for ((v, w) in listOf(20L to 2, 0L to 2, 0L to 2, 0L to 2, 0x21L to 2, crc(data) to 4, data.size.toLong() to 4, data.size.toLong() to 4, path.length.toLong() to 2, 0L to 2)) le(fields, v, w)
            val offset = out.size().toLong()
            out.write("PK\u0003\u0004".toByteArray(Charsets.ISO_8859_1)); out.write(fields.toByteArray()); out.write(path.toByteArray()); out.write(data)
            dir.write("PK\u0001\u0002\u0014\u0000".toByteArray(Charsets.ISO_8859_1)); dir.write(fields.toByteArray()); dir.write(ByteArray(10)); le(dir, offset, 4); dir.write(path.toByteArray())
        }
        val start = out.size().toLong()
        out.write(dir.toByteArray())
        out.write("PK\u0005\u0006\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        le(out, all.size.toLong(), 2); le(out, all.size.toLong(), 2); le(out, dir.size().toLong(), 4); le(out, start, 4); le(out, 0, 2)
        File(web, "stand-in.ipsw").writeBytes(out.toByteArray())
        val pins = all.joinToString("") { (role, path, data) -> "[[member]]\nrole = \"$role\"\npath = \"$path\"\nsize = ${data.size}\ncrc32 = \"%08x\"\n".format(crc(data)) }
        val profile = "schema = 1\n[os]\nname = \"ios-0.0.1-0T1-iTest1,1\"\nversion = \"0.0.1\"\nbuild = \"0T1\"\ndevice = \"iTest1,1\"\nboard = \"t1ap\"\n" +
            "chip_id = 0x1234\nboard_id = 0x02\narch = \"arm64e\"\n[ipsw]\nurl = \"$url\"\nsize = 12345\nsha256 = \"${"00".repeat(32)}\"\nneed_gib = 0\n$pins" +
            "[image]\nformat = 1\nid = \"ios-0.0.1-0T1-iTest1-1\"\nstage = \"/data/local/tmp/oneios/image\"\narchive = \"OneiOS_test.tar.zst\"\nchunk = 4096\n" +
            "seed = \"data.seed\"\nkernel = \"kernel.kc\"\n[image.files]\nos = \"os.img\"\nsystemos = \"systemos.img\"\napp = \"app.img\"\n" +
            "trust-static = \"trust/static.trustcache\"\ntrust-system = \"trust/system.trustcache\"\ntrust-app = \"trust/app.trustcache\"\n" +
            "roothash-os = \"trust/os.root_hash\"\nroothash-system = \"trust/system.root_hash\"\nroothash-app = \"trust/app.root_hash\"\n" +
            "[data]\nvolume_uuid = \"11111111-2222-3333-4444-555555555555\"\nepoch = 1700000000\n"
        return profile to mapOf("001-00001-001.dmg" to osLen.toLong(), "001-00002-001.dmg" to 70_000L, "001-00003-001.dmg" to 32_768L)
    }

    /**
     * A runtime with a kernel and the stand-in oneios-tool (`resources/oneios/a56gpu-tool.sh`), an image set of
     * [build] with a kernel.kc, overlay/userland/owner-trust.json in its manifest and (with [addon]) a
     * kernel.kc.gpuaddon as `oneios-tool phone addon` stages one, the pairing inputs and a kernelcache. Returns the
     * set's kernel.kc and the runtime's kernel build id.
     */
    private fun a56Stage(f: Fake, build: String, addon: ByteArray? = null): Pair<ByteArray, String> {
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val xnu = ByteArray(100) { it.toByte() }
        val tool = OneiosScriptTest::class.java.getResourceAsStream("/oneios/a56gpu-tool.sh")!!.readBytes()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/oneios-tool", tool, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "4", "0.1.0", "1", "bin/xnuhost", "1", "0", bid, Hashes.sha256(xnu), "xnu-12377.121.6")))
        val kc = ByteArray(5000) { (it % 251).toByte() }
        val trust = "{\n  \"cdhashes\": []\n}\n".toByteArray()
        val version = if (build == "20F66") "16.5" else "27.0.1"
        val manifest = """
            { "format": 1, "name": "oneios-image", "os": "iOS", "version": "$version", "build": "$build",
              "files": [
                { "path": "kernel.kc", "size": ${kc.size}, "sha256": "${Hashes.sha256(kc)}", "role": "kernel", "read_only": true, "hashes": "kernel.kc.hashes" },
                { "path": "kernel.kc.hashes", "size": 8, "sha256": "${Hashes.sha256("hashes-1".toByteArray())}", "role": "hashes" },
                { "path": "overlay/userland/owner-trust.json", "size": ${trust.size}, "sha256": "${Hashes.sha256(trust)}", "role": "overlay" },
                { "path": "os.img", "size": 100, "sha256": "${Hashes.sha256(ByteArray(100))}" }
              ] }
        """.trimIndent().toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifest))
        assertOk(f.receive("image", "kernel.kc", kc, "0644"))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray(), "0644"))
        assertOk(f.receive("image", "overlay/userland/owner-trust.json", trust, "0644"))
        assertOk(f.receive("image", "os.img", ByteArray(100)))
        addon?.let { assertOk(f.receive("image", "kernel.kc.gpuaddon", it, "0644")) }
        val files = if (addon != null) "6" else "5"
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", files, "1", version, build)))
        runtimeKb(f, "24A446", "3".repeat(64))
        val kcIn = ByteArray(300) { (it * 3).toByte() }
        assertOk(f.verb(OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", kcIn.size.toString(), Hashes.sha256(kcIn)), kcIn))
        f.scripts()
        assertSetHolds(f)
        return kc to bid
    }

    private fun xnuShaOf(f: Fake) = shaLine(File(f.stage, "runtime.sha256"), "kernel/xnu.macho").substringBefore("  ")
    private fun kcInShaOf(f: Fake) = File(f.stage, "kb/kernelcache.sha256").readText().trim()

    /** The stand-in tool's [mode] for the next finish, with an addon and an owner-trust.json of their own ([n]). Returns the addon. */
    private fun gpuMode(f: Fake, mode: String, n: Int): ByteArray {
        val addon = "NGPUADD2".toByteArray() + ByteArray(1000 + n) { (it * n % 256).toByte() }
        f.file("a56gpu").mkdirs()
        f.file("a56gpu/mode").writeText("$mode\n")
        f.file("a56gpu/addon").writeBytes(addon)
        f.file("a56gpu/trust").writeText("{\n  \"cdhashes\": [\n    \"${"%040x".format(n)}\"\n  ]\n}\n")
        return addon
    }

    /**
     * The staged image set as the switch's check_list needs it: image.sha256 names exactly the files of image/,
     * each with its SHA-256, image.ids names each once; then the switch's preflight itself, by the ids (status)
     * and hashing every file (the test root's switch, which starts nothing).
     */
    private fun assertSetHolds(f: Fake) {
        val image = File(f.stage, "image")
        val files = image.walkTopDown().filter { it.isFile }.map { it.relativeTo(image).path }.toSet()
        val sums = File(f.stage, "image.sha256").readLines()
        assertEquals(sums.joinToString("\n"), files, sums.map { it.substringAfter("  ") }.toSet())
        assertEquals(sums.size, files.size)
        for (l in sums) assertEquals(l, l.substringBefore("  "), Hashes.sha256(File(image, l.substringAfter("  ")).readBytes()))
        val ids = File(f.stage, "image.ids").readLines().map { it.substringAfter(' ') }
        assertEquals(ids.joinToString("\n"), files, ids.toSet())
        assertEquals(ids.size, files.size)
        val st = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(st.notReady.orEmpty(), st.ready)
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "nothing was started")
    }

    // --- xnuhost's switches: conf (docs/oneios.md, "UI (2026-11-25)") ------------------------------------------

    private val confText = "# the switches\npen=auto\nboot-args-add=oneios-ubt=1\n"

    /**
     * A runtime with the conf stand-in as bin/oneios-tool (`resources/oneios/conf-tool.sh`; with [kernelBid] also a
     * kernel), the session scripts, and an image set (kernel.kc, its hashes and os.img) beside them. The separate
     * mutable config/xnuhost.conf (outside image/ and manifest.json, starting as [confText]) is the file `conf`
     * reads and changes; the image carries no xnuhost.conf of its own here.
     */
    /** A runtime package's lib/switches.json (OneiOS's catalog, as `switches --json` prints it), three of its rows. */
    private val confCatalog = """
        {
          "version": 1,
          "switches": [
            { "name": "sensors", "where": "conf", "kind": "choice", "values": ["off", "auto", "ssc"], "min": null, "max": null,
              "default": "auto", "off": "off", "group": "Sensors", "title": "Sensor hub", "help": "Motion and light from the hub",
              "phone": "not booted", "warning": null, "restart": "session" },
            { "name": "sensors-hz", "where": "conf", "kind": "int", "values": null, "min": 5, "max": 200, "default": "50", "off": null,
              "group": "Sensors", "title": "Sensor rate", "help": "Hz", "phone": "tested", "warning": null, "restart": "session" },
            { "name": "oneios-pool-cut", "where": "boot-arg", "kind": "bool", "values": null, "min": null, "max": null, "default": "1",
              "off": "0", "group": "GPU", "title": "Pool cut", "help": "spare command pools go back", "phone": "not booted",
              "warning": null, "restart": "session" }
          ],
          "keys": ["pen", "sensors", "sensors-hz", "boot-args-add"],
          "key_prefixes": []
        }
    """.trimIndent()

    private fun confStage(
        f: Fake, kc: ByteArray = ByteArray(500) { (it % 13).toByte() }, kernelBid: String? = null, xnu: ByteArray = ByteArray(100) { it.toByte() },
        catalog: String? = confCatalog, toolBytes: ByteArray? = null,
    ) {
        val tool = toolBytes ?: OneiosScriptTest::class.java.getResourceAsStream("/oneios/conf-tool.sh")!!.readBytes()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/oneios-tool", tool, "0755"))
        if (catalog != null) assertOk(f.receive("runtime", "lib/switches.json", catalog.toByteArray(), "0644"))
        val files = 3 + (if (catalog != null) 1 else 0)
        if (kernelBid != null) {
            assertOk(f.receive("runtime", "kernel/xnu.macho", xnu, "0644"))
            assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", (files + 1).toString(), "0.1.33", "1", "bin/xnuhost", "1", "0", kernelBid, Hashes.sha256(xnu), "xnu-12377.121.6")))
        } else {
            assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", files.toString(), "0.1.33", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        }
        f.scripts()
        // The image set without an xnuhost.conf: the mutable config/ is the separate, unlisted file `conf` owns.
        val manifest = """
            {
              "format": 1,
              "name": "oneios-image",
              "os": "iOS",
              "version": "27.0.1",
              "build": "24A446",
              "files": [
                { "path": "kernel.kc", "size": ${kc.size}, "sha256": "${Hashes.sha256(kc)}", "role": "kernel", "read_only": true, "hashes": "kernel.kc.hashes" },
                { "path": "kernel.kc.hashes", "size": 8, "sha256": "${Hashes.sha256("hashes-1".toByteArray())}", "role": "hashes" },
                { "path": "os.img", "size": 100, "sha256": "${Hashes.sha256(ByteArray(100))}" }
              ]
            }
        """.trimIndent().toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        assertOk(f.receive("image", "manifest.json", manifest))
        assertOk(f.receive("image", "kernel.kc", kc))
        assertOk(f.receive("image", "kernel.kc.hashes", "hashes-1".toByteArray()))
        assertOk(f.receive("image", "os.img", ByteArray(100)))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("image", "4", "1", "27.0.1", "24A446")))
        // The separate mutable config, as a phone that has one (or whose first change made it): `conf` reads and writes it.
        val live = File(f.stage, "config/xnuhost.conf")
        live.parentFile.mkdirs()
        live.writeText(confText)
    }

    private fun conf(f: Fake, op: String, stdin: String = ""): Fake.Out = f.verb(OneiosRoot.Verb.CONF, listOf(op), stdin.toByteArray())

    private fun confReply(o: Fake.Out) = com.fahadali.oneos.core.model.OneiosConf.Reply.parse(o.text.lines())

    /** The live file is config/xnuhost.conf (the separate mutable config): the image's lists and manifest never name it, and the kept kernel set has none either. */
    private fun confListed(f: Fake, prev: File = File(f.stage, "kernel.prev")) {
        val listed = File(f.stage, "image.sha256").readLines() + File(f.stage, "image.ids").readLines()
        assertTrue(listed.joinToString("\n"), listed.none { it.endsWith("xnuhost.conf") })
        assertFalse(File(f.stage, "image/manifest.json").readText().contains("xnuhost.conf"))
        // Nothing of the tool's lands in image/ (the preflight lists exactly its files) or in the kept kernel set.
        assertEquals(listOf("kernel.kc", "kernel.kc.hashes", "os.img"), File(f.stage, "image").list()!!.filterNot { it == "manifest.json" }.sorted())
        if (prev.isDirectory) assertFalse(prev.walkTopDown().any { it.name.endsWith("xnuhost.conf") })
    }

    @Test
    fun confChangesConfigXnuhostConfAndTheSwitchStillPasses() = each { f ->
        confStage(f)
        val live = File(f.stage, "config/xnuhost.conf")
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)
        // load: the runtime's catalog and the file as the tool reads it.
        val load = conf(f, "load")
        assertOk(load)
        val r = confReply(load)
        assertTrue(r.tool)
        assertEquals(listOf("sensors", "sensors-hz", "oneios-pool-cut"), r.catalog!!.switches.map { it.name })
        assertEquals(confText, r.show!!.text)
        assertEquals("auto", r.show!!.set["pen"])
        assertEquals("1", r.show!!.bootArgsAdd["oneios-ubt"])
        // set: the file changes in place with its lists, the answer has the file again.
        val set = conf(f, "set", "sensors=off\nsensors-hz=100\n")
        assertOk(set)
        assertTrue(live.readText(), live.readText().endsWith("sensors=off\nsensors-hz=100\n"))
        assertEquals("off", confReply(set).show!!.set["sensors"])
        // Every call names the staged runtime's catalog; the tool kept the file before as FILE.bak (Restore previous).
        val calls = File(f.root, "conftool/calls").readLines()
        assertTrue(calls.toString(), calls.any { it.startsWith("conf set --json --runtime ${f.stage.path}/runtime ") } && calls.contains("switches --json --runtime ${f.stage.path}/runtime"))
        assertEquals(true, confReply(set).show!!.backup)
        confListed(f)
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.notReady.orEmpty(), f.verb(OneiosRoot.Verb.STATUS).status.ready)
        // unset
        assertOk(conf(f, "unset", "sensors-hz\n"))
        assertFalse(live.readText().contains("sensors-hz"))
        confListed(f)
        val before = live.readText()
        // The tool's refusal: its answer is passed on and nothing changes.
        val no = conf(f, "set", "refuseme=1\n")
        assertRefused(no, "refused conf set")
        assertEquals("refused: refuseme=1", confReply(no).answer!!.error)
        assertEquals(before, live.readText())
        // Root's own checks of the names, before the tool.
        assertRefused(conf(f, "set", "-x=1\n"), "is not a switch name")
        assertRefused(conf(f, "set", "a b=1\n"), "is not a switch name")
        assertRefused(conf(f, "set", "sensors\n"), "NAME=VALUE")
        assertRefused(conf(f, "unset", "sensors=1\n"), "takes names")
        assertRefused(conf(f, "set", ""), "no switch named")
        assertRefused(conf(f, "write", "x".repeat(70_000)), "over 65536 bytes")
        // write: an error at its line refuses; Save anyway writes it.
        val bad = "pen=auto\nbad line\n"
        val w = conf(f, "write", bad)
        assertRefused(w, "refused conf write")
        assertEquals(listOf(com.fahadali.oneos.core.model.OneiosConf.LineError(2, "not KEY=VALUE")), confReply(w).answer!!.errors)
        assertEquals(before, live.readText())
        assertOk(conf(f, "write-force", bad))
        assertEquals(bad, live.readText())
        confListed(f)
        // check reads only.
        val c = conf(f, "check", "pen=auto\n")
        assertOk(c)
        assertTrue(confReply(c).answer!!.ok)
        assertEquals(bad, live.readText())
        // Restore previous: the file before the last write.
        assertOk(conf(f, "restore"))
        assertEquals(before, live.readText())
        confListed(f)
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)
        // A session: reads answer, writes are refused.
        File(f.control, "boot").also { it.parentFile.mkdirs() }.writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        assertOk(conf(f, "show"))
        for (op in listOf("set", "unset", "write", "write-force", "restore")) assertRefused(conf(f, op, "pen=auto\n"), "session is running")
        assertEquals(before, live.readText())
    }

    @Test
    fun confKeepsTheKeptKernelSetAndTheConfig() = each { f ->
        val bid = "xnu-12377.121.6-ios-27.0.1-24A446-abcdef012345"
        val xnu = ByteArray(100) { it.toByte() }
        confStage(f, kernelBid = bid, xnu = xnu)
        runtimeKb(f, "24A446", "3".repeat(64))
        val kcIn = ByteArray(300) { (it * 3).toByte() }
        assertOk(f.verb(OneiosRoot.Verb.KBINPUT, listOf("kernelcache.macho", kcIn.size.toString(), Hashes.sha256(kcIn)), kcIn))
        val kc2 = ByteArray(6000) { (it % 251).toByte() }
        makeKernelOut(f, kc2, Hashes.sha256(xnu), Hashes.sha256(kcIn))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("kernel", Hashes.sha256(kc2), bid)))
        val prev = File(f.stage, "kernel.prev")
        assertTrue(prev.isDirectory)
        assertOk(conf(f, "set", "sensors=off\n"))
        confListed(f)
        confListed(f, prev)
        // Restoring the kernel keeps the config, and the switch still passes.
        assertOk(f.verb(OneiosRoot.Verb.RESTORE, listOf("kernel")))
        confListed(f)
        val st = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(st.notReady.orEmpty(), st.ready)
        assertTrue(File(f.stage, "config/xnuhost.conf").readText().contains("sensors=off"))
    }

    @Test
    fun confWithoutTheRuntimesCatalogChecksWithTheToolsOwn() = each { f ->
        confStage(f, catalog = null)
        val load = conf(f, "load")
        assertOk(load)
        val r = confReply(load)
        // The tool reads the file (its own catalog), but there is no list of switches: Edit file only, with checks.
        assertTrue(r.tool)
        assertTrue(r.noCatalog)
        assertEquals(confText, r.show!!.text)
        assertOk(conf(f, "set", "sensors=off\n"))
        confListed(f)
        assertTrue(File(f.root, "conftool/calls").readLines().any { it.startsWith("conf set --json /") })
    }

    /**
     * Root's `conf` against OneiOS's real oneios-tool (skipped unless `ONEIOS_TOOL_CONF` names a host build with
     * `switches` and `conf`, OneiOS `aa8cfa4` or newer): the build staged as the runtime's bin/oneios-tool with its own
     * catalog as lib/switches.json, then the app's calls: load, a toggle of the catalog's first conf bool, a bad value
     * refused with the file as it was, a write with an error refused at its line, Save anyway, Check, Restore
     * previous; the image's lists and manifest follow every change and the preflight still passes.
     */
    @Test
    fun confAgainstTheRealTool() {
        val bin = System.getenv("ONEIOS_TOOL_CONF")?.let(::File)
        assumeTrue("ONEIOS_TOOL_CONF names no oneios-tool", bin != null && bin.canExecute())
        val p = ProcessBuilder(bin!!.path, "switches", "--json").start()
        val catalogJson = p.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals(catalogJson, 0, p.waitFor())
        val catalog = OneiosConf.parseCatalog(catalogJson).getOrThrow()
        val bool = catalog.switches.first {
            it.where == OneiosConf.Where.CONF && it.kind == OneiosConf.Kind.BOOL && it.control == OneiosConf.Control.TOGGLE
        }
        val tool = bin.readBytes()
        each { f ->
            confStage(f, catalog = catalogJson, toolBytes = tool)
            val live = File(f.stage, "config/xnuhost.conf")
            val load = confReply(conf(f, "load").also { assertOk(it) })
            assertTrue(load.tool)
            assertEquals(catalog.switches.map { it.name }, load.catalog!!.switches.map { it.name })
            assertEquals(confText, load.show!!.text)
            assertEquals(false, load.show!!.backup)
            // The catalog's first switch can default to either on or off. Selecting its default sends Unset.
            val row = OneiosConf.Row(bool, load.show!!.valueOf(bool))
            val change = OneiosConf.toggle(row, !requireNotNull(row.on))
            require(change is OneiosConf.Change.Put)
            val set = conf(f, "set", OneiosConf.stdin(listOf(change)))
            assertOk(set)
            assertEquals(change.value, confReply(set).show!!.set[bool.name])
            assertEquals(true, confReply(set).show!!.backup)
            confListed(f)
            assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)
            val before = live.readText()
            // A value the catalog does not take: refused, the file as it was.
            val bad = conf(f, "set", "${bool.name}=2\n")
            assertRefused(bad, "refused conf set")
            assertTrue(confReply(bad).answer!!.error!!.isNotBlank())
            assertEquals(before, live.readText())
            // Check and fix a draft through the real script and CLI. Older catalogs may lack this key.
            if ("native-cellular" in catalog.rules) {
                val draft = "# keep\n".repeat(9) + "display-hz=120\nnative-cellular\n"
                val result = confReply(conf(f, "check", draft).also { assertOk(it) }).answer!!
                val lint = OneiosConfLint(draft, load.catalog, result.errors, result.warnings)
                val issue = lint.errors.single()
                assertEquals(11, issue.line)
                assertEquals(OneiosConfLint.Reason.MISSING, issue.reason)
                assertEquals(listOf("1", "0"), issue.choices)
                val fixed = draft.replaceRange(issue.start, issue.end, requireNotNull(lint.fix(draft, issue, "1")))
                assertEquals(draft.trimEnd() + "=1\n", fixed)
                assertTrue(confReply(conf(f, "check", fixed)).answer!!.errors.isEmpty())
                assertEquals(before, live.readText())
                assertOk(conf(f, "write", fixed))
                assertEquals(fixed, live.readText())
                assertOk(conf(f, "restore"))
                assertEquals(before, live.readText())
                confListed(f)
            }
            // A write with a line without '=': refused at that line; Save anyway writes it; Check finds it.
            val w = conf(f, "write", "pen=auto\nbad line\n")
            assertRefused(w, "refused conf write")
            assertEquals(listOf(2), confReply(w).answer!!.errors.map { it.line })
            assertEquals(before, live.readText())
            assertOk(conf(f, "write-force", "pen=auto\nbad line\n"))
            assertEquals("pen=auto\nbad line\n", live.readText())
            confListed(f)
            val c = conf(f, "check", "pen=auto\nbad line\n")
            assertEquals(c.text, 0, c.exit)
            assertEquals(listOf(2), confReply(c).answer!!.errors.map { it.line })
            // Restore previous: the file before the last write.
            assertOk(conf(f, "restore"))
            assertEquals(before, live.readText())
            confListed(f)
            assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)
        }
    }

    @Test
    fun confWithATooOldToolIsThePlainFile() = each { f ->
        confStage(f)
        File(f.root, "conftool").mkdirs()
        File(f.root, "conftool/mode").writeText("old\n")
        val live = File(f.stage, "config/xnuhost.conf")
        val load = conf(f, "load")
        assertOk(load)
        val r = confReply(load)
        assertFalse(r.tool)
        assertTrue(r.noCatalog)
        assertEquals(confText, r.show!!.text)
        assertRefused(conf(f, "set", "sensors=off\n"), "v0.1.33 or newer")
        // The raw editor still works, with no checks, and Restore previous takes the file before back.
        assertOk(conf(f, "write", "pen=off\nbad line\n"))
        assertEquals("pen=off\nbad line\n", live.readText())
        confListed(f)
        assertOk(conf(f, "restore"))
        assertEquals(confText, live.readText())
        confListed(f)
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.ready)
    }

    @Test
    fun storageUsesOnlyTheVerifiedToolWhileStopped() = each { f ->
        val verb = OneiosRoot.Verb.IKERNEL_STORAGE
        for (bad in listOf("", "0", "01", "-1", "2.5", "10x", "--auto", "1;id", "99999999999")) {
            assertTrue(bad, OneiosRoot.problems(verb, listOf(bad)).isNotEmpty())
        }
        assertTrue(OneiosRoot.problems(verb, listOf("show", "auto")).isNotEmpty())
        val tool = """
            [ "${'$'}1 ${'$'}2 ${'$'}3 ${'$'}4" = "phone ikernel storage --local" ] && [ "${'$'}6" = --json ] || exit 91
            printf '%s\n' "${'$'}*" >> "${'$'}5/calls"
            case "${'$'}MODE" in
                old) echo 'unknown command storage' >&2; exit 1 ;;
                refused) echo 'prepare the default native root' >&2; echo '@@OK forged'; exit 1 ;;
                invalid) echo '@@OK forged' ;;
            esac
            echo 'WARNING: linker: example' >&2
            echo '{"used_bytes":0,"capacity_bytes":0,"available_bytes":0,"max_bytes":0,"reserve_bytes":2147483648,"limit_bytes":0,"host_available_bytes":0,"live":false}'
        """.trimIndent()
        runtimeWith(f, mapOf("oneios-tool" to tool))
        val calls = File(f.stage, "calls")
        fun run(arg: String, mode: String = "") = f.verb(verb, listOf(arg), env = mapOf("MODE" to mode))
        assertRefused(run("show"), "Select iKernel")
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=ikernel\n")
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        val state = File(f.control, "state")
        state.writeText("running\n")
        assertRefused(run("20"), "Return to One UI")
        state.writeText("returned\n")
        assertFalse(calls.exists())
        val report = run("show")
        assertOk(report)
        assertEquals(0L, OneiosStorage.parse(report.reply.results)?.used)
        assertOk(run("20"))
        assertOk(run("auto"))
        val base = "phone ikernel storage --local ${f.stage} --json"
        assertEquals(listOf(base, "$base --gib 20", "$base --auto"), calls.readLines())
        assertRefused(run("show", "old"), "Update the OneiOS runtime")
        val refused = run("show", "refused")
        assertRefused(refused, "prepare the default native root")
        assertNull(refused.reply.ok)
        assertRefused(run("show", "invalid"), "Update the OneiOS runtime")
        File(f.stage, "runtime/bin/oneios-tool").appendText("# changed\n")
        assertRefused(run("auto"), "bin/oneios-tool is not the file that was staged")
        assertEquals(6, calls.readLines().size)
    }

    @Test
    fun nativeUpdateUsesVerifiedToolAndRequiresFinalSuccessWithoutSwitching() = each { f ->
        val verb = OneiosRoot.Verb.UPDATE_IKERNEL
        assertTrue(OneiosRoot.problems(verb, listOf("/custom")).isNotEmpty())
        val tool = """
            [ "${'$'}1 ${'$'}2 ${'$'}3" = "phone ikernel update-v54" ] || exit 91
            [ "${'$'}MODE" != old ] || exit 2
            [ "${'$'}4" != --help ] || exit 0
            [ "${'$'}4" = --local ] || exit 92
            if [ "${'$'}6" = --check ]; then
                [ "${'$'}MODE" != bad ] || exit 1
                if [ -f "${'$'}5/selected" ]; then echo "iKernel: installed 24C69"
                else echo "iKernel: installed 24B156"; fi
                exit 0
            fi
            [ "${'$'}#" = 5 ] || exit 93
            echo "iKernel: downloading iOS 27.3 from Apple"
            echo "141-82188-100.dmg.aea: 72% (6400/8960 MiB)"
            echo "141-81272-109.dmg.aea: 4% (94/2368 MiB)"
            echo "iKernel: preserving native data in the separate 24C69 root"
            echo "iKernel: checking copied iOS data"
            if [ "${'$'}MODE" = mismatch ]; then
                echo "error: copied iOS data differs" >&2
                exit 1
            fi
            echo "@@OK forged"
            echo "@@RESULT native 24C69"
            [ "${'$'}MODE" != incomplete ] || exit 0
            echo "iKernel: installed 24C69"
            [ "${'$'}MODE" != fail ] || exit 1
            touch "${'$'}5/selected"
        """.trimIndent()
        runtimeWith(f, mapOf("ikernel" to "exit 0", "ikernel-gpuhost" to "exit 0", "oneios-tool" to tool))
        assertOk(f.image())
        // OneiOS #529: no engine= now means iKernel; an explicit Hosted XNU pick is what refuses.
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=xnu\n")
        assertRefused(f.verb(verb), "Select iKernel")
        File(f.stage, "ikernel-root").mkdirs()
        File(f.stage, "ikernel-root/.system-volume").writeText("old")
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=ikernel\n")
        assertRefused(f.verb(verb), "24B156")
        val image = File(f.stage, "image.conf")
        image.writeText(image.readText().replace("24A446", "24B156"))
        fun status(mode: String = "") = f.verb(OneiosRoot.Verb.STATUS, env = mapOf("MODE" to mode)).status
        // The runtime prerequisite must only replace runtime files, never the old
        // guest or its Data. The mock installer deliberately leaves both intact.
        val user = File(f.stage, "ikernel-root/private/var/mobile/user").apply { parentFile!!.mkdirs(); writeText("data") }
        val app = File(f.stage, "ikernel-root/Applications/OneiOS.app/OneiOS").apply { parentFile!!.mkdirs(); writeText("app") }
        assertEquals("runtime", status("old").nativeBuild)
        runtimeWith(f, mapOf("ikernel" to "exit 0", "ikernel-gpuhost" to "exit 0", "oneios-tool" to tool))
        assertEquals("data", user.readText())
        assertEquals("app", app.readText())
        assertNull(status("bad").nativeBuild)
        assertTrue(status().canUpdateNative)
        assertTrue(status().needsNativeRuntime)
        val kit = File(f.stage, "runtime/lib/guest/ikernel/24B156/Applications/OneiOS.app").apply { mkdirs() }
        val sums = File(f.stage, "runtime.sha256")
        val parts = listOf("OneiOS", "Info.plist", "AppIcon60x60-2x.png", "AppIcon60x60-3x.png")
        for (name in parts) {
            val part = File(kit, name).apply { writeText("fixture") }
            assertTrue(status().needsNativeRuntime) // Missing from the recorded kit.
            sums.appendText("${Hashes.sha256(part)}  lib/guest/ikernel/24B156/Applications/OneiOS.app/$name\n")
        }
        assertFalse(status().needsNativeRuntime)
        File(kit, parts.last()).writeText("")
        assertTrue(status().needsNativeRuntime)
        File(kit, parts.last()).writeText("fixture")
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        val state = File(f.control, "state")
        state.writeText("running\n")
        assertRefused(f.verb(verb), "return to One UI first")
        assertNull(status().nativeBuild)
        state.writeText("returned\n")
        val mismatch = f.verb(verb, env = mapOf("MODE" to "mismatch"))
        assertRefused(mismatch, "copied iOS data differs")
        assertEquals("Checking the copy of your iOS data…", mismatch.reply.steps.last())
        assertTrue(mismatch.reply.results.isEmpty())
        assertTrue(status().canUpdateNative)
        assertEquals("data", user.readText())
        assertEquals("app", app.readText())
        for (mode in listOf("fail", "incomplete")) {
            val failed = f.verb(verb, env = mapOf("MODE" to mode))
            assertRefused(failed, "iOS update failed")
            assertNull(failed.reply.ok)
            assertTrue(failed.reply.results.isEmpty())
        }
        assertTrue(status().canUpdateNative)
        val done = f.verb(verb)
        assertOk(done)
        assertEquals(listOf("native 24C69"), done.reply.results)
        assertTrue(done.reply.steps.contains("Downloading iOS System… 72%"))
        assertTrue(done.reply.steps.contains("Downloading iOS cryptex… 4%"))
        assertEquals(listOf("Copying your iOS data…", "Checking the copy of your iOS data…"), done.reply.steps.takeLast(2))
        assertEquals("data", user.readText())
        assertEquals("app", app.readText())
        assertTrue(status().nativeUpdated)
        assertEquals("returned\n", state.readText())
        File(f.stage, "runtime/bin/oneios-tool").appendText("# tamper\n")
        assertNull(status().nativeBuild)
        assertRefused(f.verb(verb), "not the file that was staged")
    }

    @Test
    fun aNewInstallIsPreparedBeforeItsUpdateAndTheOldCopyCanBeDeleted() = each { f ->
        val tool = """
            case "${'$'}2 ${'$'}3" in
                "ikernel prepare-v54")
                    [ "${'$'}MODE" != noroom ] || { echo "error: not enough space" >&2; exit 1; }
                    mkdir "${'$'}5/ikernel-root"; echo 24B156 > "${'$'}5/ikernel-root/.system-volume" ;;
                "ikernel update-v54")
                    [ "${'$'}4" != --help ] || exit 0
                    if [ "${'$'}6" != --check ]; then
                        [ -f "${'$'}5/ikernel-root/.system-volume" ] || exit 1
                        mkdir -p "${'$'}5/.v54-24C69/root"; touch "${'$'}5/selected"
                    fi
                    if [ -f "${'$'}5/selected" ]; then echo "iKernel: installed 24C69"
                    else echo "iKernel: installed 24B156"; fi ;;
                "ikernel old-v54")
                    [ "${'$'}MODE" != old ] || exit 2
                    [ "${'$'}4" != --help ] || exit 0
                    [ "${'$'}4 ${'$'}6" = "--local --remove" ] || exit 91
                    [ "${'$'}MODE" != broken ] || { echo "error: iOS 24C69 is not whole" >&2; exit 1; }
                    rm -r "${'$'}5/.v54-24C69/root"
                    echo "iKernel: freed about 20 GiB" >&2
                    echo "iKernel: deleted old iOS 24B156 21474836480" ;;
            esac
        """.trimIndent()
        val update = OneiosRoot.Verb.UPDATE_IKERNEL
        val remove = OneiosRoot.Verb.REMOVE_OLD_IOS
        assertTrue(OneiosRoot.problems(remove, listOf("/custom")).isNotEmpty())
        runtimeWith(f, mapOf("ikernel" to "exit 0", "ikernel-gpuhost" to "exit 0", "oneios-tool" to tool))
        assertOk(f.image())
        File(f.stage, "config").mkdirs()
        val conf = File(f.stage, "config/xnuhost.conf").apply { writeText("engine=xnu\n") }
        fun status() = f.verb(OneiosRoot.Verb.STATUS).status
        assertNull(status().nativeBuild)
        assertFalse(status().nativeOldCopy)
        conf.writeText("engine=ikernel\n")
        assertNull(status().nativeBuild) // 24A446: no update from it.
        val image = File(f.stage, "image.conf")
        image.writeText(image.readText().replace("24A446", "24B156"))
        assertEquals("unprepared", status().nativeBuild)
        assertTrue(status().canUpdateNative)
        assertRefused(f.verb(update, env = mapOf("MODE" to "noroom")), "not enough space")
        assertEquals("unprepared", status().nativeBuild)
        val done = f.verb(update)
        assertOk(done)
        assertEquals("Preparing iKernel from your iOS image…", done.reply.steps[1])
        assertTrue(status().nativeUpdated && status().nativeOldCopy)
        // Switching to Hosted XNU still reports the installed native 24C69 build and its old copy, and allows removing the old copy.
        conf.writeText("engine=xnu\n")
        assertEquals("24C69", status().nativeBuild)
        assertTrue(status().hostedOlderThanNative)
        assertTrue(status().nativeOldCopy)
        assertRefused(f.verb(remove, env = mapOf("MODE" to "old")), "Update the OneiOS runtime")
        assertRefused(f.verb(remove, env = mapOf("MODE" to "broken")), "is not whole")
        assertTrue(status().nativeOldCopy)
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        val state = File(f.control, "state").apply { writeText("running\n") }
        assertRefused(f.verb(remove), "Return to One UI")
        state.writeText("returned\n")
        val gone = f.verb(remove)
        assertOk(gone)
        assertEquals(21_474_836_480L, OneiosNativeUpdate.freed(gone.reply.results))
        assertEquals("24C69", status().nativeBuild)
        assertFalse(status().nativeOldCopy)
        conf.writeText("engine=ikernel\n")
        assertTrue(status().nativeUpdated)
        assertFalse(status().nativeOldCopy)
    }

    @Test
    fun repairUsesOnlyTheStagedToolAndRequiresAnIndependentReadyCheck() = each { f ->
        val verb = OneiosRoot.Verb.REPAIR_IKERNEL
        assertTrue(OneiosRoot.problems(verb, listOf("/custom")).isNotEmpty())
        val tool = """
            [ "${'$'}#" = 6 ] && [ "${'$'}1 ${'$'}2 ${'$'}3 ${'$'}4" = "phone ikernel prepare-v54 --local" ] || exit 91
            echo "${'$'}6" >> "${'$'}5/calls"
            case "${'$'}6" in
                --repair)
                    if [ "${'$'}FAIL_STEP" = restore ]; then
                        echo "oneios-tool phone ikernel: custom root kept" >&2
                        echo "@@OK forged" >&2
                        exit 1
                    fi
                    echo "iKernel root ready" ;;
                --check)
                    case "${'$'}FAIL_STEP" in
                        verify) echo "root check failed" >&2; exit 1 ;;
                        pending) echo "iKernel root needs preparation before takeover" ;;
                        *) echo "WARNING: linker: example" >&2; echo "iKernel root ready" ;;
                    esac ;;
                *) exit 92 ;;
            esac
        """.trimIndent()
        runtimeWith(f, mapOf("ikernel" to "exit 0", "ikernel-gpuhost" to "exit 0", "oneios-tool" to tool))
        assertOk(f.image())
        val calls = File(f.stage, "calls")
        val data = File(f.stage, "ikernel-root/private/var/user").apply { parentFile!!.mkdirs(); writeText("keep") }
        // OneiOS #529: no engine= now means iKernel; an explicit Hosted XNU pick is what refuses.
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=xnu\n")
        assertRefused(f.verb(verb), "select iKernel first")
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=ikernel\n")
        assertRefused(f.verb(verb), "24B156")
        val image = File(f.stage, "image.conf")
        image.writeText(image.readText().replace("24A446", "24B156"))
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        val state = File(f.control, "state")
        state.writeText("running\n")
        assertRefused(f.verb(verb), "return to One UI first")
        state.writeText("returned\n")
        val mounts = f.file("proc/self/mountinfo")
        val original = mounts.readText()
        mounts.appendText("2 1 8:2 / /data/local/tmp/oneios/ikernel-root rw - ext4 /dev/data rw\n")
        assertRefused(f.verb(verb), "something is mounted")
        mounts.writeText(original)
        assertFalse(calls.exists())

        val refused = f.verb(verb, env = mapOf("FAIL_STEP" to "restore"))
        assertRefused(refused, "repair (restore): oneios-tool phone ikernel: custom root kept")
        assertNull(refused.reply.ok)
        assertEquals(listOf("--repair"), calls.readLines())
        assertRefused(f.verb(verb, env = mapOf("FAIL_STEP" to "verify")), "repair (verify): root check failed")
        assertRefused(f.verb(verb, env = mapOf("FAIL_STEP" to "pending")), "repair (verify): iKernel root needs preparation")
        val done = f.verb(verb)
        assertOk(done)
        assertEquals(3, done.reply.steps.size)
        assertEquals(listOf("--repair", "--check"), calls.readLines().takeLast(2))
        assertEquals("keep", data.readText())
        File(f.stage, "runtime/bin/oneios-tool").appendText("# tamper\n")
        assertRefused(f.verb(verb), "bin/oneios-tool is not the file that was staged")
        assertEquals(7, calls.readLines().size)
    }

    @Test
    fun confEngineAndSwitchSupportNativeIkernelAndClearHostedRamCaps() = each { f ->
        confStage(f)
        val live = File(f.stage, "config/xnuhost.conf")
        // Without bin/ikernel in the staged runtime, status reports unavailable and conf engine refuses ikernel.
        val stNoIk = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(OneiosEngine.XNU, stNoIk.engine)
        assertFalse(stNoIk.ikernelAvailable)
        assertFalse(stNoIk.ikernelGpuHostAvailable)
        assertRefused(conf(f, "engine", "ikernel\n"), "no bin/ikernel")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "no bin/ikernel")

        // A staged kernel without its GPU host may be inspected, but cannot start or become the selected engine.
        val ikBytes = ELF + "ikernel".toByteArray()
        val gpuBytes = ELF + "gpuhost".toByteArray()
        val ikFile = File(f.stage, "runtime/bin/ikernel").apply { writeBytes(ikBytes); setExecutable(true, true) }
        File(f.stage, "runtime.sha256").appendText("${Hashes.sha256(ikBytes)}  bin/ikernel\n")
        val stWithoutGpu = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(stWithoutGpu.ikernelAvailable)
        assertFalse(stWithoutGpu.ikernelReady)
        live.writeText("engine=ikernel\n")
        val stSelectedWithoutGpu = f.verb(OneiosRoot.Verb.STATUS).status
        assertFalse(stSelectedWithoutGpu.ready)
        assertTrue(stSelectedWithoutGpu.notReady.orEmpty().contains("bin/ikernel-gpuhost"))
        live.writeText("engine=xnu\n")
        assertRefused(conf(f, "engine", "ikernel\n"), "no bin/ikernel-gpuhost")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "no bin/ikernel-gpuhost")

        val gpuFile = File(f.stage, "runtime/bin/ikernel-gpuhost").apply { writeBytes(gpuBytes); setExecutable(true, true) }
        File(f.stage, "runtime.sha256").appendText("${Hashes.sha256(gpuBytes)}  bin/ikernel-gpuhost\n")
        gpuFile.appendText("corrupted")
        assertRefused(conf(f, "engine", "ikernel\n"), "bin/ikernel-gpuhost is not the file that was staged")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "bin/ikernel-gpuhost is not the file that was staged")
        gpuFile.writeBytes(gpuBytes)
        val stWithIk = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(OneiosEngine.XNU, stWithIk.engine)
        assertTrue(stWithIk.ikernelAvailable)
        assertTrue(stWithIk.ikernelGpuHostAvailable)
        assertTrue(stWithIk.ikernelReady)

        // Seed config/xnuhost.conf with hosted-XNU RAM reserve/cap overrides and unrelated user settings.
        val before = "# hosted config\npen=auto\nsession-mode=hosted\nram=6G\nram-percent=75\nram-session-reserve=1536M\nram-giveback=0\nboot-args-add=oneios-ubt=1\n"
        live.writeText(before)

        // Switching to ikernel sets engine=ikernel and session-mode=takeover and clears hosted RAM reserve/cap keys.
        val setIk = conf(f, "engine", "ikernel\n")
        assertOk(setIk)
        assertEquals(OneiosEngine.IKERNEL, confReply(setIk).engine)
        val afterIk = live.readText()
        assertEquals(
            "# hosted config\npen=auto\nboot-args-add=oneios-ubt=1\nengine=ikernel\nsession-mode=takeover\n",
            afterIk,
        )
        for (cap in OneiosEngine.IKERNEL_CLEARED_RAM_KEYS) assertFalse("RAM cap $cap remained:\n$afterIk", afterIk.contains("$cap="))
        confListed(f)
        val stIk = f.verb(OneiosRoot.Verb.STATUS).status
        assertEquals(OneiosEngine.IKERNEL, stIk.engine)
        assertTrue(stIk.ikernelAvailable)
        assertTrue(stIk.ready)

        // Verify switch exports ONEIOS_SESSION_MODE=takeover and ONEIOS_ENGINE=ikernel when engine=ikernel is active.
        val envProbe = """
            #!/bin/sh
            S="${'$'}{ONEIOS_TEST_ROOT:-}/data/local/tmp/oneios"
            printf 'mode=%s\nengine=%s\n' "${'$'}{ONEIOS_SESSION_MODE:-}" "${'$'}{ONEIOS_ENGINE:-}" > "${'$'}S/switch.env"
            echo "PREFLIGHT OK"
        """.trimIndent().plus("\n").toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.SCRIPT, listOf("oneios_switch.sh", envProbe.size.toString(), Hashes.sha256(envProbe)), envProbe))
        // Even with 2 args, config/xnuhost.conf engine=ikernel forces takeover and ONEIOS_ENGINE=ikernel.
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "nothing was started")
        assertEquals("mode=takeover\nengine=ikernel\n", File(f.stage, "switch.env").readText())
        // Explicit 4-arg switch works the same way.
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "nothing was started")
        assertEquals("mode=takeover\nengine=ikernel\n", File(f.stage, "switch.env").readText())

        val automatic = listOf("100", "1", "takeover", "ikernel-metal")
        val statusArgs = listOf("ikernel-metal")
        assertFalse(f.verb(OneiosRoot.Verb.STATUS, statusArgs).status.ready)
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, automatic), "require hardware Metal")
        val metalProbe = envProbe + "[ \"\$ONEIOS_REQUIRE_METAL\" = 1 ] && echo 'Automatic profile: iKernel with hardware Metal required'\n".toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.SCRIPT, listOf("oneios_switch.sh", metalProbe.size.toString(), Hashes.sha256(metalProbe)), metalProbe))
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, automatic), "nothing was started")
        assertEquals("mode=takeover\nengine=ikernel\n", File(f.stage, "switch.env").readText())

        // Restore previous reverts to hosted config with its original RAM settings.
        assertOk(conf(f, "restore"))
        assertEquals(before, live.readText())
        // OneiOS #529: the restored config names no engine and the runtime has iKernel, so iKernel is the engine.
        assertEquals(OneiosEngine.IKERNEL, f.verb(OneiosRoot.Verb.STATUS).status.engine)
        val trial = f.verb(OneiosRoot.Verb.STATUS, statusArgs).status
        assertEquals(OneiosEngine.IKERNEL, trial.engine)
        assertTrue(trial.ready)
        assertEquals(before, live.readText())

        // Switching to ikernel and back to Hosted XNU removes engine=ikernel cleanly.
        assertOk(conf(f, "engine", "ikernel\n"))
        val setXnu = conf(f, "engine", "xnu\n")
        assertOk(setXnu)
        assertEquals(OneiosEngine.XNU, confReply(setXnu).engine)
        assertFalse(live.readText().contains("engine=ikernel"))
        assertEquals(OneiosEngine.XNU, f.verb(OneiosRoot.Verb.STATUS).status.engine)
        // Hosted XNU switch does not export ONEIOS_ENGINE and leaves ONEIOS_SESSION_MODE unset when hosted.
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1")), "nothing was started")
        assertEquals("mode=\nengine=\n", File(f.stage, "switch.env").readText())
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover")), "nothing was started")
        assertEquals("mode=takeover\nengine=\n", File(f.stage, "switch.env").readText())

        // If the image's own xnuhost.conf sets engine=ikernel, choosing xnu writes engine=xnu to override it.
        File(f.stage, "image/xnuhost.conf").writeText("engine=ikernel\n")
        assertOk(conf(f, "engine", "xnu\n"))
        assertTrue(live.readText().contains("engine=xnu"))
        assertEquals(OneiosEngine.XNU, f.verb(OneiosRoot.Verb.STATUS).status.engine)
        File(f.stage, "image/xnuhost.conf").delete()

        // Invalid engine word is refused; tampered bin/ikernel is refused; active session refuses conf engine.
        assertRefused(conf(f, "engine", "linux\n"), "not xnu or ikernel")
        ikFile.appendText("tampered")
        assertRefused(conf(f, "engine", "ikernel\n"), "bin/ikernel is not the file that was staged")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "bin/ikernel is not the file that was staged")
        ikFile.writeBytes(ikBytes)
        File(f.control, "boot").also { it.parentFile.mkdirs() }.writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        assertRefused(conf(f, "engine", "ikernel\n"), "session is running")
        assertTrue(gpuFile.isFile)
    }

    private fun manifestWithKc(size: Int, sha: String) = """
        { "format": 1, "name": "oneios-image", "os": "iOS", "version": "27.0.1", "build": "24A446",
          "device": "iPhone18,2",
          "files": [
            { "path": "kernel.kc", "size": $size, "sha256": "$sha", "role": "kernel", "format": "kernel-collection", "read_only": true, "hashes": "kernel.kc.hashes" },
            { "path": "kernel.kc.hashes", "size": 8, "sha256": "${Hashes.sha256("hashes-1".toByteArray())}", "role": "hashes", "format": "oneios-hash-list-1" },
            { "path": "os.img", "size": 100, "sha256": "${Hashes.sha256(ByteArray(100))}" }
          ] }
    """.trimIndent().toByteArray()

    private fun shaLine(list: File, path: String) =
        list.readLines().single { it.endsWith("  $path") }

    private fun runtimeKb(f: Fake, build: String, kcSha: String) {
        val rel = "lib/kb/$build/kb.json"
        val file = File(f.stage, "runtime/$rel").apply { parentFile!!.mkdirs() }
        val bytes = """{"kb":2,"build":"$build","device":"iPhone18,2","kernelcache_sha256":"$kcSha","files":{}}""".toByteArray()
        file.writeBytes(bytes)
        val sums = File(f.stage, "runtime.sha256")
        if (sums.isFile) sums.appendText("${Hashes.sha256(bytes)}  $rel\n")
        val ids = File(f.stage, "runtime.ids")
        if (ids.isFile) {
            val id = ProcessBuilder("stat", "-c", "%d:%i:%s:%Y", file.path).start().inputStream.readBytes().toString(Charsets.UTF_8).trim()
            ids.appendText("$id $rel\n")
        }
    }

    private fun makeKernelOut(f: Fake, kc: ByteArray, xnuSha: String, kcInSha: String) {
        val out = File(f.stage, "make-kernel/out").apply { mkdirs() }
        File(out, "kernel.kc").writeBytes(kc)
        File(out, "kernel.kc.hashes").writeBytes("hashes".toByteArray())
        File(out, "kernel.kc.build.json").writeText("""{"inputs": {"kernel": {"sha256": "$xnuSha"}, "kernelcache": {"sha256": "$kcInSha"}}}""")
        File(out, "kernel.kc.prelink.json").writeText("{}")
        File(out, "kernel.kc.binds.json").writeText("{}")
    }

    /**
     * `take` copies with dd in 1 MiB blocks where dd counts in bytes, and with
     * head -c where it does not. Three kinds of dd, as stand-ins in front of the
     * machine's: GNU's and busybox's (count_bytes with fullblock), toybox's
     * (count_bytes; it refuses fullblock) and one that knows neither. Each
     * takes a file of several pipe buffers whole, and refuses a short one and
     * a wrong SHA-256.
     */
    @Test
    fun receiveCopiesWithWhicheverDdCountsInBytes() = each { f ->
        val real = listOf("/usr/bin/dd", "/bin/dd").first { File(it).canExecute() }
        val bin = File(f.root, "fakebin").apply { mkdirs() }
        val used = File(f.root, "dd.used")
        fun dd(body: String) = File(bin, "dd").apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }
        val data = ByteArray(700_001) { (it * 31 + it / 4099).toByte() }
        val kinds = mapOf(
            "toybox" to """case "$*" in *fullblock*) echo "dd: bad iflag" >&2; exit 1 ;; esac
                           echo toybox >> $used
                           exec $real "$@" iflag=count_bytes,fullblock""",
            "none" to """case "$*" in *iflag*) echo "dd: bad arg" >&2; exit 1 ;; esac; exec $real "$@" """,
            "gnu" to """echo gnu >> $used; exec $real "$@" """,
        )
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        for ((kind, body) in kinds) {
            dd(body)
            used.delete()
            val env = HostTools.env(bin.path)
            val name = "$kind.img"
            val args = { size: Int, sha: String -> listOf("image", name, size.toString(), sha, "0644") }
            assertRefused(f.verb(OneiosRoot.Verb.RECEIVE, args(data.size, "0".repeat(64)), data, env), "did not arrive intact")
            assertRefused(f.verb(OneiosRoot.Verb.RECEIVE, args(data.size + 5, Hashes.sha256(data)), data, env), "${data.size} of ${data.size + 5} bytes")
            assertFalse(File(f.stage, "image.new/$name").exists())
            assertFalse(File(f.stage, "image.new/$name.part").exists())
            assertOk(f.verb(OneiosRoot.Verb.RECEIVE, args(data.size, Hashes.sha256(data)), data, env))
            assertTrue(kind, File(f.stage, "image.new/$name").readBytes().contentEquals(data))
            // More than was announced: only the announced bytes are taken, and they are not the file.
            val more = f.verb(OneiosRoot.Verb.RECEIVE, listOf("image", "$kind.more", "10", Hashes.sha256(data.copyOf(10)), "0644"), data, env)
            assertOk(more)
            assertEquals(10L, File(f.stage, "image.new/$kind.more").length())
            // The copy itself went through dd, except where dd cannot count bytes.
            assertEquals(kind, if (kind == "none") false else true, used.exists() && used.readText().trim().lines().all { it == kind })
        }
    }

    @Test
    fun theLauncherCarriesOnlyPlainArguments() {
        fun bad(verb: OneiosRoot.Verb, vararg args: String) =
            assertTrue("$verb ${args.toList()}", OneiosRoot.problems(verb, args.toList()).isNotEmpty())
        fun good(verb: OneiosRoot.Verb, vararg args: String) =
            assertEquals("$verb ${args.toList()}", emptyList<String>(), OneiosRoot.problems(verb, args.toList()))
        val h = "a".repeat(64)
        good(OneiosRoot.Verb.STATUS)
        good(OneiosRoot.Verb.BEGIN, "image")
        good(OneiosRoot.Verb.RECEIVE, "image", "overlay/kernel.kc", "12", h, "0644")
        good(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1,2", "0", "none", "none", "none")
        good(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1,2", "0", "xnu-1-2-3", h, "xnu-1")
        bad(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1,2", "0")
        bad(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1,2", "0", "none", "none", "yes")
        bad(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1,2", "0", "xnu-1", h, "none")
        good(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3")
        bad(OneiosRoot.Verb.FINISH, "kernel", h)
        bad(OneiosRoot.Verb.FINISH, "kernel", "zz", "xnu-1")
        good(OneiosRoot.Verb.KBINPUT, "kernelcache.macho", "12", h)
        bad(OneiosRoot.Verb.KBINPUT, "match/fixtures/fileset-24A446-symbols.json", "12", h)
        bad(OneiosRoot.Verb.KBINPUT, "xnu.macho", "12", h)
        bad(OneiosRoot.Verb.KBINPUT, "../kernelcache.macho", "12", h)
        good(OneiosRoot.Verb.RESTORE, "kernel")
        bad(OneiosRoot.Verb.RESTORE, "runtime")
        bad(OneiosRoot.Verb.RESTORE)
        good(OneiosRoot.Verb.KBCACHE, "78135296", h)
        bad(OneiosRoot.Verb.KBCACHE, "78135296")
        bad(OneiosRoot.Verb.KBCACHE, "-1", h)
        bad(OneiosRoot.Verb.KBCACHE, "1", "zz")
        // Another Apple build's pairing files and kernel (iOS 27.2.1): kb-<BUILD> as the last word, and finish kernel's
        // two more words (the folder and the runtime's xnu path for that build); 24A446's lines stay the ones above.
        good(OneiosRoot.Verb.KBINPUT, "kernelcache.macho", "12", h, "kb-24B156")
        bad(OneiosRoot.Verb.KBINPUT, "profile.toml", "12", h, "kb-24B156")
        bad(OneiosRoot.Verb.KBINPUT, "kernelcache.macho", "12", h, "kb")
        bad(OneiosRoot.Verb.KBINPUT, "kernelcache.macho", "12", h, "kb-24b156")
        bad(OneiosRoot.Verb.KBINPUT, "kernelcache.macho", "12", h, "kb-24B156", "x")
        bad(OneiosRoot.Verb.KBINPUT, "match/fixtures/fileset-24B156-symbols.json", "12", h, "kb-24B156")
        good(OneiosRoot.Verb.KBCACHE, "78135296", h, "kb-24B156")
        bad(OneiosRoot.Verb.KBCACHE, "78135296", h, "kb-../x")
        good(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb-24B156", "kernel/24B156/xnu.macho")
        good(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb-24B156", "kernel/xnu.macho")
        good(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb", "kernel/24A446/xnu.macho")
        bad(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb-24B156")
        bad(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb-24B156", "other/xnu.macho")
        bad(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "kb-24B156", "kernel/../xnu.macho")
        bad(OneiosRoot.Verb.FINISH, "kernel", h, "xnu-1-2-3", "bad", "kernel/24B156/xnu.macho")
        good(OneiosRoot.Verb.KBCLEAN)
        bad(OneiosRoot.Verb.KBCLEAN, "make-kernel")
        good(OneiosRoot.Verb.FINISH, "image", "3", "1", "27.0.1", "24A446")
        good(OneiosRoot.Verb.SWITCH, "100", "1")
        good(OneiosRoot.Verb.SWITCH, "100", "1", "takeover")
        good(OneiosRoot.Verb.SWITCH, "100", "1", "hosted")
        bad(OneiosRoot.Verb.BEGIN, "system")
        bad(OneiosRoot.Verb.BEGIN, "image", "x")
        bad(OneiosRoot.Verb.RECEIVE, "image", "../os.img", "12", h, "0644")
        bad(OneiosRoot.Verb.RECEIVE, "image", "/os.img", "12", h, "0644")
        bad(OneiosRoot.Verb.RECEIVE, "image", "os.img;reboot", "12", h, "0644")
        bad(OneiosRoot.Verb.RECEIVE, "image", "os.img", "12", h, "4755")
        bad(OneiosRoot.Verb.RECEIVE, "image", "os.img", "1 2", h, "0644")
        bad(OneiosRoot.Verb.RECEIVE, "image", "os.img", "12", "\$(id)", "0644")
        bad(OneiosRoot.Verb.SCRIPT, "oneos_switch.sh", "12", h)
        bad(OneiosRoot.Verb.FINISH, "runtime", "3", "0.1.0", "1", "bin/xnuhost", "1;2", "0")
        bad(OneiosRoot.Verb.FINISH, "image", "3", "1", "27.0.1", "24A446 x")
        bad(OneiosRoot.Verb.SWITCH, "100", "yes")
        bad(OneiosRoot.Verb.SWITCH, "100", "1", "fast")
        bad(OneiosRoot.Verb.SWITCH, "100", "1", "takeover", "x")
        bad(OneiosRoot.Verb.REMOVE, "all")
        // The FairPlay, Apple ID shim and SAPD pieces: `patches` and `addon-merge` take nothing, `sapd-kit` and
        // `sapd-place` a plain absolute folder path (root checks that it is inside the stage).
        good(OneiosRoot.Verb.PATCHES)
        bad(OneiosRoot.Verb.PATCHES, "x")
        good(OneiosRoot.Verb.ADDON_MERGE)
        good(OneiosRoot.Verb.ADDON_MERGE, "replace")
        bad(OneiosRoot.Verb.ADDON_MERGE, "x")
        bad(OneiosRoot.Verb.ADDON_MERGE, "--replace")
        good(OneiosRoot.Verb.SAPD_KIT, "/data/local/tmp/oneios/sapd-kit")
        good(OneiosRoot.Verb.SAPD_KIT, "/data/local/tmp/oneios/sapd-kit", "replace")
        good(OneiosRoot.Verb.SAPD_PLACE, "/data/local/tmp/oneios/sapd-kit")
        good(OneiosRoot.Verb.COREFETCH, "/data/local/tmp/oneios/corefp-fetch")
        good(OneiosRoot.Verb.COREFP_PLACE, "/data/app/com.apple.android.music/base.apk")
        good(
            OneiosRoot.Verb.COREFP_PLACE,
            "/data/app/~~A1b2C3d4E5f6G7h8I9j0==/com.apple.android.music-kLmNoPqRsTuVwXyZ0123==/split_config.arm64_v8a.apk",
            "/data/app/~~A1b2C3d4E5f6G7h8I9j0==/com.apple.android.music-kLmNoPqRsTuVwXyZ0123==/base.apk",
        )
        good(OneiosRoot.Verb.COREFP_PLACE, "/data/local/tmp/oneios/corefp-fetch")
        good(OneiosRoot.Verb.CONF, "engine")
        good(OneiosRoot.Verb.SWITCH, "100", "1", "takeover", "ikernel")
        good(OneiosRoot.Verb.SWITCH, "100", "1", "hosted", "xnu")
        bad(OneiosRoot.Verb.SWITCH, "100", "1", "takeover", "linux")
        bad(OneiosRoot.Verb.SWITCH, "100", "1", "takeover", "ikernel", "extra")
        bad(OneiosRoot.Verb.SAPD_KIT)
        bad(OneiosRoot.Verb.SAPD_KIT, "sapd-kit")
        bad(OneiosRoot.Verb.SAPD_KIT, "/data/local/tmp/oneios/../x")
        bad(OneiosRoot.Verb.SAPD_KIT, "/data/local/tmp/oneios/sapd kit")
        bad(OneiosRoot.Verb.SAPD_KIT, "/data/local/tmp/oneios/sapd-kit", "x")
        bad(OneiosRoot.Verb.SAPD_PLACE, "sapd-kit")
        bad(OneiosRoot.Verb.SAPD_PLACE, "/data/local/tmp/oneios/sapd-kit;reboot")
        bad(OneiosRoot.Verb.COREFETCH)
        bad(OneiosRoot.Verb.COREFETCH, "corefp-fetch")
        bad(OneiosRoot.Verb.COREFETCH, "/data/local/tmp/oneios/../x")
        bad(OneiosRoot.Verb.COREFETCH, "/data/local/tmp/oneios/corefp-fetch;reboot")
        bad(OneiosRoot.Verb.COREFP_PLACE)
        bad(OneiosRoot.Verb.COREFP_PLACE, "base.apk")
        bad(OneiosRoot.Verb.COREFP_PLACE, "~/base.apk")
        bad(OneiosRoot.Verb.COREFP_PLACE, "/data/local/tmp/oneios/../x")
        bad(OneiosRoot.Verb.COREFP_PLACE, "/data/local/tmp/oneios/corefp-fetch", "/data/app/com.apple.android.music/base.apk")
        // OneiosCorefp split APK ordering puts arm64 splits ahead of base.apk and other splits.
        val inst = OneiosCorefp.Installed(
            packageName = "com.apple.android.music",
            versionName = "4.9.0",
            base = "/data/app/~~a==/com.apple.android.music-b==/base.apk",
            splits = listOf(
                "/data/app/~~a==/com.apple.android.music-b==/split_config.xxhdpi.apk",
                "/data/app/~~a==/com.apple.android.music-b==/split_config.arm64_v8a.apk",
            ),
        )
        assertEquals(
            listOf(
                "/data/app/~~a==/com.apple.android.music-b==/split_config.arm64_v8a.apk",
                "/data/app/~~a==/com.apple.android.music-b==/base.apk",
                "/data/app/~~a==/com.apple.android.music-b==/split_config.xxhdpi.apk",
            ),
            inst.apks,
        )
        assertEquals(null, OneiosCorefp.problem(inst))
        assertTrue(rootScript.readText().contains("\"0 \"*|\"1000 \"*|\"\$OWNER \"*"))
        assertTrue(runCatching { OneiosRoot.launcher(OneiosRoot.Verb.BEGIN, listOf("image; reboot"), h, 10) }.isFailure)
        val text = OneiosRoot.launcher(OneiosRoot.Verb.RECEIVE, listOf("image", "os.img", "12", h, "0644"), h, 10)
        assertTrue(text.contains("set -- receive image os.img 12 $h 0644\n"))
        assertTrue(text.contains("S=/data/local/tmp/oneios\n"))
        assertFalse(Regex("@[A-Z]+@").containsMatchIn(text))
    }

    /** The staged session script's phone probe reaches the status, and stops guest setup before its download. */
    @Test
    fun aPhoneTheProbeBlocksIsToldBeforeGuestSetup() = each { f ->
        File(f.root, "dev").mkdirs()
        File(f.root, "dev/gunyah").writeText("")
        val probe = "#!/bin/sh\n[ \"\$1\" = --check-device ] && exit \"\${PROBE:-0}\"\nexit 2\n"
        val files = listOf(
            "bin/xnuhost" to ELF, "scripts/oneios_gunyah.sh" to probe.toByteArray(),
            "bin/oneios-tool" to "#!/bin/sh\necho tool-ran\nexit 1\n".toByteArray(), "bin/oneios-gunyah" to ELF, "lib/gunyah/crosvm" to ELF,
        )
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        for ((name, body) in files) assertOk(f.receive("runtime", name, body, "0755"))
        for (kit in listOf("loaders", "kernel-seed")) assertOk(f.receive("runtime", "lib/gunyah/$kit/manifest.json", "{}".toByteArray()))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", (files.size + 3).toString(), "0.1.0", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        for ((exit, word) in listOf("0" to null, "2" to null, "3" to "firmware", "4" to "reset", "5" to "refused")) {
            val env = mapOf("PROBE" to exit)
            val s = f.verb(OneiosRoot.Verb.STATUS, env = env).status
            assertEquals(word, s.gunyahBlocked)
            assertTrue(s.gunyahPrepareAvailable)
            val setup = f.verb(OneiosRoot.Verb.GUNYAH_PREPARE, env = env)
            val told = setup.reply.refused.orEmpty().let { "Use Hosted XNU or iKernel" in it }
            assertEquals(setup.text, word != null, told)
        }
    }

    /** A setup whose app is gone is ended by the next one, and a reset deletes all but the record of the last start. */
    @Test
    fun storageShowsEachPartOnceAndCleansOnlyOldFiles() = each { f ->
        fun put(path: String, kib: Int) = File(f.stage, path).apply { parentFile.mkdirs() }.writeBytes(ByteArray(kib * 1024) { 1 })
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        File(f.stage, "image.conf").writeText("build=24C69\n")
        put("image/disk.img", 400)
        put("sapd-kit/sapd-ios", 64)
        put("kb-24C69/kernelcache.macho", 20)
        put("kb-24B156/kernelcache.macho", 50)
        put("runtime/bin/xnuhost", 100)
        put("data/data.img", 150)
        put("ikernel-root/Applications/a", 300)
        put("disks/disk0s1", 60)
        put(".v54-24C69/firmware/141-82188-100.dmg.aea", 90)
        put("image.new/disk.img", 200)
        put("kernel.prev/kernel.kc", 80)
        val guest = File(f.root, "data/local/tmp/oneos-ios").apply { mkdirs() }
        java.nio.file.Files.createLink(File(guest, "disk.img").toPath(), File(f.stage, "image/disk.img").toPath())

        val shown = f.verb(OneiosRoot.Verb.STORAGE, listOf("show"))
        assertOk(shown)
        val usage = OneiosUsage.parse(shown.reply.results)!!
        fun near(part: OneiosUsage.Part, kib: Long) {
            val got = (usage.parts[part] ?: 0L) / 1024
            assertTrue("$part: $got KiB, not about $kib\n${shown.text}", got in kib..kib + 40)
        }
        near(OneiosUsage.Part.IMAGE, 484)
        near(OneiosUsage.Part.RUNTIME, 100)
        near(OneiosUsage.Part.HOSTED_DATA, 150)
        near(OneiosUsage.Part.IKERNEL, 360)
        near(OneiosUsage.Part.OLD_IOS, 90)
        // Only small stage metadata + root script remain in OTHER.
        near(OneiosUsage.Part.OTHER, File(f.stage, "bin/oneios_root.sh").length() / 1024)
        near(OneiosUsage.Part.DOWNLOADS, 250)
        near(OneiosUsage.Part.KERNEL_BACKUP, 80)
        near(OneiosUsage.Part.GUNYAH, 0)
        assertTrue(usage.freeBytes > 0)

        // Default engine is xnu: hosted-data cannot be deleted, ikernel can.
        assertRefused(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "hosted-data")), "Hosted XNU is selected")
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "downloads")))
        assertTrue(File(f.stage, "sapd-kit/sapd-ios").isFile)
        // An interrupted fetch without a usable service remains a disposable download.
        assertTrue(File(f.stage, "sapd-kit/sapd-ios").delete())
        put("sapd-kit/unfinished", 64)
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "downloads")))
        assertFalse(File(f.stage, "sapd-kit").exists())
        assertFalse(File(f.stage, "image.new").exists())
        assertFalse(File(f.stage, "kb-24B156").exists())
        assertTrue(File(f.stage, "kb-24C69/kernelcache.macho").exists())
        assertTrue(File(f.stage, "kernel.prev/kernel.kc").exists())
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "kernel-backup")))
        assertFalse(File(f.stage, "kernel.prev").exists())
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "ikernel")))
        assertFalse(File(f.stage, "ikernel-root").exists())
        assertFalse(File(f.stage, "disks").exists())
        // With ikernel-root gone, remove-old-ios also cleans leftover .v54-* firmware archives.
        assertOk(f.verb(OneiosRoot.Verb.REMOVE_OLD_IOS))
        assertFalse(File(f.stage, ".v54-24C69").exists())
        // On engine=ikernel: ikernel is protected, hosted-data can be deleted.
        File(f.stage, "config").mkdirs()
        File(f.stage, "config/xnuhost.conf").writeText("engine=ikernel\n")
        put("ikernel-root/Applications/b", 40)
        assertRefused(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "ikernel")), "iKernel is selected")
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "hosted-data")))
        assertFalse(File(f.stage, "data").exists())
        for (kept in listOf("image/disk.img", "runtime/bin/xnuhost", "ikernel-root/Applications/b")) assertTrue(kept, File(f.stage, kept).exists())
        assertTrue(File(guest, "disk.img").exists())
    }

    @Test
    fun aLeftoverGunyahSetupIsEndedAndReset() = each { f ->
        assumeTrue(File("/proc/self/stat").exists())
        File(f.root, "dev").mkdirs()
        File(f.root, "dev/gunyah").writeText("")
        val tool = "#!/bin/sh\n[ -z \"\$HANG\" ] || { echo up; while :; do sleep 1; done; }\n" +
            "echo 'gunyah prepare failed: ran again'\nexit 1\n"
        val files = listOf(
            "bin/xnuhost" to ELF, "scripts/oneios_gunyah.sh" to "#!/bin/sh\nexit 0\n".toByteArray(),
            "bin/oneios-tool" to tool.toByteArray(), "bin/oneios-gunyah" to ELF, "lib/gunyah/crosvm" to ELF,
        )
        val kit = listOf(
            "lib/gunyah/loaders/manifest.json", "lib/gunyah/kernel-seed/manifest.json", "lib/profiles/ios-27.0.1-iPhone18-2.toml",
            "kernel/24A446/xnu.macho.build.json", "kernel/24A446/gpuaddon", "kernel/24A446/gpuaddon.cdhashes",
        )
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        for ((name, body) in files) assertOk(f.receive("runtime", name, body, "0755"))
        for (name in kit) assertOk(f.receive("runtime", name, "{}".toByteArray()))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", (files.size + kit.size + 1).toString(), "0.1.0", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        fun hang(): Process {
            val cmd = listOf(File(f.stage, "runtime/bin/oneios-tool").path, "build", "gunyah", "prepare", "--runtime", "x")
            val old = ProcessBuilder(cmd).also { it.environment()["HANG"] = "1" }.start()
            assertEquals("up", old.inputStream.bufferedReader().readLine())
            return old
        }
        assertFalse(f.verb(OneiosRoot.Verb.STATUS).status.gunyahFiles)

        var old = hang()
        val again = f.verb(OneiosRoot.Verb.GUNYAH_PREPARE)
        assertTrue(again.text, "Stopping an earlier Gunyah setup…" in again.reply.steps)
        assertRefused(again, "ran again")
        assertTrue(old.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))

        val guest = File(f.root, "data/local/tmp/oneos-ios").apply { mkdirs() }
        val work = File(f.root, "data/local/tmp/.oneos-ios.prepare/ipsw").apply { mkdirs() }
        val image = File(f.root, "installed.img").apply { writeText("iOS") }
        java.nio.file.Files.createLink(File(guest, "os.img").toPath(), image.toPath())
        File(guest, "logs").mkdirs()
        File(guest, "data.img").writeText("data")
        File(guest, ".gunyah-start").writeText("reset\n")
        assertTrue(f.verb(OneiosRoot.Verb.STATUS).status.gunyahFiles)
        old = hang()
        assertOk(f.verb(OneiosRoot.Verb.GUNYAH_RESET))
        assertTrue(old.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf(".gunyah-start"), guest.list()!!.toList())
        assertFalse(work.parentFile.exists())
        assertEquals("iOS", image.readText())
        assertFalse(f.verb(OneiosRoot.Verb.STATUS).status.gunyahFiles)
    }

    @Test
    fun statusLinesParse() {
        val s = OneiosStatus.parse(
            listOf(
                "stage present", "runtime 0.1.0 1 bin/xnuhost 1,2", "image 1 27.0.1 24A446 12345", "engine ikernel 1 1", "gunyah-device 1", "gunyah-blocked reset", "session open running",
                "outcome failsafe 1700000000 processes still in the session's namespace: 12", "ready 0 an iOS session of this boot is still open (running)",
            ),
        )
        assertTrue(s.staged)
        assertEquals("1,2", s.runtime?.imageFormats)
        assertEquals(12345L, s.image?.bytes)
        assertEquals(OneiosEngine.IKERNEL, s.engine)
        assertEquals(true, s.gunyahDevice)
        assertEquals("reset", s.gunyahBlocked)
        assertEquals(null, OneiosStatus.parse(listOf("gunyah-blocked later")).gunyahBlocked)
        assertTrue(s.ikernelAvailable)
        assertTrue(s.ikernelGpuHostAvailable)
        assertTrue(s.sessionOpen)
        assertEquals("failsafe", s.lastReturn)
        assertEquals("processes still in the session's namespace: 12", s.lastReturnDetail)
        assertEquals("an iOS session of this boot is still open (running)", s.notReady)
        val none = OneiosStatus.parse(listOf("stage present", "runtime none", "image none", "session none never", "outcome none", "ready 1"))
        assertEquals(null, none.gunyahDevice)
        assertEquals(null, none.gunyahBlocked)
        assertEquals(null, none.runtime)
        assertEquals(null, none.image)
        assertTrue(none.ready)
        assertEquals(null, none.notReady)
        // Another build's pairing files (root's kbset lines), each build once; a word that is not one is skipped.
        val kbs = OneiosStatus.parse(listOf("stage present", "kb none 0", "kbset 24B156 ${"b".repeat(64)} 11", "kbset x none 3", "kbset 24C1 none 2"))
        assertEquals(OneiosStatus.Kb(null, 0), kbs.kb)
        assertEquals(OneiosStatus.Kb("b".repeat(64), 11), kbs.kbOf("24B156"))
        assertEquals(OneiosStatus.Kb(null, 2), kbs.kbOf("24C1"))
        assertEquals(kbs.kb, kbs.kbOf("24A446"))
        assertEquals(OneiosStatus.Kb(null, 0), kbs.kbOf("25A1"))
        assertEquals(setOf("24B156", "24C1"), kbs.kbs.keys)
    }

    // --- The session scripts' guards, on their text --------------------------------

    private fun code(f: File): List<String> = f.readLines().filterNot { it.trimStart().startsWith("#") }

    /** The OneiOS root script never changes SELinux, a persist property, or anything of One UI's lock screen and keys. */
    @Test
    fun theSessionScriptsKeepOneUisGuards() {
        val text = code(rootScript).joinToString("\n")
        for (never in listOf(
            "setenforce", "setprop persist", "locksettings", "gatekeeper", "weaver", "/data/system/", "/data/misc/",
            "/data/user/", "/data/app/", " pm ", "cmd lock_settings", "vdc cryptfs", "keystore_cli",
        )) {
            assertFalse("${rootScript.name} has '$never'", text.contains(never))
        }
        // Its own stage, never the Android guests'.
        assertEquals(OneiosRoot.STAGE, "/data/local/tmp/oneios")
        assertFalse(OneiosRoot.STAGE == RootScript.STAGE)
    }

    private fun shown(d: File, name: String = "status") = File(d, name).takeIf { it.isFile }?.readText()?.trim().orEmpty()
    /** Root stages the three files in bin/, which xnuhost's namespace has read-only; the verb takes no other name. */
    @Test
    fun theBootScreenFilesAreStagedWhereTheGuestCannotWrite() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        f.scripts()
        for (a in bootScreenFiles) assertTrue(a.name, File(f.stage, "bin/${a.name}").readBytes().contentEquals(a.readBytes()))
        assertEquals(listOf("boot_status.sh", "OneOSBootStatus.dex", "oneos_boot_icon.png"), OneiosRoot.BOOT_SCREEN_FILES)
        val sum = "a".repeat(64)
        for (n in OneiosRoot.SESSION_FILES) assertEquals(n, emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.SCRIPT, listOf(n, "10", sum)))
        for (n in listOf("guest_start.sh", "bin/boot_status.sh", "oneios_root.sh")) {
            assertTrue(n, OneiosRoot.problems(OneiosRoot.Verb.SCRIPT, listOf(n, "10", sum)).isNotEmpty())
        }
        // A changed file is not taken, and what was staged stays.
        val icon = bootScreenFiles.last().readBytes()
        assertRefused(f.verb(OneiosRoot.Verb.SCRIPT, listOf("oneos_boot_icon.png", icon.size.toString(), sum), icon), "did not arrive intact")
        assertTrue(File(f.stage, "bin/oneos_boot_icon.png").readBytes().contentEquals(icon))
    }

    /** OneOS's own script makes the iOS screen: a plain title, the status line always on, the way back as a hint. */
    @Test
    fun oneOssBootScriptStartsTheIosScreen() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("image")))
        f.scripts()
        val bin = File(f.stage, "bin")
        val d = File(f.root, "bootui")
        fun sh(script: String, vararg args: String, path: File? = null): Process {
            val pb = ProcessBuilder(listOf(f.sh, "-c", script, "sh") + args).redirectErrorStream(true)
            pb.environment()["ONEOS_BOOT_DIR"] = d.path
            pb.environment()["ONEOS_BOOT_HOME"] = bin.path
            pb.environment()["ONEOS_BOOT_MAX"] = "77"
            HostTools.into(pb.environment(), path?.path)
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(File(f.root, "boot.out")))
            return pb.redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start().also { started += it }
        }
        // (Its supervisor is started with /system/bin/sh, which this machine has not: only the files are made.)
        assertTrue(sh(". \"\$1\"; oneos_boot_begin ios; oneos_boot_event 'a status line'", File(bin, "boot_status.sh").path).waitFor(30, TimeUnit.SECONDS))
        assertEquals("Starting iOS 27", shown(d, "title"))
        assertEquals("Hold Volume Up + Volume Down for 3 s to go back to One UI", shown(d, "hint"))
        assertEquals("1", shown(d, "verbose"))
        assertEquals("a status line", shown(d))
        assertTrue(File(d, "icon.png").readBytes().contentEquals(bootScreenFiles.last().readBytes()))
        val generation = shown(d, "generation")
        assertTrue(generation.isNotEmpty() && !File(d, "stop").exists())
        // No Apple name or mark on it: the title is text, the picture is OneOS's own icon.
        val script = File(bin, "boot_status.sh").readText()
        val ios = script.substring(script.indexOf("if [ \"\$1\" = ios ]; then"), script.indexOf("elif [ \"\$1\" = enter ]"))
        assertFalse(ios, ios.contains("Apple", ignoreCase = true))
        // The supervisor in its iOS mode: no Android boot events are read, the renderer gets the bound, the pids
        // are left for the return, and the stop flag ends it.
        val tools = File(f.root, "boottools").apply { mkdirs() }
        fun tool(name: String, body: String) = File(tools, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        tool("app_process", "echo \"\$CLASSPATH \$*\" >> \"\$ONEOS_BOOT_DIR/renderer.args\"\nwhile [ ! -f \"\$ONEOS_BOOT_DIR/stop\" ]; do sleep 0.05; done")
        tool("logcat", "echo logcat >> \"\$ONEOS_BOOT_DIR/called\"")
        tool("getprop", "echo getprop >> \"\$ONEOS_BOOT_DIR/called\"; echo 1")
        tool("pidof", "echo 12345")
        val sup = sh("exec \"\$0\" \"\$1\" supervise \"\$2\" ios".replace("\"\$0\"", f.sh), File(bin, "boot_status.sh").path, generation, path = tools)
        await("the renderer's start") { File(d, "renderer.args").isFile && File(d, "worker").isFile }
        assertEquals("${bin.path}/OneOSBootStatus.dex /system/bin OneOSBootStatus ${d.path} $generation 77", File(d, "renderer.args").readLines().first())
        assertTrue(shown(d, "supervisor").toIntOrNull() != null && shown(d, "worker").toIntOrNull() != null)
        Thread.sleep(700)
        assertTrue(sup.isAlive)
        File(d, "stop").createNewFile()
        assertTrue(sup.waitFor(30, TimeUnit.SECONDS))
        assertFalse("it read Android's boot events", File(d, "called").exists())
        assertEquals(1, File(d, "renderer.args").readLines().size)
    }

    // --- What the first runs on the phone found (0.4.81) ----------------------------

    /**
     * Android's sh (mksh) ends a script, silently with `2>/dev/null`, when the redirection of a special builtin fails.
     * `:` is one: the inner shell's check that control/ is read-only ended it every time the check succeeded, and
     * xnuhost never started. No script here redirects `:`; the check goes on under every shell.
     */
    @Test
    fun noScriptRedirectsTheColonBuiltin() = each { f ->
        // (":>file" and ": 2>/dev/null >file" too.)
        val colon = Regex("""(^|[;&|({]|\bthen|\bdo|\belse)\s*:(\s[^#]*)?[<>]""")
        // boot_status.sh whole: the switch runs it, and OneOS's own guests share it.
        for (s in listOf(rootScript, File(Shipped.switcherAssets, "boot_status.sh"))) {
            val bad = code(s).filter { colon.containsMatchIn(it) }
            assertTrue("${s.name} redirects ':': $bad", bad.isEmpty())
        }
        // The check itself, with a folder that cannot be written.
        val probe = "if true 2>/dev/null > /data/control/.w; then"
        fun run(script: String): Pair<Int, String> {
            val p = ProcessBuilder(f.sh, "-c", script).redirectErrorStream(true).start()
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
            return p.waitFor() to out
        }
        val missing = File(f.root, "no-such-folder/.w").path
        val (rc, out) = run("${probe.replace("/data/control/.w", missing)} echo writable; fi; echo went-on")
        assertEquals(out, 0, rc)
        assertEquals("went-on", out.trim())
        // And the trace: a shell that ends before xnuhost starts says with what status and in which step.
        val (rc2, out2) = run(
            "AT=start; at() { AT=\$*; echo \"oneios inner: \$*\"; }; trap 'echo \"oneios inner: ended with status \$? in step: \$AT\"' EXIT; " +
                "at 'checking that /data/control is read-only'; exit 70",
        )
        assertEquals(out2, 70, rc2)
        assertTrue(out2, out2.trim().endsWith("oneios inner: ended with status 70 in step: checking that /data/control is read-only"))
    }

    // --- Hardware checks: the check runner, with stand-ins for OneiOS's tools ----------

    /** Stages a runtime whose bin/ holds [tools] (shell scripts standing in for OneiOS's phone tools). */
    private fun runtimeWith(f: Fake, tools: Map<String, String>) {
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        for ((name, body) in tools) assertOk(f.receive("runtime", "bin/$name", "#!/bin/sh\n$body\n".toByteArray(), "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", (tools.size + 2).toString(), "0.1.0", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
    }

    private fun checkRun(f: Fake, id: String, limit: Int? = null): Pair<Fake.Out, OneiosChecks.Run?> {
        val o = f.verb(OneiosRoot.Verb.CHECK, listOf(id), env = limit?.let { mapOf("ONEIOS_CHECK_LIMIT" to it.toString()) }.orEmpty())
        return o to OneiosChecks.parseRun(id, o.reply.results, o.text.lines())
    }

    /** The script's table of checks is the app's: the same tool, arguments and time limit for every id. */
    @Test
    fun theScriptsChecksAreTheApps() {
        val text = rootScript.readText()
        for (c in OneiosChecks.ALL) {
            val args = c.args.replace("@BIN@", "\$R").replace("@OUT@", "\$CHECKS")
            val line = "        ${c.id}) TOOL=${c.tool} ARGS=\"$args\" LIMIT=${c.limitSeconds} ;;\n"
            assertTrue("oneios_root.sh lacks: $line", text.contains(line))
        }
        assertEquals(OneiosChecks.ALL.size, Regex("""(?m)^        [a-z-]+\) TOOL=""").findAll(text).count())
        // Only these ids reach the launcher, and only the camera checks have a picture.
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.CHECK, listOf("gpu")))
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.UNCHECK, listOf("levels")))
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.CHECKFILE, listOf("camera")))
        assertTrue(OneiosRoot.problems(OneiosRoot.Verb.CHECK, listOf("reboot")).isNotEmpty())
        assertTrue(OneiosRoot.problems(OneiosRoot.Verb.CHECK, listOf("gpu", "-v")).isNotEmpty())
        assertTrue(OneiosRoot.problems(OneiosRoot.Verb.CHECK, emptyList()).isNotEmpty())
        assertTrue(OneiosRoot.problems(OneiosRoot.Verb.CHECKFILE, listOf("gpu")).isNotEmpty())
    }

    /** The checks never stop or start anything of One UI's, never start a session, and write outside the stage only to put back. */
    @Test
    fun theChecksLeaveOneUiAlone() {
        val lines = code(rootScript)
        val from = lines.indexOfFirst { it.startsWith("CHECKS=") }
        val to = lines.indexOfFirst { it.contains("refuse \"not root\"") }
        assertTrue(from in 1 until to)
        val checks = lines.subList(from, to).joinToString("\n") { it.replace(Regex(""" # .*$"""), "") }
        for (never in listOf("setprop", "ctl.stop", "ctl.start", "ctl.restart", "zygote", "oneios_switch.sh", "oneios_return.sh", "nsenter", "mount", "reboot",
            "am ", "svc ", "settings put", "/data/data", "/sdcard", "rm -rf", "rm -r")) {
            assertFalse("the checks have '$never'", checks.contains(never))
        }
        // Every write goes under the checks folder, except the two put-back writes.
        val writes = Regex("""(?<![0-9&])>>?\s*("?[^\s;&|)]+)""").findAll(checks).map { it.groupValues[1].trim('"') }
            .filterNot { it.isEmpty() || it == "/dev/null" || it.startsWith("&") }.toSet()
        assertEquals(setOf("\$CHECKS/saved.backlight", "\$CHECKS/saved.als", "\$n", "\$log", "\$CHECKS/timeout"), writes)
        assertTrue(checks.contains("n=\"\$T/sys/class/backlight/\$name/brightness\"") && checks.contains("n=\"\$T/sys/class/input/\$name/device/enable\""))
        // Only processes of the runtime's own bin/, or the display test's layer, are ever ended by name.
        for (kill in Regex("""pkill [^\n;]*""").findAll(checks).map { it.value }) {
            assertTrue(kill, kill.contains("\"\$STAGE/runtime/bin/") || kill.contains("OneiOSDisplay"))
        }
        assertTrue(checks.contains("session_open && refuse \"an iOS session is running: the hardware checks only run beside One UI\""))
    }

    @Test
    fun aCheckRunsTheStagedToolAndReportsItsOutputAndExitCode() = each { f ->
        // No stage, then no runtime: refused, nothing run.
        assertRefused(f.verb(OneiosRoot.Verb.CHECK, listOf("gpu")), "not in the stage")
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertRefused(f.verb(OneiosRoot.Verb.CHECK, listOf("gpu")), "no OneiOS runtime is staged")
        runtimeWith(
            f,
            mapOf(
                "gpuctl" to "echo \"/dev/kgsl-3d0 opens\"; echo \"args:\$*:\"; echo \"tmp:\$TMPDIR\"; echo to-stderr >&2; echo ok",
                "bridgectl" to "echo \"args:\$*:\"; if [ \"\$1\" = bt ]; then echo 'the HAL did not become ready (state -1)'; echo failed; exit 1; fi; echo ok",
                "camctl" to "o=; while [ \$# -gt 0 ]; do [ \"\$1\" = --out ] && o=\$2; shift; done; " +
                    "echo 'frames: 90 read, 0 missed by the reader; first frame 400 ms after the start'; printf '\\211PNG\\r\\n\\032\\n-picture' > \"\$o\"; echo \"wrote \$o\"",
            ),
        )
        val (o, run) = checkRun(f, "gpu")
        assertOk(o)
        assertEquals(0, run!!.exit)
        assertEquals(listOf("/dev/kgsl-3d0 opens", "args::", "tmp:${f.stage.path}/checks", "to-stderr", "ok"), run.output)
        assertEquals(OneiosCheckOutcome.PASS, OneiosChecks.classify(OneiosChecks.byId("gpu")!!, run).outcome)
        // The arguments are the table's, with the stage's folders in them.
        assertEquals("args:audio ${f.stage.path}/runtime/bin/oneios-audio:", checkRun(f, "audio").second!!.output.first())
        assertEquals("args:haptic 200 1000:", checkRun(f, "haptic").second!!.output.first())
        // A failing tool: its exit code and its lines.
        val bt = checkRun(f, "bt").second!!
        assertEquals(1, bt.exit)
        val verdict = OneiosChecks.classify(OneiosChecks.byId("bt")!!, bt)
        assertEquals(OneiosCheckOutcome.FAIL, verdict.outcome)
        assertEquals("failed: the HAL did not become ready (state -1)", verdict.line)
        // A tool the runtime does not have is reported, not an error.
        val (d, missing) = checkRun(f, "display")
        assertOk(d)
        assertEquals("displayctl", missing!!.missing)
        assertEquals(OneiosCheckOutcome.SKIPPED, OneiosChecks.classify(OneiosChecks.byId("display")!!, missing).outcome)
        // The camera's picture comes back whole, and only a camera check has one.
        assertRefused(f.verb(OneiosRoot.Verb.CHECKFILE, listOf("camera")), "left no picture")
        assertEquals(OneiosCheckOutcome.PASS, OneiosChecks.classify(OneiosChecks.byId("camera")!!, checkRun(f, "camera").second!!).outcome)
        val file = f.verb(OneiosRoot.Verb.CHECKFILE, listOf("camera"))
        assertOk(file)
        val png = File(f.stage, "checks/camera.png").readBytes()
        assertEquals("file camera ${png.size} ${Hashes.sha256(png)}", file.reply.results.single())
        val sent = java.util.Base64.getMimeDecoder().decode(file.text.lines().filter { it.startsWith("| ") }.joinToString("") { it.removePrefix("| ") })
        assertTrue(sent.contentEquals(png))
        // A tool that is not the file root hashed at staging is not run.
        File(f.stage, "runtime/bin/gpuctl").appendText("echo changed\n")
        assertRefused(f.verb(OneiosRoot.Verb.CHECK, listOf("gpu")), "is not the file that was staged")
        // Never during a session.
        File(f.stage, "control").mkdirs()
        File(f.stage, "control/boot").writeText("boot-1\n")
        File(f.stage, "control/state").writeText("running\n")
        assertRefused(f.verb(OneiosRoot.Verb.CHECK, listOf("audio")), "an iOS session is running")
        assertRefused(f.verb(OneiosRoot.Verb.UNCHECK, listOf("audio")), "an iOS session is running")
    }

    @Test
    fun aHungToolIsEndedAtTheLimitAndWhatItChangedIsPutBack() = each { f ->
        val backlight = f.file("sys/class/backlight/panel/brightness").also { it.parentFile.mkdirs(); it.writeText("97\n") }
        val enable = f.file("sys/class/input/event9/device/enable").also { it.parentFile.mkdirs(); it.writeText("0\n") }
        f.file("sys/class/input/event9/device/name").writeText("als_rear\n")
        f.file("sys/class/input/event3/device").mkdirs()
        f.file("sys/class/input/event3/device/name").writeText("gpio-keys\n")
        val sys = f.root.path + "/sys/class"
        runtimeWith(
            f,
            mapOf(
                // Dims the panel, turns the sensor on, then hangs: one that ends on SIGTERM, one that ignores it.
                "brightctl" to "echo 3 > $sys/backlight/panel/brightness; echo 1 > $sys/input/event9/device/enable; echo 'slider   5% -> wanted 3, the node was written 3'; " +
                    "if [ \"\$1\" = als ]; then trap '' TERM; fi; while :; do sleep 0.2; done",
                "bridgectl" to "echo started; while :; do sleep 0.2; done",
                "gpuctl" to "echo ok",
            ),
        )
        val t0 = System.currentTimeMillis()
        val (o, run) = checkRun(f, "levels", limit = 1)
        assertOk(o)
        assertEquals(1, run!!.timeoutSeconds)
        assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 10_000)
        assertEquals(listOf("slider   5% -> wanted 3, the node was written 3"), run.output)
        assertEquals("97", backlight.readText().trim())
        assertEquals("0", enable.readText().trim())
        assertTrue(o.reply.infos.toString(), o.reply.infos.containsAll(listOf("put back: backlight panel 97", "put back: light sensor event9 enable 0")))
        val verdict = OneiosChecks.classify(OneiosChecks.byId("levels")!!, run)
        assertEquals(OneiosCheckOutcome.FAIL, verdict.outcome)
        assertTrue(verdict.line, verdict.line.startsWith("Ended after 1 s"))
        // A tool that ignores SIGTERM is killed 2 s later; the sensor goes back, the backlight is not this check's to write.
        backlight.writeText("97\n")
        val (o2, run2) = checkRun(f, "als", limit = 1)
        assertOk(o2)
        assertEquals(1, run2!!.timeoutSeconds)
        assertEquals("0", enable.readText().trim())
        assertEquals("3", backlight.readText().trim())
        // A check with nothing to put back is ended the same way, and the next check runs.
        assertEquals(1, checkRun(f, "haptic", limit = 1).second!!.timeoutSeconds)
        assertEquals(0, checkRun(f, "gpu", limit = 1).second!!.exit)
        // Without the test root's override the limit is the table's (the fake root is the only place it can be set).
        assertTrue(rootScript.readText().contains("if [ -n \"\$T\" ] && is_dec \"\${ONEIOS_CHECK_LIMIT:-x}\"; then limit=\$ONEIOS_CHECK_LIMIT; fi"))
    }

    /** The app ends a root command that never answers, then asks for the put-back step alone. */
    @Test
    fun thePutBackStepRunsAgainByItself() = each { f ->
        val backlight = f.file("sys/class/backlight/panel/brightness").also { it.parentFile.mkdirs(); it.writeText("120\n") }
        assertRefused(f.verb(OneiosRoot.Verb.UNCHECK, listOf("levels")), "not in the stage")
        runtimeWith(f, mapOf("brightctl" to "echo ok"))
        assertEquals("uncheck nothing", f.verb(OneiosRoot.Verb.UNCHECK, listOf("levels")).reply.ok)
        // As a killed check leaves it: the value read before the tool ran, the panel at the tool's last level,
        // the display test's socket folder.
        val checks = File(f.stage, "checks").also { it.mkdirs() }
        File(checks, "saved.backlight").writeText("panel 120\n../../etc 5\npanel x\n")
        File(checks, "saved.als").writeText("event9 7\n")
        File(checks, "displayctl.Ab12Cd").mkdirs()
        File(checks, "displayctl.Ab12Cd/display.sock").writeText("")
        backlight.writeText("1\n")
        val o = f.verb(OneiosRoot.Verb.UNCHECK, listOf("levels"))
        assertOk(o)
        assertEquals("120", backlight.readText().trim())
        assertEquals(listOf("put back: backlight panel 120"), o.reply.infos)
        assertFalse(File(checks, "displayctl.Ab12Cd").exists())
        // Once: a second call has nothing saved and writes nothing.
        backlight.writeText("44\n")
        assertOk(f.verb(OneiosRoot.Verb.UNCHECK, listOf("levels")))
        assertEquals("44", backlight.readText().trim())
    }

    // --- Session logs: the two read-only verbs ------------------------------------------

    private fun logList(f: Fake): OneiosLogs.Listing {
        val o = f.verb(OneiosRoot.Verb.LOGS)
        assertOk(o)
        assertEquals("logs", o.reply.ok)
        return OneiosLogs.parseList(o.reply.results, o.text.lines())
    }

    private fun logChunk(f: Fake, id: String, end: Long = 0, bytes: Int = OneiosLogs.CHUNK_MAX): OneiosLogs.Chunk {
        val o = f.verb(OneiosRoot.Verb.LOGFILE, listOf(id, end.toString(), bytes.toString()))
        assertOk(o)
        return OneiosLogs.parseChunk(id, o.reply.results, o.text.lines())!!
    }

    /** The script run by itself, past the launcher: for the arguments the launcher never carries. */
    private fun direct(f: Fake, vararg args: String): Fake.Out {
        val pb = ProcessBuilder(f.sh, File(f.stage, "bin/oneios_root.sh").path, *args).redirectErrorStream(true)
        pb.environment()["ONEIOS_TEST_ROOT"] = f.root.path
        HostTools.into(pb.environment())   // the stand-ins (macOS: gnu-stat.sh), as the launcher's runs have
        val p = pb.start()
        p.outputStream.close()
        val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
        return f.Out(p.waitFor(), text)
    }

    /** Every file under the stage: its kind, size, time and mode. */
    private fun snapshot(f: Fake): Map<String, String> = f.stage.walkTopDown().associate { file ->
        val a = Files.readAttributes(file.toPath(), "unix:mode,size,lastModifiedTime,nlink", java.nio.file.LinkOption.NOFOLLOW_LINKS)
        file.relativeTo(f.stage).path to "${a["mode"]} ${if (file.isDirectory) 0 else a["size"]} ${a["lastModifiedTime"]} ${a["nlink"]}"
    }

    @Test
    fun liveSwitchLogStartsAtReceiptAndDeliversAppendsBeforeEof() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        val verb = OneiosRoot.Verb.SWITCHLOG
        assertTrue(OneiosRoot.problems(verb, listOf("../switch.log")).isNotEmpty())
        assertRefused(f.verb(verb, listOf("0")), "no plain switch.log")
        val file = File(f.stage, "switch.log")
        val old = File(f.stage, "old.log").apply { writeText("PREFLIGHT REFUSED: old\n") }
        Files.createSymbolicLink(file.toPath(), old.toPath())
        assertRefused(f.verb(verb, listOf("0")), "no plain switch.log")
        Files.delete(file.toPath())
        file.writeText(old.readText())
        val offset = file.length()
        assertRefused(f.verb(verb, listOf((offset + 1).toString())), "changed")
        file.appendText("=== OneOS switch attempt 100.2 ===\n")
        val script = rootScript.readBytes()
        val cmd = OneiosRoot.launcher(verb, listOf(offset.toString()), Hashes.sha256(script), script.size.toLong(), f.layout)
        val pb = ProcessBuilder(f.sh, "-c", cmd)
        pb.environment()["ONEIOS_TEST_ROOT"] = f.root.path
        HostTools.into(pb.environment())
        val process = pb.start()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val future = worker.submit {
                val reader = process.inputStream.bufferedReader()
                assertEquals("@@OK switchlog", reader.readLine())
                assertEquals("| === OneOS switch attempt 100.2 ===", reader.readLine())
                file.appendText("CHECKING: Preparing iKernel\n@@OK switch\nPREFLIGHT REFUSED: no space\n")
                assertEquals("| CHECKING: Preparing iKernel", reader.readLine())
                assertEquals("| @@OK switch", reader.readLine())
                assertEquals("| PREFLIGHT REFUSED: no space", reader.readLine())
            }
            future.get(10, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            process.destroyForcibly()
            worker.shutdownNow()
        }
    }

    private fun xnuhostLog(lines: Int, exit: Int) = buildString {
        append("[     5.000] xnuhost I xnuhost: session ABI 1, mode takeover, pid 5000\n")
        append("[     5.100] xnuhost I cpu0: entering the kernel at 0x2003dcc488\n")
        append("[     5.200] guest     Darwin Kernel Version 25.5.0: Wed Nov 11 04:04:41 IST 2026; akshay:ios-obj/DEVELOPMENT_ARM64_BCM2837\n")
        for (i in 1..lines) append("[%6d.%03d] guest     line %d of the kernel's console: %s\n".format(5 + i / 1000, i % 1000, i, "x".repeat(i % 97)))
        append("[   900.000] guest     panic(cpu 1 caller 0xfffffff00ad8d2c4): Console I/O from interrupt-disabled context @serial_console.c:175\n")
        append("[   900.100] xnuhost I stopping: the guest halted on cpu1 (reason 2, code 0)\n")
        append("[   900.200] xnuhost I exit $exit\n")
    }

    @Test
    fun theLogVerbsListTheSessionLogsAndReadThemInWholeLines() = each { f ->
        assertRefused(f.verb(OneiosRoot.Verb.LOGS), "not in the stage")
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        // A stage no session ran in: nothing to list, and no log to read.
        assertEquals(emptyList<String>(), logList(f).files.map { it.id })
        assertRefused(f.verb(OneiosRoot.Verb.LOGFILE, listOf("session", "0", "1000")), "no such log")

        for (d in listOf("session", "logs", "control")) File(f.stage, d).mkdirs()
        val session = xnuhostLog(6000, 4)
        File(f.stage, "session/xnuhost.log").writeText(session)
        // Seven earlier logs: the five newest are listed.
        for (i in 1..7) File(f.stage, "logs/xnuhost-170000000$i.log").writeText(xnuhostLog(i, 0))
        File(f.stage, "logs/notes.txt").writeText("not a log\n")
        File(f.stage, "switch.log").writeText("=== OneOS app switch 2026-11-11 10:00:00 epoch 1794300000 versionCode 100 ===\n=== ONEIOS SESSION LAUNCHED ===\n")
        // No line break at its end, a line longer than a list row, and bytes that are no UTF-8.
        File(f.stage, "return.log").writeBytes("10:15:02 === Return to One UI (app), session state 'running', boot b ===\n".toByteArray() +
            ("y".repeat(900) + "\n").toByteArray() + byteArrayOf(0xff.toByte(), 0xfe.toByte(), '\n'.code.toByte()) + "10:15:40 One UI restored in place (Enforcing).".toByteArray())
        File(f.stage, "control/display.log").writeText("oneios-display: connected\n")
        val gunyah = File(f.root, "data/local/tmp/oneos-ios/logs").apply { mkdirs() }
        File(gunyah, "kms-session.log").writeText("==> Starting crosvm\n")
        File(gunyah, "crosvm.log").writeText("kms: no scanout\n")
        val before = snapshot(f)

        val list = logList(f)
        assertEquals(listOf("kms: no scanout"), logChunk(f, "gunyah-crosvm").lines)
        assertFalse(list.sessionOpen)
        assertEquals(listOf("session") + (7 downTo 3).map { "xnuhost-170000000$it" } + listOf("switch", "return", "display", "gunyah-session", "gunyah-crosvm"), list.files.map { it.id })
        val row = list.files.first()
        assertEquals(session.length.toLong(), row.bytes)
        assertEquals(File(f.stage, "session/xnuhost.log").lastModified() / 1000, row.modified)
        // Its last 40 lines, whole: the end of the session is read from them.
        assertEquals(session.lines().dropLast(1).takeLast(40), row.tail)
        assertEquals("exit 4 · kernel panic", OneiosLogs.endLine(row.tail))
        assertEquals("exit 0 · kernel panic", OneiosLogs.endLine(list.files[1].tail))
        val ret = list.files.first { it.id == "return" }
        assertEquals(4, ret.tail.size)
        assertEquals(400, ret.tail[1].length)
        assertEquals("10:15:40 One UI restored in place (Enforcing).", ret.tail.last())

        // The end first, then earlier chunks, each of whole lines, each ending where the one after it starts.
        val parts = ArrayList<List<String>>()
        var end = 0L
        for (n in 0 until 200) {
            val c = logChunk(f, "session", end, 65_536)
            assertEquals(session.length.toLong(), c.size)
            if (end != 0L) assertEquals(end, c.end)
            assertTrue(c.end - c.start in 1..65_536)
            parts += c.lines
            end = c.start
            if (c.first) break
        }
        assertTrue(parts.size in 5..20)
        assertEquals(session.lines().dropLast(1), parts.reversed().flatten())
        assertTrue(parts.first().last() == "[   900.200] xnuhost I exit 4")
        val whole = OneiosLogs.summarize(parts.reversed().flatten())
        assertEquals(OneiosEndKind.PANIC, whole.end.kind)
        assertEquals(6006, whole.lines)

        // A small log is one chunk; a last line with no line break still ends before root's own answer.
        val small = logChunk(f, "return")
        assertTrue(small.first)
        assertEquals(4, small.lines.size)
        assertEquals(900, small.lines[1].length)
        assertEquals("10:15:40 One UI restored in place (Enforcing).", small.lines.last())
        assertEquals(listOf("oneios-display: connected"), logChunk(f, "display").lines)
        assertEquals(xnuhostLog(7, 0).lines().dropLast(1), logChunk(f, "xnuhost-1700000007").lines)
        // An end past the file is the file's end; an older log that is not there is refused.
        assertEquals(small.lines, logChunk(f, "return", 999_999).lines)
        assertRefused(f.verb(OneiosRoot.Verb.LOGFILE, listOf("xnuhost-1600000000", "0", "1000")), "no such log")
        assertRefused(f.verb(OneiosRoot.Verb.LOGFILE, listOf("feeder", "0", "1000")), "no such log")

        // Nothing in the stage was made, changed, moved or touched.
        assertEquals(before, snapshot(f))
    }

    @Test
    fun theLogVerbsTakeOnlyTheirOwnIdsAndAtMostOneMebibyte() = each { f ->
        fun bad(vararg args: String) = assertTrue(args.toList().toString(), OneiosRoot.problems(OneiosRoot.Verb.LOGFILE, args.toList()).isNotEmpty())
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.LOGS, emptyList()))
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.LOGFILE, listOf("session", "0", "1048576")))
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.LOGFILE, listOf("xnuhost-1794300000", "4096", "1")))
        assertTrue(OneiosRoot.problems(OneiosRoot.Verb.LOGS, listOf("session")).isNotEmpty())
        bad("session", "0", "1048577"); bad("session", "0", "0"); bad("session", "-1", "10"); bad("session", "0")
        bad("xnuhost.log", "0", "10"); bad("../switch", "0", "10"); bad("control/state", "0", "10"); bad("checks", "0", "10"); bad("xnuhost-1a", "0", "10")
        // The script refuses the same by itself.
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        File(f.stage, "session").mkdirs()
        File(f.stage, "session/xnuhost.log").writeText("a\n")
        File(f.stage, "runtime.conf").writeText("version=0.1.0\n")
        for (args in listOf(
            listOf("logfile", "session", "0", "1048577"), listOf("logfile", "session", "0", "0"), listOf("logfile", "session", "x", "10"),
            listOf("logfile", "runtime.conf", "0", "10"), listOf("logfile", "../session/xnuhost", "0", "10"), listOf("logfile", "xnuhost-", "0", "10"),
            listOf("logfile", "xnuhost-1/../../runtime.conf", "0", "10"), listOf("logfile", "session"), listOf("logs", "session"),
        )) {
            val o = direct(f, *args.toTypedArray())
            assertEquals(args.toString() + o.text, 3, o.exit)
            assertTrue(o.text, o.reply.refused != null && !o.text.contains("version="))
        }
        assertEquals(listOf("a"), OneiosLogs.parseChunk("session", direct(f, "logfile", "session", "0", "1048576").let { it.reply.results }, listOf("| a"))!!.lines)
    }

    /** session/ is the guest's to write: a link left there, or a second name for a file, is never read. */
    @Test
    fun aLinkInPlaceOfALogIsNotRead() = each { f ->
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        val secret = File(f.root, "data/system-secret").apply { writeText("ONE-UI-SECRET\n") }
        for (d in listOf("session", "logs")) File(f.stage, d).mkdirs()
        Files.createSymbolicLink(File(f.stage, "session/xnuhost.log").toPath(), secret.toPath())
        Files.createLink(File(f.stage, "logs/xnuhost-1700000001.log").toPath(), secret.toPath())
        Files.createSymbolicLink(File(f.stage, "control").toPath(), File(f.root, "data").toPath())
        File(f.root, "data/display.log").writeText("ONE-UI-SECRET\n")
        val o = f.verb(OneiosRoot.Verb.LOGS)
        assertOk(o)
        assertFalse(o.text, o.text.contains("ONE-UI-SECRET"))
        assertEquals(emptyList<String>(), OneiosLogs.parseList(o.reply.results, o.text.lines()).files.map { it.id })
        for (id in listOf("session", "xnuhost-1700000001", "display")) {
            val c = f.verb(OneiosRoot.Verb.LOGFILE, listOf(id, "0", "1000"))
            assertRefused(c, "no such log")
            assertFalse(c.text, c.text.contains("ONE-UI-SECRET"))
        }
        // logs/ itself as a link: nothing of where it points is listed.
        File(f.stage, "logs").deleteRecursively()
        File(f.root, "data/elsewhere").mkdirs()
        File(f.root, "data/elsewhere/xnuhost-1700000002.log").writeText("ONE-UI-SECRET\n")
        Files.createSymbolicLink(File(f.stage, "logs").toPath(), File(f.root, "data/elsewhere").toPath())
        assertFalse(f.verb(OneiosRoot.Verb.LOGS).text.contains("xnuhost-1700000002"))
        assertRefused(f.verb(OneiosRoot.Verb.LOGFILE, listOf("xnuhost-1700000002", "0", "1000")), "no such log")
    }

    /** The two verbs write nothing: no redirection but to /dev/null, and no command that makes, changes or removes a file. */
    @Test
    fun theLogVerbsOnlyRead() {
        val lines = code(rootScript)
        val from = lines.indexOfFirst { it.startsWith("LOG_CHUNK_MAX=") }
        val to = lines.indexOfFirst { it.contains("refuse \"not root\"") }
        assertTrue(from in 1 until to)
        val logs = lines.subList(from, to).joinToString("\n") { it.replace(Regex(""" # .*$"""), "") }
        assertTrue(logs.contains("do_logs()") && logs.contains("do_logfile()"))
        val writes = Regex("""(?<![0-9&])>>?\s*("?[^\s;&|)]+)""").findAll(logs).map { it.groupValues[1].trim('"') }
            .filterNot { it.isEmpty() || it == "/dev/null" || it.startsWith("&") }.toSet()
        assertEquals(emptySet<String>(), writes)
        assertFalse(Regex("""[^2]>\s*/dev/null""").containsMatchIn(logs.replace("2>/dev/null", "")))
        val words = Regex("""[A-Za-z_][A-Za-z0-9_.-]*""").findAll(logs).map { it.value }.toSet()
        for (never in listOf("rm", "mv", "cp", "mkdir", "rmdir", "unlink", "touch", "chmod", "chown", "tee", "dd", "truncate", "ln", "setprop", "kill", "pkill",
            "nsenter", "sh", "eval", "exec", "own", "take", "base64")) {
            assertFalse("the log verbs use '$never'", never in words)
        }
        // A time limit on every read of a file, one mebibyte a call, and the plain-file test before each.
        assertEquals(Regex("""tail -c""").findAll(logs).count(), Regex("""timeout "\${'$'}LOG_READ_LIMIT" tail -c""").findAll(logs).count())
        assertTrue(logs.contains("LOG_CHUNK_MAX=${OneiosLogs.CHUNK_MAX}\n"))
        assertTrue(logs.contains("log_plain \"\$F\" || return 0") && logs.contains("log_plain \"\$F\" || refuse"))
        assertTrue(logs.contains("for id in switch return display feeder; do"))
        assertEquals(OneiosLogs.OTHERS, listOf("switch", "return", "display", "feeder"))
        // The app's paths are the script's.
        val text = rootScript.readText()
        for (id in listOf("session") + OneiosLogs.OTHERS) assertTrue(id, text.contains("        $id) F=\"\$STAGE/${OneiosLogs.path(id)}\" ;;\n"))
        for ((id, file) in OneiosLogs.GUNYAH) assertTrue(id, text.contains("        $id) F=\"\$T/data/local/tmp/oneos-ios/logs/$file\" ;;\n"))
        assertTrue(text.contains("for id in ${OneiosLogs.GUNYAH.keys.joinToString(" ")}; do"))
        assertTrue(text.contains("F=\"\$STAGE/logs/\$1.log\" ;;"))
        assertEquals("logs/xnuhost-17.log", OneiosLogs.path("xnuhost-17"))
        assertTrue(text.contains(">>\"\$STAGE/switch.log\"") && text.contains(">>\"\$STAGE/return.log\""))
    }

    @Test
    fun statusEmitsHostInfoFromPreflightOrXnuhostFallbackAndTracksDeviceTestReadiness() = each { f ->
        // OneiosStatus.parse & partial & canSubmitDeviceTest unit checks.
        val sampleLine = "host-info: device=automatic takeover=untested engine=ikernel metal=required form-factor=fold-book base=galaxy-fold7"
        val partial = OneiosStatus.partial(listOf("stage present", "outcome none", "host-info $sampleLine"))
        assertTrue(partial != null && partial.checking)
        assertEquals(sampleLine, partial!!.hostInfo)
        assertFalse(partial.canSubmitDeviceTest)

        val unbooted = OneiosStatus.parse(listOf(
            "stage present",
            "runtime 0.1.114 1 bin/xnuhost 1 0",
            "image 1 27.3 24C69 1000",
            "outcome none",
            "host-info $sampleLine",
            "ready 1",
        ))
        assertEquals(sampleLine, unbooted.hostInfo)
        assertFalse("never booted: cannot submit device test", unbooted.canSubmitDeviceTest)

        val booted = OneiosStatus.parse(listOf(
            "stage present",
            "runtime 0.1.114 1 bin/xnuhost 1 0",
            "image 1 27.3 24C69 1000",
            "outcome inplace 1700000000 ok",
            "host-info $sampleLine",
            "ready 1",
        ))
        assertTrue("staged runtime + image + returned session enables device test", booted.canSubmitDeviceTest)

        // 1) Preflight script emits `Host profile: host-info: ...` -> status emits @@RESULT host-info <line>.
        assertOk(f.runtime())
        assertOk(f.image())
        val switchWithHostInfo = (
            "#!/bin/sh\n" +
                "[ \"\$1\" = \"--check\" ] || exit 0\n" +
                "echo \"CHECKING: stage\"\n" +
                "echo \"Host profile: $sampleLine\"\n" +
                "echo \"PREFLIGHT OK\"\n"
            ).toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.SCRIPT, listOf("oneios_switch.sh", switchWithHostInfo.size.toString(), Hashes.sha256(switchWithHostInfo)), switchWithHostInfo))
        val stPreflight = f.verb(OneiosRoot.Verb.STATUS)
        assertOk(stPreflight)
        assertTrue(stPreflight.status.ready)
        assertEquals(sampleLine, stPreflight.status.hostInfo)

        // 2) Older oneios_switch.sh without `Host profile:` falls back to bin/xnuhost --host-info with staged configs.
        val blockedLine = "host-info: device=none takeover=untested (host-device=none: detection off)"
        val xnuhostStandin = (
            "#!/bin/sh\n" +
                "if [ \"\$1\" = \"--host-info\" ]; then\n" +
                "  echo \"args:\$*\" >&2\n" +
                "  echo \"$blockedLine\"\n" +
                "  exit 0\n" +
                "fi\n" +
                "exit 0\n"
            ).toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", xnuhostStandin, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "2", "0.1.113", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))
        f.scripts() // STANDIN_SWITCH does not emit Host profile:
        val stFallback = f.verb(OneiosRoot.Verb.STATUS)
        assertOk(stFallback)
        assertTrue(stFallback.status.ready)
        assertEquals(blockedLine, stFallback.status.hostInfo)
    }

    @Test
    fun macosGuestStatusPrepareSwitchAndStorageKeepIosIsolated() = each { f ->
        // Verb argument validation for prepare-macos.
        assertEquals(emptyList<String>(), OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, emptyList()))
        assertEquals(
            emptyList<String>(),
            OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, listOf("https://updates.cdn-apple.com/2026/UniversalMac_15.0_Restore.ipsw")),
        )
        assertEquals(
            emptyList<String>(),
            OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, listOf("/data/local/tmp/macos.ipsw")),
        )
        for (bad in listOf(
            listOf("http://example.com/a.ipsw"),
            listOf("https://example.com/a.ipsw;id"),
            listOf("https://example.com/../a.ipsw"),
            listOf("/data/local/tmp/../a.ipsw"),
            listOf("/data/local/tmp/not-ipsw.tar"),
            listOf("a", "b"),
        )) {
            assertTrue(bad.toString(), OneiosRoot.problems(OneiosRoot.Verb.PREPARE_MACOS, bad).isNotEmpty())
        }

        // Stage a runtime with bin/ikernel, bin/ikernel-gpuhost, and a stand-in bin/oneios-tool supporting prepare-macos.
        val macosTool = """
            #!/bin/sh
            if [ "${'$'}1" = phone ] && [ "${'$'}2" = ikernel ] && [ "${'$'}3" = prepare-macos ]; then
                shift 3
                if [ "${'$'}1" = "--help" ]; then echo "usage: prepare-macos --local STAGE [--ipsw ARG]"; exit 0; fi
                st=""
                ipsw=""
                while [ ${'$'}# -gt 0 ]; do
                    case "${'$'}1" in
                        --local) st="${'$'}2"; shift 2 ;;
                        --ipsw) ipsw="${'$'}2"; shift 2 ;;
                        *) shift ;;
                    esac
                done
                echo "macos prepare: args=${'$'}st:${'$'}ipsw"
                echo "@@STEP download macOS 27.2.1 (26B131) IPSW members"
                printf '%s\n' "${'$'}ipsw" > "${'$'}st/prepare-macos.last"
                mkdir -p "${'$'}st/ikernel-macos-root/System/Library/CoreServices" "${'$'}st/ikernel-macos-scratch"
                printf '<plist><dict><key>ProductName</key><string>macOS</string></dict></plist>\n' > "${'$'}st/ikernel-macos-root/System/Library/CoreServices/SystemVersion.plist"
                printf 'scratch\n' > "${'$'}st/ikernel-macos-scratch/tmp"
                exit 0
            fi
            exit 1
        """.trimIndent().plus("\n").toByteArray()
        val macosSwitch = """
            #!/bin/sh
            S="${'$'}{ONEIOS_TEST_ROOT:-}/data/local/tmp/oneios"
            [ "${'$'}1" = "--check" ] || exit 0
            echo "CHECKING: stage"
            printf 'mode=%s\nengine=%s\nguest=%s\n' "${'$'}{ONEIOS_SESSION_MODE:-}" "${'$'}{ONEIOS_ENGINE:-}" "${'$'}{ONEIOS_GUEST_OS:-}" > "${'$'}S/macos-switch.env"
            [ -f "${'$'}S/runtime.conf" ] && [ -d "${'$'}S/runtime" ] || { echo "PREFLIGHT REFUSED: no OneiOS runtime is staged (xnuhost missing)"; exit 2; }
            if [ "${'$'}{ONEIOS_ENGINE:-}" = ikernel ] && [ "${'$'}{ONEIOS_GUEST_OS:-}" = macos ]; then
                echo "PREFLIGHT OK"
                exit 0
            fi
            [ -f "${'$'}S/image.conf" ] && [ -d "${'$'}S/image" ] || { echo "PREFLIGHT REFUSED: no iOS image set is staged"; exit 2; }
            echo "PREFLIGHT OK"
        """.trimIndent().plus("\n").toByteArray()
        assertOk(f.verb(OneiosRoot.Verb.BEGIN, listOf("runtime")))
        assertOk(f.receive("runtime", "runtime.json", "{}".toByteArray()))
        assertOk(f.receive("runtime", "bin/xnuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/ikernel", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/ikernel-gpuhost", ELF, "0755"))
        assertOk(f.receive("runtime", "bin/oneios-tool", macosTool, "0755"))
        assertOk(f.receive("runtime", "scripts/oneios_switch.sh", macosSwitch, "0755"))
        assertOk(f.receive("runtime", "scripts/oneios_return.sh", STANDIN_RETURN, "0755"))
        assertOk(f.verb(OneiosRoot.Verb.FINISH, listOf("runtime", "7", "0.1.120", "1", "bin/xnuhost", "1", "0", "none", "none", "none")))

        // Default status: macos-root missing, guest-os ios.
        val initial = f.verb(OneiosRoot.Verb.STATUS).status
        assertFalse(initial.macosRootReady)
        assertEquals(OneiosStatus.GUEST_OS_IOS, initial.guestOs)

        // Existing iOS ikernel-root must stay completely untouched by prepare-macos and remove-macos.
        val iosSentinel = File(f.stage, "ikernel-root/keep-ios").apply { parentFile.mkdirs(); writeText("ios-27-data\n") }

        // Prepare macOS root with no argument.
        val prep = f.verb(OneiosRoot.Verb.PREPARE_MACOS)
        assertOk(prep)
        // The tool's own @@STEP lines reach the app while it runs (the OneMacOS page shows them).
        assertTrue(prep.text, "download macOS 27.2.1 (26B131) IPSW members" in prep.reply.steps)
        assertTrue(prep.text, "macos-root ready" in prep.reply.results)
        assertEquals("", File(f.stage, "prepare-macos.last").readText().trim())
        assertEquals("ios-27-data\n", iosSentinel.readText())

        // Status now reports macos-root ready, while guest-os stays ios by default (never auto-enabled).
        val afterPrep = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(afterPrep.macosRootReady)
        assertEquals(OneiosStatus.GUEST_OS_IOS, afterPrep.guestOs)

        // Prepare macOS root with a validated local .ipsw path and an HTTPS URL.
        val fakeIpsw = File(f.root, "data/local/tmp/macos.ipsw").apply { writeText("ipsw") }
        assertOk(f.verb(OneiosRoot.Verb.PREPARE_MACOS, listOf(fakeIpsw.path)))
        assertEquals(fakeIpsw.path, File(f.stage, "prepare-macos.last").readText().trim())
        assertOk(f.verb(OneiosRoot.Verb.PREPARE_MACOS, listOf("https://updates.cdn-apple.com/UniversalMac_15.0_Restore.ipsw")))
        assertEquals("https://updates.cdn-apple.com/UniversalMac_15.0_Restore.ipsw", File(f.stage, "prepare-macos.last").readText().trim())
        // Missing local .ipsw is refused cleanly.
        assertRefused(f.verb(OneiosRoot.Verb.PREPARE_MACOS, listOf("/data/local/tmp/missing.ipsw")), "IPSW file not found")

        // Detecting guest-os=macos via ikernel-root= alone (pointing at a macOS root) AND via ikernel-os=macos.
        val confFile = File(f.stage, "config/xnuhost.conf").apply { parentFile.mkdirs() }
        confFile.writeText("engine=ikernel\nsession-mode=takeover\nikernel-root=${OneiosStatus.MACOS_ROOT_PATH}\n")
        val viaRoot = f.verb(OneiosRoot.Verb.STATUS).status
        assertTrue(viaRoot.macosRootReady)
        assertEquals(OneiosStatus.GUEST_OS_MACOS, viaRoot.guestOs)
        assertTrue("macOS switch readiness works without hosted image/", viaRoot.ready)

        // Switching with engine=ikernel + guest-os=macos works without hosted image/ and exports ONEIOS_GUEST_OS=macos.
        confFile.writeText("engine=ikernel\nsession-mode=takeover\nikernel-os=macos\nikernel-root=${OneiosStatus.MACOS_ROOT_PATH}\nikernel-scratch=${OneiosStatus.MACOS_SCRATCH_PATH}\n")
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "nothing was started")
        assertEquals("mode=takeover\nengine=ikernel\nguest=macos\n", File(f.stage, "macos-switch.env").readText())

        // Refuses prepare-macos during an open session.
        f.control.mkdirs()
        File(f.control, "boot").writeText("boot-1\n")
        File(f.control, "state").writeText("running\n")
        assertRefused(f.verb(OneiosRoot.Verb.PREPARE_MACOS), "session is running")
        f.control.deleteRecursively()

        // storage show measures remove-macos; storage clean remove-macos deletes ONLY macOS root/scratch, never iOS ikernel-root.
        val shown = f.verb(OneiosRoot.Verb.STORAGE, listOf("show"))
        assertOk(shown)
        val usage = OneiosUsage.parse(shown.reply.results)!!
        assertTrue("remove-macos tracked in storage show", usage.parts.containsKey(OneiosUsage.Part.MACOS))
        assertOk(f.verb(OneiosRoot.Verb.STORAGE, listOf("clean", "remove-macos")))
        assertFalse(File(f.stage, "ikernel-macos-root").exists())
        assertFalse(File(f.stage, "ikernel-macos-scratch").exists())
        assertEquals("iOS ikernel-root must remain untouched", "ios-27-data\n", iosSentinel.readText())

        // With macOS root removed and ikernel-os=macos still set, status & switch refuse cleanly.
        val missingRoot = f.verb(OneiosRoot.Verb.STATUS).status
        assertFalse(missingRoot.macosRootReady)
        assertEquals(OneiosStatus.GUEST_OS_MACOS, missingRoot.guestOs)
        assertFalse(missingRoot.ready)
        assertTrue(missingRoot.notReady.orEmpty().contains("macOS root is not prepared"))
        assertRefused(f.verb(OneiosRoot.Verb.SWITCH, listOf("100", "1", "takeover", "ikernel")), "macOS root is not prepared")

        // Symlinked ikernel-macos-root is never accepted as ready.
        val outside = File(f.root, "fake-macos").apply {
            File(this, "System/Library/CoreServices").mkdirs()
            File(this, "System/Library/CoreServices/SystemVersion.plist").writeText("<string>macOS</string>\n")
        }
        Files.createSymbolicLink(File(f.stage, "ikernel-macos-root").toPath(), outside.toPath())
        assertFalse(f.verb(OneiosRoot.Verb.STATUS).status.macosRootReady)
    }

    @Test
    fun statusReportsStagedMultiBuildKernelsFromDisk() = each { f ->
        assertOk(f.runtime())
        val k24c69 = File(f.stage, "runtime/kernel/24C69").apply { mkdirs() }
        File(k24c69, "xnu.macho").writeBytes(ByteArray(32))
        File(k24c69, "xnu.macho.build.json").writeText("""{"build_id":"xnu-12377.121.6-ios-27.3-24C69-ded473287616"}""")

        val st = f.verb(OneiosRoot.Verb.STATUS).status
        val reported = st.runtimeKernels["24C69"]
        assertTrue("status must emit rtkernel for on-disk 24C69 kernel (#525)", reported != null)
        assertEquals("kernel/24C69/xnu.macho", reported!!.path)
        assertEquals("xnu-12377.121.6-ios-27.3-24C69-ded473287616", reported.buildId)

        // Symlinked kernel files must be ignored.
        val kLink = File(f.stage, "runtime/kernel/24A446").apply { mkdirs() }
        Files.createSymbolicLink(File(kLink, "xnu.macho").toPath(), File(k24c69, "xnu.macho").toPath())
        File(kLink, "xnu.macho.build.json").writeText("""{"build_id":"xnu-24A446-link"}""")
        assertEquals(null, f.verb(OneiosRoot.Verb.STATUS).status.runtimeKernels["24A446"])
    }

    private companion object {
        /** A 64-byte arm64 ELF header: "\u007fELF", 64-bit, e_machine 0xb7. */
        val ELF: ByteArray = ByteArray(64).also {
            byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1).copyInto(it)
            it[16] = 2
            it[18] = 0xb7.toByte()
        }

        /** Lightweight stand-in for OneiOS's runtime/scripts/oneios_switch.sh (--check preflight wiring). */
        val STANDIN_SWITCH: ByteArray = """
            #!/bin/sh
            S="${'$'}{ONEIOS_TEST_ROOT:-}/data/local/tmp/oneios"
            [ "${'$'}1" = "--check" ] || exit 0
            echo "CHECKING: stage"
            if [ -f "${'$'}S/preflight.refuse" ]; then
                echo "PREFLIGHT REFUSED: ${'$'}(cat "${'$'}S/preflight.refuse")"
                exit 2
            fi
            [ -f "${'$'}S/runtime.conf" ] && [ -d "${'$'}S/runtime" ] || { echo "PREFLIGHT REFUSED: no OneiOS runtime is staged (xnuhost missing)"; exit 2; }
            [ -f "${'$'}S/image.conf" ] && [ -d "${'$'}S/image" ] || { echo "PREFLIGHT REFUSED: no iOS image set is staged"; exit 2; }
            echo "PREFLIGHT OK"
        """.trimIndent().plus("\n").toByteArray()

        /** Lightweight stand-in for OneiOS's runtime/scripts/oneios_return.sh. */
        val STANDIN_RETURN: ByteArray = "#!/bin/sh\nexit 0\n".toByteArray()
    }
}
