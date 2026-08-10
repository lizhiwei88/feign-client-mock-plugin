package com.github.lizhiwei88.feign.mock.plugin.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.github.lizhiwei88.feign.mock.plugin.notifications.NotificationUtil;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.management.JMX;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;

/**
 * JMX Agent 客户端
 *
 * <p>关键点：
 * <ol>
 *   <li>使用 {@link JMXConnector} 长连接，一次建立多次调用，比 HTTP 短连接高效</li>
 *   <li>端口由 Agent 通过 stdout 协议动态输出，{@link JmxUrlHolder} 持有</li>
 *   <li><b>所有 JMX 调用通过 {@link #callWithTimeout} 包装超时</b>，
 *       防止目标 JVM 被断点挂起时 RMI 调用无限阻塞导致 IDE 卡死</li>
 *   <li>进程结束时由 {@code ProjectRunListener.processTerminated} 调用 {@link #close()}</li>
 * </ol>
 * </p>
 *
 * <p><b>超时机制设计</b>：
 * <ul>
 *   <li>使用守护线程线程池执行 JMX 调用，主线程通过 {@link Future#get(long, TimeUnit)} 等待</li>
 *   <li><b>超时不关闭连接</b>：目标 JVM 可能只是暂时忙（断点暂停、GC、Spring 启动），
 *       断开连接会导致后续所有调用失败。守护线程上的 RMI 调用会在 JVM 恢复后自然完成</li>
 *   <li>仅在真正的通信异常（IOException 等）时关闭失效连接</li>
 * </ul>
 * </p>
 *
 * @author lizhiwei
 */
@Service(Service.Level.PROJECT)
public final class JmxAgentClient {

    private static final Logger log = Logger.getInstance(JmxAgentClient.class);

    private static final String OBJECT_NAME = "com.github.lizhiwei88.feign.mock:type=MockRegistry";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** JMX 调用超时时间（毫秒）。正常 < 10ms，10s 足够覆盖断点暂停、GC、Spring 启动等场景 */
    private static final long JMX_CALL_TIMEOUT_MS = 10000L;

    /** JMX 专用线程池：守护线程，进程退出时自动终止 */
    private static final ExecutorService JMX_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "FeignMock-JMX-Call");
        t.setDaemon(true);
        return t;
    });

    private final Project project;

    private volatile JMXConnector connector;
    private volatile MockRegistryMBeanProxy proxy;

    /**
     * Mock 请求 payload，与 Agent 端 {@code MockDataHolder} 格式一致。
     *
     * <p>格式：{@code {"methodSignature":"...", "json":"..."}}</p>
     */
    private static class MockPayload {
        final String methodSignature;
        final String json;

        MockPayload(String methodSignature, String json) {
            this.methodSignature = methodSignature;
            this.json = json;
        }
    }

    public JmxAgentClient(Project project) {
        this.project = project;
    }

    public static JmxAgentClient getInstance(@NotNull Project project) {
        return project.getService(JmxAgentClient.class);
    }

    /**
     * 根据 JMX URL 建立连接
     *
     * <p>关键点：
     * <ul>
     *   <li>若已有连接，先关闭旧连接再建立新连接</li>
     *   <li>本地连接关闭认证，避免 credentials 复杂度</li>
     * </ul>
     * </p>
     *
     * @param jmxUrl JMX 服务 URL
     * @return true 表示连接成功
     */
    public synchronized boolean connect(@NotNull String jmxUrl) {
        close();
        try {
            JMXServiceURL url = new JMXServiceURL(jmxUrl);
            Map<String, Object> env = new HashMap<>();
            // 本地连接不使用认证
            env.put(JMXConnector.CREDENTIALS, new String[]{"", ""});
            // 连接超时配置（毫秒）
            env.put("jmx.remote.x.client.connection.timeout", Long.toString(2000L));
            env.put("jmx.remote.x.request.waiting.timeout", Long.toString(3000L));

            this.connector = JMXConnectorFactory.newJMXConnector(url, env);
            this.connector.connect();

            MBeanServerConnection mbsc = connector.getMBeanServerConnection();
            ObjectName name = new ObjectName(OBJECT_NAME);
            this.proxy = JMX.newMBeanProxy(mbsc, name, MockRegistryMBeanProxy.class);
            log.info("JMX connected: " + jmxUrl);
            return true;
        } catch (Exception e) {
            log.warn("Failed to connect JMX: " + e.getMessage());
            close();
            return false;
        }
    }

    /**
     * 判断是否已连接
     */
    public synchronized boolean isConnected() {
        return connector != null && proxy != null;
    }

    /**
     * ping 对应原 HTTP /ping
     */
    @Nullable
    public String ping() {
        if (!isConnected()) return null;
        return callWithTimeout("ping", () -> proxy.ping());
    }

    /**
     * update 对应原 HTTP /update
     */
    @Nullable
    public String update(String signature, String json) {
        if (!isConnected()) return null;
        String payload = GSON.toJson(new MockPayload(signature, json));
        return callWithTimeout("update", () -> proxy.update(payload));
    }

    /**
     * delete 对应原 HTTP /delete
     */
    @Nullable
    public String delete(String signature) {
        if (!isConnected()) return null;
        String payload = GSON.toJson(new MockPayload(signature, null));
        return callWithTimeout("delete", () -> proxy.delete(payload));
    }

    /**
     * clearAll 对应原 HTTP /clear-all
     */
    @Nullable
    public String clearAll() {
        if (!isConnected()) return null;
        return callWithTimeout("clearAll", () -> proxy.clearAll());
    }

    /**
     * listSignatures 列出所有已 mock 的签名
     */
    @Nullable
    public String listSignatures() {
        if (!isConnected()) return null;
        return callWithTimeout("listSignatures", () -> proxy.listSignatures());
    }

    /**
     * 带超时执行 JMX 调用
     *
     * <p>核心防护机制：
     * <ul>
     *   <li>在守护线程上执行 JMX 调用，主线程通过 {@link Future#get} 等待指定超时</li>
     *   <li><b>超时不关闭连接</b>：目标 JVM 可能只是暂时忙（断点暂停、GC、Spring 启动），
     *       连接本身是好的，断开会导致后续所有调用失败。守护线程上的 RMI 调用
     *       会在目标 JVM 恢复后自然完成，无需干预</li>
     *   <li>仅在真正的通信异常（ExecutionException）时关闭连接</li>
     * </ul>
     * </p>
     *
     * <p><b>为什么需要超时</b>：防止 RMI 调用无限阻塞导致 IDE 线程卡死。
     * 超时返回 null，调用方可以稍后重试。</p>
     *
     * @param operationName 操作名称（用于日志）
     * @param call          JMX 调用
     * @return 调用结果，或 null 表示失败/超时
     */
    @Nullable
    private String callWithTimeout(@NotNull String operationName, @NotNull Callable<String> call) {
        Future<String> future = JMX_EXECUTOR.submit(call);
        try {
            return future.get(JMX_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // 超时不关闭连接：目标 JVM 可能只是暂时忙（断点/GC/启动）
            // 守护线程上的 RMI 调用会在 JVM 恢复后自然完成
            log.warn("JMX " + operationName + " timed out after " + JMX_CALL_TIMEOUT_MS + "ms (agent may be busy or at breakpoint)");
            return null;
        } catch (ExecutionException e) {
            log.warn("JMX " + operationName + " failed: " + e.getCause().getMessage());
            // 真正的通信异常，连接已失效，需要关闭
            handleConnectionFailure();
            return null;
        } catch (InterruptedException e) {
            log.warn("JMX " + operationName + " interrupted");
            future.cancel(true);
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.warn("JMX " + operationName + " failed: " + e.getMessage());
            handleConnectionFailure();
            return null;
        }
    }

    /**
     * 处理连接失败：关闭失效连接，避免后续操作持续使用已断开的 proxy
     */
    private synchronized void handleConnectionFailure() {
        if (connector == null) return;
        log.info("JMX connection appears broken, closing stale connection.");
        close();
        NotificationUtil.showError(project, "Feign Mock connection lost (application still running). Check Agent status or restart application.");
    }

    /**
     * 关闭连接
     *
     * <p>由 {@code ProjectRunListener.processTerminated} 调用，
     * 也可在连接异常时主动调用。</p>
     */
    public synchronized void close() {
        if (connector != null) {
            try {
                connector.close();
                log.info("JMX connection closed");
            } catch (Exception e) {
                // 忽略关闭异常
            } finally {
                connector = null;
                proxy = null;
            }
        }
    }

    /**
     * MBean 代理接口
     *
     * <p>关键点：方法签名与 agent 端 {@code MockRegistryMBean} 一致，
     * 由 {@link javax.management.JMX#newMBeanProxy} 动态实现。</p>
     */
    public interface MockRegistryMBeanProxy {
        String ping();

        String update(String payload);

        String delete(String payload);

        String clearAll();

        String listSignatures();
    }
}
