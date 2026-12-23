package com.fahadali.oneos.core.model

/**
 * Pure model and fallback switch definition for xnuhost's `ikernel-gpu-engine` switch
 * (`reims` = default Metal2Vulkan + Reims GPU host runtime; `nativemetal` = opt-in
 * UniXNU/NativeMetal direct KGSL backend on Adreno 740/750).
 */
object OneiosIkernelGpuEngine {
    const val SWITCH_NAME = "ikernel-gpu-engine"
    const val VALUE_REIMS = "reims"
    const val VALUE_NATIVEMETAL = "nativemetal"

    enum class Engine(val value: String) {
        REIMS(VALUE_REIMS),
        NATIVEMETAL(VALUE_NATIVEMETAL),
        ;

        companion object {
            fun parse(raw: String?): Engine = when (raw?.trim()?.lowercase()) {
                VALUE_NATIVEMETAL -> NATIVEMETAL
                else -> REIMS
            }
        }
    }

    val VALUES: List<String> = listOf(VALUE_REIMS, VALUE_NATIVEMETAL)

    fun parse(raw: String?): Engine = Engine.parse(raw)

    /** Fallback switch metadata when a runtime catalog lists `ikernel-gpu-engine` only in `keys`. */
    fun fallbackSwitch(): OneiosConf.Switch = OneiosConf.Switch(
        name = SWITCH_NAME,
        where = OneiosConf.Where.CONF,
        kind = OneiosConf.Kind.CHOICE,
        values = VALUES,
        min = null,
        max = null,
        default = VALUE_REIMS,
        off = null,
        group = "iKernel",
        title = "iKernel GPU engine",
        help = "reims: default Metal2Vulkan + Reims GPU host runtime (all supported GPUs). nativemetal: opt-in UniXNU/NativeMetal (direct AIR->IR3 + PM4 on KGSL) on supported Adreno 740/750 models.",
        phone = "not booted",
        warning = "Experimental opt-in for Adreno 740/750 (SM8550/SM8650) only; unsupported GPUs fall back to Reims/metal2vulkan.",
        restart = "session",
    )
}
