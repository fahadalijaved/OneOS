package com.fahadali.oneos.core.model

import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * OneOS fixes without a new APK (12-20, docs/hotfix-spec.md; owner: ship script and set fixes to phones in
 * seconds instead of rebuilding and publishing APKs). A hotfix is a signed delta against the lists this APK
 * pins: it may change the sha256 of names already in the scripts list or a set's list, never add a name,
 * never the root script, never host_installd*.txt (root's INSTALLD_SHA ties those to the root script).
 *
 * Envelope `hotfix-<versionCode>-<channel>.json`:
 * ```
 * {"key": "k1", "payload": "<base64 payload JSON>", "sig": "<base64 DER SHA256withECDSA over the payload bytes>"}
 * ```
 * The payload is this class as JSON (see the spec for the exact shape).
 */
data class HotfixFile(val sha256: String, val bytes: Long)

/** The changed names of one list ("scripts" or a set id); applies only while [base] is the APK's pin for that list. */
data class HotfixBlock(val base: String, val files: Map<String, HotfixFile>)

data class Hotfix(
    /** BuildConfig.VERSION_CODE it is for, exactly. */
    val app: Int,
    /** "stable" or "testing". */
    val channel: String,
    /** Strictly increasing per app versionCode across both channels: the app refuses anything below the highest seen. */
    val serial: Long,
    val issued: String,
    /** Shown in the app (Settings, Home's notice after an auto-revert). */
    val notes: String,
    /** 1..100: only installs whose [Hotfixes.bucket] is at most this use it. */
    val rollout: Int,
    /** Empty = every phone; else only these profile ids. */
    val profiles: List<String>,
    val scripts: HotfixBlock?,
    val sets: Map<String, HotfixBlock>,
    /** Where every listed sha is hosted, in the forms SetDownloader.url takes (no raw Drive ids). */
    val sources: List<String>,
    /**
     * Which changes may apply while the other system runs, and how much of it restarts (docs/guest-live-spec.md 3.2).
     * Null when the payload has no `live`. Read leniently: anything wrong in it only lands in [HotfixLive.problems]
     * and never refuses the fix, so the staged path of the next setup works whatever this part says.
     */
    val live: HotfixLive? = null,
) {
    /**
     * No block at all: a remote revert to the APK's own files (a higher serial with nothing in it,
     * `hotfix.py revert`).
     */
    val empty: Boolean get() = scripts == null && sets.isEmpty()
}

/**
 * What decides whether a fix applies on this phone besides the fix itself ([Hotfixes.skipReason]): serials turned off
 * here with their reasons, the content keys of those ([Hotfixes.contentKey], so a promoted copy stays off), this
 * install's rollout bucket, and whether a fix's blocks are for this APK's lists.
 */
data class HotfixSnapshot(
    val bad: Map<Long, String>,
    val badKeys: Map<String, Long>,
    val bucket: Int,
    val builtFor: (Hotfix) -> Boolean,
)

/**
 * The public keys hotfixes are signed with (id -> X.509 SubjectPublicKeyInfo, base64). `k1` is the server's key
 * (~/.oneos-hotfix-key.pem); `k2` is the owner's offline backup, so a lost or leaked k1 is retired by an APK that
 * leaves it out. An empty constant is no key: until the real ones are pasted, [ALL] is empty and every hotfix is
 * refused, which is the APK's own behaviour.
 */
object HotfixKeys {
    /** Primary key, from `scripts/hotfix.py keygen` (base64 SPKI, one line). */
    const val K1_SPKI_B64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEkwyxmiHjV5nv5fAJDtcXjX6HxiP+ZCYXRfqC/AXX9Deo2OEIfyiOZxJIVyr/h7J30YtOKAgdKyEiaM/fr1vRQQ=="

    /** Backup key, kept offline by the owner (base64 SPKI, one line). */
    const val K2_SPKI_B64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEA4sSQwjwnlG/ghJhrqVRQplxu5f1vHw0FktPiZgX+ikxGkn3U2yDBIVqocbYg2h11muoi6bc/6wkihp7gO3euQ=="

    /** The order of NIST P-256: any other curve is refused, so a pasted key of the wrong kind cannot slip in. Declared before ALL:
     *  object properties initialise in order, and ALL reads it (with the real keys pasted it was still null: every key
     *  "not P-256", HotfixKeys failed to load). */
    private val P256_ORDER = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)

    /** The usable keys by id; built only from the non-empty constants. A malformed paste fails here (and in the tests). */
    val ALL: Map<String, PublicKey> = buildMap {
        if (K1_SPKI_B64.isNotEmpty()) put("k1", publicKey(K1_SPKI_B64))
        if (K2_SPKI_B64.isNotEmpty()) put("k2", publicKey(K2_SPKI_B64))
    }

    /** An EC P-256 public key from its base64 SubjectPublicKeyInfo; throws IllegalArgumentException otherwise. */
    fun publicKey(spkiB64: String): PublicKey {
        val der = try {
            Base64.getDecoder().decode(spkiB64.trim())
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("hotfix key is not base64")
        }
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        } catch (e: java.security.GeneralSecurityException) {
            throw IllegalArgumentException("hotfix key is not an EC public key")
        }
        require(key is ECPublicKey && key.params.order == P256_ORDER) { "hotfix key is not P-256" }
        return key
    }
}

object Hotfixes {
    const val SCHEMA = 1
    const val SCRIPTS = "scripts"
    val CHANNELS = setOf("stable", "testing")

    /** Larger than any real manifest (a few KiB); the cap applies before anything is parsed. */
    const val MAX_ENVELOPE = 256 * 1024

    /** Root's `receive` limit, the same as a set file's (PatchManifest). */
    const val MAX_FILE = 268_435_456L
    const val MAX_NOTES = 300

    /** Serials are below 2^53 (scripts/hotfix.py's cap, JSON-safe everywhere). */
    const val MAX_SERIAL = 1L shl 53

    /** The set file guards.txt pins its guarded files with (PackageSet.checkGuards). */
    const val GUARDS = "guards.txt"

    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val KEY_ID = Regex("^[a-z0-9]{1,16}$")
    private val SET_ID = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
    private val PROFILE = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val ISSUED = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")
    private val TAG = Regex("^[a-z0-9][a-z0-9.-]{0,39}$")
    private val OWN_REPO = Regex("^fahadalijaved/[A-Za-z0-9][A-Za-z0-9_.-]*$")

    /**
     * Names no hotfix may change: root's INSTALLD_SHA* pin the installd tables (a changed one fails check_table),
     * and the root script is pinned by ROOT_SCRIPT_SHA256 in the APK. Both need a new APK.
     */
    fun forbidden(name: String): Boolean =
        name == "oneos_root.sh" || name.endsWith("/oneos_root.sh") || (name.startsWith("host_installd") && name.endsWith(".txt"))

    /**
     * A source a hotfix may name: the OneOS files repository's releases (`gh:<tag>`, or `gh:fahadalijaved/<repo>:<tag>`),
     * the Hugging Face mirror or SourceForge. No Drive ids and no other owner: the signature covers the hashes, but
     * the manifest should not send phones to hosts the team does not run.
     */
    fun validSource(s: String): Boolean = when {
        s == DownloadSources.HF || s == DownloadSources.SF -> true
        s.startsWith("gh:") -> {
            val parts = s.removePrefix("gh:").split(':')
            when (parts.size) {
                1 -> TAG.matches(parts[0])
                2 -> OWN_REPO.matches(parts[0]) && TAG.matches(parts[1])
                else -> false
            }
        }
        else -> false
    }

    /** Verify the envelope's signature with [keys] (id -> public key) and parse; throws IllegalArgumentException with a plain reason. */
    fun open(envelope: ByteArray, keys: Map<String, PublicKey> = HotfixKeys.ALL): Hotfix {
        require(envelope.size <= MAX_ENVELOPE) { "hotfix is too large (${envelope.size} bytes)" }
        val env = MiniJson.obj(MiniJson.parse(envelope.toString(Charsets.UTF_8)), "hotfix envelope")
        MiniJson.only(env, setOf("key", "payload", "sig"), "hotfix envelope")
        val keyId = MiniJson.str(env, "key", "hotfix envelope")
        require(KEY_ID.matches(keyId)) { "hotfix key id is malformed" }
        val key = keys[keyId] ?: throw IllegalArgumentException("hotfix is signed with unknown key $keyId")
        val payload = b64(MiniJson.str(env, "payload", "hotfix envelope"), "payload")
        val sig = b64(MiniJson.str(env, "sig", "hotfix envelope"), "signature")
        val ok = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(payload)
                verify(sig)
            }
        } catch (e: java.security.GeneralSecurityException) {
            false
        }
        require(ok) { "hotfix signature does not verify" }
        return parsePayload(payload)
    }

    private fun b64(s: String, what: String): ByteArray = try {
        Base64.getDecoder().decode(s)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("hotfix $what is not base64")
    }

    /** The signed payload's JSON as a [Hotfix]; only after the signature verified, so a parse error is ours, not an attacker's. */
    private fun parsePayload(bytes: ByteArray): Hotfix {
        val p = MiniJson.obj(MiniJson.parse(bytes.toString(Charsets.UTF_8)), "hotfix")
        // "live" (12-20, docs/guest-live-spec.md 3.2): admitted now, or a fix could never use it on phones with this APK.
        MiniJson.only(p, setOf("schema", "app", "channel", "serial", "issued", "notes", "rollout", "profiles", "scripts", "sets", "sources", "live"), "hotfix")
        val schema = MiniJson.long(p, "schema", "hotfix")
        require(schema == SCHEMA.toLong()) { "hotfix schema $schema is not supported" }
        val app = MiniJson.long(p, "app", "hotfix")
        require(app in 1..Int.MAX_VALUE.toLong()) { "hotfix app $app is out of range" }
        val rollout = MiniJson.long(p, "rollout", "hotfix")
        require(rollout in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "hotfix rollout $rollout is out of range" }
        val scripts = p["scripts"]?.let { block(it, SCRIPTS) }
        val sets = when (val s = p["sets"]) {
            null -> emptyMap()
            else -> MiniJson.obj(s, "hotfix sets").mapValues { (id, b) -> block(b, id) }
        }
        return Hotfix(
            app = app.toInt(),
            channel = MiniJson.str(p, "channel", "hotfix"),
            serial = MiniJson.long(p, "serial", "hotfix"),
            issued = MiniJson.str(p, "issued", "hotfix"),
            notes = MiniJson.str(p, "notes", "hotfix"),
            rollout = rollout.toInt(),
            profiles = MiniJson.strings(p["profiles"], "hotfix profiles"),
            scripts = scripts,
            sets = sets,
            sources = MiniJson.strings(p["sources"], "hotfix sources"),
            live = if ("live" in p) HotfixLives.parse(p["live"], scripts, sets) else null,
        )
    }

    private fun block(v: Any?, id: String): HotfixBlock {
        val what = "hotfix block $id"
        val o = MiniJson.obj(v, what)
        MiniJson.only(o, setOf("base", "files"), what)
        val files = MiniJson.obj(o["files"] ?: throw IllegalArgumentException("$what has no files"), "$what files")
            .mapValues { (name, f) ->
                val fo = MiniJson.obj(f, "$what $name")
                MiniJson.only(fo, setOf("sha256", "bytes"), "$what $name")
                HotfixFile(MiniJson.str(fo, "sha256", "$what $name"), MiniJson.long(fo, "bytes", "$what $name"))
            }
        return HotfixBlock(MiniJson.str(o, "base", what), files)
    }

    /**
     * Structural checks against this app: versionCode, names allowed, sizes, sources, notes length; empty = OK.
     * [setNames] gives a set's names (null = the app has no such set). [guarded] gives a set's guarded names
     * (PackageFile.GUARDED roles): a block that changes one must change [GUARDS] with it; whether guards.txt's
     * entries match is PackageSet.checkGuards on the effective list once the bytes are there.
     */
    fun check(
        h: Hotfix,
        versionCode: Int,
        scriptNames: Set<String>,
        setNames: (String) -> Set<String>?,
        guarded: (String) -> Set<String> = { id ->
            PackageSets.byId(id)?.files?.filter { it.role in PackageFile.GUARDED }?.map { it.name }?.toSet().orEmpty()
        },
    ): List<String> = buildList {
        if (h.app != versionCode) add("hotfix is for app ${h.app}, this is $versionCode")
        if (h.channel !in CHANNELS) add("hotfix channel '${h.channel.take(20)}' is unknown")
        // The same 1..2^53 hotfix.py allows: a serial near Long.MAX_VALUE signed with a leaked key would otherwise
        // leave no room above it for the revert that follows (anti-rollback refuses anything below the highest seen).
        if (h.serial !in 1 until MAX_SERIAL) add("hotfix serial ${h.serial} is out of range")
        if (!ISSUED.matches(h.issued)) add("hotfix issue time '${h.issued.take(30)}' is malformed")
        if (h.notes.length > MAX_NOTES) add("hotfix notes are longer than $MAX_NOTES characters")
        if (h.notes.any { it < ' ' }) add("hotfix notes have control characters")
        if (h.rollout !in 1..100) add("hotfix rollout ${h.rollout} is out of range")
        h.profiles.filterNot(PROFILE::matches).forEach { add("hotfix profile '${it.take(32)}' is malformed") }
        if (h.profiles.distinct().size != h.profiles.size) add("hotfix names a profile twice")
        h.sources.filterNot { validSource(it) }.forEach { add("hotfix source '${it.take(60)}' is not allowed") }
        if (h.sources.distinct().size != h.sources.size) add("hotfix names a source twice")
        val anyFile = (h.scripts?.files.orEmpty().isNotEmpty()) || h.sets.values.any { it.files.isNotEmpty() }
        if (anyFile && h.sources.isEmpty()) add("hotfix changes files but names no source")
        h.scripts?.let { checkBlock(it, SCRIPTS, scriptNames, emptySet()) }
        for ((id, b) in h.sets) {
            if (!SET_ID.matches(id) || id == SCRIPTS) {
                add("hotfix set id '${id.take(64)}' is malformed")
                continue
            }
            val names = setNames(id)
            if (names == null) {
                add("hotfix names set $id, which this app does not have")
                continue
            }
            checkBlock(b, id, names, guarded(id))
        }
    }

    /**
     * What was wrong in [h]'s `live` part (ignored entries; empty when it has none or all of it reads). Never part of
     * [check]: a live part that does not read only means its files apply at the next start, as without it.
     */
    fun liveProblems(h: Hotfix): List<String> = h.live?.problems.orEmpty()

    /**
     * What a fix changes, whatever its serial and channel: a hash of its blocks. `hotfix.py promote` signs the same
     * blocks again as stable under a new serial; a phone that turned the testing serial off must not start the same
     * files again under the stable one (review 12-20). Null for an empty manifest.
     */
    fun contentKey(h: Hotfix): String? {
        if (h.empty) return null
        val lines = (listOfNotNull(h.scripts?.let { SCRIPTS to it }) + h.sets.toList()).flatMap { (id, b) ->
            b.files.map { (n, f) -> "$id ${b.base} $n ${f.sha256}" }
        }.sorted()
        return Hashes.sha256(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
    }

    /**
     * Why [h] is not used on this phone, or null when it is: the same rules for the next setup (HotfixStore.current)
     * and for a fix applied while the other system runs (the host CLI's plan), so both say the same.
     */
    fun skipReason(s: HotfixSnapshot, h: Hotfix, profile: String?): String? = when {
        h.serial in s.bad -> "turned off on this phone (${s.bad[h.serial]})"
        contentKey(h)?.let { it in s.badKeys } == true -> "the same files as serial ${s.badKeys[contentKey(h)]}, turned off on this phone"
        s.bucket > h.rollout -> "not rolled out to this phone yet (${h.rollout} %)"
        h.profiles.isNotEmpty() && profile !in h.profiles -> "for ${h.profiles.joinToString()} only"
        // A fix built for another build of this versionCode (a tester APK) changes nothing here: the one before it does.
        !h.empty && !s.builtFor(h) -> "built for another build of this version"
        else -> null
    }

    /** [h] was turned off on this phone: its serial, or a fix with the same files ([contentKey], a promoted copy). */
    fun turnedOff(s: HotfixSnapshot, h: Hotfix): Boolean = h.serial in s.bad || contentKey(h)?.let { it in s.badKeys } == true

    /**
     * The serials to turn back on so [h] is used again: its own, and the one its files were turned off as (a promoted
     * copy is off under the testing serial; HotfixStore.clearBad of that serial drops its content key too).
     */
    fun retrySerials(s: HotfixSnapshot, h: Hotfix): List<Long> =
        listOfNotNull(h.serial.takeIf { it in s.bad }, contentKey(h)?.let { s.badKeys[it] }).distinct()

    private val NOTE_PREFIX = Regex("^(?i:serial|fix|hotfix)\\s*#?\\s*[0-9]+\\s*[:.\\-–—]\\s*")
    private val NOTE_HEX = Regex("(?<![0-9A-Za-z])[0-9A-Fa-f]{16,}(?![0-9A-Za-z])")
    private val NOTE_EMPTY_BRACKETS = Regex("\\(\\s*[,;:]?\\s*\\)|\\[\\s*\\]")
    private val NOTE_SPACE_BEFORE_PUNCT = Regex("\\s+([,.;:!?])")
    private val WS = Regex("\\s+")

    /** About two lines on a phone: the page shows a short note, never the whole text. */
    const val NOTES_SHOWN = 160

    /**
     * The day a fix was [Hotfix.issued] (ISO-8601, "2026-12-20T00:00:00Z" or "2026-12-20"), as the manifest writes it
     * in UTC; null when it is not a date. A system's page shows it in the phone's language.
     */
    fun issuedDay(issued: String): java.time.LocalDate? =
        runCatching { java.time.LocalDate.parse(issued.trim().take(10)) }.getOrNull()

    /**
     * A fix's notes as a system's page shows them (owner 12-20: no raw serial or hash dumps): whitespace collapsed,
     * a leading "serial 12:" or "fix 12:" and hex runs of 16 or more characters taken out, the first letter
     * capitalised, a full stop at the end, and cut at a word near [max] characters with "…". Null when nothing
     * readable is left (the app shows its own line then).
     */
    fun displayNotes(notes: String, max: Int = NOTES_SHOWN): String? {
        var s = WS.replace(notes, " ").trim()
        s = NOTE_PREFIX.replace(s, "")
        s = NOTE_HEX.replace(s, "")
        s = NOTE_EMPTY_BRACKETS.replace(s, "")
        s = NOTE_SPACE_BEFORE_PUNCT.replace(WS.replace(s, " "), "$1").trim()
        s = s.trim(' ', ',', ';', ':', '-', '–', '—')
        if (s.isEmpty() || s.none { it.isLetterOrDigit() }) return null
        s = s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.ROOT) else it.toString() }
        if (s.length > max) {
            val room = s.substring(0, max - 1)
            val cut = room.lastIndexOf(' ').takeIf { it >= max / 2 } ?: room.length
            return room.substring(0, cut).trimEnd(' ', ',', ';', ':', '-', '.', '–', '—') + "…"
        }
        if (s.last() !in ".!?…") s += "."
        return s
    }

    private fun MutableList<String>.checkBlock(b: HotfixBlock, id: String, names: Set<String>, guarded: Set<String>) {
        if (!HEX64.matches(b.base)) add("$id: base is not a sha256")
        for ((name, f) in b.files) {
            when {
                forbidden(name) -> add("$id: $name cannot be changed by a hotfix (it needs a new APK)")
                name !in names -> add("$id: $name is not in this app's list")
            }
            if (!HEX64.matches(f.sha256)) add("$id: $name has no valid sha256")
            if (f.bytes !in 1..MAX_FILE) add("$id: $name size ${f.bytes} is out of range")
        }
        val changedGuards = b.files.keys.filter { it in guarded }
        if (changedGuards.isNotEmpty() && GUARDS !in b.files)
            add("$id: ${changedGuards.joinToString()} changed without a new $GUARDS")
    }

    /**
     * The effective list for [id] ("scripts" or a set id) given the APK's pinned list and pin; null = no change.
     * A block made for another build (its base is not [pin]), or one naming anything [check] refuses here
     * (a name not in [apkList], a forbidden name, a malformed hash), is ignored as a whole: a half-applied
     * block could pair a new script with the old one it expects.
     */
    fun effective(h: Hotfix, id: String, pin: String, apkList: Map<String, String>): Map<String, String>? {
        val b = (if (id == SCRIPTS) h.scripts else h.sets[id]) ?: return null
        if (b.base != pin || b.files.isEmpty()) return null
        if (b.files.any { (name, f) -> forbidden(name) || name !in apkList || !HEX64.matches(f.sha256) }) return null
        val out = LinkedHashMap(apkList)
        for ((name, f) in b.files) out[name] = f.sha256
        return if (out == apkList) null else out
    }

    /**
     * Per-install rollout bucket 1..100 from a stable install id: the first four bytes of its SHA-256, so the same
     * id lands in the same bucket on every run and every app version, and buckets are even across ids.
     */
    fun bucket(installId: String): Int {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(installId.toByteArray(Charsets.UTF_8))
        val n = ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or
            ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
        return (n % 100).toInt() + 1
    }
}

/**
 * A small strict JSON reader for the hotfix manifest (:core:model has only the writer, [Json], and no
 * library). Objects keep key order and refuse a repeated key (a manifest must mean one thing); numbers
 * are integers only (the manifest has no fractions); nesting is capped.
 */
internal object MiniJson {
    private const val MAX_DEPTH = 16

    fun parse(text: String): Any? {
        val r = Reader(text)
        r.ws()
        val v = r.value(0)
        r.ws()
        if (r.i != text.length) r.fail("trailing data")
        return v
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(v: Any?, what: String): Map<String, Any?> =
        v as? Map<String, Any?> ?: throw IllegalArgumentException("$what is not a JSON object")

    fun only(o: Map<String, Any?>, keys: Set<String>, what: String) {
        val extra = o.keys - keys
        require(extra.isEmpty()) { "$what has unknown keys: ${extra.joinToString { it.take(40) }}" }
    }

    fun str(o: Map<String, Any?>, key: String, what: String): String =
        o[key] as? String ?: throw IllegalArgumentException(if (key in o) "$what $key is not a string" else "$what has no $key")

    fun long(o: Map<String, Any?>, key: String, what: String): Long =
        o[key] as? Long ?: throw IllegalArgumentException(if (key in o) "$what $key is not an integer" else "$what has no $key")

    fun strings(v: Any?, what: String): List<String> = when (v) {
        null -> emptyList()
        is List<*> -> v.map { it as? String ?: throw IllegalArgumentException("$what has a non-string entry") }
        else -> throw IllegalArgumentException("$what is not a list")
    }

    private class Reader(val s: String) {
        var i = 0

        fun fail(why: String): Nothing = throw IllegalArgumentException("hotfix JSON: $why at $i")

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("nested too deep")
            if (i >= s.length) fail("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (s[i] == '-' || s[i] in '0'..'9') number() else fail("unexpected '${s[i]}'")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("unexpected word")
            i += w.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a key")
                val k = string()
                if (k in out) fail("key '${k.take(40)}' repeated")
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                ws()
                out[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> { i--; fail("expected ',' or '}'") }
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val out = ArrayList<Any?>()
            i++
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out += value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> { i--; fail("expected ',' or ']'") }
                }
            }
        }

        private fun string(): String {
            val b = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated string")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000c')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("short \\u escape")
                                val hex = s.substring(i, i + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("bad \\u escape")
                                b.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("bad escape")
                        }
                    }
                    c < ' ' -> fail("control character in string")
                    else -> b.append(c)
                }
            }
        }

        private fun number(): Long {
            val start = i
            if (s[i] == '-') i++
            val digits = i
            while (i < s.length && s[i] in '0'..'9') i++
            if (i == digits) fail("bad number")
            if (s[digits] == '0' && i - digits > 1) fail("leading zero")
            if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) fail("only integers are allowed")
            return s.substring(start, i).toLongOrNull() ?: fail("number out of range")
        }
    }
}
