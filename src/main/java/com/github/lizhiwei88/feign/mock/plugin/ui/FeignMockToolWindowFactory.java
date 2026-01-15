package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

/**
 * FeignMockToolWindowFactory 工具窗口工厂
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2025/12/25
 */
public class FeignMockToolWindowFactory implements ToolWindowFactory {

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        // 获取内容工厂
        ContentFactory contentFactory = ContentFactory.getInstance();

        // 创建主标签页
        FeignMockTab launchParamTab = new FeignMockTab(project);
        Content launchParamContent = contentFactory.createContent(launchParamTab, "", false);

        // 将所有标签页添加到工具窗口
        toolWindow.getContentManager().addContent(launchParamContent);
    }
}