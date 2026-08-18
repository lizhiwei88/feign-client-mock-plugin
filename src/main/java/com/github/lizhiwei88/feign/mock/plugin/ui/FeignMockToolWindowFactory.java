package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.github.lizhiwei88.feign.mock.plugin.common.FeignMockRuntimeManager;
import com.github.lizhiwei88.feign.mock.plugin.common.StartupStatus;
import com.github.lizhiwei88.feign.mock.plugin.notifications.NotificationUtil;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * FeignMockToolWindowFactory 工具窗口工厂
 *
 * <p>工具栏按钮（从左到右）：
 * <ol>
 *   <li><b>Mock Toggle</b> — Mock 开关，连接失败时禁用并显示 "Connection Failed"</li>
 *   <li><b>Refresh</b> — 刷新 Feign Client 列表</li>
 *   <li><b>GitHub</b> — 打开仓库页面</li>
 * </ol>
 * </p>
 *
 * <p><b>开关行为矩阵</b>：
 * <pre>
 *   连接状态          可点击   显示                        Mock 生效
 *   DISCONNECTED      ✅      用户设定值（Enable/Disable）  ❌
 *   CONNECTING        ❌      用户设定值（灰色）            ❌
 *   CONNECTION_FAILED ❌      "Connection Failed"（灰色）   ❌
 *   CONNECTED         ✅      用户设定值（Enable/Disable）  取决于开关
 * </pre>
 * </p>
 *
 * @author lizhiwei
 * @version 1.4
 * @since 2026/07/31
 */
public class FeignMockToolWindowFactory implements ToolWindowFactory {

    private static final Logger log = Logger.getInstance(FeignMockToolWindowFactory.class);

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        ContentFactory contentFactory = ContentFactory.getInstance();

        FeignMockTab launchParamTab = new FeignMockTab(project);
        Content launchParamContent = contentFactory.createContent(launchParamTab, "", false);
        toolWindow.getContentManager().addContent(launchParamContent);

        List<AnAction> actions = new ArrayList<>();

        // 1. Mock Toggle 按钮
        actions.add(createMockToggleAction(project, toolWindow, actions));

        // 2. Refresh 按钮
        actions.add(new AnAction("Refresh", "Refresh feign mock data", AllIcons.Actions.Refresh) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                launchParamTab.refreshTree();
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        });

        // 3. GitHub 按钮
        actions.add(new AnAction("GitHub", "Visit GitHub repository", AllIcons.Vcs.Vendors.Github) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                BrowserUtil.browse("https://github.com/lizhiwei88/feign-client-mock-plugin");
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        });

        toolWindow.setTitleActions(actions);
    }

    /**
     * 创建 Mock 开关按钮
     *
     * <p>开关状态由 {@link FeignMockRuntimeManager#isMockEnabled()} 决定（独立布尔标志）。
     * 按钮可点击性由 JMX 连接状态决定（连接中/连接失败时禁用）。</p>
     */
    private AnAction createMockToggleAction(Project project, ToolWindow toolWindow, List<AnAction> actions) {
        AnAction action = new AnAction(
                "Enable Mock",
                "Enable Feign Mock",
                AllIcons.Actions.Execute
        ) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                FeignMockRuntimeManager manager = FeignMockRuntimeManager.getInstance(project);
                // 切换开关（内部会根据 JMX 状态决定是否同步到 Agent）
                manager.setMockEnabled(!manager.isMockEnabled());
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                FeignMockRuntimeManager manager = FeignMockRuntimeManager.getInstance(project);
                StartupStatus status = manager.getStatus();
                boolean mockEnabled = manager.isMockEnabled();

                switch (status) {
                    case CONNECTED -> {
                        // JMX 已连接：开关可用，按 mockEnabled 显示
                        if (mockEnabled) {
                            e.getPresentation().setIcon(AllIcons.Actions.Suspend);
                            e.getPresentation().setText("Disable Mock");
                            e.getPresentation().setDescription("Disable Feign Mock (Feign calls will hit real services)");
                        } else {
                            e.getPresentation().setIcon(AllIcons.Actions.Execute);
                            e.getPresentation().setText("Enable Mock");
                            e.getPresentation().setDescription("Enable Feign Mock (intercept Feign calls with mock data)");
                        }
                        e.getPresentation().setEnabled(true);
                    }
                    case DISCONNECTED -> {
                        // 未连接：开关可用（纯本地切换），按 mockEnabled 显示
                        if (mockEnabled) {
                            e.getPresentation().setIcon(AllIcons.Actions.Suspend);
                            e.getPresentation().setText("Disable Mock");
                            e.getPresentation().setDescription("Mock will be active when application starts");
                        } else {
                            e.getPresentation().setIcon(AllIcons.Actions.Execute);
                            e.getPresentation().setText("Enable Mock");
                            e.getPresentation().setDescription("Mock will be active when application starts");
                        }
                        e.getPresentation().setEnabled(true);
                    }
                    case CONNECTING -> {
                        // 连接中：禁用，保持当前显示
                        if (mockEnabled) {
                            e.getPresentation().setIcon(AllIcons.Actions.Suspend);
                            e.getPresentation().setText("Disable Mock");
                        } else {
                            e.getPresentation().setIcon(AllIcons.Actions.Execute);
                            e.getPresentation().setText("Enable Mock");
                        }
                        e.getPresentation().setDescription("Connecting to agent...");
                        e.getPresentation().setEnabled(false);
                    }
                    case CONNECTION_FAILED -> {
                        // 连接失败：禁用，强制显示为关闭状态
                        e.getPresentation().setIcon(AllIcons.Actions.Execute);
                        e.getPresentation().setText("Connection Failed");
                        e.getPresentation().setDescription("Failed to connect to agent. Restart your Spring Boot application to retry.");
                        e.getPresentation().setEnabled(false);
                    }
                }
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        };

        // 注册状态变更监听器
        final StartupStatus[] prevStatus = { null };
        final boolean[] prevMockEnabled = { false };
        FeignMockRuntimeManager.getInstance(project).setStatusListener(status -> {
            ApplicationManager.getApplication().invokeLater(() -> {
                FeignMockRuntimeManager manager = FeignMockRuntimeManager.getInstance(project);
                boolean mockEnabled = manager.isMockEnabled();

                switch (status) {
                    case CONNECTED -> {
                        // 连接成功不通知，避免打扰用户
                    }
                    case CONNECTION_FAILED -> {
                        if (prevStatus[0] == StartupStatus.CONNECTING) {
                           log.warn("Showing connection failed notification. prevStatus=" + prevStatus[0] + ", current=" + status);
                            NotificationUtil.showError(project, "Feign Mock connection failed. Please check if Agent started properly.");
                       } else {
                           log.info("CONNECTION_FAILED received but not shown. prevStatus=" + prevStatus[0]);
                        }
                    }
                    case DISCONNECTED -> {
                        // 应用正常停止时不通知（用户已知），运行时连接异常断开由 JmxAgentClient 单独通知
                    }
                    default -> { /* CONNECTING 不通知 */ }
                }

                // 开关状态变化通知（仅在非连接失败状态下）
                if (status != StartupStatus.CONNECTION_FAILED && prevMockEnabled[0] != mockEnabled) {
                    if (status.isJmxConnected()) {
                        if (mockEnabled) {
                            NotificationUtil.showInfo(project, "Feign Mock enabled");
                        } else {
                            NotificationUtil.showInfo(project, "Feign Mock disabled. Feign calls will hit real services.");
                        }
                    }
                }

                toolWindow.setTitleActions(actions);

                prevStatus[0] = status;
                prevMockEnabled[0] = mockEnabled;
            });
        }, false);

        return action;
    }
}
