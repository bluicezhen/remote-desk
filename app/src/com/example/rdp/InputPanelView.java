package com.example.rdp;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 临时输入面板：没有实体键盘时的文字输入与控制手段。
 *
 * 组成：
 *  - 文字页：Android IME + 本地输入缓冲框，提交式输入
 *  - 快捷键页：修饰键（点击锁定/按住临时）+ 预定义快捷键
 *  - 符号页：常用标点，点击插入缓冲框
 *
 * 设计约束（见 docs/temporary-input-panel.md）：
 *  - 只在 CONNECTED 状态允许提交
 *  - 拼音组合态不发送，只有 IME 确认后的最终文本进入缓冲框
 *  - 缓冲上限 4096 个 Unicode 字符
 *  - 发送失败保留缓冲内容
 *  - 密码模式隐藏字符、提交后清空、不持久化
 */
public class InputPanelView extends LinearLayout {

    private static final String TAG = "RDP";
    private static final int MAX_CODE_POINTS = 4096;
    private static final long HOLD_THRESHOLD_MS = 350;

    public interface Host {
        RemoteSession session();

        void onStatus(String message);

        void onHidePanel();
    }

    private final Host host;
    private final ModifierState modifiers = new ModifierState();

    private EditText buffer;
    private TextView counter;
    private Button passwordToggle;
    private Button sendButton;
    private Button sendEnterButton;
    private Button ctrlButton;
    private Button altButton;
    private Button shiftButton;

    private LinearLayout textPage;
    private LinearLayout shortcutPage;
    private LinearLayout symbolPage;
    private Button tabText;
    private Button tabShortcut;
    private Button tabSymbol;

    private boolean passwordMode = false;

    public InputPanelView(Context ctx, Host host) {
        super(ctx);
        this.host = host;
        setOrientation(VERTICAL);
        setBackgroundColor(0xFF14161A);
        setPadding(dp(8), dp(6), dp(8), dp(6));
        build();
    }

    // ------------------------------------------------------------- 构建

    private void build() {
        addView(buildTabs(), new LayoutParams(LayoutParams.MATCH_PARENT, dp(38)));

        FrameLayout content = new FrameLayout(getContext());
        LayoutParams contentParams = new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
        addView(content, contentParams);

        textPage = buildTextPage();
        shortcutPage = buildShortcutPage();
        symbolPage = buildSymbolPage();

        content.addView(textPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(shortcutPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(symbolPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        showPage(0);
    }

    private View buildTabs() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);

        tabText = tabButton("文字");
        tabShortcut = tabButton("快捷键");
        tabSymbol = tabButton("符号");

        tabText.setOnClickListener(v -> showPage(0));
        tabShortcut.setOnClickListener(v -> showPage(1));
        tabSymbol.setOnClickListener(v -> showPage(2));

        row.addView(tabText, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        row.addView(tabShortcut, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        row.addView(tabSymbol, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        return row;
    }

    private Button tabButton(String text) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        return b;
    }

    private void showPage(int index) {
        textPage.setVisibility(index == 0 ? VISIBLE : GONE);
        shortcutPage.setVisibility(index == 1 ? VISIBLE : GONE);
        symbolPage.setVisibility(index == 2 ? VISIBLE : GONE);
        tabText.setSelected(index == 0);
        tabShortcut.setSelected(index == 1);
        tabSymbol.setSelected(index == 2);
        if (index != 0) hideIme();
    }

    private LinearLayout buildTextPage() {
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(VERTICAL);

        buffer = new EditText(getContext());
        buffer.setHint("在此输入，然后发送到远程当前窗口");
        buffer.setTextSize(15);
        buffer.setGravity(Gravity.TOP | Gravity.START);
        buffer.setMinLines(2);
        buffer.setBackgroundColor(0xFF1E2026);
        buffer.setTextColor(Color.WHITE);
        buffer.setHintTextColor(0xFF7A808C);
        buffer.setPadding(dp(10), dp(8), dp(10), dp(8));
        buffer.setSaveEnabled(false);
        buffer.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        applyInputType();
        buffer.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                enforceLimit(s);
                updateCounter();
            }
        });
        page.addView(buffer, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        counter = new TextView(getContext());
        counter.setTextSize(11);
        counter.setTextColor(0xFF7A808C);
        counter.setPadding(dp(4), dp(2), 0, 0);
        page.addView(counter);
        updateCounter();

        LinearLayout actions = new LinearLayout(getContext());
        actions.setOrientation(HORIZONTAL);

        passwordToggle = smallButton("密码");
        passwordToggle.setOnClickListener(v -> togglePasswordMode());

        Button clear = smallButton("清空");
        clear.setOnClickListener(v -> buffer.setText(""));

        sendButton = smallButton("发送");
        sendButton.setOnClickListener(v -> submit(false));

        sendEnterButton = smallButton("发送并回车");
        sendEnterButton.setOnClickListener(v -> submit(true));

        actions.addView(passwordToggle, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(clear, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(sendButton, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f));
        actions.addView(sendEnterButton, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.6f));
        page.addView(actions);

        return page;
    }

    private LinearLayout buildShortcutPage() {
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(VERTICAL);

        LinearLayout modRow = new LinearLayout(getContext());
        modRow.setOrientation(HORIZONTAL);
        ctrlButton = modifierButton("Ctrl", ModifierState.VK_CTRL);
        altButton = modifierButton("Alt", ModifierState.VK_ALT);
        shiftButton = modifierButton("Shift", ModifierState.VK_SHIFT);
        modRow.addView(ctrlButton, new LayoutParams(0, dp(44), 1f));
        modRow.addView(altButton, new LayoutParams(0, dp(44), 1f));
        modRow.addView(shiftButton, new LayoutParams(0, dp(44), 1f));
        page.addView(modRow);

        TextView hint = new TextView(getContext());
        hint.setText("点一下锁定（下次生效后自动释放），按住为临时修饰键");
        hint.setTextSize(10);
        hint.setTextColor(0xFF7A808C);
        hint.setPadding(dp(2), dp(3), 0, dp(3));
        page.addView(hint);

        // 高频组合单独一行，避免每次都要组合
        LinearLayout freqRow = new LinearLayout(getContext());
        freqRow.setOrientation(HORIZONTAL);
        addShortcutButton(freqRow, RemoteShortcut.chord("Ctrl+C", ModifierState.VK_CTRL, 0x43));
        addShortcutButton(freqRow, RemoteShortcut.chord("Ctrl+V", ModifierState.VK_CTRL, 0x56));
        addShortcutButton(freqRow, RemoteShortcut.chord("Ctrl+A", ModifierState.VK_CTRL, 0x41));
        page.addView(freqRow);

        LinearLayout freqRow2 = new LinearLayout(getContext());
        freqRow2.setOrientation(HORIZONTAL);
        addShortcutButton(freqRow2, RemoteShortcut.chord("Ctrl+X", ModifierState.VK_CTRL, 0x58));
        addShortcutButton(freqRow2, RemoteShortcut.chord("Ctrl+↵", ModifierState.VK_CTRL,
                RemoteShortcut.VK_RETURN));
        addShortcutButton(freqRow2,
                RemoteShortcut.chord("Ctrl+Esc", ModifierState.VK_CTRL, 0x1B));
        page.addView(freqRow2);

        HorizontalScrollView scroller = new HorizontalScrollView(getContext());
        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(HORIZONTAL);
        for (RemoteShortcut sc : RemoteShortcut.defaults()) {
            addScrollingShortcutButton(grid, sc);
        }
        scroller.addView(grid);
        page.addView(scroller, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        return page;
    }

    /** 等分行内按钮（父容器宽度受约束时使用）。 */
    private void addShortcutButton(LinearLayout row, RemoteShortcut shortcut) {
        Button b = smallButton(shortcut.label);
        b.setOnClickListener(v -> executeShortcut(shortcut));
        row.addView(b, new LayoutParams(0, dp(44), 1f));
    }

    /**
     * 横向滚动区里的按钮不能用 weight：父容器宽度是 wrap_content，
     * width=0 + weight 会被压成 0 宽而不可见。
     */
    private void addScrollingShortcutButton(LinearLayout row, RemoteShortcut shortcut) {
        Button b = smallButton(shortcut.label);
        b.setMinWidth(dp(64));
        b.setOnClickListener(v -> executeShortcut(shortcut));
        row.addView(b, new LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)));
    }

    private LinearLayout buildSymbolPage() {
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(VERTICAL);

        String[] symbols = {"`", "~", "!", "@", "#", "$", "%", "^", "&", "*", "(", ")",
                "-", "_", "=", "+", "[", "]", "{", "}", "\\", "|", ";", ":", "'", "\"",
                ",", ".", "<", ">", "/", "?", "…", "–", "—", "、", "。", "，", "：", "；"};
        int perRow = 8;
        LinearLayout current = null;
        for (int i = 0; i < symbols.length; i++) {
            if (i % perRow == 0) {
                current = new LinearLayout(getContext());
                current.setOrientation(HORIZONTAL);
                page.addView(current, new LayoutParams(LayoutParams.MATCH_PARENT, dp(44)));
            }
            final String sym = symbols[i];
            Button b = smallButton(sym);
            b.setOnClickListener(v -> insertIntoBuffer(sym));
            current.addView(b, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        }
        return page;
    }

    private Button smallButton(String text) {
        Button b = new Button(getContext());
        b.setText(text);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    // ------------------------------------------------------- 修饰键

    /**
     * 修饰键按钮：点击锁定、按住临时。
     *
     * 只维护本地意图状态，真正的按键事件在快捷键执行时原子发送（按下+抬起），
     * 因此不会在远程端留下"卡住"的修饰键。
     */
    private Button modifierButton(String label, int vk) {
        Button b = smallButton(label);
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        b.setOnTouchListener(new OnTouchListener() {
            private boolean holding;
            private final Runnable enterHold = () -> {
                // 按住超过阈值：转为临时修饰键，并吃掉已有的锁定
                if (modifiers.isLocked(vk)) modifiers.toggleLock(vk);
                modifiers.pressHold(vk);
                holding = true;
                updateModifierVisuals();
            };

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        holding = false;
                        v.setPressed(true);
                        handler.postDelayed(enterHold, HOLD_THRESHOLD_MS);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        handler.removeCallbacks(enterHold);
                        v.setPressed(false);
                        if (holding || modifiers.isHeld(vk)) {
                            modifiers.releaseHold(vk);
                        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            // 短按：切换锁定
                            modifiers.toggleLock(vk);
                        }
                        holding = false;
                        updateModifierVisuals();
                        return true;
                    default:
                        return false;
                }
            }
        });
        updateModifierVisuals();
        return b;
    }

    private void updateModifierVisuals() {
        styleModifier(ctrlButton, ModifierState.VK_CTRL);
        styleModifier(altButton, ModifierState.VK_ALT);
        styleModifier(shiftButton, ModifierState.VK_SHIFT);
    }

    private void styleModifier(Button b, int vk) {
        if (b == null) return;
        boolean locked = modifiers.isLocked(vk);
        boolean held = modifiers.isHeld(vk);
        b.setTypeface(locked || held ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(locked || held ? Color.rgb(0, 255, 130) : Color.WHITE);
    }

    private void executeShortcut(RemoteShortcut shortcut) {
        RemoteSession s = host.session();
        if (s == null || !s.acceptsInput()) {
            host.onStatus("未连接，无法发送快捷键");
            return;
        }
        List<Integer> active = modifiers.consumeActive();
        int[] keys = new int[active.size() + shortcut.keys.length];
        for (int i = 0; i < active.size(); i++) keys[i] = active.get(i);
        System.arraycopy(shortcut.keys, 0, keys, active.size(), shortcut.keys.length);

        s.sendChord(keys);
        updateModifierVisuals();
        host.onStatus("已发送 " + shortcut.label);
    }

    // --------------------------------------------------------- 文字

    private void togglePasswordMode() {
        passwordMode = !passwordMode;
        applyInputType();
        passwordToggle.setSelected(passwordMode);
        passwordToggle.setTypeface(passwordMode ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        if (passwordMode) {
            Toast.makeText(getContext(), "密码模式：隐藏字符，发送后清空", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyInputType() {
        if (passwordMode) {
            buffer.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            buffer.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_NORMAL
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        }
    }

    private void enforceLimit(Editable s) {
        if (s == null) return;
        if (Character.codePointCount(s, 0, s.length()) <= MAX_CODE_POINTS) return;
        int keep = Character.offsetByCodePoints(s, 0, MAX_CODE_POINTS);
        int selection = buffer.getSelectionStart();
        s.delete(keep, s.length());
        if (selection > keep) buffer.setSelection(keep);
        host.onStatus("已达 " + MAX_CODE_POINTS + " 字符上限");
    }

    private void updateCounter() {
        if (counter == null || buffer == null) return;
        CharSequence cs = buffer.getText();
        int n = Character.codePointCount(cs, 0, cs.length());
        counter.setText(n + " / " + MAX_CODE_POINTS);
    }

    private void insertIntoBuffer(String text) {
        int start = Math.max(0, buffer.getSelectionStart());
        buffer.getText().insert(start, text);
    }

    /** 提交文字：成功才清空，失败保留内容。 */
    private void submit(boolean appendEnter) {
        final String text = buffer.getText().toString();
        if (text.isEmpty()) return;

        RemoteSession s = host.session();
        if (s == null || !s.acceptsInput()) {
            host.onStatus("未连接，无法发送");
            return;
        }

        setSubmitEnabled(false);
        new Thread(() -> {
            boolean ok = s.sendUnicodeText(text);
            if (ok && appendEnter) {
                s.sendVirtualKey(RemoteShortcut.VK_RETURN, true);
                s.sendVirtualKey(RemoteShortcut.VK_RETURN, false);
            }
            final boolean success = ok;
            post(() -> {
                setSubmitEnabled(true);
                if (success) {
                    buffer.setText("");
                    host.onStatus(appendEnter ? "已发送并回车" : "已发送");
                } else {
                    host.onStatus("远程端未接受文本，内容已保留");
                }
            });
        }, "rdp-text").start();
    }

    private void setSubmitEnabled(boolean enabled) {
        if (sendButton != null) sendButton.setEnabled(enabled);
        if (sendEnterButton != null) sendEnterButton.setEnabled(enabled);
    }

    // ------------------------------------------------------- 外部接口

    /** 会话状态变化时刷新按钮可用性。 */
    public void onSessionStateChanged(RemoteSession.State state) {
        boolean connected = state == RemoteSession.State.CONNECTED;
        setSubmitEnabled(connected);
        if (!connected) {
            releaseModifiers();
        }
    }

    /** 收起面板时调用：清掉修饰键锁定，收起输入法。 */
    public void onPanelHidden() {
        releaseModifiers();
        hideIme();
    }

    /** 密码模式内容在会话结束时清空；普通文本保留供用户决定。 */
    public void onSessionEnded() {
        releaseModifiers();
        if (passwordMode && buffer != null) {
            buffer.setText("");
        }
    }

    public void releaseModifiers() {
        modifiers.clearAll();
        updateModifierVisuals();
    }

    /** 面板显示后聚焦输入框并弹出输入法，省一次点击。 */
    public void focusBuffer() {
        if (buffer == null) return;
        showPage(0);
        buffer.requestFocus();
        buffer.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(buffer, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }, 150);
    }

    /** 编辑框是否持有焦点（决定实体键盘的归属）。 */
    public boolean hasEditFocus() {
        return buffer != null && buffer.hasFocus();
    }

    /** 密码模式下不允许把内容留在内存里。 */
    public boolean isPasswordMode() {
        return passwordMode;
    }

    private void hideIme() {
        if (buffer == null) return;
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(buffer.getWindowToken(), 0);
        buffer.clearFocus();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
