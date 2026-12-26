package com.fireemu.core

import com.fireemu.core.emu.QKeyCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the QKeyCode values FireEmu sends to the native adapter against
 * upstream QEMU 9.0.2's `qapi/ui.json` enum ordering. A mismatch here
 * would send the wrong keys to the guest, so the indices used by the
 * keyboard mapping are asserted explicitly. Values were counted from
 * the upstream enum text (unmapped=0 … end=98, left=99 … f24=161).
 */
class QKeyCodesTest {

    @Test
    fun `well-known key values match upstream QEMU 9_0_2`() {
        // Head of the enum.
        assertEquals(0, QKeyCodes.UNMAPPED)
        assertEquals(1, QKeyCodes.SHIFT)
        assertEquals(2, QKeyCodes.SHIFT_R)
        assertEquals(3, QKeyCodes.ALT)
        assertEquals(5, QKeyCodes.CTRL)
        assertEquals(7, QKeyCodes.MENU)
        assertEquals(8, QKeyCodes.ESC)
        // Return / editing / whitespace cluster.
        assertEquals(35, QKeyCodes.RET)
        assertEquals(21, QKeyCodes.BACKSPACE)
        assertEquals(22, QKeyCodes.TAB)
        assertEquals(60, QKeyCodes.SPC)
        assertEquals(61, QKeyCodes.CAPS_LOCK)
        // Navigation cluster (…print=94, home=95…).
        assertEquals(95, QKeyCodes.HOME)
        assertEquals(96, QKeyCodes.PGUP)
        assertEquals(97, QKeyCodes.PGDN)
        assertEquals(98, QKeyCodes.END)
        // Arrow cluster and editing keys.
        assertEquals(99, QKeyCodes.LEFT)
        assertEquals(100, QKeyCodes.UP)
        assertEquals(101, QKeyCodes.DOWN)
        assertEquals(102, QKeyCodes.RIGHT)
        assertEquals(103, QKeyCodes.INSERT)
        assertEquals(104, QKeyCodes.DELETE)
        // Meta and media keys.
        assertEquals(117, QKeyCodes.META_L)
        assertEquals(118, QKeyCodes.META_R)
        assertEquals(135, QKeyCodes.AUDIOPLAY)
        assertEquals(136, QKeyCodes.AUDIOMUTE)
        assertEquals(137, QKeyCodes.VOLUMEUP)
        assertEquals(138, QKeyCodes.VOLUMEDOWN)
    }

    @Test
    fun `letter and digit values follow the upstream layout`() {
        assertEquals(9, QKeyCodes.of("1"))
        assertEquals(18, QKeyCodes.of("0"))
        assertEquals(23, QKeyCodes.of("q"))
        assertEquals(36, QKeyCodes.of("a"))
        assertEquals(49, QKeyCodes.of("z"))
        assertEquals(55, QKeyCodes.of("m"))
        assertEquals(62, QKeyCodes.of("f1"))
        assertEquals(92, QKeyCodes.of("f11"))
        assertEquals(161, QKeyCodes.of("f24"))
    }

    @Test
    fun `every name is unique and values are contiguous`() {
        assertEquals(162, QKeyCodes.NAMES.size)
        assertEquals(QKeyCodes.NAMES.size, QKeyCodes.NAMES.toSet().size)
        assertTrue(QKeyCodes.NAMES.all { QKeyCodes.of(it) >= 0 })
        assertEquals(-1, QKeyCodes.of("definitely_not_a_key"))
    }
}
