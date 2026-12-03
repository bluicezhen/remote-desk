package com.example.rdp;

import java.util.ArrayList;
import java.util.List;

/**
 * 预定义的远程快捷键。
 *
 * 只提供固定组合，不做任意组合键编辑器：
 * 手机上的修饰键状态机比实体键盘更难做对，先限定范围降低误操作风险。
 */
final class RemoteShortcut {

    /** 扩展键标志，方向键等必须带，否则扫描码查表失败。 */
    static final int EXT = 0x100;

    static final int VK_ESCAPE = 0x1B;
    static final int VK_TAB = 0x09;
    static final int VK_RETURN = 0x0D;
    static final int VK_BACK = 0x08;
    static final int VK_DELETE = 0x2E | EXT;
    static final int VK_LEFT = 0x25 | EXT;
    static final int VK_UP = 0x26 | EXT;
    static final int VK_RIGHT = 0x27 | EXT;
    static final int VK_DOWN = 0x28 | EXT;
    static final int VK_HOME = 0x24 | EXT;
    static final int VK_END = 0x23 | EXT;
    static final int VK_PRIOR = 0x21 | EXT;
    static final int VK_NEXT = 0x22 | EXT;
    static final int VK_F4 = 0x73;

    final String label;
    final int[] keys;

    private RemoteShortcut(String label, int... keys) {
        this.label = label;
        this.keys = keys;
    }

    /** 单纯的按键（无修饰）。 */
    static RemoteShortcut key(String label, int vk) {
        return new RemoteShortcut(label, vk);
    }

    /** 修饰键组合，修饰键在前。 */
    static RemoteShortcut chord(String label, int modifier, int vk) {
        return new RemoteShortcut(label, modifier, vk);
    }

    static List<RemoteShortcut> defaults() {
        List<RemoteShortcut> list = new ArrayList<>();
        list.add(key("Esc", VK_ESCAPE));
        list.add(key("Tab", VK_TAB));
        list.add(key("Enter", VK_RETURN));
        list.add(key("←", VK_LEFT));
        list.add(key("↑", VK_UP));
        list.add(key("→", VK_RIGHT));
        list.add(key("↓", VK_DOWN));
        list.add(key("Home", VK_HOME));
        list.add(key("End", VK_END));
        list.add(key("PgUp", VK_PRIOR));
        list.add(key("PgDn", VK_NEXT));
        list.add(key("Del", VK_DELETE));
        list.add(key("Back", VK_BACK));
        list.add(chord("Alt+Tab", ModifierState.VK_ALT, VK_TAB));
        list.add(chord("Ctrl+S", ModifierState.VK_CTRL, 0x53));
        list.add(chord("Ctrl+Z", ModifierState.VK_CTRL, 0x5A));
        list.add(chord("Alt+F4", ModifierState.VK_ALT, VK_F4));
        return list;
    }
}
