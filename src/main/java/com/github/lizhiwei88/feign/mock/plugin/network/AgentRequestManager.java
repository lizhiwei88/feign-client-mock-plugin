package com.github.lizhiwei88.feign.mock.plugin.network;

import com.github.lizhiwei88.feign.mock.plugin.settings.FeignMockData;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agent 请求管理器，负责通过 JMX 与 Agent 交互，并处理断点感知。
 *
 * <p>关键职责：
 * <ol>
 *   <li>通过 {@link JmxAgentClient} 发送 update/delete/ping 请求</li>
 *   <li>检测断点挂起状态，挂起时延迟请求到恢复后回放</li>
 *   <li>发送前对 Mock JSON 做压缩校验，确保格式正确</li>
 * </ol>
 * </p>
 *
 * @author lizhiwei
 * @version 1.2
 * @since 2026/01/15
 */
public class AgentRequestManager {
    private static final Logger log = Logger.getInstance(AgentRequestManager.class);

    /** 用于 JSON 压缩的 Gson 实例（不带 pretty printing） */
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

    // Prevent instantiation
    private AgentRequestManager() {}

    public static final String STATUS_SUSPENDED = "Suspended";

    // Store signatures that need to be updated after resume
    private static final Set<String> pendingSignatures = ConcurrentHashMap.newKeySet();

    public static String sendUpdate(Project project, String signature, String json) {
        if (isExecutionSuspended(project)) {
            log.warn("Target application is suspended. Update request deferred for: " + signature);
            pendingSignatures.add(signature);
            return STATUS_SUSPENDED;
        }
        JmxAgentClient client = JmxAgentClient.getInstance(project);
        if (!client.isConnected()) {
            return "Agent not connected.";
        }
        // 发送前压缩 JSON，去除多余空白和换行
        String compactedJson = compactJson(json);
        if (compactedJson == null) {
            return "Error: Invalid JSON";
        }
        String result = client.update(signature, compactedJson);
        return result != null ? result : "Error: JMX update failed";
    }

    public static String sendClear(Project project, String signature) {
        if (isExecutionSuspended(project)) {
            log.warn("Target application is suspended. Clear request deferred for: " + signature);
            pendingSignatures.add(signature);
            return STATUS_SUSPENDED;
        }
        JmxAgentClient client = JmxAgentClient.getInstance(project);
        if (!client.isConnected()) {
            return "Agent not connected.";
        }
        String result = client.delete(signature);
        return result != null ? result : "Error: JMX delete failed";
    }

    public static String sendPing(Project project) {
        if (isExecutionSuspended(project)) {
            return STATUS_SUSPENDED;
        }
        JmxAgentClient client = JmxAgentClient.getInstance(project);
        if (!client.isConnected()) {
            return null;
        }
        return client.ping();
    }

    /**
     * 清除 Agent 端所有 Mock 数据
     *
     * <p>在停止监控时调用，让 Feign 调用走实际请求而非 Mock 返回。
     * 检查断点挂起状态：如果目标 JVM 被断点挂起，JMX 调用会阻塞，
     * 此时跳过清除（进程终止后 Agent 端数据自然消失）。</p>
     *
     * @param project 当前项目
     * @return 操作结果字符串
     */
    public static String sendClearAll(Project project) {
        if (isExecutionSuspended(project)) {
            log.info("Execution suspended, skipping clearAll (JMX call would block at breakpoint).");
            return STATUS_SUSPENDED;
        }
        JmxAgentClient client = JmxAgentClient.getInstance(project);
        if (!client.isConnected()) {
            return "Agent not connected.";
        }
        String result = client.clearAll();
        return result != null ? result : "Error: JMX clearAll failed";
    }

    /**
     * 检查目标应用是否处于断点挂起状态
     *
     * <p>供 {@link FeignMockRuntimeManager} 等外部调用方使用，
     * 在执行 JMX 调用前判断是否可能阻塞。</p>
     *
     * @param project 当前项目
     * @return true 表示有 Debug Session 处于 paused 状态
     */
    public static boolean isSuspended(Project project) {
        return isExecutionSuspended(project);
    }

    /**
     * 压缩 JSON 字符串
     *
     * <p>将用户输入的 JSON（可能包含缩进、换行、多余空格）解析后重新序列化为紧凑格式。
     * 这样做的好处：
     * <ul>
     *   <li>去除换行符，避免 Agent 端解析异常</li>
     *   <li>验证 JSON 格式合法性，提前发现问题</li>
     *   <li>减少传输数据量</li>
     * </ul>
     * </p>
     *
     * @param json 原始 JSON 字符串
     * @return 压缩后的 JSON 字符串，或 null 表示 JSON 格式无效
     */
    private static String compactJson(String json) {
        if (json == null || json.isBlank()) {
            return json;
        }
        try {
            JsonElement element = JsonParser.parseString(json);
            return COMPACT_GSON.toJson(element);
        } catch (Exception e) {
            log.warn("Invalid JSON format, refusing to send: " + e.getMessage());
            // 严格模式：JSON 格式无效时返回 null，由调用方拒绝发送
            // 避免向 Agent 发送无效 JSON 导致 Agent 端解析异常
            return null;
        }
    }

    private static boolean isExecutionSuspended(Project project) {
        if (project == null || project.isDisposed()) return false;

        try {
            XDebuggerManager debuggerManager = XDebuggerManager.getInstance(project);
            if (debuggerManager == null) return false;

            XDebugSession[] sessions = debuggerManager.getDebugSessions();
            for (XDebugSession session : sessions) {
                if (session.isPaused()) {
                    return true;
                }
            }
        } catch (NoClassDefFoundError e) {
            // In case XDebugger is not available (e.g. some minimalist IDE distributions)
            log.warn("XDebuggerManager not found, skipping breakpoint detection.");
        }
        return false;
    }

    /**
     * Replays pending requests when execution resumes.
     * Guaranteed to run on background thread.
     */
    public static void processPendingRequests(Project project) {
        if (pendingSignatures.isEmpty()) return;

        log.info("Processing " + pendingSignatures.size() + " pending requests...");

        // Execute in background to avoid blocking critical threads
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            FeignMockData feignMockData = FeignMockData.getInstance(project);
            if (feignMockData == null) return;

            Set<String> processed = ConcurrentHashMap.newKeySet();

            for (String signature : pendingSignatures) {
                String currentJson = feignMockData.get(signature);
                String result;

                if (currentJson != null) {
                    // It exists in data, so it was an update (or create)
                    log.info("Replaying Update for: " + signature);
                    result = sendUpdate(project, signature, currentJson);
                } else {
                    // It does not exist, so it was a deleted
                    log.info("Replaying Clear for: " + signature);
                    result = sendClear(project, signature);
                }

                // If successful or effectively processed, remove from pending
                processed.add(signature);
            }

            pendingSignatures.removeAll(processed);
            log.info("Pending requests processed.");
        });
    }
}
