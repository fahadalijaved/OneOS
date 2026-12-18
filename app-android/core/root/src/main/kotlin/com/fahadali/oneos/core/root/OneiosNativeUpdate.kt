package com.fahadali.oneos.core.root

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** An explicit native update has one optional switch offer. No switch command runs here. */
class OneiosNativeUpdate {
    companion object {
        const val TARGET_BUILD = "24C69"
    }

    private val pending = AtomicBoolean()

    fun install(
        initial: OneiosStatus,
        updateRuntime: (String) -> OneiosStatus,
        updateNative: () -> List<String>,
    ): String {
        val current = if (initial.canUpdateNative && initial.needsNativeRuntime) {
            updateRuntime(requireNotNull(initial.runtime).version)
        } else initial
        if (current.nativeUpdated) return "iOS 27.3 is already installed."
        if (current.nativeBuild == "runtime") {
            throw IOException("This runtime cannot install iOS 27.3. Install a newer OneiOS runtime with update-v54 and try again.")
        }
        if (current.nativeCompanionMissing) {
            throw IOException("OneiOS.app is missing or incomplete. Install a runtime with the full iKernel companion kit, then try again.")
        }
        if (!current.canUpdateNative) throw IOException("Select iKernel and check your iOS 27.2.1 installation before updating.")
        if (updateNative().singleOrNull() != "native $TARGET_BUILD") throw IOException("The installer did not confirm iOS 27.3.")
        return "iOS 27.3 is installed."
    }

    fun completed(job: OneiosFlow.Job, success: Boolean, refreshed: OneiosStatus?) {
        if (job == OneiosFlow.Job.UPDATE_IKERNEL) {
            pending.set(success && refreshed?.nativeUpdated == true && refreshed.ready && !refreshed.sessionOpen)
        } else if (job != OneiosFlow.Job.CHECK || refreshed?.nativeUpdated != true) {
            pending.set(false)
        }
    }

    fun takePrompt(status: OneiosStatus?, ready: Boolean): Boolean =
        ready && status?.nativeUpdated == true && pending.compareAndSet(true, false)
}
