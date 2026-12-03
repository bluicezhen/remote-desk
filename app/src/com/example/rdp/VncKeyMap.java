package com.example.rdp;

import android.view.KeyEvent;

/**
 * Android KeyEvent keycode → X11 KeySym 映射（VNC 用）。
 *
 * 与 RDP 的 Windows VK 映射是两套东西：
 * RDP 走虚拟键码 + 扫描码表，VNC 直接发送 X11 KeySym。
 * 拉丁字符的 keysym 与 ASCII 码相同，特殊键使用 0xFFxx 段。
 */
final class VncKeyMap {

    static final int XK_BackSpace = 0xFF08;
    static final int XK_Tab = 0xFF09;
    static final int XK_Return = 0xFF0D;
    static final int XK_Escape = 0xFF1B;
    static final int XK_Delete = 0xFFFF;
    static final int XK_Home = 0xFF50;
    static final int XK_Left = 0xFF51;
    static final int XK_Up = 0xFF52;
    static final int XK_Right = 0xFF53;
    static final int XK_Down = 0xFF54;
    static final int XK_Page_Up = 0xFF55;
    static final int XK_Page_Down = 0xFF56;
    static final int XK_End = 0xFF57;
    static final int XK_Insert = 0xFF63;
    static final int XK_Shift_L = 0xFFE1;
    static final int XK_Shift_R = 0xFFE2;
    static final int XK_Control_L = 0xFFE3;
    static final int XK_Control_R = 0xFFE4;
    static final int XK_Alt_L = 0xFFE9;
    static final int XK_Alt_R = 0xFFEA;
    static final int XK_Super_L = 0xFFEB;
    static final int XK_Super_R = 0xFFEC;
    static final int XK_Caps_Lock = 0xFFE5;

    private VncKeyMap() {
    }

    static int toKeysym(int androidKeyCode) {
        // 字母：X11 中字母 keysym 为小写 ASCII
        if (androidKeyCode >= KeyEvent.KEYCODE_A && androidKeyCode <= KeyEvent.KEYCODE_Z) {
            return 'a' + (androidKeyCode - KeyEvent.KEYCODE_A);
        }
        // 数字
        if (androidKeyCode >= KeyEvent.KEYCODE_0 && androidKeyCode <= KeyEvent.KEYCODE_9) {
            return '0' + (androidKeyCode - KeyEvent.KEYCODE_0);
        }
        // 小键盘
        if (androidKeyCode >= KeyEvent.KEYCODE_NUMPAD_0 && androidKeyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return 0xFFB0 + (androidKeyCode - KeyEvent.KEYCODE_NUMPAD_0);
        }
        // F1-F12
        if (androidKeyCode >= KeyEvent.KEYCODE_F1 && androidKeyCode <= KeyEvent.KEYCODE_F12) {
            return 0xFFBE + (androidKeyCode - KeyEvent.KEYCODE_F1);
        }

        switch (androidKeyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return XK_Return;
            case KeyEvent.KEYCODE_ESCAPE:
                return XK_Escape;
            case KeyEvent.KEYCODE_DEL:
                return XK_BackSpace;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return XK_Delete;
            case KeyEvent.KEYCODE_TAB:
                return XK_Tab;
            case KeyEvent.KEYCODE_SPACE:
                return 0x20;
            case KeyEvent.KEYCODE_CAPS_LOCK:
                return XK_Caps_Lock;

            case KeyEvent.KEYCODE_SHIFT_LEFT:
                return XK_Shift_L;
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
                return XK_Shift_R;
            case KeyEvent.KEYCODE_CTRL_LEFT:
                return XK_Control_L;
            case KeyEvent.KEYCODE_CTRL_RIGHT:
                return XK_Control_R;
            case KeyEvent.KEYCODE_ALT_LEFT:
                return XK_Alt_L;
            case KeyEvent.KEYCODE_ALT_RIGHT:
                return XK_Alt_R;
            case KeyEvent.KEYCODE_META_LEFT:
                return XK_Super_L;
            case KeyEvent.KEYCODE_META_RIGHT:
                return XK_Super_R;

            case KeyEvent.KEYCODE_DPAD_LEFT:
                return XK_Left;
            case KeyEvent.KEYCODE_DPAD_UP:
                return XK_Up;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return XK_Right;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return XK_Down;
            case KeyEvent.KEYCODE_MOVE_HOME:
                return XK_Home;
            case KeyEvent.KEYCODE_MOVE_END:
                return XK_End;
            case KeyEvent.KEYCODE_PAGE_UP:
                return XK_Page_Up;
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return XK_Page_Down;
            case KeyEvent.KEYCODE_INSERT:
                return XK_Insert;

            case KeyEvent.KEYCODE_COMMA:
                return 0x2C;
            case KeyEvent.KEYCODE_PERIOD:
                return 0x2E;
            case KeyEvent.KEYCODE_SLASH:
                return 0x2F;
            case KeyEvent.KEYCODE_SEMICOLON:
                return 0x3B;
            case KeyEvent.KEYCODE_APOSTROPHE:
                return 0x27;
            case KeyEvent.KEYCODE_LEFT_BRACKET:
                return 0x5B;
            case KeyEvent.KEYCODE_RIGHT_BRACKET:
                return 0x5D;
            case KeyEvent.KEYCODE_BACKSLASH:
                return 0x5C;
            case KeyEvent.KEYCODE_GRAVE:
                return 0x60;
            case KeyEvent.KEYCODE_MINUS:
                return 0x2D;
            case KeyEvent.KEYCODE_EQUALS:
                return 0x3D;
            default:
                return 0;
        }
    }

    /**
     * Windows 虚拟键码 → X11 KeySym。
     * 快捷键表沿用 RDP 的 VK 常量，VNC 侧需要做一次转换。
     */
    static int vkToKeysym(int vk) {
        int base = vk & 0xFF;
        boolean extended = (vk & 0x100) != 0;

        if (base >= 'A' && base <= 'Z') return 'a' + (base - 'A');
        if (base >= '0' && base <= '9') return base;

        switch (base) {
            case 0x08:
                return XK_BackSpace;
            case 0x09:
                return XK_Tab;
            case 0x0D:
                return XK_Return;
            case 0x1B:
                return XK_Escape;
            case 0x20:
                return 0x20;
            case 0xA0:
                return XK_Shift_L;
            case 0xA1:
                return XK_Shift_R;
            case 0xA2:
                return XK_Control_L;
            case 0xA3:
                return XK_Control_R;
            case 0xA4:
                return XK_Alt_L;
            case 0xA5:
                return XK_Alt_R;
            case 0x5B:
                return XK_Super_L;
            case 0x5C:
                return XK_Super_R;
            case 0x73:
                return 0xFFC5; // F4
            case 0x25:
                return extended ? XK_Left : 0xFF95;
            case 0x26:
                return extended ? XK_Up : 0xFF97;
            case 0x27:
                return extended ? XK_Right : 0xFF98;
            case 0x28:
                return extended ? XK_Down : 0xFF99;
            case 0x24:
                return XK_Home;
            case 0x23:
                return XK_End;
            case 0x21:
                return XK_Page_Up;
            case 0x22:
                return XK_Page_Down;
            case 0x2D:
                return XK_Insert;
            case 0x2E:
                return XK_Delete;
            default:
                return 0;
        }
    }
}
