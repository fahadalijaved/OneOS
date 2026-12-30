package com.fahadali.oneos.session

import android.content.Context
import com.fahadali.oneos.BuildConfig
import com.fahadali.oneos.core.model.Hashes
import com.fahadali.oneos.core.model.Hotfix
import com.fahadali.oneos.core.model.Hotfixes
import com.fahadali.oneos.core.model.Images
import com.fahadali.oneos.core.model.InstalldExpected
import com.fahadali.oneos.core.model.PackageSet
import com.fahadali.oneos.core.model.PackageSets
import com.fahadali.oneos.core.model.ShaList
import com.fahadali.oneos.core.root.RootScript
import java.io.InputStream

/**
 * What the APK carries for build 2 (app/build.gradle.kts, task oneosFiles):
 * `assets/root/oneos_root.sh` (pinned in BuildConfig), the per-set lists
 * `assets/oneos/sets/<set>.sha256` and `scripts.sha256` (their hashes pinned
 * in BuildConfig too), and every file once under `assets/oneos/files/<sha256>`
 * with its size in `index.txt`. 0.4.41: the set files are not in the APK; `remote.txt`
 * names each one's Drive id and [SetDownloader] fetches the phone's set by hash. Every list is checked against its pin before
 * use; every file is hashed again while it streams to root, and root checks
 * it once more.
 */
object AppAssets {
    /**
     * One staged file. [source]: a contributor channel's override; [sources]: where a OneOS fix's file is hosted
     * (12-20, HotfixStore), tried before remote.txt's.
     */
    data class Staged(val name: String, val sha256: String, val bytes: Long, val source: String? = null, val sources: List<String> = emptyList())

    class Broken(message: String) : IllegalStateException(message)

    private fun read(ctx: Context, path: String): ByteArray = ctx.applicationContext.assets.open(path).use { it.readBytes() }

    /** The root script, exactly the pinned bytes. */
    fun rootScript(ctx: Context): ByteArray {
        val b = read(ctx, RootScript.ASSET)
        if (b.size.toLong() != BuildConfig.ROOT_SCRIPT_BYTES || Hashes.sha256(b) != BuildConfig.ROOT_SCRIPT_SHA256) {
            throw Broken("the root script in the app is not the pinned one")
        }
        return b
    }

    /**
     * The pin app/build.gradle.kts writes for every packed set, as
     * BuildConfig.SET_<ID>_SHA256 (0.4.12: looked up by name; the hand-written
     * list missed pixel-sultra and x9u-in-sultra, and their setups stopped at
     * "no pin for <set>").
     */
    private fun pinned(set: String): String {
        if (set == "scripts") return BuildConfig.SCRIPTS_SHA256
        if (PackageSets.byId(set) == null) throw Broken("no pin for $set")
        val field = "SET_${set.uppercase(java.util.Locale.ROOT).replace('-', '_')}_SHA256"
        return runCatching { BuildConfig::class.java.getField(field).get(null) as String }.getOrNull()
            ?: throw Broken("no pin for $set")
    }

    internal fun list(ctx: Context, id: String): Map<String, String> {
        val text = runCatching { read(ctx, "oneos/sets/$id.sha256") }
            .getOrElse { throw Broken("this OneOS download does not carry the $id set (another series' download has it)") }
        if (Hashes.sha256(text) != pinned(id)) throw Broken("the app's $id list is not the pinned one")
        val parsed = ShaList.parse(text.toString(Charsets.UTF_8))
        if (parsed.problems.isNotEmpty()) throw Broken("$id: ${parsed.problems.first()}")
        return parsed.entries
    }

    private fun sizes(ctx: Context): Map<String, Long> =
        read(ctx, "oneos/files/index.txt").toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }
            .associate { it.substringBefore(' ') to (it.substringAfter(' ').toLongOrNull() ?: -1) }

    /** The scripts list's names (HotfixStore checks a fix's names against them). */
    internal fun scriptNames(ctx: Context): Set<String> = list(ctx, Hotfixes.SCRIPTS).keys

    /**
     * [apk] (the pinned list [id]) with [hotfix]'s changes, else [apk] itself (12-20, docs/hotfix-spec.md). Never
     * throws because of the fix: a block for another build, or anything wrong with it, means the APK's list (logged),
     * so a bad fix can never leave a phone on "Update" or stop a setup.
     */
    private fun applyFix(id: String, apk: Map<String, String>, hotfix: Hotfix?): Map<String, String> {
        if (hotfix == null) return apk
        return try {
            Hotfixes.effective(hotfix, id, pinned(id), apk) ?: apk
        } catch (e: Exception) {
            android.util.Log.w("OneOS", "hotfix ${hotfix.serial} not applied to $id: ${e.message}")
            apk
        }
    }

    /**
     * True when one of [h]'s blocks is for this APK's lists (its base is one of this build's pins). A tester APK
     * shares the release's versionCode; a fix made for it changes nothing here, and HotfixStore then keeps using the
     * fix before it instead of falling back to the built-in files (review 12-20).
     */
    internal fun builtFor(h: Hotfix): Boolean =
        h.scripts?.base == BuildConfig.SCRIPTS_SHA256 || h.sets.any { (id, b) -> runCatching { pinned(id) }.getOrNull() == b.base }

    /**
     * The staged names [hotfix] gives another hash for [set]'s setup, with that hash: its scripts and the set's
     * files (host_installd*.txt never; [Hotfixes.forbidden]). Empty when it changes nothing for this setup.
     */
    fun hotfixChanges(ctx: Context, set: PackageSet, hotfix: Hotfix?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (names in hotfixChangesByList(ctx, set, hotfix).values) out.putAll(names)
        return out
    }

    /**
     * [hotfixChanges] per list: [Hotfixes.SCRIPTS] (every system's start scripts) and [set]'s id (this system's own
     * files), each with the names it changes and their hashes. Empty when it changes nothing for this setup or a list
     * can't be read. A system's page says from it what a fix touches.
     */
    fun hotfixChangesByList(ctx: Context, set: PackageSet, hotfix: Hotfix?): Map<String, Map<String, String>> {
        if (hotfix == null) return emptyMap()
        return runCatching {
            val out = LinkedHashMap<String, Map<String, String>>()
            for (id in listOf(Hotfixes.SCRIPTS, set.id)) {
                val apk = list(ctx, id)
                val eff = applyFix(id, apk, hotfix)
                out[id] = eff.filter { (n, sha) -> apk[n] != sha }
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** For the logs: the names [hotfix] changes per list of this app it applies to ("scripts" or a set id). */
    fun hotfixNames(ctx: Context, hotfix: Hotfix): Map<String, List<String>> = runCatching {
        (listOfNotNull(hotfix.scripts?.let { Hotfixes.SCRIPTS }) + hotfix.sets.keys).mapNotNull { id ->
            val apk = runCatching { list(ctx, id) }.getOrNull() ?: return@mapNotNull null
            val eff = applyFix(id, apk, hotfix)
            eff.filter { (n, sha) -> apk[n] != sha }.keys.sorted().takeIf { it.isNotEmpty() }?.let { id to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    /**
     * The session scripts and host_installd.txt, then the set's files, in staging order. 12-20: with [hotfix]
     * (HotfixStore.current; Prepare passes the one it records) the scripts and the set come from the effective
     * lists, the fix's files with their sizes and hosts from its manifest.
     */
    fun files(ctx: Context, set: PackageSet, profile: String, hotfix: Hotfix? = HotfixStore.current(ctx, profile)): List<Staged> {
        val apkScripts = list(ctx, Hotfixes.SCRIPTS)
        val scripts = applyFix(Hotfixes.SCRIPTS, apkScripts, hotfix)
        val apkSet = list(ctx, set.id)
        val base = applyFix(set.id, apkSet, hotfix)
        // A contributor channel is checked against the APK's own list, as without fixes, and then stacks on the fix:
        // only the files it really replaces (PatchManifest.REPLACEABLE, differing from the APK) come from it, every
        // other name from the effective list. Checked against the fixed list instead, a fix of guards.txt or a guard
        // jar made every channel manifest "not this app's" and stopped setup and Boot (review 12-20).
        val channel = PatchChannels.snapshot(ctx, set, profile)
        val replaced = channel?.files?.filter { it.sha256 != apkSet[it.name] }?.associateBy { it.name }.orEmpty()
        val files = base.mapValues { (n, sha) -> replaced[n]?.sha256 ?: sha }
        val problems = set.check(ShaList.render(files))
        if (problems.isNotEmpty()) throw Broken(problems.first())
        if (scripts.keys != RootScript.SCRIPTS.toSet() + INSTALLD_A16) throw Broken("the app's script list is not ${RootScript.SCRIPTS}")
        val size = sizes(ctx)
        // The fix's own files (only of the blocks that applied): their sizes and hosts are the manifest's.
        val fixed = HashMap<String, Long>()
        if (hotfix != null) {
            if (scripts !== apkScripts) hotfix.scripts?.files?.values?.forEach { fixed[it.sha256] = it.bytes }
            if (base !== apkSet) hotfix.sets[set.id]?.files?.values?.forEach { fixed[it.sha256] = it.bytes }
        }
        // The installd table of the set's host One UI, staged as host_installd.txt (0.4.66: Android 16 images'
        // sets carry One UI 8.5's codes).
        val installd = scripts.getValue(InstalldExpected.assetName(sdkOf(set)))
        return (RootScript.SCRIPTS.map { it to if (it == "host_installd.txt") installd else scripts.getValue(it) } +
            set.names.map { it to files.getValue(it) }).map { (n, sha) ->
            // Only a file the channel really replaced (PatchManifest.REPLACEABLE) comes from its source.
            val override = replaced[n]
            val fix = if (override == null) fixed[sha] else null
            val b = override?.bytes ?: fix ?: size[sha] ?: throw Broken("$n has no size in the app's index")
            Staged(n, sha, b, override?.source, if (fix != null) hotfix!!.sources else emptyList())
        }
    }

    /**
     * Problems with [hotfix]'s guards.txt for [set] once its files are here ([files] downloaded): a fix that
     * changes the set must leave guards.txt pinning the guard files' new hashes (PackageSet.checkGuards), or
     * guest_prepare.sh would refuse the switch. Empty when the fix does not touch the set or the set has no guards.
     */
    fun hotfixGuardProblems(ctx: Context, set: PackageSet, files: List<Staged>, hotfix: Hotfix?): List<String> {
        if (hotfix == null || hotfix.sets[set.id] == null) return emptyList()
        return try {
            val apk = list(ctx, set.id)
            if (applyFix(set.id, apk, hotfix) === apk) return emptyList()
            val guards = files.firstOrNull { it.name == Hotfixes.GUARDS } ?: return emptyList()
            val text = open(ctx, guards).use { it.readBytes() }.toString(Charsets.UTF_8)
            val list = files.filter { it.name in set.names }.associate { it.name to it.sha256 }
            set.checkGuards(text, ShaList.render(list)) +
                if (guards.sha256 != apk[Hotfixes.GUARDS]) runtimeCodesProblems(ctx, text, apk[Hotfixes.GUARDS]) else emptyList()
        } catch (e: Exception) {
            listOf("guards.txt not read: ${e.message}")
        }
    }

    /**
     * Root's RUNTIME_CODES line (oneos_root.sh check_table, `grep -qxF` in the staged guards.txt) decides whether One
     * UI 9.5's installd table is accepted, and it is this APK's root script that reads it. A fix's guards.txt comes
     * from a later repo, which may word that line otherwise (review 12-20): it must have the line exactly when the
     * APK's own guards.txt has it. When the APK's guards.txt is not on the phone, a line that is plainly that comment
     * but not root's exact text is refused. Empty when the root script has no such line.
     */
    private fun runtimeCodesProblems(ctx: Context, fixed: String, apkGuardsSha: String?): List<String> {
        val line = runCatching {
            rootScript(ctx).toString(Charsets.UTF_8).lineSequence()
                .firstNotNullOfOrNull { RUNTIME_CODES.matchEntire(it)?.groupValues?.get(1) }
        }.getOrNull() ?: return emptyList()
        val has = line in fixed.split('\n')
        val apkText = apkGuardsSha?.let { sha ->
            runCatching {
                val bytes = if (sha in packed(ctx)) read(ctx, "oneos/files/$sha") else java.io.File(SetDownloader.dir(ctx), sha).readBytes()
                bytes.takeIf { Hashes.sha256(it) == sha }?.toString(Charsets.UTF_8)
            }.getOrNull()
        }
        return when {
            apkText != null && (line in apkText.split('\n')) != has ->
                listOf("guards.txt ${if (has) "adds" else "drops"} the RUNTIME_CODES line this app's root script reads")
            apkText == null && !has && fixed.split('\n').any { it.startsWith("#") && it.contains("read on the phone at runtime") } ->
                listOf("guards.txt words the RUNTIME_CODES line otherwise than this app's root script")
            else -> emptyList()
        }
    }

    /** `RUNTIME_CODES="<the comment line>"` in oneos_root.sh. */
    private val RUNTIME_CODES = Regex("^RUNTIME_CODES=\"(.*)\"$")

    /** Compare the stage with the selected channel snapshot, including its exact payload hashes. */
    fun expectedStageHashes(ctx: Context, set: PackageSet, profile: String, hotfix: Hotfix? = HotfixStore.current(ctx, profile)): Map<String, String> =
        files(ctx, set, profile, hotfix).associate { it.name to it.sha256 } + ("bin/oneos_root.sh" to BuildConfig.ROOT_SCRIPT_SHA256)

    /**
     * sha256 -> the sources of every set file the APK does not carry (0.4.41: one Drive id; empty in a packed
     * test build). 0.4.53: several per file: "gh:<tag>", a GitHub release asset, and Drive copies in other
     * folders, each with its own download limit ([SetDownloader.url]).
     */
    fun remoteIds(ctx: Context): Map<String, List<String>> =
        runCatching { read(ctx, "oneos/files/remote.txt") }.getOrNull()?.toString(Charsets.UTF_8)?.lines()
            ?.filter { it.isNotBlank() }
            ?.associate { l -> l.substringBefore(' ') to l.substringAfter(' ').split(',').map { it.trim() }.filter { it.isNotEmpty() } }
            ?: emptyMap()

    private fun packed(ctx: Context): Set<String> =
        ctx.applicationContext.assets.list("oneos/files")?.toSet() ?: emptySet()

    /** The files of [files] that are neither in the APK nor downloaded yet, with their sources. */
    fun toDownload(ctx: Context, files: List<Staged>): List<Pair<Staged, List<String>>> {
        val inApk = packed(ctx)
        val ids = remoteIds(ctx)
        return files.filter { it.sha256 !in inApk && SetDownloader.cached(ctx, it) == null }.map { f ->
            // A channel's override first, then a fix's hosts (12-20), then remote.txt's.
            val sources = (listOfNotNull(f.source) + f.sources + ids[f.sha256].orEmpty()).distinct()
            f to sources.ifEmpty { throw Broken("${f.name} is neither in the app nor on its download list") }
        }
    }

    /**
     * Every set file hash any list in this app names: what the download cache may keep. 12-20: also the OneOS fixes'
     * files (the cached manifests', the last setup's and the one before), so a fix's script is not deleted right
     * after the setup that used it, and going back to the fix before needs no download.
     */
    fun allSetHashes(ctx: Context): Set<String> = remoteIds(ctx).keys + PatchChannels.cachedHashes(ctx) + HotfixStore.keepHashes(ctx)

    /** From the APK when it carries the file, else from the downloads ([SetDownloader]). */
    fun open(ctx: Context, f: Staged): InputStream {
        if (f.sha256 in packed(ctx)) return ctx.applicationContext.assets.open("oneos/files/${f.sha256}")
        val file = SetDownloader.cached(ctx, f) ?: throw Broken("${f.name} is not downloaded")
        return file.inputStream()
    }

    /** One UI 8.5's installd table: an app asset beside the scripts, staged as host_installd.txt for SDK 36 images. */
    private const val INSTALLD_A16 = "host_installd_a16.txt"

    /** The Android version of [set]'s image (37 when the image is unknown). */
    private fun sdkOf(set: PackageSet): Int = Images.byId(set.imageId)?.sdk ?: 37

    /** The installd table the app ships for SDK [sdk] images (the installd gate's expected table). */
    fun hostInstalldTxt(ctx: Context, sdk: Int = 37): String {
        val name = InstalldExpected.assetName(sdk)
        val sha = list(ctx, "scripts")[name] ?: throw Broken("no $name in the app")
        val b = read(ctx, "oneos/files/$sha")
        if (Hashes.sha256(b) != sha) throw Broken("$name in the app is damaged")
        return b.toString(Charsets.UTF_8)
    }
}
