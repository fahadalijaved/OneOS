package com.fahadali.oneos.session

import com.fahadali.oneos.AppText
import com.fahadali.oneos.R
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.fahadali.oneos.core.root.RootScript
import java.util.concurrent.Executors

/** Serialized access to the selected guest's root state. Never guesses host modules. */
object GuestRuntimeStore {
    data class Module(
        val id: String,
        val name: String,
        val description: String,
        val enabled: Boolean,
        val pending: Boolean,
        val framework: String?,
        val version: String = "",
        val author: String = "",
        val versionCode: Long = 0,
        val updateUrl: String = "",
        val capabilities: Set<String> = emptySet(),
        val removing: Boolean = false,
        val installed: Boolean = !pending,
        val updateStaged: Boolean = false,
        val stagedVersion: String = "",
        val disabledReason: String = "",
    )
    private data class ParsedModule(val base: String, val module: Module)
    data class State(val image: String, val enabled: Boolean = false, val ready: Boolean = false,
        val selected: String = "zygisk_vector", val modules: List<Module> = emptyList(), val error: String? = null) {
        fun providerName(id: String = selected): String = when {
            id == "zygisk_vector" -> "Vector"
            modules.any { it.id == id && it.framework == "lsposed" } -> "LSPosed"
            modules.any { it.id == id && it.framework == "vector" } -> "Vector"
            else -> modules.firstOrNull { it.id == id }?.name ?: id
        }
    }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun refresh(ctx: Context, image: String, done: (State) -> Unit) = submit(ctx, image, null, done)
    fun setEnabled(ctx: Context, image: String, enabled: Boolean, done: (State) -> Unit) =
        submit(ctx, image, listOf(image, if (enabled) "enable" else "disable"), done)
    fun select(ctx: Context, image: String, provider: String, done: (State) -> Unit) =
        submit(ctx, image, listOf(image, "select-$provider"), done)
    fun setModule(ctx: Context, image: String, id: String, enabled: Boolean, done: (State) -> Unit) {
        changeModule(ctx, image, id, if (enabled) "on" else "off", done)
    }
    fun changeModule(ctx: Context, image: String, id: String, action: String, done: (State) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val state = runCatching {
                val reply = RootVerbs.run(app, RootScript.Verb.GUEST_MODULE_STATE, listOf(image, id, action))
                check(reply.ok) { reply.problem ?: AppText.get(R.string.job_guest_change_module) }
                read(app, image)
            }.getOrElse { State(image, error = it.message ?: AppText.get(R.string.job_guest_read_modules)) }
            main.post { done(state) }
        }
    }
    private fun submit(ctx: Context, image: String, action: List<String>?, done: (State) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val state = runCatching {
                if (action != null) {
                    val reply = RootVerbs.run(app, RootScript.Verb.GUEST_RUNTIME, action)
                    check(reply.ok) { reply.problem ?: AppText.get(R.string.job_guest_change_root) }
                }
                read(app, image)
            }.getOrElse { State(image, error = it.message ?: AppText.get(R.string.job_guest_read_root)) }
            main.post { done(state) }
        }
    }
    fun read(ctx: Context, image: String): State {
        val reply = RootVerbs.run(ctx, RootScript.Verb.GUEST_RUNTIME, listOf(image, "status"))
        check(reply.ok) { reply.problem ?: AppText.get(R.string.job_guest_read_root) }
        val result = reply.reply.results
        val reasons = mutableMapOf<Pair<String, String>, String>()
        result.filter { it.startsWith("module-reason ") }.forEach { row ->
            val p = row.split(' ')
            if (p.size == 4) runCatching { reasons[p[1] to p[2]] = unhex(p[3]) }
        }
        val byId = linkedMapOf<String, MutableList<ParsedModule>>()
        result.filter { it.startsWith("module-info ") }.forEach { row ->
            val parts = row.split(' ')
            if (parts.size != 8 && parts.size != 13) return@forEach
            val parsed = runCatching {
                val base = parts[3]
                val caps = parts.getOrNull(11)?.split(',')?.filter { it.isNotBlank() && it != "-" }?.toSet() ?: emptySet()
                ParsedModule(
                    base = base,
                    module = Module(
                        id = parts[1],
                        name = unhex(parts[6]).ifBlank { parts[1] },
                        description = unhex(parts[7]),
                        enabled = parts[2] == "1",
                        pending = base == "modules_update",
                        framework = parts[4].takeUnless { it == "module" },
                        version = unhex(parts[5]),
                        author = parts.getOrNull(8)?.let(::unhex).orEmpty(),
                        versionCode = parts.getOrNull(9)?.let(::unhex)?.toLongOrNull() ?: 0,
                        updateUrl = parts.getOrNull(10)?.let(::unhex).orEmpty(),
                        capabilities = caps,
                        removing = parts.getOrNull(12) == "1",
                        installed = base == "modules",
                        disabledReason = reasons[parts[1] to base].orEmpty(),
                    ),
                )
            }.getOrNull() ?: return@forEach
            byId.getOrPut(parsed.module.id) { mutableListOf() }.add(parsed)
        }
        val modules = byId.values.map { entries ->
            val active = entries.firstOrNull { it.base == "modules" }?.module
            val staged = entries.firstOrNull { it.base == "modules_update" }?.module
            if (active != null && staged != null) {
                active.copy(
                    name = staged.name.ifBlank { active.name },
                    description = staged.description.ifBlank { active.description },
                    author = staged.author.ifBlank { active.author },
                    updateUrl = staged.updateUrl.ifBlank { active.updateUrl },
                    enabled = active.enabled && staged.enabled,
                    pending = false,
                    installed = true,
                    updateStaged = true,
                    stagedVersion = staged.version.ifBlank { staged.versionCode.takeIf { it > 0 }?.toString().orEmpty() },
                    removing = active.removing || staged.removing,
                    disabledReason = active.disabledReason.ifBlank { staged.disabledReason },
                )
            } else {
                active ?: staged!!
            }
        }.sortedBy { it.name.lowercase() }
        return State(image, "enabled" in result, "runtime-ready" in result,
            result.firstOrNull { it.startsWith("selected ") }?.removePrefix("selected ") ?: "zygisk_vector", modules)
    }
    private fun unhex(value: String): String {
        if (value == "-") return ""
        require(value.length % 2 == 0 && value.length <= 4096)
        return value.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8)
    }
}
