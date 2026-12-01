package com.example.rdp;

import android.view.KeyEvent;

/**
 * Android KeyEvent keycode → Windows 虚拟键码(VK) 映射。
 *
 * 为什么需要这张表：
 * native 侧 freerdp_send_key_event() 内部调用
 * GetVirtualScanCodeFromVirtualKeyCode(keycode, 4)，它期望的是 **Windows VK 码**，
 * 而不是 Android 的 KeyEvent keycode。直接把 Android keycode 传进去会得到错误的按键。
 */
final class KeyMap {

    /**
     * 扩展键标志。
     *
     * WinPR 的 VK→扫描码查找分两张表：
     *   vkcode & 0x100 != 0 → 查 kbdext 表（扩展键）
     *   否则               → 查 normal 表
     * 方向键、Home/End/PageUp/PageDown、Insert/Delete 等只存在于 kbdext 表；
     * 若不标记这个标志，查找会落到 normal 表里同下标的小键盘键（例如 0x48 是小键盘 8），
     * 结果返回 0，最终发出的扫描码为 0，远程端毫无反应。
     */
    private static final int EXT = 0x00000100;

    private KeyMap() {
    }

    static int toVirtualKey(int androidKeyCode) {
        // 字母 A-Z: Android 29..54 → VK 0x41..0x5A
        if (androidKeyCode >= KeyEvent.KEYCODE_A && androidKeyCode <= KeyEvent.KEYCODE_Z) {
            return 'A' + (androidKeyCode - KeyEvent.KEYCODE_A);
        }
        // 数字 0-9: Android 7..16 → VK 0x30..0x39
        if (androidKeyCode >= KeyEvent.KEYCODE_0 && androidKeyCode <= KeyEvent.KEYCODE_9) {
            return '0' + (androidKeyCode - KeyEvent.KEYCODE_0);
        }
        // 小键盘 0-9: Android 144..153 → VK_NUMPAD0..9 0x60..0x69
        if (androidKeyCode >= KeyEvent.KEYCODE_NUMPAD_0 && androidKeyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return 0x60 + (androidKeyCode - KeyEvent.KEYCODE_NUMPAD_0);
        }
        // F1-F12: Android 131..142 → VK 0x70..0x7B
        if (androidKeyCode >= KeyEvent.KEYCODE_F1 && androidKeyCode <= KeyEvent.KEYCODE_F12) {
            return 0x70 + (androidKeyCode - KeyEvent.KEYCODE_F1);
        }

        switch (androidKeyCode) {
            // 控制键
            case KeyEvent.KEYCODE_ENTER: return 0x0D;          // VK_RETURN
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 0x0D | EXT;
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B;         // VK_ESCAPE
            case KeyEvent.KEYCODE_DEL: return 0x08;            // VK_BACK（退格）
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E | EXT; // VK_DELETE
            case KeyEvent.KEYCODE_TAB: return 0x09;            // VK_TAB
            case KeyEvent.KEYCODE_SPACE: return 0x20;          // VK_SPACE
            case KeyEvent.KEYCODE_CAPS_LOCK: return 0x14;      // VK_CAPITAL
            case KeyEvent.KEYCODE_NUM_LOCK: return 0x90;       // VK_NUMLOCK

            // 修饰键
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xA0;     // VK_LSHIFT
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xA1;    // VK_RSHIFT
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xA2;      // VK_LCONTROL
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xA3;     // VK_RCONTROL
            case KeyEvent.KEYCODE_ALT_LEFT: return 0xA4;       // VK_LMENU
            case KeyEvent.KEYCODE_ALT_RIGHT: return 0xA5;      // VK_RMENU
            case KeyEvent.KEYCODE_META_LEFT: return 0x5B;      // VK_LWIN
            case KeyEvent.KEYCODE_META_RIGHT: return 0x5C;     // VK_RWIN

            // 方向与导航
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25 | EXT;   // VK_LEFT
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26 | EXT;     // VK_UP
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27 | EXT;  // VK_RIGHT
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28 | EXT;   // VK_DOWN
            case KeyEvent.KEYCODE_MOVE_HOME: return 0x24 | EXT;   // VK_HOME
            case KeyEvent.KEYCODE_MOVE_END: return 0x23 | EXT;    // VK_END
            case KeyEvent.KEYCODE_PAGE_UP: return 0x21 | EXT;     // VK_PRIOR
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0x22 | EXT;   // VK_NEXT
            case KeyEvent.KEYCODE_INSERT: return 0x2D | EXT;      // VK_INSERT

            // 标点（US 布局 OEM 键）
            case KeyEvent.KEYCODE_COMMA: return 0xBC;          // VK_OEM_COMMA
            case KeyEvent.KEYCODE_PERIOD: return 0xBE;         // VK_OEM_PERIOD
            case KeyEvent.KEYCODE_SLASH: return 0xBF;          // VK_OEM_2
            case KeyEvent.KEYCODE_SEMICOLON: return 0xBA;      // VK_OEM_1
            case KeyEvent.KEYCODE_APOSTROPHE: return 0xDE;     // VK_OEM_7
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 0xDB;   // VK_OEM_4
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 0xDD;  // VK_OEM_6
            case KeyEvent.KEYCODE_BACKSLASH: return 0xDC;      // VK_OEM_5
            case KeyEvent.KEYCODE_GRAVE: return 0xC0;          // VK_OEM_3
            case KeyEvent.KEYCODE_MINUS: return 0xBD;          // VK_OEM_MINUS
            case KeyEvent.KEYCODE_EQUALS: return 0xBB;         // VK_OEM_PLUS
            case KeyEvent.KEYCODE_PLUS: return 0xBB;

            default: return 0;
        }
    }
}
