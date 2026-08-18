package com.github.lizhiwei88.feign.mock.plugin.common;

import com.github.lizhiwei88.feign.mock.plugin.network.AgentRequestManager;
import com.github.lizhiwei88.feign.mock.plugin.network.JmxAgentClient;
import com.github.lizhiwei88.feign.mock.plugin.network.JmxUrlHolder;
import com.github.lizhiwei88.feign.mock.plugin.settings.FeignMockData;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 运行时管理器
 *
 * <p>两个完全独立的维度：
 * <ol>
 *   <li><b>JMX 连接状态</b>（{@link StartupStatus}）：由应用生命周期自动驱动
 *     <ul>
 *       <li>{@link #onProcessStarted()} — 应用启动 → 自动连接 JMX</li>
 *       <li>{@link #onProcessTerminated()} — 应用停止 → 自动断开 JMX</li>
 *     </ul>
 *   </li>
 *   <li><b>Mock 开关</b>（{@code mockEnabled}）：用户自由切换的本地布尔标志
 *     <ul>
 *       <li>未启动项目时也可切换（纯本地状态，持久化在内存中）</li>
 *       <li>JMX 连接成功后，根据开关状态决定是否推送 Mock 数据</li>
 *       <li>连接失败时，开关显示为关闭且禁用（视觉覆盖，不改变底层值）</li>
 *       <li>应用停止后，开关恢复到用户的设定值</li>
 *     </ul>
 *   </li>
 * </ol>
 * </p>
 *
 * <p><b>开关行为矩阵</b>：
 * <pre>
 *   连接状态          开关可点击   开关显示      Mock 生效
 *   DISCONNECTED      ✅          用户设定值     ❌（无 JMX）
 *   CONNECTING        ❌          用户设定值     ❌
 *   CONNECTION_FAILED ❌          关闭（灰色）   ❌
 *   CONNECTED         ✅          用户设定值     取决于开关
 * </pre>
 * </p>
 *
 * @author lizhiwei
 * @version 1.4
 * @since 2026/07/31
 */
@Service(Service.Level.PROJECT)
public final class FeignMockRuntimeManager {

    private static final Logger log = Logger.getInstance(FeignMockRuntimeManager.class);

    /** 等待 JMX URL 的最大轮询次数 */
    private static final int MAX_WAIT_ROUNDS = 200;
    /** 每轮等待间隔（毫秒） */
    private static final long WAIT_INTERVAL_MS = 500;

    /** JMX 连接状态 */
    private volatile StartupStatus status = StartupStatus.DISCONNECTED;

    /** 防止重复启动连接任务（onProcessStarted 可能在 EDT 上被快速连续调用） */
    private final AtomicBoolean connecting = new AtomicBoolean(false);

    /** 自动重连轮次计数器（连接失败后静默重试，避免误报） */
    private final AtomicInteger reconnectRounds = new AtomicInteger(0);
    private static final int MAX_RECONNECT_ROUNDS = 2;

    /** Mock 开关（用户本地偏好，独立于 JMX 连接状态） */
    private volatile boolean mockEnabled = true;

    private final Project project;

    /** 状态变更监听器，由 UI 注册 */
    private volatile Consumer<StartupStatus> statusListener;

    public FeignMockRuntimeManager(Project project) {
        this.project = project;
    }

    public static FeignMockRuntimeManager getInstance(@NotNull Project project) {
        return project.getService(FeignMockRuntimeManager.class);
    }

    // ======================== 状态访问 ========================

    public StartupStatus getStatus() {
        return status;
    }

    public boolean isMockEnabled() {
        return mockEnabled;
    }

    public synchronized void setStatus(StartupStatus newStatus) {
        StartupStatus oldStatus = this.status;
        if (newStatus == StartupStatus.CONNECTION_FAILED && oldStatus == StartupStatus.DISCONNECTED) {
            log.info("Skip CONNECTION_FAILED: already DISCONNECTED (process terminated)");
            return;
        }
        if (newStatus == StartupStatus.CONNECTION_FAILED) {
            log.warn("Status: " + oldStatus + " -> " + newStatus, new Throwable("CONNECTION_FAILED stack trace"));
        } else {
            log.info("Status: " + oldStatus + " -> " + newStatus);
        }
        this.status = newStatus;
        notifyStatusListener(newStatus);
    }

    /**
     * 注册状态变更监听器
     *
     * @param listener 状态变更回调（接收连接状态，UI 自行结合 mockEnabled 渲染）
     * @param fireImmediately 是否立即用当前状态触发一次回调
     */
    public void setStatusListener(@NotNull Consumer<StartupStatus> listener, boolean fireImmediately) {
        this.statusListener = listener;
        if (fireImmediately) {
            listener.accept(this.status);
        }
    }

    private void notifyStatusListener(StartupStatus newStatus) {
        Consumer<StartupStatus> listener = this.statusListener;
        if (listener != null) {
            listener.accept(newStatus);
        }
    }

    // ======================== JMX 连接管理（自动，应用生命周期驱动） ========================

    /**
     * 应用启动时调用（由 ProjectRunListener.processStarted 触发）
     *
     * <p>在后台线程中等待 JMX URL 就绪 → 建立 JMX 连接 → ping 验证。
     * 连接成功后根据 {@code mockEnabled} 决定是否推送 Mock 数据。</p>
     */
    public void onProcessStarted() {
       reconnectRounds.set(0);
        if (status == StartupStatus.CONNECTING || status == StartupStatus.CONNECTED) {
            log.info("onProcessStarted: already " + status + ", skip.");
            return;
        }
        if (!connecting.compareAndSet(false, true)) {
            log.info("onProcessStarted: another connect task is starting, skip.");
            return;
        }
       // 清除旧进程的 JMX URL，确保 waitForJmxUrl 等待新进程的 URL
       // 避免 Rerun（Ctrl+F5）时 processStarted 先于 processTerminated 到达导致使用旧 URL
       JmxUrlHolder.getInstance(project).clear();
       JmxAgentClient.getInstance(project).close();
        log.info("onProcessStarted: starting connect task, status=" + status);
        new Task.Backgroundable(project, "Connecting to Feign Mock Agent...", false) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    connectJmx(indicator);
                } finally {
                    connecting.set(false);
                }
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                log.error("JMX connection task failed", error);
                if (status != StartupStatus.CONNECTED && status != StartupStatus.DISCONNECTED) {
                    setStatus(StartupStatus.CONNECTION_FAILED);
                }
                connecting.set(false);
            }
        }.queue();
    }

    /**
     * 应用停止时调用（由 ProjectRunListener.processTerminated 触发）
     *
     * <p>仅断开 JMX 连接和清理 URL。不改变 {@code mockEnabled}，
     * 开关恢复为用户的设定值，下次应用启动后按开关状态自动推送。</p>
     */
    public void onProcessTerminated() {
        log.info("onProcessTerminated: previous status=" + status);
       reconnectRounds.set(0);
        setStatus(StartupStatus.DISCONNECTED);
        connecting.set(false);
        JmxAgentClient.getInstance(project).close();
        JmxUrlHolder.getInstance(project).clear();
    }

   /**
    * Spring Boot 启动完成时调用（由 ProjectRunListener 检测 stdout "Started ... in X seconds" 触发）
    *
    * <p>兜底机制：如果 JMX URL 捕获后连接失败（RMI Server 未就绪），
    * 等 Spring Boot 启动完成后再次尝试连接。此时 RMI Server 必然已就绪，
    * 连接成功率最高。与 {@link #scheduleAutoReconnect} 互补：
    * <ul>
    *   <li>自动重连：固定延迟重试（适用于 Agent 启动慢）</li>
    *   <li>Spring Boot Ready：事件驱动重试（适用于 RMI Server 未就绪）</li>
    * </ul></p>
    */
   public void onSpringBootReady() {
       log.info("onSpringBootReady: Spring Boot started, checking connection. Current status=" + status);
       if (status == StartupStatus.CONNECTED) {
           return;
       }
       if (status == StartupStatus.DISCONNECTED) {
           return;
       }
       if (!connecting.compareAndSet(false, true)) {
           log.info("onSpringBootReady: another connect task is running, will be handled by auto-reconnect");
           return;
       }
       reconnectRounds.set(0);
       new Task.Backgroundable(project, "Connecting to Feign Mock Agent (Spring Boot ready)...", false) {
           @Override
           public void run(@NotNull ProgressIndicator indicator) {
               try {
                   connectJmx(indicator);
               } finally {
                   connecting.set(false);
               }
           }

           @Override
           public void onThrowable(@NotNull Throwable error) {
               log.error("Spring Boot ready connect task failed", error);
               if (status != StartupStatus.CONNECTED && status != StartupStatus.DISCONNECTED) {
                   setStatus(StartupStatus.CONNECTION_FAILED);
               }
               connecting.set(false);
           }
       }.queue();
   }

    /**
     * JMX 连接流程
     */
    private void connectJmx(ProgressIndicator indicator) {
        setStatus(StartupStatus.CONNECTING);
        log.info("Connecting to JMX...");

        // 1. 等待 JMX URL 就绪
        String jmxUrl = waitForJmxUrl(indicator);
        if (jmxUrl == null) {
            log.warn("JMX URL not received within timeout");
            if (status != StartupStatus.DISCONNECTED) {
                setStatus(StartupStatus.CONNECTION_FAILED);
            }
            return;
        }
        log.info("JMX URL received: " + jmxUrl);

        if (status == StartupStatus.DISCONNECTED) {
            return; // 被取消
        }

        // 2. 建立 JMX 连接
       //    重试机制：Agent 输出 stdout URL 时 RMI Server 可能尚未完全就绪，
       //    首次 connect 可能被拒绝，重试给予 RMI Server 启动完成的时间。
        JmxAgentClient client = JmxAgentClient.getInstance(project);
        boolean connected = false;
        for (int attempt = 1; attempt <= 5; attempt++) {
            if (status == StartupStatus.DISCONNECTED) {
                return;
            }
            connected = client.connect(jmxUrl);
            log.info("Connect attempt " + attempt + ", result: " + connected);
            if (connected) {
                break;
            }
            if (attempt < 5) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    setStatus(StartupStatus.DISCONNECTED);
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (!connected) {
           int round = reconnectRounds.incrementAndGet();
           if (round <= MAX_RECONNECT_ROUNDS && status != StartupStatus.DISCONNECTED) {
               log.warn("JMX connection failed, scheduling auto-reconnect round " + round + "/" + MAX_RECONNECT_ROUNDS + " in 5s");
               connecting.set(false);
              scheduleAutoReconnect();
               return;
            }
           reconnectRounds.set(0);
           log.warn("JMX connection failed after all retries and reconnect rounds");
           if (status != StartupStatus.DISCONNECTED) {
               setStatus(StartupStatus.CONNECTION_FAILED);
           }
            return;
        }

        // 3. ping 验证（直接调用 client.ping()，不检查 isExecutionSuspended，
        //    因为初始连接阶段需要验证 JMX 连通性，JMX RMI 线程不受断点影响）
        //    重试机制：Spring Boot 启动期间 JMX 线程可能繁忙，首次 ping 可能超时，
        //    重试给予目标 JVM 恢复的机会，避免误报连接失败。
        String result = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (status == StartupStatus.DISCONNECTED) {
                return;
            }
            result = client.ping();
            log.info("Ping attempt " + attempt + ", result: " + result);
            if ("pong".equals(result)) {
                break;
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    setStatus(StartupStatus.DISCONNECTED);
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (!"pong".equals(result)) {
            log.warn("Ping failed after retries, result: " + result);
            if (status != StartupStatus.DISCONNECTED) {
                setStatus(StartupStatus.CONNECTION_FAILED);
            }
            return;
        }

        log.info("JMX connected and ping succeeded.");
       reconnectRounds.set(0);
        setStatus(StartupStatus.CONNECTED);

        // 4. 根据开关状态决定是否推送 Mock 数据
        if (mockEnabled) {
            log.info("Mock is enabled, pushing config...");
            pushConfig();
        } else {
            log.info("Mock is disabled, skip pushing config.");
        }
    }

    /**
     * 调度延迟自动重连
     *
     * <p>连接失败后不立即报错，等待 5 秒后重试，给予 RMI Server 充分启动时间。
     * 重连成功后静默设为 CONNECTED 并推送 Mock 数据，用户无感知。
     * 所有重连轮次耗尽后才设置 CONNECTION_FAILED 触发错误通知。</p>
     */
    private void scheduleAutoReconnect() {
        new Task.Backgroundable(project, "Reconnecting to Feign Mock Agent...", false) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    return;
                }
                if (status == StartupStatus.DISCONNECTED) {
                    return;
                }
                if (!connecting.compareAndSet(false, true)) {
                    return;
                }
                try {
                    JmxAgentClient client = JmxAgentClient.getInstance(project);
                    boolean connected = false;
                    for (int attempt = 1; attempt <= 5; attempt++) {
                        if (status == StartupStatus.DISCONNECTED) {
                            return;
                        }
                        String currentUrl = JmxUrlHolder.getInstance(project).getUrl();
                        if (currentUrl == null) {
                            log.warn("No JMX URL available for reconnect");
                            break;
                        }
                        connected = client.connect(currentUrl);
                        log.info("Reconnect attempt " + attempt + ", result: " + connected);
                        if (connected) {
                            break;
                        }
                        if (attempt < 5) {
                            try {
                                Thread.sleep(2000);
                            } catch (InterruptedException e) {
                                setStatus(StartupStatus.DISCONNECTED);
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    }
                    if (connected) {
                        String pingResult = client.ping();
                        log.info("Reconnect ping result: " + pingResult);
                        if ("pong".equals(pingResult)) {
                            reconnectRounds.set(0);
                            log.info("Auto-reconnect succeeded.");
                            setStatus(StartupStatus.CONNECTED);
                            if (mockEnabled) {
                                pushConfig();
                            }
                            return;
                        }
                    }
                    int round = reconnectRounds.incrementAndGet();
                    if (round <= MAX_RECONNECT_ROUNDS && status != StartupStatus.DISCONNECTED) {
                        log.warn("Auto-reconnect failed, scheduling round " + round + "/" + MAX_RECONNECT_ROUNDS);
                        connecting.set(false);
                        scheduleAutoReconnect();
                    } else {
                        reconnectRounds.set(0);
                        log.warn("All reconnect rounds exhausted");
                        if (status != StartupStatus.DISCONNECTED) {
                            setStatus(StartupStatus.CONNECTION_FAILED);
                        }
                    }
                } finally {
                    connecting.set(false);
                }
            }
        }.queue();
    }

    @Nullable
    private String waitForJmxUrl(ProgressIndicator indicator) {
        JmxUrlHolder holder = JmxUrlHolder.getInstance(project);

        String existingUrl = holder.getUrl();
        if (existingUrl != null) {
            return existingUrl;
        }

        CountDownLatch latch = new CountDownLatch(1);
        String[] urlHolder = new String[1];

        holder.setUrlReadyListener(url -> {
            urlHolder[0] = url;
            latch.countDown();
        });

        for (int i = 0; i < MAX_WAIT_ROUNDS; i++) {
            if (indicator != null && indicator.isCanceled()) {
                setStatus(StartupStatus.DISCONNECTED);
                return null;
            }
            if (status == StartupStatus.DISCONNECTED) {
                return null;
            }

            try {
                if (latch.await(WAIT_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    return urlHolder[0];
                }
            } catch (InterruptedException e) {
                setStatus(StartupStatus.DISCONNECTED);
                Thread.currentThread().interrupt();
                return null;
            }
        }

        return null;
    }

    // ======================== Mock 开关管理（手动，用户按钮驱动） ========================

    /**
     * 切换 Mock 开关
     *
     * <p>用户随时可调用（即使 JMX 未连接），仅改变本地标志。
     * 如果 JMX 已连接，同步推送/清除 Agent 端数据。</p>
     *
     * @param enabled true=开启，false=关闭
     */
    public void setMockEnabled(boolean enabled) {
        boolean oldValue = this.mockEnabled;
        this.mockEnabled = enabled;

        if (oldValue == enabled) {
            return; // 无变化
        }

        log.info("Mock toggle changed: " + enabled + " (JMX status: " + status + ")");

        // 仅在 JMX 已连接时同步到 Agent
        if (status.isJmxConnected()) {
            if (enabled) {
                // 开启 → 推送全量 Mock 数据
                new Task.Backgroundable(project, "Enabling Feign Mock...", true) {
                    @Override
                    public void run(@NotNull ProgressIndicator indicator) {
                        pushConfig();
                    }
                }.queue();
            } else {
                // 关闭 → 清除 Agent 端所有 Mock 数据
                new Task.Backgroundable(project, "Disabling Feign Mock...", true) {
                    @Override
                    public void run(@NotNull ProgressIndicator indicator) {
                        try {
                            String result = AgentRequestManager.sendClearAll(project);
                            if (AgentRequestManager.STATUS_SUSPENDED.equals(result)) {
                                log.info("Execution suspended, mock data will be cleared on process termination.");
                            } else {
                                log.info("Agent mock data cleared: " + result);
                            }
                        } catch (Exception e) {
                            log.warn("Failed to clear agent mock data: " + e.getMessage());
                        }
                    }
                }.queue();
            }
        }

        // 通知 UI 更新（开关状态变化也需要刷新按钮显示）
        notifyStatusListener(status);
    }

    // ======================== 配置推送 ========================

    private void pushConfig() {
        FeignMockData feignMockData = FeignMockData.getInstance(project);
        if (feignMockData == null) return;

        feignMockData.getAll().forEach((signature, json) -> {
            if (json == null || json.isBlank()) {
                return;
            }
           log.debug("Pushing mock config: " + signature);
            String result = AgentRequestManager.sendUpdate(project, signature, json);
           log.debug("Push result: " + result);
        });
    }

    /**
     * 推送单条 Mock 配置到 Agent（由 UI 编辑器保存时调用）
     *
     * <p>仅在 Mock 已开启且 JMX 已连接时才推送。</p>
     */
    public void pushSingleConfig(String signature, String json) {
        if (!mockEnabled || !status.isJmxConnected()) {
            return;
        }
        AgentRequestManager.sendUpdate(project, signature, json);
    }

    /**
     * 删除单条 Mock 配置（由 UI 删除操作时调用）
     */
    public void removeSingleConfig(String signature) {
        if (!mockEnabled || !status.isJmxConnected()) {
            return;
        }
        AgentRequestManager.sendClear(project, signature);
    }
}
