package com.example.rdp;

/** 连接目标：协议类型决定端口默认值与协议实现。 */
final class ConnectionConfig {

    enum Protocol {
        RDP,
        VNC
    }

    final Protocol protocol;
    final String host;
    final int port;
    final String user;
    final String password;

    ConnectionConfig(Protocol protocol, String host, int port, String user, String password) {
        this.protocol = protocol;
        this.host = host;
        this.port = port;
        this.user = user;
        this.password = password;
    }

    static int defaultPort(Protocol protocol) {
        return protocol == Protocol.VNC ? 5900 : 3389;
    }
}
