package com.fahadali.oneos.core.model

import java.util.Locale

/**
 * Whether this phone's GPU can run iOS (OneiOS). iKernel, the engine iOS 27 runs on, draws through hardware Metal
 * (metal2vulkan): Metal on the phone's Vulkan driver, which needs a Vulkan 1.3-class GPU with the features and
 * workgroup limits Metal's shaders use. Without it the iKernel GPU host refuses the device and iOS cannot start.
 *
 * Mali GPUs are tracked in OneiOS issue #549 ([TRACKING_ISSUE]). Four phones of that issue are refused by their model
 * or codename ([KNOWN]) whatever a probe says, since two of them (the Galaxy A15 and the Moto G06) report Vulkan 1.3
 * and still fail: the Vulkan version alone does not prove support. Any other Mali GPU whose Vulkan version is below
 * 1.3 is refused by the capability rule. A Mali GPU with Vulkan 1.3 or an unknown version is [Result.Unknown] (not
 * refused); every other GPU (Adreno, Xclipse) is not judged by this rule ([Result.Supported] once anything is known).
 *
 * Pure JVM: the app reads the facts ([Facts]) and shows the refusal; the rule itself is unit tested.
 */
object OneiosGpuSupport {
    /** OneiOS issue that tracks Mali GPU support (Galaxy A15, A16, A33, Moto G06). */
    const val TRACKING_ISSUE = 549

    /** The Vulkan API version hardware Metal (metal2vulkan) needs. */
    const val MIN_VULKAN_MAJOR = 1
    const val MIN_VULKAN_MINOR = 3

    /** Why a GPU is refused; the app picks its translated text by it. */
    enum class Kind {
        /** The iKernel GPU host found no usable GPU device on this driver (`rt-refused-no-device`). */
        NO_DEVICE,

        /** The GPU lacks the Vulkan features or workgroup limits hardware Metal needs. */
        MISSING_FEATURES,

        /** The GPU's Vulkan version is below [MIN_VULKAN_MAJOR].[MIN_VULKAN_MINOR]. */
        OLD_VULKAN,
    }

    /**
     * What the app knows of the GPU, all read without root. [model] is `ro.product.model`, [device] the codename
     * (`ro.product.device`), [soc] `ro.soc.model`, [egl] `ro.hardware.egl` (`mali`, `adreno`, ...), [gpuRenderer] the
     * GL renderer string when the app has one, [vulkanVersion] `FEATURE_VULKAN_HARDWARE_VERSION` as `1.3.0`.
     */
    data class Facts(
        val model: String = "",
        val device: String = "",
        val soc: String = "",
        val egl: String = "",
        val gpuRenderer: String = "",
        val vulkanVersion: String? = null,
    )

    sealed interface Result {
        /** Not a GPU this rule refuses. */
        data object Supported : Result

        /** Nothing known of the GPU, or a Mali GPU with no proof either way: not refused. */
        data object Unknown : Result

        /**
         * Refused: [gpu] names the GPU (and its chip), [kind] says why, [vulkan] is the reported Vulkan version when
         * known, [issue] the OneiOS issue of this phone (null for a GPU refused by the capability rule alone), and
         * [trackingIssue] the issue that tracks Mali support.
         */
        data class Unsupported(
            val gpu: String,
            val kind: Kind,
            val vulkan: String? = null,
            val issue: Int? = null,
            val trackingIssue: Int = TRACKING_ISSUE,
        ) : Result {
            /** Why, in one English sentence part (the job failures and logs; the screens use translated strings). */
            val reason: String
                get() = when (kind) {
                    Kind.NO_DEVICE -> "its driver reports Vulkan ${vulkan ?: "1.3"}, but the iKernel GPU host finds no usable GPU device on it"
                    Kind.MISSING_FEATURES -> "it lacks the GPU features and workgroup limits hardware Metal needs"
                    Kind.OLD_VULKAN -> "it reports Vulkan ${vulkan ?: "below $MIN_VULKAN_MAJOR.$MIN_VULKAN_MINOR"}, " +
                        "below the Vulkan $MIN_VULKAN_MAJOR.$MIN_VULKAN_MINOR hardware Metal needs"
                }

            /** The whole refusal in English: what, why, that iOS cannot run, where it is tracked, and no report. */
            val message: String
                get() = "GPU acceleration is not supported on this phone's GPU ($gpu): $reason. " +
                    "iOS cannot run here, because iKernel needs hardware Metal. Mali GPU support is tracked in " +
                    "OneiOS #$trackingIssue; no report is needed for this phone."
        }
    }

    /** A phone refused by model number prefix or codename, with its GPU and its OneiOS issue. */
    data class Known(
        val modelPrefixes: List<String>,
        val devices: List<String>,
        val label: String,
        val gpu: String,
        val kind: Kind,
        val issue: Int,
    ) {
        fun matches(model: String, device: String): Boolean {
            val m = model.trim().uppercase(Locale.ROOT)
            val d = device.trim().lowercase(Locale.ROOT)
            return (m.isNotEmpty() && modelPrefixes.any { m.startsWith(it) }) || (d.isNotEmpty() && d in devices)
        }
    }

    /** The phones of OneiOS issue #549, refused whatever a probe says. */
    val KNOWN: List<Known> = listOf(
        // OneiOS #507: SM-A155M reported Vulkan 1.3; the iKernel GPU host refused it (rt-refused-no-device).
        Known(listOf("SM-A155"), listOf("a15"), "Galaxy A15", "Mali-G57 MC2, MT6789", Kind.NO_DEVICE, 507),
        // OneiOS #505: Vulkan 1.3 reported; refused the same way.
        Known(emptyList(), listOf("lagos"), "Moto G06", "Mali-G52 MC2, MT6769", Kind.NO_DEVICE, 505),
        // OneiOS #514 (tracker report 90): required GPU features and workgroup limits missing.
        Known(listOf("SM-A165"), listOf("a16"), "Galaxy A16", "Mali-G57 MC2, MT6789", Kind.MISSING_FEATURES, 514),
        // OneiOS #562 / #568 (tracker report 114): Mali-G57 MC2 refused by metal2vulkan-runtime.
        Known(listOf("SM-A175"), listOf("a17"), "Galaxy A17", "Mali-G57 MC2, MT6789", Kind.MISSING_FEATURES, 562),
        // OneiOS #504 (tracker report 83): Vulkan 1.1.
        Known(listOf("SM-A336"), listOf("a33x"), "Galaxy A33", "Mali-G68, Exynos 1280", Kind.OLD_VULKAN, 504),
    )

    /** Chips whose only GPU is a Mali, for a phone whose `ro.hardware.egl` is empty. Exynos 1480 and up are Xclipse. */
    private val MALI_SOCS = setOf("mt6769", "mt6789", "s5e8825")

    /** The Vulkan version as (major, minor), or null when it is missing or not a version. */
    fun vulkanOf(version: String?): Pair<Int, Int>? {
        val parts = version?.trim()?.split('.') ?: return null
        if (parts.size < 2) return null
        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        return major to minor
    }

    /** Whether [version] is below what hardware Metal needs; null when not known. */
    fun vulkanTooOld(version: String?): Boolean? {
        val (major, minor) = vulkanOf(version) ?: return null
        return major < MIN_VULKAN_MAJOR || (major == MIN_VULKAN_MAJOR && minor < MIN_VULKAN_MINOR)
    }

    /** Whether the facts name a Mali GPU (EGL driver, GL renderer, or a Mali-only chip). */
    fun isMali(f: Facts): Boolean {
        if (f.egl.contains("mali", ignoreCase = true) || f.gpuRenderer.contains("mali", ignoreCase = true)) return true
        val soc = f.soc.trim().lowercase(Locale.ROOT)
        return soc.isNotEmpty() && MALI_SOCS.any { soc.startsWith(it) }
    }

    fun evaluate(f: Facts): Result {
        KNOWN.firstOrNull { it.matches(f.model, f.device) }?.let { k ->
            val vk = vulkanOf(f.vulkanVersion)?.let { "${it.first}.${it.second}" }
            return Result.Unsupported("${k.label}: ${k.gpu}", k.kind, vk, k.issue)
        }
        val mali = isMali(f)
        if (mali && vulkanTooOld(f.vulkanVersion) == true) {
            val (major, minor) = vulkanOf(f.vulkanVersion)!!
            val name = f.gpuRenderer.trim().takeIf { it.contains("mali", ignoreCase = true) } ?: "Mali"
            val gpu = listOf(name, f.soc.trim()).filter { it.isNotEmpty() }.joinToString(", ")
            return Result.Unsupported(gpu, Kind.OLD_VULKAN, "$major.$minor")
        }
        if (mali) return Result.Unknown
        val known = f.egl.isNotBlank() || f.gpuRenderer.isNotBlank() || vulkanOf(f.vulkanVersion) != null
        return if (known) Result.Supported else Result.Unknown
    }

    /** The facts of [d] ([DeviceFacts.vulkanVersion] read by the app's probe). */
    fun of(d: DeviceFacts): Result = evaluate(
        Facts(d.model, d.device, d.socProps.model.ifEmpty { d.soc.model }, d.socProps.egl, "", d.vulkanVersion),
    )

    /** The refusal of [d], or null when its GPU is not refused. */
    fun unsupported(d: DeviceFacts): Result.Unsupported? = of(d) as? Result.Unsupported
}
