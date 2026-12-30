namespace Keyck.Protocol;

/// <summary>
/// Maps Windows Virtual-Key (VK_*) codes to Android KeyEvent.KEYCODE_* values.
/// </summary>
public static class KeyCodeMap
{
    public static ushort FromVirtualKey(int vk)
    {
        // Letters A-Z -> KEYCODE_A (29) .. KEYCODE_Z (54)
        if (vk >= 0x41 && vk <= 0x5A)
            return (ushort)(29 + (vk - 0x41));

        // Digits 0-9 -> KEYCODE_0 (7) .. KEYCODE_9 (16)
        if (vk >= 0x30 && vk <= 0x39)
            return (ushort)(7 + (vk - 0x30));

        // Numpad 0-9 (Windows emits 0x60..0x69 only when PC NumLock is ON).
        // Map directly to KEYCODE_0..9 (7..16) so Android never requires META_NUM_LOCK_ON
        // and numpad digits work reliably across all apps, lock-screen PINs, and both modes.
        if (vk >= 0x60 && vk <= 0x69)
            return (ushort)(7 + (vk - 0x60));

        // F1-F12 -> KEYCODE_F1 (131) .. KEYCODE_F12 (142)
        if (vk >= 0x70 && vk <= 0x7B)
            return (ushort)(131 + (vk - 0x70));

        return vk switch
        {
            0x08 => 67,  // VK_BACK -> KEYCODE_DEL
            0x09 => 61,  // VK_TAB -> KEYCODE_TAB
            0x0D => 66,  // VK_RETURN -> KEYCODE_ENTER
            0x13 => 121, // VK_PAUSE -> KEYCODE_BREAK
            0x14 => 115, // VK_CAPITAL -> KEYCODE_CAPS_LOCK
            0x1B => 111, // VK_ESCAPE -> KEYCODE_ESCAPE
            0x20 => 62,  // VK_SPACE -> KEYCODE_SPACE
            0x21 => 92,  // VK_PRIOR -> KEYCODE_PAGE_UP
            0x22 => 93,  // VK_NEXT -> KEYCODE_PAGE_DOWN
            0x23 => 123, // VK_END -> KEYCODE_MOVE_END
            0x24 => 122, // VK_HOME -> KEYCODE_MOVE_HOME
            0x25 => 21,  // VK_LEFT -> KEYCODE_DPAD_LEFT
            0x26 => 19,  // VK_UP -> KEYCODE_DPAD_UP
            0x27 => 22,  // VK_RIGHT -> KEYCODE_DPAD_RIGHT
            0x28 => 20,  // VK_DOWN -> KEYCODE_DPAD_DOWN
            0x2D => 124, // VK_INSERT -> KEYCODE_INSERT
            0x2E => 112, // VK_DELETE -> KEYCODE_FORWARD_DEL
            0x2C => 120, // VK_SNAPSHOT -> KEYCODE_SYSRQ

            // Modifiers
            0xA0 => 59,  // VK_LSHIFT -> KEYCODE_SHIFT_LEFT
            0xA1 => 60,  // VK_RSHIFT -> KEYCODE_SHIFT_RIGHT
            0x10 => 59,  // VK_SHIFT
            0xA2 => 113, // VK_LCONTROL -> KEYCODE_CTRL_LEFT
            0xA3 => 114, // VK_RCONTROL -> KEYCODE_CTRL_RIGHT
            0x11 => 113, // VK_CONTROL
            0xA4 => 57,  // VK_LMENU -> KEYCODE_ALT_LEFT
            0xA5 => 58,  // VK_RMENU -> KEYCODE_ALT_RIGHT
            0x12 => 57,  // VK_MENU (Alt)
            0x5B => 117, // VK_LWIN -> KEYCODE_META_LEFT
            0x5C => 118, // VK_RWIN -> KEYCODE_META_RIGHT
            0x5D => 82,  // VK_APPS -> KEYCODE_MENU

            // Numpad operators
            0x6A => 155, // VK_MULTIPLY
            0x6B => 157, // VK_ADD
            0x6D => 156, // VK_SUBTRACT
            0x6E => 56,  // VK_DECIMAL -> KEYCODE_PERIOD ('.', reliable without NumLock meta)
            0x6F => 154, // VK_DIVIDE
            0x90 => 143, // VK_NUMLOCK
            0x91 => 116, // VK_SCROLL

            // Punctuation (US layout)
            0xBA => 74,  // ;: -> KEYCODE_SEMICOLON
            0xBB => 70,  // =+ -> KEYCODE_EQUALS
            0xBC => 55,  // ,< -> KEYCODE_COMMA
            0xBD => 69,  // -_ -> KEYCODE_MINUS
            0xBE => 56,  // .> -> KEYCODE_PERIOD
            0xBF => 76,  // /? -> KEYCODE_SLASH
            0xC0 => 68,  // `~ -> KEYCODE_GRAVE
            0xDB => 71,  // [{ -> KEYCODE_LEFT_BRACKET
            0xDC => 73,  // \| -> KEYCODE_BACKSLASH
            0xDD => 72,  // ]} -> KEYCODE_RIGHT_BRACKET
            0xDE => 75,  // '" -> KEYCODE_APOSTROPHE

            // Media / Volume
            0xAD => 164, // VK_VOLUME_MUTE
            0xAE => 25,  // VK_VOLUME_DOWN
            0xAF => 24,  // VK_VOLUME_UP
            0xB0 => 87,  // VK_MEDIA_NEXT_TRACK
            0xB1 => 88,  // VK_MEDIA_PREV_TRACK
            0xB3 => 85,  // VK_MEDIA_PLAY_PAUSE

            _ => 0
        };
    }
}
