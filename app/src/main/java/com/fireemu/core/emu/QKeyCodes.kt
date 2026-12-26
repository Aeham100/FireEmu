package com.fireemu.core.emu

/**
 * QEMU `QKeyCode` values (the enum the adapter's
 * [EmulatorBackend.sendKey] expects), in the exact order of upstream
 * QEMU 9.0.2's `qapi/ui.json`. Indices are derived from the name table
 * at runtime so they cannot drift from the ordering by miscounting.
 *
 * The Android-side mapping from `android.view.KeyEvent` keycodes to
 * these values lives in the app module (`GuestKeyboard`), keeping this
 * core type free of Android dependencies.
 */
object QKeyCodes {

    /** Key names in upstream QKeyCode enum order (index = enum value). */
    val NAMES: Array<String> = arrayOf(
        "unmapped",
        "shift", "shift_r", "alt", "alt_r", "ctrl",
        "ctrl_r", "menu", "esc", "1", "2", "3", "4", "5", "6", "7", "8",
        "9", "0", "minus", "equal", "backspace", "tab", "q", "w", "e",
        "r", "t", "y", "u", "i", "o", "p", "bracket_left", "bracket_right",
        "ret", "a", "s", "d", "f", "g", "h", "j", "k", "l", "semicolon",
        "apostrophe", "grave_accent", "backslash", "z", "x", "c", "v", "b",
        "n", "m", "comma", "dot", "slash", "asterisk", "spc", "caps_lock",
        "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10",
        "num_lock", "scroll_lock", "kp_divide", "kp_multiply",
        "kp_subtract", "kp_add", "kp_enter", "kp_decimal", "sysrq", "kp_0",
        "kp_1", "kp_2", "kp_3", "kp_4", "kp_5", "kp_6", "kp_7", "kp_8",
        "kp_9", "less", "f11", "f12", "print", "home", "pgup", "pgdn", "end",
        "left", "up", "down", "right", "insert", "delete", "stop", "again",
        "props", "undo", "front", "copy", "open", "paste", "find", "cut",
        "lf", "help", "meta_l", "meta_r", "compose", "pause",
        "ro", "hiragana", "henkan", "yen", "muhenkan", "katakanahiragana",
        "kp_comma", "kp_equals", "power", "sleep", "wake",
        "audionext", "audioprev", "audiostop", "audioplay", "audiomute",
        "volumeup", "volumedown", "mediaselect",
        "mail", "calculator", "computer",
        "ac_home", "ac_back", "ac_forward", "ac_refresh", "ac_bookmarks",
        "lang1", "lang2", "f13", "f14", "f15", "f16", "f17", "f18", "f19", "f20", "f21", "f22", "f23", "f24"
    )

    private val BY_NAME: Map<String, Int> = NAMES.withIndex().associate { (index, name) -> name to index }

    /** Enum value for [name], or -1 when the name is not a QKeyCode. */
    fun of(name: String): Int = BY_NAME[name] ?: -1

    val UNMAPPED = of("unmapped")
    val SHIFT = of("shift")
    val SHIFT_R = of("shift_r")
    val ALT = of("alt")
    val ALT_R = of("alt_r")
    val CTRL = of("ctrl")
    val CTRL_R = of("ctrl_r")
    val MENU = of("menu")
    val ESC = of("esc")
    val BACKSPACE = of("backspace")
    val TAB = of("tab")
    val RET = of("ret")
    val SPC = of("spc")
    val CAPS_LOCK = of("caps_lock")
    val NUM_LOCK = of("num_lock")
    val SCROLL_LOCK = of("scroll_lock")
    val SYSRQ = of("sysrq")
    val HOME = of("home")
    val PGUP = of("pgup")
    val PGDN = of("pgdn")
    val END = of("end")
    val LEFT = of("left")
    val UP = of("up")
    val DOWN = of("down")
    val RIGHT = of("right")
    val INSERT = of("insert")
    val DELETE = of("delete")
    val META_L = of("meta_l")
    val META_R = of("meta_r")
    val VOLUMEUP = of("volumeup")
    val VOLUMEDOWN = of("volumedown")
    val AUDIOMUTE = of("audiomute")
    val AUDIOPLAY = of("audioplay")
}
