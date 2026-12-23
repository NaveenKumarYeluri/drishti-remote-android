package dev.drishti.core.input

/** Windows virtual-key codes used by the Drishti input protocol. */
object VirtualKeys {
    const val VK_BACK = 0x08
    const val VK_TAB = 0x09
    const val VK_RETURN = 0x0D
    const val VK_ESCAPE = 0x1B
    const val VK_SPACE = 0x20

    /** Maximum accepted `text {text}` length on the host. */
    const val MAX_TEXT_CHARS = 4096

    /** Wheel delta for one notch. Protocol deltas are multiples of 120. */
    const val WHEEL_NOTCH = 120

    /** Host clamps `mouse_wheel {delta}` to this range. */
    const val MAX_WHEEL_DELTA = 1200

    /**
     * Maps a Windows virtual-key code back to its [RemoteKey]. Every key in [RemoteKey] has a
     * unique virtual-key code, matching the Windows `VirtualKeys.TryGetVirtualKey` mapping.
     */
    fun fromVirtualKey(virtualKey: Int): RemoteKey? = byVirtualKey[virtualKey]

    private val byVirtualKey: Map<Int, RemoteKey> by lazy {
        RemoteKey.entries.associateBy { it.virtualKey }
    }
}

/**
 * Hardware/shortcut keys the controller can send as `key {vk, down, extended}`. The mapping
 * mirrors the Windows controller's `VirtualKeys.TryGetVirtualKey` table, including the
 * `extended` flag Windows requires for navigation, Windows keys, right-side modifiers, media
 * keys, and numpad divide/num lock.
 */
enum class RemoteKey(val virtualKey: Int, val extended: Boolean = false) {
    // Letters and number row.
    A(0x41), B(0x42), C(0x43), D(0x44), E(0x45), F(0x46), G(0x47), H(0x48), I(0x49),
    J(0x4A), K(0x4B), L(0x4C), M(0x4D), N(0x4E), O(0x4F), P(0x50), Q(0x51), R(0x52),
    S(0x53), T(0x54), U(0x55), V(0x56), W(0x57), X(0x58), Y(0x59), Z(0x5A),

    D0(0x30), D1(0x31), D2(0x32), D3(0x33), D4(0x34),
    D5(0x35), D6(0x36), D7(0x37), D8(0x38), D9(0x39),

    // Numpad digits.
    Numpad0(0x60), Numpad1(0x61), Numpad2(0x62), Numpad3(0x63), Numpad4(0x64),
    Numpad5(0x65), Numpad6(0x66), Numpad7(0x67), Numpad8(0x68), Numpad9(0x69),

    // Function keys.
    F1(0x70), F2(0x71), F3(0x72), F4(0x73), F5(0x74), F6(0x75),
    F7(0x76), F8(0x77), F9(0x78), F10(0x79), F11(0x7A), F12(0x7B),
    F13(0x7C), F14(0x7D), F15(0x7E), F16(0x7F), F17(0x80), F18(0x81),
    F19(0x82), F20(0x83), F21(0x84), F22(0x85), F23(0x86), F24(0x87),

    // Editing and navigation.
    Backspace(VirtualKeys.VK_BACK),
    Tab(VirtualKeys.VK_TAB),
    Enter(VirtualKeys.VK_RETURN),
    Pause(0x13),
    CapsLock(0x14),
    Escape(VirtualKeys.VK_ESCAPE),
    Space(VirtualKeys.VK_SPACE),
    PageUp(0x21, extended = true),
    PageDown(0x22, extended = true),
    End(0x23, extended = true),
    Home(0x24, extended = true),
    Left(0x25, extended = true),
    Up(0x26, extended = true),
    Right(0x27, extended = true),
    Down(0x28, extended = true),
    Select(0x29),
    PrintScreen(0x2C, extended = true),
    Insert(0x2D, extended = true),
    Delete(0x2E, extended = true),
    Help(0x2F),

    // System and modifiers.
    LWin(0x5B, extended = true),
    RWin(0x5C, extended = true),
    Apps(0x5D, extended = true),
    Sleep(0x5F),
    Multiply(0x6A),
    Add(0x6B),
    Separator(0x6C),
    Subtract(0x6D),
    Decimal(0x6E),
    Divide(0x6F, extended = true),
    NumLock(0x90, extended = true),
    Scroll(0x91),
    LeftShift(0xA0),
    RightShift(0xA1),
    LeftCtrl(0xA2),
    RightCtrl(0xA3, extended = true),
    LeftAlt(0xA4),
    RightAlt(0xA5, extended = true),

    // Browser, media, and launch keys.
    BrowserBack(0xA6),
    BrowserForward(0xA7),
    BrowserRefresh(0xA8),
    BrowserStop(0xA9),
    BrowserSearch(0xAA),
    BrowserFavorites(0xAB),
    BrowserHome(0xAC),
    VolumeMute(0xAD, extended = true),
    VolumeDown(0xAE, extended = true),
    VolumeUp(0xAF, extended = true),
    MediaNextTrack(0xB0, extended = true),
    MediaPreviousTrack(0xB1, extended = true),
    MediaStop(0xB2, extended = true),
    MediaPlayPause(0xB3, extended = true),
    LaunchMail(0xB4, extended = true),
    SelectMedia(0xB5, extended = true),
    LaunchApplication1(0xB6, extended = true),
    LaunchApplication2(0xB7, extended = true),

    // OEM punctuation.
    OemSemicolon(0xBA),
    OemPlus(0xBB),
    OemComma(0xBC),
    OemMinus(0xBD),
    OemPeriod(0xBE),
    OemQuestion(0xBF),
    OemTilde(0xC0),
    OemOpenBrackets(0xDB),
    OemPipe(0xDC),
    OemCloseBrackets(0xDD),
    OemQuotes(0xDE),
    Oem8(0xDF),
    Oem102(0xE2);

    /** True for keys that normally produce text (sent through `text` unless a shortcut is held). */
    val isTextKey: Boolean
        get() = this in TEXT_KEYS

    val isModifierKey: Boolean
        get() = this in MODIFIER_KEYS

    val isControlKey: Boolean
        get() = this == LeftCtrl || this == RightCtrl

    val isAltKey: Boolean
        get() = this == LeftAlt || this == RightAlt

    val isShiftKey: Boolean
        get() = this == LeftShift || this == RightShift

    val isWindowsKey: Boolean
        get() = this == LWin || this == RWin

    companion object {
        private val TEXT_KEYS: Set<RemoteKey> = buildSet {
            addAll(entries.filter { it.name.length == 1 && it.name[0] in 'A'..'Z' })
            addAll(entries.filter { it.name.matches(Regex("D[0-9]")) })
            addAll(entries.filter { it.name.startsWith("Numpad") })
            add(Space)
            addAll(listOf(Multiply, Add, Separator, Subtract, Decimal))
            addAll(
                listOf(
                    OemSemicolon, OemPlus, OemComma, OemMinus, OemPeriod, OemQuestion,
                    OemTilde, OemOpenBrackets, OemPipe, OemCloseBrackets, OemQuotes,
                    Oem8, Oem102,
                ),
            )
        }

        private val MODIFIER_KEYS: Set<RemoteKey> = setOf(
            LeftCtrl, RightCtrl, LeftShift, RightShift, LeftAlt, RightAlt, LWin, RWin,
        )
    }
}
