package com.fahadali.oneos.core.root

import com.fahadali.oneos.core.model.OneiosEngine
import com.fahadali.oneos.core.root.OneiosUsage.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosUsageTest {
    private val usage = OneiosUsage.parse(
        listOf(
            "storage-item image 10",
            "storage-item hosted-data 4",
            "storage-item ikernel 20",
            "storage-item other 5",
            "storage-item newer 1",
            "storage-item old-ios 7",
            "storage-item downloads 0",
            "storage-item x -3",
            "storage-free 100",
        ),
    )!!

    @Test
    fun readsPartsAndCountsUnknownOnesAsIos() {
        assertEquals(47 * 1024L, usage.total)
        assertEquals(100 * 1024L, usage.freeBytes)
        assertNull(OneiosUsage.parse(listOf("storage-item image 10")))
    }

    @Test
    fun theOldCopyIsOfferedOnlyOnceItWasReplaced() {
        assertEquals(listOf(Part.OLD_IOS to 7 * 1024L, Part.IKERNEL to 20 * 1024L), usage.cleanable(true, OneiosEngine.XNU))
        assertEquals(
            listOf(Part.IMAGE to 10 * 1024L, Part.OTHER to 6 * 1024L, Part.HOSTED_DATA to 4 * 1024L),
            usage.inUse(true, OneiosEngine.XNU),
        )
        assertEquals(listOf(Part.IKERNEL to 20 * 1024L), usage.cleanable(false, OneiosEngine.XNU))
        assertEquals(
            listOf(Part.OTHER to 13 * 1024L, Part.IMAGE to 10 * 1024L, Part.HOSTED_DATA to 4 * 1024L),
            usage.inUse(false, OneiosEngine.XNU),
        )
    }

    @Test
    fun unusedOtherEngineDataIsCleanableOnlyWhenInactive() {
        // On iKernel: ikernel is in use, hosted-data and old-ios are cleanable.
        assertEquals(listOf(Part.OLD_IOS to 7 * 1024L, Part.HOSTED_DATA to 4 * 1024L), usage.cleanable(true, OneiosEngine.IKERNEL))
        assertEquals(
            listOf(Part.IKERNEL to 20 * 1024L, Part.IMAGE to 10 * 1024L, Part.OTHER to 6 * 1024L),
            usage.inUse(true, OneiosEngine.IKERNEL),
        )
        // On Gunyah: both ikernel and hosted-data are unused and cleanable.
        assertEquals(
            listOf(Part.OLD_IOS to 7 * 1024L, Part.IKERNEL to 20 * 1024L, Part.HOSTED_DATA to 4 * 1024L),
            usage.cleanable(true, OneiosEngine.GUNYAH),
        )
    }

    @Test
    fun onlyOldFilesPassTheVerb() {
        assertEquals(
            emptyList<String>(),
            OneiosRoot.problems(OneiosRoot.Verb.STORAGE, listOf("clean", "downloads", "kernel-backup", "ikernel", "hosted-data", "remove-macos")),
        )
        for (bad in listOf(emptyList(), listOf("clean"), listOf("clean", "image"), listOf("clean", "runtime"), listOf("clean", "gunyah"), listOf("show", "x"), listOf("drop"))) {
            assertTrue(bad.toString(), OneiosRoot.problems(OneiosRoot.Verb.STORAGE, bad).isNotEmpty())
        }
    }
}
