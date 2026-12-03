package com.example.rdp;

import android.app.Activity;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import java.util.Locale;

import com.freerdp.freerdpcore.services.LibFreeRDP;

/**
 * 主界面：连接配置 + 触控板。
 * 远程桌面画面由 DesktopPresentation 呈现在外接屏上。
 */
public class MainActivity extends Activity implements DisplayManager.DisplayListener {

    private static final String TAG = "RDP";

    /** 调试开关：仅用于无外接屏时验证协议栈。正式使用不应开启。 */
    private static final boolean DEBUG_ALLOW_HEADLESS = true;

    private DisplayManager displayManager;
    private RemoteSession session;
    private DesktopPresentation presentation;
    private int secondaryDisplayId = Display.INVALID_DISPLAY;

    private TextView statusView;
    private EditText hostInput;
    private EditText portInput;
    private EditText userInput;
    private EditText passInput;
    private Spinner protocolSpinner;
    private TextView sensLabel;
    private SeekBar sensBar;
    private Button connectButton;
    private Button disconnectButton;
    private TouchPadView padView;
    private InputPanelView inputPanel;
    private Button keyboardToggle;
    private LinearLayout configSection;
    private ScrollView configScroller;
    private LinearLayout.LayoutParams configParams;
    private LinearLayout.LayoutParams padParams;
    private LinearLayout.LayoutParams panelParams;

    private float sensitivity = 1.8f;
    private boolean allowHeadless = false;

    private final TouchPadView.Host padHost = new TouchPadView.Host() {
        @Override
        public RemoteSession session() {
            return session;
        }

        @Override
        public void onCursorMoved() {
            if (presentation != null) presentation.refreshCursor();
        }

        @Override
        public void onCursorPulse() {
            if (presentation != null) presentation.pulseCursor();
        }
    };

    private final InputPanelView.Host inputHost = new InputPanelView.Host() {
        @Override
        public RemoteSession session() {
            return session;
        }

        @Override
        public void onStatus(String message) {
            setStatus(message);
        }

        @Override
        public void onHidePanel() {
            setInputPanelVisible(false);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        displayManager = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        session = new RemoteSession(this);
        session.setCallback(new SessionCallback());

        buildUi();
        loadConfig();
        applyIntentExtras();

        dumpDisplays();
        probeNative();
        updateSecondaryDisplayState();

        displayManager.registerDisplayListener(this, null);
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101014);

        // 配置区：连接后自动隐藏，把空间让给触控板与输入面板
        configSection = new LinearLayout(this);
        configSection.setOrientation(LinearLayout.VERTICAL);
        configSection.setPadding(dp(16), dp(8), dp(16), dp(8));

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(0xFF44DD88);
        statusView.setText("就绪");

        protocolSpinner = new Spinner(this);
        ArrayAdapter<String> protocolAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item,
                new String[]{"Windows（RDP）", "macOS（VNC）"});
        protocolAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        protocolSpinner.setAdapter(protocolAdapter);
        protocolSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                       int position, long id) {
                ConnectionConfig.Protocol next = position == 1
                        ? ConnectionConfig.Protocol.VNC
                        : ConnectionConfig.Protocol.RDP;
                applyProtocolDefaults(next);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        hostInput = field("主机地址（VPN 内网 IP 或域名）", false);
        portInput = field("端口", false);
        userInput = field("用户名", false);
        passInput = field("密码（仅本次连接使用，不保存）", true);

        sensLabel = new TextView(this);
        sensLabel.setTextSize(12);
        sensLabel.setText(String.format(Locale.US, "灵敏度 %.1fx", sensitivity));

        sensBar = new SeekBar(this);
        sensBar.setMax(35);
        sensBar.setProgress(sensToProgress(sensitivity));
        sensBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                sensitivity = 0.5f + progress * 0.1f;
                sensLabel.setText(String.format(Locale.US, "灵敏度 %.1fx", sensitivity));
                if (padView != null) padView.setSensitivity(sensitivity);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });

        connectButton = new Button(this);
        connectButton.setText("连接远程桌面");
        connectButton.setOnClickListener(v -> startConnection());

        disconnectButton = new Button(this);
        disconnectButton.setText("断开");
        disconnectButton.setOnClickListener(v -> stopConnection("已断开"));

        configSection.addView(protocolSpinner);
        configSection.addView(hostInput);
        configSection.addView(portInput);
        configSection.addView(userInput);
        configSection.addView(passInput);
        configSection.addView(sensLabel);
        configSection.addView(sensBar);
        configSection.addView(connectButton);
        configSection.addView(disconnectButton);

        statusView.setPadding(dp(16), dp(8), dp(16), dp(4));
        root.addView(statusView);

        configScroller = new ScrollView(this);
        configScroller.addView(configSection);
        configParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(configScroller, configParams);

        // 触控板
        padView = new TouchPadView(this, padHost);
        padView.setSensitivity(sensitivity);
        padParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(padView, padParams);

        // 输入面板（默认隐藏）
        inputPanel = new InputPanelView(this, inputHost);
        panelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.5f);
        inputPanel.setVisibility(View.GONE);
        root.addView(inputPanel, panelParams);

        // 底部操作条
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setPadding(dp(8), dp(4), dp(8), dp(8));

        keyboardToggle = new Button(this);
        keyboardToggle.setText("键盘");
        keyboardToggle.setAllCaps(false);
        keyboardToggle.setEnabled(false);
        keyboardToggle.setOnClickListener(v ->
                setInputPanelVisible(inputPanel.getVisibility() != View.VISIBLE));

        Button leftClick = new Button(this);
        leftClick.setText("左键");
        leftClick.setAllCaps(false);
        leftClick.setOnClickListener(v -> clickButton(LibFreeRDP.PTRFLAGS_LBUTTON));

        Button rightClick = new Button(this);
        rightClick.setText("右键");
        rightClick.setAllCaps(false);
        rightClick.setOnClickListener(v -> clickButton(LibFreeRDP.PTRFLAGS_RBUTTON));

        bottomBar.addView(keyboardToggle,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bottomBar.addView(leftClick,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bottomBar.addView(rightClick,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bottomBar);

        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, top, 0, bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();

        applyLayoutForState(RemoteSession.State.IDLE);
    }

    /** 按会话状态决定配置区与触控板的可见性。 */
    private void applyLayoutForState(RemoteSession.State state) {
        boolean idle = state == RemoteSession.State.IDLE;
        // 按钮可用性也随状态刷新，避免初始状态下「断开」可点
        if (connectButton != null) connectButton.setEnabled(idle);
        if (disconnectButton != null) disconnectButton.setEnabled(!idle);
        if (passInput != null) passInput.setEnabled(idle);
        configScroller.setVisibility(idle ? View.VISIBLE : View.GONE);
        // 未连接时触控板没有意义，把空间留给配置
        padView.setVisibility(idle ? View.GONE : View.VISIBLE);
        keyboardToggle.setEnabled(!idle);
        if (idle && inputPanel.getVisibility() == View.VISIBLE) {
            setInputPanelVisible(false);
        }
        applyPanelWeights();
    }

    private void setInputPanelVisible(boolean visible) {
        if (inputPanel == null) return;
        inputPanel.setVisibility(visible ? View.VISIBLE : View.GONE);
        keyboardToggle.setSelected(visible);
        keyboardToggle.setText(visible ? "收起键盘" : "键盘");
        if (visible) {
            inputPanel.focusBuffer();
        } else {
            inputPanel.onPanelHidden();
        }
        applyPanelWeights();
    }

    /** 面板打开时触控板约占 40%、面板约占 60%；关闭时触控板占满。 */
    private void applyPanelWeights() {
        boolean panelVisible = inputPanel != null && inputPanel.getVisibility() == View.VISIBLE;
        padParams.weight = 1f;
        panelParams.weight = 1.5f;
        padParams.height = 0;
        panelParams.height = 0;
        if (padView != null) padView.setLayoutParams(padParams);
        if (inputPanel != null) inputPanel.setLayoutParams(panelParams);
        Log.d(TAG, "panel visible=" + panelVisible);
    }

    private EditText field(String hint, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(14);
        if (password) {
            e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        return e;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int sensToProgress(float s) {
        return Math.max(0, Math.min(35, Math.round((s - 0.5f) * 10f)));
    }

    private ConnectionConfig.Protocol currentProtocol() {
        return protocolSpinner != null && protocolSpinner.getSelectedItemPosition() == 1
                ? ConnectionConfig.Protocol.VNC
                : ConnectionConfig.Protocol.RDP;
    }

    /** 切换协议时同步端口默认值；只覆盖仍处于默认端口的场景。 */
    private void applyProtocolDefaults(ConnectionConfig.Protocol protocol) {
        String port = portInput.getText().toString().trim();
        int target = ConnectionConfig.defaultPort(protocol);
        if (port.isEmpty() || port.equals("3389") || port.equals("5900")) {
            portInput.setText(String.valueOf(target));
        }
    }

    private void loadConfig() {
        ConnectionConfig.Protocol saved = AppConfig.protocol(this);
        protocolSpinner.setSelection(saved == ConnectionConfig.Protocol.VNC ? 1 : 0, false);
        hostInput.setText(AppConfig.host(this));
        portInput.setText(String.valueOf(AppConfig.port(this)));
        userInput.setText(AppConfig.user(this));
        sensitivity = AppConfig.sensitivity(this);
        sensBar.setProgress(sensToProgress(sensitivity));
        sensLabel.setText(String.format(Locale.US, "灵敏度 %.1fx", sensitivity));
        padView.setSensitivity(sensitivity);
    }

    private void saveConfig() {
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            port = 3389;
        }
        AppConfig.save(this, currentProtocol(), hostInput.getText().toString().trim(), port,
                userInput.getText().toString().trim(), sensitivity);
    }

    /** 调试用：am start ... --es host 1.2.3.4 --ez allowheadless true */
    private void applyIntentExtras() {
        Intent intent = getIntent();
        if (intent == null) return;
        String host = intent.getStringExtra("host");
        String port = intent.getStringExtra("port");
        String user = intent.getStringExtra("user");
        if (host != null) hostInput.setText(host);
        if (port != null) portInput.setText(port);
        if (user != null) userInput.setText(user);
        allowHeadless = DEBUG_ALLOW_HEADLESS && intent.getBooleanExtra("allowheadless", false);
    }

    // ------------------------------------------------------------- 显示

    private Display findSecondaryDisplay() {
        for (Display d : displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        for (Display d : displayManager.getDisplays()) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        return null;
    }

    private void dumpDisplays() {
        for (Display d : displayManager.getDisplays()) {
            android.util.DisplayMetrics m = new android.util.DisplayMetrics();
            d.getMetrics(m);
            Log.i(TAG, "display #" + d.getDisplayId() + " \"" + d.getName() + "\" "
                    + m.widthPixels + "x" + m.heightPixels + " " + m.densityDpi + "dpi"
                    + " presentation=" + ((d.getFlags() & Display.FLAG_PRESENTATION) != 0));
        }
    }

    private void probeNative() {
        try {
            String ver = LibFreeRDP.freerdp_get_version();
            boolean h264 = LibFreeRDP.freerdp_has_h264();
            Log.i(TAG, "native OK: freerdp=" + ver + " h264=" + h264);
            setStatus("FreeRDP " + ver + (h264 ? "" : "（无 H.264）"));
        } catch (Throwable t) {
            Log.e(TAG, "native load FAILED", t);
            setStatus("原生库加载失败：" + t);
        }
    }

    private void updateSecondaryDisplayState() {
        Display d = findSecondaryDisplay();
        if (d == null) {
            secondaryDisplayId = Display.INVALID_DISPLAY;
            if (!allowHeadless) setStatus("未检测到外接屏幕，请先连接 AR 眼镜或显示器");
        } else {
            secondaryDisplayId = d.getDisplayId();
            Log.i(TAG, "secondary display id=" + secondaryDisplayId);
        }
    }

    // ------------------------------------------------------------- 连接

    private void startConnection() {
        if (session.getState() != RemoteSession.State.IDLE) {
            setStatus("已在连接中或已连接");
            return;
        }
        updateSecondaryDisplayState();

        String host = hostInput.getText().toString().trim();
        String user = userInput.getText().toString().trim();
        String pass = passInput.getText().toString();

        ConnectionConfig.Protocol protocol = currentProtocol();
        // VNC 经典认证只用密码，不强制用户名
        if (host.isEmpty() || (user.isEmpty() && protocol == ConnectionConfig.Protocol.RDP)) {
            setStatus(protocol == ConnectionConfig.Protocol.RDP
                    ? "请填写主机地址和用户名"
                    : "请填写主机地址");
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            setStatus("端口格式不正确");
            return;
        }

        Display target = findSecondaryDisplay();
        if (target == null && !allowHeadless) {
            setStatus("外接屏已断开，无法建立会话");
            return;
        }

        presentation = target == null ? null
                : new DesktopPresentation(this, target, session);
        if (presentation != null) {
            try {
                presentation.show();
            } catch (Throwable t) {
                Log.e(TAG, "presentation show failed", t);
                presentation = null;
                setStatus("无法在外接屏上创建画面：" + t.getMessage());
                return;
            }
        }

        saveConfig();
        session.connect(new ConnectionConfig(protocol, host, port, user, pass));
    }

    private void stopConnection(String reason) {
        releasePointerCapture();
        DesktopPresentation p = presentation;
        presentation = null;
        if (p != null) {
            try {
                p.dismiss();
            } catch (Throwable ignored) {
            }
        }
        passInput.setText("");   // 密码不留在内存/界面
        setStatus(reason);
        new Thread(session::disconnect, "rdp-stop").start();
    }

    private void releasePointerCapture() {
        try {
            if (padView != null && padView.hasPointerCapture()) {
                padView.releasePointerCapture();
            }
        } catch (Throwable ignored) {
        }
    }

    private void clickButton(int flag) {
        if (!session.acceptsInput()) return;
        session.button(flag, true);
        session.button(flag, false);
        if (presentation != null) presentation.pulseCursor();
    }

    private void setStatus(String s) {
        statusView.setText(s);
        Log.i(TAG, "status: " + s);
    }

    private void hideImeAndDropFocus() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                focus.clearFocus();
            }
            if (padView != null) {
                boolean ok = padView.requestFocus();
                Log.i(TAG, "padView.requestFocus() = " + ok
                        + ", currentFocus=" + getCurrentFocus());
                // 有时首次 requestFocus 会失败（窗口焦点尚未稳定），延迟再试一次
                padView.postDelayed(() -> {
                    boolean retry = padView.requestFocus();
                    Log.i(TAG, "padView.requestFocus() retry = " + retry
                            + ", currentFocus=" + getCurrentFocus());
                }, 500);
            }
        } catch (Throwable t) {
            Log.w(TAG, "hideIme failed", t);
        }
    }

    // ------------------------------------------------------- 会话回调

    private class SessionCallback implements RemoteSession.Callback {

        @Override
        public void onStateChanged(RemoteSession.State state) {
            applyLayoutForState(state);
            if (inputPanel != null) inputPanel.onSessionStateChanged(state);
            boolean idle = state == RemoteSession.State.IDLE;
            connectButton.setEnabled(idle);
            disconnectButton.setEnabled(!idle);
            passInput.setEnabled(idle);
            hostInput.setEnabled(idle);
            portInput.setEnabled(idle);
            userInput.setEnabled(idle);
        }

        @Override
        public void onStatus(String text) {
            setStatus(text);
        }

        @Override
        public void onConnected(int width, int height) {
            setStatus("已连接 " + width + "x" + height + "，触控板可用");
            hideImeAndDropFocus();
            padView.resetPointer(width, height);
            if (presentation != null) presentation.refreshCursor();
            try {
                padView.requestPointerCapture();
                Log.i(TAG, "pointer capture requested");
            } catch (Throwable t) {
                Log.w(TAG, "requestPointerCapture failed", t);
            }
        }

        @Override
        public void onSessionEnded(String reason) {
            if (inputPanel != null) inputPanel.onSessionEnded();
            releasePointerCapture();
            DesktopPresentation p = presentation;
            presentation = null;
            if (p != null) {
                try {
                    p.dismiss();
                } catch (Throwable ignored) {
                }
            }
            setStatus(reason);
        }

        @Override
        public void onFrameDirty(int x, int y, int width, int height) {
            if (presentation != null) presentation.refreshRect(x, y, width, height);
        }
    }

    // ------------------------------------------------------- 显示事件

    @Override
    public void onDisplayAdded(int displayId) {
        Log.i(TAG, "onDisplayAdded " + displayId);
        dumpDisplays();
        updateSecondaryDisplayState();
    }

    @Override
    public void onDisplayRemoved(int displayId) {
        Log.i(TAG, "onDisplayRemoved " + displayId);
        if (displayId == secondaryDisplayId) {
            secondaryDisplayId = Display.INVALID_DISPLAY;
            if (session.getState() != RemoteSession.State.IDLE) {
                stopConnection("外接屏已断开，会话已结束");
            } else {
                setStatus("外接屏已断开");
            }
        }
        dumpDisplays();
    }

    @Override
    public void onDisplayChanged(int displayId) {
        Log.i(TAG, "onDisplayChanged " + displayId);
    }

    // --------------------------------------------------------- 实体键盘

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // 连接期间所有实体按键一律转发给远程桌面。
        // 不能判断焦点是否为 EditText —— 连接后焦点常常仍停在密码框上。
        // 输入面板打开且编辑框持焦时，实体键盘用于本地编辑（更符合直觉）；
        // 其余情况一律转发给远程桌面。
        boolean editingLocally = inputPanel != null
                && inputPanel.getVisibility() == View.VISIBLE
                && inputPanel.hasEditFocus();
        if (!editingLocally && session.acceptsInput()) {
            int action = event.getAction();
            if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
                session.sendKey(event.getKeyCode(), action == KeyEvent.ACTION_DOWN);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        displayManager.unregisterDisplayListener(this);
        releasePointerCapture();
        if (inputPanel != null) inputPanel.releaseModifiers();
        if (presentation != null) {
            try {
                presentation.dismiss();
            } catch (Throwable ignored) {
            }
            presentation = null;
        }
        new Thread(session::disconnect, "rdp-destroy").start();
        super.onDestroy();
    }
}
