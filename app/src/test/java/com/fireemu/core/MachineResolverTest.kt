package com.fireemu.core

import com.fireemu.core.emu.MachineResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class MachineResolverTest {

    @Test
    fun requestedMachineWinsWhenAdvertised() {
        assertEquals("goldfish", MachineResolver.resolve("goldfish", listOf("goldfish", "ranchu")))
        assertEquals("ranchu", MachineResolver.resolve("ranchu", listOf("goldfish", "ranchu")))
    }

    @Test
    fun advertisedSpellingWinsCaseInsensitively() {
        assertEquals("Goldfish", MachineResolver.resolve("goldfish", listOf("Goldfish")))
        assertEquals("VIRT", MachineResolver.resolve("virt", listOf("VIRT")))
    }

    @Test
    fun codenameFallsBackToGenericVirt() {
        // The linked adapter implements only virt today: codename hints
        // (retail or emulator) must resolve to it rather than failing
        // with "unsupported machine" (the compatibility verdict, not
        // this resolver, decides whether a boot attempt is honest).
        assertEquals("virt", MachineResolver.resolve("flame", listOf("virt")))
        assertEquals("virt", MachineResolver.resolve("goldfish", listOf("virt")))
        assertEquals("virt", MachineResolver.resolve("emulator", listOf("vexpress-a15", "virt")))
    }

    @Test
    fun fallsBackToFirstAdvertisedWithoutVirt() {
        assertEquals("vexpress-a15", MachineResolver.resolve("flame", listOf("vexpress-a15", "integrator")))
    }

    @Test
    fun nothingAdvertisedKeepsRequestUnchanged() {
        // Stub/unlinked cores advertise no machines; the start must
        // fail honestly at the backend layer, not on a guessed name.
        assertEquals("goldfish", MachineResolver.resolve("goldfish", emptyList()))
        assertEquals("flame", MachineResolver.resolve("flame", emptyList()))
    }
}
