package com.example.rdp;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 本地连接配置。
 *
 * 只持久化非敏感项：主机、端口、用户名、灵敏度。
 * 密码永不落盘，仅在本次会话期间驻留内存（见 RemoteSession）。
 */
final class AppConfig {

    private static final String PREFS = "remote_desk";
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_USER = "user";
    private static final String KEY_SENSITIVITY = "sensitivity";
    private static final String KEY_PROTOCOL = "protocol";

    private AppConfig() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String host(Context ctx) {
        return prefs(ctx).getString(KEY_HOST, "");
    }

    static int port(Context ctx) {
        return prefs(ctx).getInt(KEY_PORT, 3389);
    }

    static String user(Context ctx) {
        return prefs(ctx).getString(KEY_USER, "");
    }

    /** 协议类型；旧配置没有该字段时按 RDP 处理，升级不失效。 */
    static ConnectionConfig.Protocol protocol(Context ctx) {
        String name = prefs(ctx).getString(KEY_PROTOCOL, ConnectionConfig.Protocol.RDP.name());
        try {
            return ConnectionConfig.Protocol.valueOf(name);
        } catch (IllegalArgumentException e) {
            return ConnectionConfig.Protocol.RDP;
        }
    }

    static float sensitivity(Context ctx) {
        return prefs(ctx).getFloat(KEY_SENSITIVITY, 1.8f);
    }

    static void save(Context ctx, ConnectionConfig.Protocol protocol, String host, int port,
                     String user, float sensitivity) {
        prefs(ctx).edit()
                .putString(KEY_PROTOCOL, protocol.name())
                .putString(KEY_HOST, host)
                .putInt(KEY_PORT, port)
                .putString(KEY_USER, user)
                .putFloat(KEY_SENSITIVITY, sensitivity)
                .apply();
    }
}
