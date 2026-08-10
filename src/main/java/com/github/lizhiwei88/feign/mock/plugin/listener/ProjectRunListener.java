package com.github.lizhiwei88.feign.mock.plugin.listener;

import com.github.lizhiwei88.feign.mock.plugin.common.FeignMockRuntimeManager;
import com.github.lizhiwei88.feign.mock.plugin.network.JmxUrlHolder;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Key;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import org.jetbrains.annotations.NotNull;

/**
 * 项目运行监听器
 *
 * <p>核心职责：
 * <ol>
 *   <li>{@code processStarted} 时附加 {@link ProcessListener} 捕获 stdout</li>
 *   <li>从 stdout 中按行解析 JMX URL 协议行（{@code FEIGN_MOCK_JMX=...}）</li>
 *   <li>设置 URL 到 {@link JmxUrlHolder}，触发 {@link FeignMockRuntimeManager} 建立连接</li>
 *   <li>{@code processTerminated} 时关闭 JMX 连接并清理状态</li>
 * </ol>
 * </p>
 *
 * <p>关键设计点：
 * <ul>
 *   <li><b>行缓冲</b>：{@code onTextAvailable} 的文本可能分批到达（单行被拆成多次回调），
 *       必须用 {@link StringBuilder} 累积，按换行符切分完整行后再解析</li>
 *   <li><b>STDOUT 过滤</b>：只处理 {@link ProcessOutputTypes#STDOUT}，忽略 stderr 和 system 输出，
 *       避免误匹配</li>
 * </ul>
 * </p>
 *
 * @author lizhiwei
 * @version 1.2
 * @since 2026/1/6
 */
public class ProjectRunListener implements ExecutionListener {

    private static final Logger log = Logger.getInstance(ProjectRunListener.class);

    @Override
    public void processStarted(@NotNull String executorId, @NotNull ExecutionEnvironment env, @NotNull ProcessHandler handler) {
        log.info("Process started: " + env.getRunProfile().getName());

        // 1. 附加 ProcessListener 捕获 stdout，按行解析 JMX URL
        handler.addProcessListener(new ProcessListener() {
            /** 行缓冲区：onTextAvailable 文本可能分批到达，需累积完整行后再解析 */
            private final StringBuilder lineBuffer = new StringBuilder();

            @Override
            public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                // 关键：只过滤 stdout，避免 stderr 干扰
                if (outputType != ProcessOutputTypes.STDOUT) return;

                String chunk = event.getText();
                if (chunk == null || chunk.isEmpty()) return;

                lineBuffer.append(chunk);

                // 按换行符切分，只处理完整行
                int nlIdx;
                while ((nlIdx = indexOfNewline(lineBuffer)) >= 0) {
                    String line = lineBuffer.substring(0, nlIdx);
                    // 跳过换行符本身（\n 或 \r\n）
                    if (nlIdx < lineBuffer.length() && lineBuffer.charAt(nlIdx) == '\r'
                            && nlIdx + 1 < lineBuffer.length() && lineBuffer.charAt(nlIdx + 1) == '\n') {
                        lineBuffer.delete(0, nlIdx + 2);
                    } else {
                        lineBuffer.delete(0, nlIdx + 1);
                    }

                    // 在完整行中查找协议前缀
                    String jmxUrl = JmxUrlHolder.parseJmxUrl(line);
                    if (jmxUrl != null) {
                        log.info("Captured JMX URL: " + jmxUrl);
                       JmxUrlHolder jmxUrlHolder = JmxUrlHolder.getInstance(env.getProject());
                       jmxUrlHolder.setUrl(jmxUrl);
                       jmxUrlHolder.setTrackedProcessHandler(handler);
                        // URL 就绪后移除自身，不再监听后续 stdout
                        handler.removeProcessListener(this);
                        return;
                    }
                }
            }
        });

        // 2. 尝试关联 Debug Session
        try {
            XDebuggerManager manager = XDebuggerManager.getInstance(env.getProject());
            if (manager != null) {
                for (XDebugSession session : manager.getDebugSessions()) {
                    if (session.getRunContentDescriptor().getProcessHandler() == handler) {
                        FeignMockDebugListener.attach(session);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 忽略可能的类缺失或非Debug环境错误
        }

        // 3. 启动后台线程等待 JMX URL 就绪并建立连接（自动连接 + 自动启用 Mock）
        FeignMockRuntimeManager.getInstance(env.getProject()).onProcessStarted();
    }

    @Override
    public void processTerminated(@NotNull String executorId, @NotNull ExecutionEnvironment env, @NotNull ProcessHandler handler, int exitCode) {
        log.info("Process terminated: " + env.getRunProfile().getName());
        // 仅当终止的是输出 JMX URL 的目标进程时，才断开 JMX 连接
        // 避免其他进程（如 IntelliJ HTTP Client 请求）终止时误断开连接
        ProcessHandler tracked = JmxUrlHolder.getInstance(env.getProject()).getTrackedProcessHandler();
        if (tracked == handler) {
            log.info("Tracked Spring Boot process terminated, disconnecting JMX.");
            FeignMockRuntimeManager.getInstance(env.getProject()).onProcessTerminated();
        } else {
            log.info("Ignoring process termination (not the tracked process): " + env.getRunProfile().getName());
        }
    }

    /**
     * 查找 StringBuilder 中第一个换行符位置
     *
     * @param sb 行缓冲区
     * @return 第一个换行符（\n 或 \r）的索引，或 -1 表示无换行符
     */
    private static int indexOfNewline(StringBuilder sb) {
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '\n' || c == '\r') return i;
        }
        return -1;
    }
}
