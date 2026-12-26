package com.fireemu.ui

import android.view.KeyEvent
import com.fireemu.core.emu.QKeyCodes

/**
 * Maps Android `KeyEvent` keycodes to QEMU QKeyCode values for guest
 * keyboard injection ([com.fireemu.core.emu.EmulatorBackend.sendKey]).
 *
 * Only keys with a clear QEMU equivalent are mapped; unmapped keys
 * return null so the host UI keeps its default handling. Letters and
 * digits map regardless of the host keyboard layout's shifted symbols
 * (the guest applies its own keymap to scancodes, as real hardware
 * would).
 */
object GuestKeyboard {

    /** QKeyCode for an Android keycode, or null when unmapped. */
    fun qKeyCodeFor(androidKeyCode: Int): Int? = when (androidKeyCode) {
        KeyEvent.KEYCODE_ESCAPE -> QKeyCodes.ESC
        KeyEvent.KEYCODE_BACK -> QKeyCodes.ESC
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> QKeyCodes.RET
        KeyEvent.KEYCODE_DEL -> QKeyCodes.BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> QKeyCodes.DELETE
        KeyEvent.KEYCODE_TAB -> QKeyCodes.TAB
        KeyEvent.KEYCODE_SPACE -> QKeyCodes.SPC
        KeyEvent.KEYCODE_SHIFT_LEFT -> QKeyCodes.SHIFT
        KeyEvent.KEYCODE_SHIFT_RIGHT -> QKeyCodes.SHIFT_R
        KeyEvent.KEYCODE_CTRL_LEFT -> QKeyCodes.CTRL
        KeyEvent.KEYCODE_CTRL_RIGHT -> QKeyCodes.CTRL_R
        KeyEvent.KEYCODE_ALT_LEFT -> QKeyCodes.ALT
        KeyEvent.KEYCODE_ALT_RIGHT -> QKeyCodes.ALT_R
        KeyEvent.KEYCODE_META_LEFT -> QKeyCodes.META_L
        KeyEvent.KEYCODE_META_RIGHT -> QKeyCodes.META_R
        KeyEvent.KEYCODE_CAPS_LOCK -> QKeyCodes.CAPS_LOCK
        KeyEvent.KEYCODE_NUM_LOCK -> QKeyCodes.NUM_LOCK
        KeyEvent.KEYCODE_SCROLL_LOCK -> QKeyCodes.SCROLL_LOCK
        KeyEvent.KEYCODE_SYSRQ -> QKeyCodes.SYSRQ
        KeyEvent.KEYCODE_MENU -> QKeyCodes.MENU
        KeyEvent.KEYCODE_HOME -> QKeyCodes.HOME
        KeyEvent.KEYCODE_MOVE_HOME -> QKeyCodes.HOME
        KeyEvent.KEYCODE_MOVE_END -> QKeyCodes.END
        KeyEvent.KEYCODE_PAGE_UP -> QKeyCodes.PGUP
        KeyEvent.KEYCODE_PAGE_DOWN -> QKeyCodes.PGDN
        KeyEvent.KEYCODE_INSERT -> QKeyCodes.INSERT
        KeyEvent.KEYCODE_DPAD_UP -> QKeyCodes.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> QKeyCodes.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> QKeyCodes.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> QKeyCodes.RIGHT
        KeyEvent.KEYCODE_VOLUME_UP -> QKeyCodes.VOLUMEUP
        KeyEvent.KEYCODE_VOLUME_DOWN -> QKeyCodes.VOLUMEDOWN
        KeyEvent.KEYCODE_VOLUME_MUTE -> QKeyCodes.AUDIOMUTE
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> QKeyCodes.AUDIOPLAY
        KeyEvent.KEYCODE_COMMA -> QKeyCodes.of("comma")
        KeyEvent.KEYCODE_PERIOD -> QKeyCodes.of("dot")
        KeyEvent.KEYCODE_SLASH -> QKeyCodes.of("slash")
        KeyEvent.KEYCODE_MINUS -> QKeyCodes.of("minus")
        KeyEvent.KEYCODE_EQUALS -> QKeyCodes.of("equal")
        KeyEvent.KEYCODE_LEFT_BRACKET -> QKeyCodes.of("bracket_left")
        KeyEvent.KEYCODE_RIGHT_BRACKET -> QKeyCodes.of("bracket_right")
        KeyEvent.KEYCODE_SEMICOLON -> QKeyCodes.of("semicolon")
        KeyEvent.KEYCODE_APOSTROPHE -> QKeyCodes.of("apostrophe")
        KeyEvent.KEYCODE_BACKSLASH -> QKeyCodes.of("backslash")
        KeyEvent.KEYCODE_GRAVE -> QKeyCodes.of("grave_accent")
        KeyEvent.KEYCODE_STAR -> QKeyCodes.of("asterisk")
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> QKeyCodes.of("kp_divide")
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> QKeyCodes.of("kp_multiply")
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> QKeyCodes.of("kp_subtract")
        KeyEvent.KEYCODE_NUMPAD_ADD -> QKeyCodes.of("kp_add")
        KeyEvent.KEYCODE_NUMPAD_DOT -> QKeyCodes.of("kp_decimal")
        KeyEvent.KEYCODE_NUMPAD_COMMA -> QKeyCodes.of("kp_comma")
        KeyEvent.KEYCODE_NUMPAD_EQUALS -> QKeyCodes.of("kp_equals")
        else -> letterOrDigitOrFunction(androidKeyCode)
    }

    private fun letterOrDigitOrFunction(androidKeyCode: Int): Int? {
        // KEYCODE_0..9 are contiguous (7..16), KEYCODE_A..Z contiguous
        // (29..54), KEYCODE_F1..F12 contiguous (131..142).
        return when (androidKeyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                QKeyCodes.of((androidKeyCode - KeyEvent.KEYCODE_0).toString())
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
                QKeyCodes.of(('a' + (androidKeyCode - KeyEvent.KEYCODE_A)).toString())
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 ->
                QKeyCodes.of("f${androidKeyCode - KeyEvent.KEYCODE_F1 + 1}")
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                QKeyCodes.of("kp_${androidKeyCode - KeyEvent.KEYCODE_NUMPAD_0}")
            else -> null
        }?.takeIf { it >= 0 }
    }
}
