package com.github.lizhiwei88.feign.mock.plugin.network;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.execution.process.ProcessHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * JMX URL 持有器
 *
 * <p>核心职责：
 * <ol>
 *   <li>由 {@code ProjectRunListener} 的 {@code ProcessListener.onTextAvailable} 捕获 stdout 协议行后调用 {@link #setUrl}</li>
 *   <li>支持注册监听器，URL 就绪时通知 {@link FeignMockRuntimeManager} 建立连接</li>
 *   <li>进程结束时调用 {@link #clear()} 清理状态</li>
 * </ol>
 * </p>
 *
 * <p>线程安全保证：
 * <ul>
 *   <li>{@link #setUrl} 和 {@link #setUrlReadyListener} 均 synchronized，保证原子性</li>
 *   <li>避免 "setUrl 设置 URL → 检查 listener" 和 "setUrlReadyListener 设置 listener → 检查 URL"
 *       之间的交叉执行导致 double-fire 或 miss-event</li>
 *   <li>典型场景：ProcessListener 线程调用 setUrl，FeignMockRuntimeManager 后台线程调用 setUrlReadyListener</li>
 * </ul>
 * </p>
 *
 * @author lizhiwei
 */
@Service(Service.Level.PROJECT)
public final class JmxUrlHolder {

    private static final Logger log = Logger.getInstance(JmxUrlHolder.class);

    /** 协议前缀，与 agent 端 StdoutProtocol.PREFIX 保持一致 */
    public static final String PROTOCOL_PREFIX = "FEIGN_MOCK_JMX=";

    private final Project project;

    /** 当前持有的 JMX URL，null 表示未就绪 */
    private volatile String url;

    /** URL 就绪监听器，由 FeignMockRuntimeManager 注册 */
    private volatile Consumer<String> urlReadyListener;

    /** 输出 JMX URL 的进程句柄，用于区分 Spring Boot 应用进程和其他进程（如 HTTP Client） */
    private volatile ProcessHandler trackedProcessHandler;

    public JmxUrlHolder(Project project) {
        this.project = project;
    }

    public static JmxUrlHolder getInstance(@NotNull Project project) {
        return project.getService(JmxUrlHolder.class);
    }

    /**
     * 设置 JMX URL，并触发监听器
     *
     * <p>关键点：
     * <ul>
     *   <li>synchronized 与 {@link #setUrlReadyListener} 互斥，避免竞态</li>
     *   <li>仅在 URL 从 null 变为非 null 时触发监听器，避免重复触发</li>
     * </ul>
     * </p>
     */
    public synchronized void setUrl(@NotNull String url) {
        String old = this.url;
        this.url = url;
        log.info("JMX URL received: " + url);
        if (old == null && urlReadyListener != null) {
            urlReadyListener.accept(url);
        }
    }

    @Nullable
    public String getUrl() {
        return url;
    }

    /**
     * 注册 URL 就绪监听器
     *
     * <p>关键点：
     * <ul>
     *   <li>synchronized 与 {@link #setUrl} 互斥，避免竞态</li>
     *   <li>若 URL 已就绪，立即触发；否则等待 {@link #setUrl} 触发</li>
     *   <li>保证监听器恰好被触发一次：不会 double-fire，不会 miss-event</li>
     * </ul>
     * </p>
     *
     * @param listener URL 就绪回调
     */
    public synchronized void setUrlReadyListener(@NotNull Consumer<String> listener) {
        this.urlReadyListener = listener;
        if (url != null) {
            listener.accept(url);
        }
    }

    /**
     * 清理状态
     *
     * <p>由 {@code FeignMockRuntimeManager.stopMonitoring()} 调用。</p>
     */
    public synchronized void clear() {
        this.url = null;
        this.urlReadyListener = null;
        this.trackedProcessHandler = null;
        log.info("JMX URL cleared");
    }

    /**
     * 设置被跟踪的进程句柄（输出 JMX URL 的 Spring Boot 应用进程）
     *
     * <p>由 {@code ProjectRunListener} 在捕获到 JMX URL 时调用，
     * 用于在 {@code processTerminated} 时区分目标进程和其他进程。</p>
     */
    public void setTrackedProcessHandler(ProcessHandler handler) {
        this.trackedProcessHandler = handler;
    }

    /**
     * 获取被跟踪的进程句柄
     *
     * @return 输出 JMX URL 的进程句柄，或 null 表示未设置
     */
    @Nullable
    public ProcessHandler getTrackedProcessHandler() {
        return trackedProcessHandler;
    }

    /**
     * 从 stdout 文本行中解析 JMX URL
     *
     * <p>在完整行中查找 {@link #PROTOCOL_PREFIX}，提取该行中前缀之后的全部内容作为 URL。
     * 调用方负责保证传入的是完整行（通过行缓冲切分）。</p>
     *
     * @param line stdout 的一个完整行
     * @return 解析到的 URL，或 null 表示该行不包含协议前缀
     */
    @Nullable
    public static String parseJmxUrl(@NotNull String line) {
        int idx = line.indexOf(PROTOCOL_PREFIX);
        if (idx < 0) return null;
        String after = line.substring(idx + PROTOCOL_PREFIX.length());
        // 去除行尾可能残留的 \r
        String url = after.trim();
        return url.isEmpty() ? null : url;
    }
}
