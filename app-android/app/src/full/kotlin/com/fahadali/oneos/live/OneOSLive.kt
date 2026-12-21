package com.fahadali.oneos.live

import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.AppInfo
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.Hotfixes
import com.fahadali.oneos.core.model.LiveCli
import com.fahadali.oneos.core.model.LiveCommand
import com.fahadali.oneos.core.model.LiveGate
import com.fahadali.oneos.core.model.LivePlan
import com.fahadali.oneos.core.model.LiveState
import com.fahadali.oneos.core.model.Reports
import com.fahadali.oneos.core.model.SessionRecord
import com.fahadali.oneos.core.model.ShaList
import com.fahadali.oneos.core.root.LogBundle
import com.fahadali.oneos.core.root.LogTrim
import com.fahadali.oneos.core.root.OutcomeKind
import com.fahadali.oneos.core.root.ReturnOutcome
import com.fahadali.oneos.session.LogCollect
import com.fahadali.oneos.session.ReadOnlyRun
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * The host side of in-guest log sharing and live fixes (12-20, docs/guest-live-spec.md 2.1, 3.3): this APK's own
 * Kotlin run headless as root in init's mount namespace by guest_agent.sh, while the other system runs and One UI's
 * framework is down:
 * `cd /; umask 077; CLASSPATH=<host base.apk> nice -n 10 timeout 900 /system/bin/app_process64 /system/bin com.fahadali.oneos.live.OneOSLive <verb> ...`
 *
 * Verbs ([LiveCli.parse]):
 * - `logs <short|full> <k> <tmp dir>`: this session's logs up to now, redacted before any byte lands
 *   (assets/logs/collect.list with the probe runner, then logcat itself), as `oneos-logs-<sid>-L<k>.zip` in the
 *   root-only tmp dir. Short keeps the capture's start and its last [LogTrim.LIVE_BEFORE_END] seconds.
 * - `ingest <agent dir> <out dir>`: the guest app's downloads (`in-envelope`, `in-<sha256>`) copied into a host-only
 *   folder without following links, regular files with one link only, each copy hashed after it is made.
 * - `plan <envelope> <in dir>`: the signed fix checked against this APK, the launch's fix state and the running
 *   session; prints [LivePlan.Plan.lines]. Applies nothing. The signature is checked with this APK's own keys
 *   ([com.fahadali.oneos.core.model.HotfixKeys], through [Hotfixes.open]): the guest supplies only bytes, never trust.
 *   guest_agent.sh applies what it prints (docs/guest-live-spec.md 3.4-3.5).
 *
 * It prints `@@P <verb> <text>` while it works, then `@@OK <verb> ...` or `@@ERR <verb> <reason>` (one line, no
 * personal data) and exits 0 or 1. It never touches LogJob or any BackgroundJob (their main-thread Handler does not
 * exist here), never the network, and has no key but the APK's public ones.
 */
object OneOSLive {
    /** The app's name in the bundle's report.json (ProbeSession.appInfo reads it from resources, which this has not). */
    const val APP_NAME = "OneOS"

    /** Short shares: the app's send cap (the bot takes more, but short is meant to be quick). */
    const val SHORT_MAX = Reports.MAX_ZIP_BYTES

    /** Everything: under the report bot's 200 MiB (reports/tgbot.py MAX_BYTES). */
    const val FULL_MAX = 190L * 1024 * 1024

    /** Everything one ingest may copy (a fix is a few files; a set jar is the largest, well under this). */
    private const val INGEST_MAX_TOTAL = 1024L * 1024 * 1024
    private const val INGEST_MAX_FILES = 64

    const val ENVELOPE_IN = "in-envelope"
    const val ENVELOPE_OUT = "envelope.json"
    private val IN_FILE = Regex("^in-([0-9a-f]{64})$")
    private val SHA = Regex("^[0-9a-f]{64}$")

    /** Root's own shell for the probe runner: this already runs as root (RootProbeRunner's `su -c` from the app). */
    private val SHELL = listOf("/system/bin/sh", "-c")

    private val stage = File(LivePlan.STAGE)

    private class Refused(message: String) : Exception(message)

    @JvmStatic
    fun main(args: Array<String>) {
        val rc = run(args, System.out)
        System.out.flush()
        exitProcess(rc)
    }

    /** Runs one verb, printing to [out]; the exit code. Never throws. */
    fun run(args: Array<String>, out: PrintStream): Int {
        val verb = args.firstOrNull()?.takeIf { it in setOf("logs", "ingest", "plan") } ?: "usage"
        return try {
            val cmd = LiveCli.parse(args)
            if (!isRoot()) throw Refused("not root")
            when (cmd) {
                is LiveCommand.Logs -> logs(cmd, out)
                is LiveCommand.Ingest -> ingest(cmd, out)
                is LiveCommand.Plan -> plan(cmd, out)
            }
            0
        } catch (e: Throwable) {
            val why = when (e) {
                is Refused, is IllegalArgumentException, is IllegalStateException, is IOException -> e.message ?: e.javaClass.simpleName
                else -> "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
            }
            out.println("@@ERR $verb ${oneLine(why)}")
            1
        }
    }

    private fun oneLine(s: String): String = s.replace(Regex("[\\r\\n\\t]+"), " ").filter { it >= ' ' }.take(300)

    private fun progress(out: PrintStream, verb: String, text: String) {
        out.println("@@P $verb ${oneLine(text)}")
        out.flush()
    }

    // ---------------------------------------------------------------- what every verb checks

    /** Real uid 0, from /proc (no android.os call needed). */
    private fun isRoot(): Boolean = runCatching {
        File("/proc/self/status").readLines().firstOrNull { it.startsWith("Uid:") }?.split(Regex("\\s+"))?.getOrNull(1) == "0"
    }.getOrDefault(false)

    /** This APK: the CLASSPATH app_process was given (guest_agent.sh checked its sha256 against session/host_apk). */
    private fun ownApk(): File {
        val path = System.getProperty("java.class.path").orEmpty().split(':').firstOrNull { it.endsWith(".apk") }
            ?: throw Refused("not started from the app's APK")
        return File(path).takeIf { it.isFile } ?: throw Refused("the app's APK is not readable")
    }

    private fun readSmall(f: File, max: Int): String? {
        val p = f.toPath()
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null
        return Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS).use { readCapped(it, max) }?.toString(Charsets.UTF_8)
    }

    private fun readCapped(input: InputStream, max: Int): ByteArray? {
        val buf = java.io.ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = input.read(b)
            if (n < 0) break
            if (buf.size() + n > max) return null
            buf.write(b, 0, n)
        }
        return buf.toByteArray()
    }

    /** The launch record; refused when the session was started by another app build (spec 2.1). */
    private fun session(): Pair<SessionRecord, String> {
        val text = readSmall(File(stage, "session/current.json"), 64 * 1024) ?: throw Refused("no session record")
        val s = SessionRecord.parse(text) ?: throw Refused("the session record does not read")
        if (s.versionCode != BuildConfig.VERSION_CODE) throw Refused("the session was started by app build ${s.versionCode}, this is ${BuildConfig.VERSION_CODE}")
        return s to text
    }

    private fun zipText(z: ZipFile, name: String, max: Int = 4 * 1024 * 1024): String {
        val e = z.getEntry(name) ?: throw Refused("the app has no $name")
        return z.getInputStream(e).use { readCapped(it, max) }?.toString(Charsets.UTF_8) ?: throw Refused("$name is too large")
    }

    /** lstat's owner uid: through the "unix" attribute view, else android.system.Os.lstat; null when neither answers. */
    private fun ownerUid(p: Path): Int? =
        runCatching { (Files.getAttribute(p, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Number).toInt() }.getOrNull()
            ?: runCatching {
                val os = Class.forName("android.system.Os")
                val st = os.getMethod("lstat", String::class.java).invoke(null, p.toString())
                (st.javaClass.getField("st_uid").get(st) as Number).toInt()
            }.getOrNull()

    /**
     * A root-only folder of ours: a real directory (not a link), root's, not writable by anyone but root. Root's
     * because a folder the guest made (its /data is system's) would let it swap what is under it while root works
     * there; an owner that cannot be read is refused too.
     */
    private fun ownDir(path: String, create: Boolean): File {
        val f = File(path)
        val p = f.toPath()
        if (create && !Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            if (!f.mkdirs()) throw Refused("could not make $path")
        }
        if (Files.isSymbolicLink(p) || !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) throw Refused("$path is not a folder")
        if (ownerUid(p) != 0) throw Refused("$path is not root's")
        runCatching { Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS) }.getOrNull()?.let { perms ->
            val open = perms.any { it.name.startsWith("GROUP_WRITE") || it.name.startsWith("OTHERS_") }
            if (open) throw Refused("$path is open to others")
        }
        return f
    }

    // ---------------------------------------------------------------- logs

    private fun logs(cmd: LiveCommand.Logs, out: PrintStream) {
        val (session, currentJson) = session()
        val tmp = ownDir(cmd.tmpDir, create = false)
        val apk = ownApk()
        val (listText, runnerText) = ZipFile(apk).use { z ->
            zipText(z, "assets/" + ReadOnlyRun.COLLECT_LIST) to zipText(z, "assets/" + ReadOnlyRun.RUNNER_ASSET)
        }
        // The same audit as the app's (ProbeAudit): a list that fails is never run.
        val runner = ReadOnlyRun(ReadOnlyRun.COLLECT_LIST, "live-lists")
        val audited = runner.bundled(listText, runnerText)
        if (audited.problems.isNotEmpty()) throw Refused("the bundled list failed its read-only check")
        val name = LogBundle.name("${session.session}-L${cmd.k}")
        val work = File(tmp, "work-${cmd.k}").also { LogCollect.deleteTree(it) }
        val final = File(tmp, "$name.zip").apply { delete() }
        val epoch = Regex("\"epoch\":\\s*(\\d{1,12})").find(currentJson)?.groupValues?.get(1)?.toLongOrNull()
        val since = epoch?.let { (System.currentTimeMillis() / 1000 - it).takeIf { s -> s in 0..Int.MAX_VALUE.toLong() }?.toInt() }
        try {
            val result = LogCollect.run(
                listText, runnerText, File(work, "run"), File(work, name),
                LogCollect.Meta(AppInfo(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, APP_NAME), session.session, session.profile, session.image, dryRun = false, live = true),
                SHELL,
                onProgress = { n, total, _ -> progress(out, "logs", "collecting $n/$total") },
                runner = runner,
                // Not an end: the session runs. The seconds are since the launch (current.json's epoch).
                outcome = { ReturnOutcome(OutcomeKind.LIVE, since, null, null) },
                extra = { sink, _ ->
                    progress(out, "logs", "logcat")
                    liveLogcat(sink)
                },
            ) ?: throw Refused("the collection stopped")
            progress(out, "logs", "zipping")
            val full = result.zip
            if (cmd.full) {
                if (full.length() > FULL_MAX) throw Refused("too big, use Short")
                Files.move(full.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } else {
                // No session header to cut by: the whole bundle, if it is small enough.
                if (!LogTrim.shorten(full, final, LogTrim.LIVE_BEFORE_END)) Files.move(full.toPath(), final.toPath(), StandardCopyOption.REPLACE_EXISTING)
                if (final.length() > SHORT_MAX) {
                    final.delete()
                    throw Refused("too big")
                }
            }
        } finally {
            // The unpacked folder holds every redacted file; only the zip leaves this folder (the agent hands it over).
            LogCollect.deleteTree(work)
        }
        out.println("@@OK logs ${final.absolutePath} ${final.length()}")
    }

    /**
     * Host and guest share logd (oneos_switch.sh), so the host's logcat shows the guest's lines too. Run with a fixed
     * argv (no shell): ProbeAudit refuses "logcat" in a list. Its output goes through the same redacting sink, under
     * capture/ so the short share cuts it like the session capture. Returns what did not finish.
     */
    private fun liveLogcat(sink: (String) -> OutputStream): List<String> {
        val proc = try {
            ProcessBuilder("/system/bin/logcat", "-d", "-b", "main,system,crash,events", "-v", "threadtime")
                .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
                .start()
        } catch (e: IOException) {
            return listOf("live logcat could not start")
        }
        proc.outputStream.close()
        val killer = Thread {
            try {
                if (!proc.waitFor(180, TimeUnit.SECONDS)) proc.destroyForcibly()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }
        try {
            sink("capture/live_logcat.txt").use { o -> proc.inputStream.use { it.copyTo(o, 1 shl 16) } }
        } finally {
            killer.interrupt()
            if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
        val rc = runCatching { proc.exitValue() }.getOrNull()
        return if (rc == 0) emptyList() else listOf("live logcat exit ${rc ?: "killed"}")
    }

    // ---------------------------------------------------------------- ingest

    /** lstat's link count: through the "unix" attribute view, else android.system.Os.lstat; null when neither answers. */
    private fun linkCount(p: Path): Int? =
        runCatching { (Files.getAttribute(p, "unix:nlink", LinkOption.NOFOLLOW_LINKS) as Number).toInt() }.getOrNull()
            ?: runCatching {
                val os = Class.forName("android.system.Os")
                val st = os.getMethod("lstat", String::class.java).invoke(null, p.toString())
                (st.javaClass.getField("st_nlink").get(st) as Number).toInt()
            }.getOrNull()

    private fun ingest(cmd: LiveCommand.Ingest, out: PrintStream) {
        val src = Paths.get(cmd.agentDir)
        if (Files.isSymbolicLink(src) || !Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) throw Refused("the agent folder is not a folder")
        val dst = ownDir(cmd.outDir, create = true)
        // A fresh folder for each ingest: a plan reads only what this one copied.
        dst.listFiles()?.forEach { f -> if (Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(f.toPath())) f.delete() }
        val names = Files.newDirectoryStream(src).use { s -> s.map { it.fileName.toString() } }
            .filter { it == ENVELOPE_IN || IN_FILE.matches(it) }.sorted()
        if (names.size > INGEST_MAX_FILES) throw Refused("more than $INGEST_MAX_FILES files offered")
        var total = 0L
        var copied = 0
        for (n in names) {
            val p = src.resolve(n)
            val attrs = runCatching { Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
            val why = when {
                attrs == null -> "not readable"
                !attrs.isRegularFile -> "not a plain file"
                linkCount(p) != 1 -> "not a single-link file"
                n == ENVELOPE_IN && attrs.size() > Hotfixes.MAX_ENVELOPE -> "too large"
                attrs.size() > Hotfixes.MAX_FILE -> "too large"
                total + attrs.size() > INGEST_MAX_TOTAL -> "over the total"
                else -> null
            }
            if (why != null) {
                progress(out, "ingest", "refused $n: $why")
                continue
            }
            val cap = if (n == ENVELOPE_IN) Hotfixes.MAX_ENVELOPE.toLong() else Hotfixes.MAX_FILE
            val target = File(dst, if (n == ENVELOPE_IN) ENVELOPE_OUT else n.removePrefix("in-"))
            val part = File(dst, "${target.name}.part")
            val size = try {
                // O_NOFOLLOW: a link swapped in after the check is refused by the open itself.
                Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS).use { input -> part.outputStream().use { o -> copyCapped(input, o, cap) } }
            } catch (e: IOException) {
                part.delete()
                progress(out, "ingest", "refused $n: ${e.message ?: "not copied"}")
                continue
            }
            // The copy is what is hashed: the source may change under the stream.
            val ok = if (n == ENVELOPE_IN) true else Hashes.sha256(part) == n.removePrefix("in-")
            if (!ok) {
                part.delete()
                progress(out, "ingest", "refused $n: its content does not match its name")
                continue
            }
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            total += size
            copied++
        }
        out.println("@@OK ingest $copied $total")
    }

    private fun copyCapped(input: InputStream, o: OutputStream, cap: Long): Long {
        val b = ByteArray(1 shl 16)
        var n = 0L
        while (true) {
            val k = input.read(b)
            if (k < 0) break
            n += k
            if (n > cap) throw IOException("larger than $cap bytes")
            o.write(b, 0, k)
        }
        return n
    }

    // ---------------------------------------------------------------- plan

    /** BuildConfig.SET_<ID>_SHA256, the pin of a set's list in this APK (as AppAssets.pinned); null when none. */
    private fun pinOf(id: String): String? = runCatching {
        BuildConfig::class.java.getField("SET_${id.uppercase(java.util.Locale.ROOT).replace('-', '_')}_SHA256").get(null) as String
    }.getOrNull()?.takeIf { SHA.matches(it) }

    private fun plan(cmd: LiveCommand.Plan, out: PrintStream) {
        val (session, _) = session()
        val envelope = Paths.get(cmd.envelope).let { p ->
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) throw Refused("no fix to check")
            Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS).use { readCapped(it, Hotfixes.MAX_ENVELOPE) } ?: throw Refused("the fix is too large")
        }
        val inDir = ownDir(cmd.inDir, create = false)
        val h = Hotfixes.open(envelope)
        progress(out, "plan", "checking")
        val apk = ownApk()
        val (apkScripts, setPin, apkSet) = ZipFile(apk).use { z ->
            // The scripts list sits with the set lists (build.gradle.kts writes sets/scripts.sha256; AppAssets reads it there).
            val scriptsText = zipText(z, "assets/oneos/sets/${Hotfixes.SCRIPTS}.sha256")
            if (Hashes.sha256(scriptsText) != BuildConfig.SCRIPTS_SHA256) throw Refused("the app's scripts list is not the pinned one")
            val scripts = ShaList.parse(scriptsText).entries
            val pin = pinOf(session.set)
            val set = pin?.let {
                val e = z.getEntry("assets/oneos/sets/${session.set}.sha256") ?: return@let null
                val t = z.getInputStream(e).use { s -> readCapped(s, 1 shl 20) }?.toString(Charsets.UTF_8) ?: return@let null
                if (Hashes.sha256(t) != pin) null else ShaList.parse(t).entries
            }
            Triple(scripts, if (set != null) pin else null, set)
        }
        val staged = readSmall(File(stage, "files.sha256"), 1 shl 20)?.let { ShaList.parse(it).entries } ?: throw Refused("no staged file list")
        val stateBad = LiveState.parse(readSmall(File(stage, "live/state.json"), LiveState.MAX_BYTES)).bad
        val mounts = LivePlan.mounts(File("/proc/self/mountinfo").readText())
        val plan = LivePlan.plan(
            LivePlan.Input(
                envelope = h,
                versionCode = BuildConfig.VERSION_CODE,
                gate = LiveGate.parse(readSmall(File(stage, "session/hotfix.env"), 4096)),
                session = session,
                scriptsPin = BuildConfig.SCRIPTS_SHA256,
                apkScripts = apkScripts,
                setPin = setPin,
                apkSet = apkSet,
                staged = staged,
                stateBad = stateBad,
                mounts = mounts,
                exists = { Files.exists(Paths.get(it), LinkOption.NOFOLLOW_LINKS) },
                have = { name, sha, bytes, target -> have(apk, inDir, name, sha, bytes, target) },
                manifestSame = { name, sha -> manifestSame(File(stage, name), File(inDir, sha)) },
                guardsText = { sha -> File(inDir, sha).takeIf { it.isFile && it.length() < 64 * 1024 && Hashes.sha256(it) == sha }?.readText() },
                copyIs = { path, sha -> Files.isRegularFile(Paths.get(path), LinkOption.NOFOLLOW_LINKS) && runCatching { Hashes.sha256(File(path)) }.getOrNull() == sha },
            ),
        )
        plan.lines().forEach { out.println(it) }
        out.println("@@OK plan ${plan.files.size} ${plan.next.size}")
    }

    /**
     * Null when the bytes of [sha] are in [inDir] (ingested; or this APK's own copy, for a fix that goes back to the
     * built-in file), of the manifest's size and hash, and sound for what they replace: `sh -n` for a script, an
     * AndroidManifest.xml in an APK, classes.dex in a jar, the same ELF class and machine as the staged binary.
     */
    private fun have(apk: File, inDir: File, name: String, sha: String, bytes: Long, target: LivePlan.Target): String? {
        val f = File(inDir, sha)
        if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            val copied = runCatching {
                ZipFile(apk).use { z ->
                    val e = z.getEntry("assets/oneos/files/$sha") ?: return@use false
                    val part = File(inDir, "$sha.part")
                    z.getInputStream(e).use { i -> part.outputStream().use { o -> copyCapped(i, o, Hotfixes.MAX_FILE) } }
                    Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    true
                }
            }.getOrDefault(false)
            if (!copied) return "its file was not downloaded"
        }
        if (f.length() != bytes) return "its file has the wrong size"
        if (Hashes.sha256(f) != sha) return "its file does not match the fix"
        val path = target.guestPath
        return when {
            name.endsWith(".sh") -> if (shellSyntaxOk(f)) null else "the script does not parse"
            path.endsWith(".apk") || name.endsWith(".apk") -> if (zipHas(f, "AndroidManifest.xml")) null else "the APK has no manifest"
            path.endsWith(".jar") || name.endsWith(".jar") -> if (zipHas(f, "classes.dex")) null else "the jar has no code"
            else -> elfProblem(File(stage, name), f)
        }
    }

    private fun shellSyntaxOk(f: File): Boolean = runCatching {
        val p = ProcessBuilder("/system/bin/sh", "-n", f.absolutePath)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        p.outputStream.close()
        if (!p.waitFor(20, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            false
        } else {
            p.exitValue() == 0
        }
    }.getOrDefault(false)

    private fun zipHas(f: File, entry: String): Boolean = runCatching { ZipFile(f).use { it.getEntry(entry) != null } }.getOrDefault(false)

    /** The first 20 bytes (ELF magic, class, machine at 18..19); null when the file is shorter or not readable. */
    private fun head(f: File): ByteArray? = runCatching {
        Files.newInputStream(f.toPath(), LinkOption.NOFOLLOW_LINKS).use { s ->
            val b = ByteArray(20)
            var n = 0
            while (n < b.size) {
                val k = s.read(b, n, b.size - n)
                if (k < 0) break
                n += k
            }
            if (n == b.size) b else null
        }
    }.getOrNull()

    private fun isElf(b: ByteArray?) = b != null && b[0] == 0x7f.toByte() && b[1] == 'E'.code.toByte() && b[2] == 'L'.code.toByte() && b[3] == 'F'.code.toByte()

    /** A staged ELF binary is replaced only by an ELF of the same class and machine; other files need no check. */
    private fun elfProblem(old: File, new: File): String? {
        val o = head(old)
        if (!isElf(o)) return null
        val n = head(new)
        if (!isElf(n)) return "the new file is not a program"
        return if (o!![4] == n!![4] && o[18] == n[18] && o[19] == n[19]) null else "the new program is for another processor"
    }

    /** The SHA-256 of an APK's AndroidManifest.xml (the APK rule of LiveScopes.raiseForApk); null when not readable. */
    private fun manifestSha(f: File): String? = runCatching {
        ZipFile(f).use { z -> z.getEntry("AndroidManifest.xml")?.let { e -> z.getInputStream(e).use { Hashes.hex(java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes())) } } }
    }.getOrNull()

    private fun manifestSame(old: File, new: File): Boolean? {
        if (Files.isSymbolicLink(old.toPath())) return null
        val a = manifestSha(old) ?: return null
        val b = manifestSha(new) ?: return null
        return a == b
    }
}
