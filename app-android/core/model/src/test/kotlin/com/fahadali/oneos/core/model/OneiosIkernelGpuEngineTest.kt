package com.fahadali.oneos.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneiosIkernelGpuEngineTest {
    @Test
    fun parsesReimsAsDefaultAndNativemetalOptIn() {
        assertEquals(OneiosIkernelGpuEngine.Engine.REIMS, OneiosIkernelGpuEngine.parse(null))
        assertEquals(OneiosIkernelGpuEngine.Engine.REIMS, OneiosIkernelGpuEngine.parse(""))
        assertEquals(OneiosIkernelGpuEngine.Engine.REIMS, OneiosIkernelGpuEngine.parse("reims"))
        assertEquals(OneiosIkernelGpuEngine.Engine.NATIVEMETAL, OneiosIkernelGpuEngine.parse("nativemetal"))
        assertEquals(OneiosIkernelGpuEngine.Engine.NATIVEMETAL, OneiosIkernelGpuEngine.parse(" NativeMetal "))
        assertEquals(OneiosIkernelGpuEngine.Engine.REIMS, OneiosIkernelGpuEngine.parse("unknown"))
    }

    @Test
    fun catalogRowMapsSelectionToConfPutAndUnset() {
        val catalog = OneiosConf.Catalog(
            version = 1,
            switches = listOf(OneiosIkernelGpuEngine.fallbackSwitch()),
        )
        val defaultShow = OneiosConf.Show(null, "", emptyMap(), emptyMap(), emptyList(), emptyList())
        val row = OneiosConf.ikernelGpuEngineRow(catalog, defaultShow)
        assertNotNull(row)
        assertEquals("reims", row!!.value)
        assertFalse(row.changed)
        assertEquals(OneiosConf.Control.CHOICE, row.switch.control)
        assertEquals(
            OneiosConf.Change.Put("ikernel-gpu-engine", "nativemetal"),
            OneiosConf.change(row, "nativemetal"),
        )
        assertEquals(
            OneiosConf.Change.Unset("ikernel-gpu-engine"),
            OneiosConf.change(row, "reims"),
        )

        val nmShow = OneiosConf.Show(
            null,
            "ikernel-gpu-engine=nativemetal\n",
            mapOf("ikernel-gpu-engine" to "nativemetal"),
            emptyMap(),
            emptyList(),
            emptyList(),
        )
        val nmRow = OneiosConf.ikernelGpuEngineRow(catalog, nmShow)!!
        assertEquals("nativemetal", nmRow.value)
        assertTrue(nmRow.changed)
    }

    @Test
    fun fallsBackWhenSwitchIsOnlyInKeysAndReturnsNullWhenAbsent() {
        val keysOnly = OneiosConf.Catalog(
            version = 1,
            switches = emptyList(),
            keys = listOf(OneiosIkernelGpuEngine.fallbackSwitch()),
        )
        val emptyCatalog = OneiosConf.Catalog(version = 1, switches = emptyList())
        val show = OneiosConf.Show(null, "", emptyMap(), emptyMap(), emptyList(), emptyList())
        assertNotNull(OneiosConf.ikernelGpuEngineRow(keysOnly, show))
        assertNull(OneiosConf.ikernelGpuEngineRow(emptyCatalog, show))
    }
}
