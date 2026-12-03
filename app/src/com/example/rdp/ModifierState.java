package com.example.rdp;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 远程修饰键状态（Ctrl / Alt / Shift）。
 *
 * 手机没有实体键盘的"按住"手感，因此提供两种语义：
 *  - 点击锁定：下一次字符或快捷键执行时生效，随后自动释放
 *  - 按住临时：按下期间有效，松手立即释放
 *
 * 断线、收起面板、App 退到后台等情况下必须调用 {@link #clearAll()} 并同步释放远程端，
 * 否则会出现 Ctrl/Alt 卡住，导致后续所有输入异常。
 */
final class ModifierState {

    static final int VK_SHIFT = 0xA0;    // VK_LSHIFT
    static final int VK_CTRL = 0xA2;     // VK_LCONTROL
    static final int VK_ALT = 0xA4;      // VK_LMENU

    private final Set<Integer> locked = new LinkedHashSet<>();
    private final Set<Integer> held = new LinkedHashSet<>();

    boolean isLocked(int vk) {
        return locked.contains(vk);
    }

    boolean isHeld(int vk) {
        return held.contains(vk);
    }

    boolean isActive(int vk) {
        return locked.contains(vk) || held.contains(vk);
    }

    /** 点击：切换锁定状态。 */
    void toggleLock(int vk) {
        if (!locked.remove(vk)) locked.add(vk);
    }

    /** 按住：开始临时生效。 */
    void pressHold(int vk) {
        held.add(vk);
    }

    /** 松手：结束临时生效。 */
    void releaseHold(int vk) {
        held.remove(vk);
    }

    /**
     * 取出当前生效的修饰键并清除锁定状态。
     * 用于在发送一次字符/快捷键后消费掉锁定。
     */
    List<Integer> consumeActive() {
        List<Integer> active = new ArrayList<>(3);
        for (int vk : new int[]{VK_CTRL, VK_ALT, VK_SHIFT}) {
            if (isActive(vk)) active.add(vk);
        }
        locked.clear();
        return active;
    }

    void clearAll() {
        locked.clear();
        held.clear();
    }

    boolean isEmpty() {
        return locked.isEmpty() && held.isEmpty();
    }
}
