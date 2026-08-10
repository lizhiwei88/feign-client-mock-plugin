package com.github.lizhiwei88.feign.mock.plugin.common;

/**
 * JMX 连接状态枚举
 *
 * <p>仅表示 JMX 连接维度，与 Mock 开关（{@code mockEnabled}）完全独立。
 * Mock 开关是一个独立的布尔标志，由用户自由切换，持久化在本地。</p>
 *
 * <p>状态流转：
 * <pre>
 *   DISCONNECTED →（应用启动）→ CONNECTING →（成功）→ CONNECTED
 *                                          →（失败）→ CONNECTION_FAILED
 *   CONNECTED →（应用停止）→ DISCONNECTED
 *   CONNECTION_FAILED →（应用停止）→ DISCONNECTED
 *   CONNECTION_FAILED →（重新启动）→ CONNECTING
 * </pre>
 * </p>
 *
 * @author lizhiwei
 * @version 1.2
 * @since 2026/07/31
 */
public enum StartupStatus {

    /** JMX 未连接（初始状态 / 应用停止后） */
    DISCONNECTED("Disconnected"),

    /** JMX 连接中（等待 stdout JMX URL 就绪） */
    CONNECTING("Connecting"),

    /** JMX 连接失败（URL 超时 / 连接拒绝 / ping 失败） */
    CONNECTION_FAILED("Connection Failed"),

    /** JMX 已连接 */
    CONNECTED("Connected");

    private final String description;

    StartupStatus(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /**
     * JMX 是否已连接
     */
    public boolean isJmxConnected() {
        return this == CONNECTED;
    }
}
