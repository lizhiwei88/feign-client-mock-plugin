package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.github.lizhiwei88.feign.mock.plugin.common.FeignMockRuntimeManager;
import com.github.lizhiwei88.feign.mock.plugin.common.StartupStatus;
import com.github.lizhiwei88.feign.mock.plugin.model.FeignMethodNode;
import com.github.lizhiwei88.feign.mock.plugin.network.AgentHttpClient;
import com.github.lizhiwei88.feign.mock.plugin.notifications.NotificationUtil;
import com.github.lizhiwei88.feign.mock.plugin.settings.FeignMockData;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.treeStructure.Tree;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;
import java.util.Objects;

/**
 * JsonPanel
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2025/12/30
 */
public class FeignMockJsonPanel extends JBPanel<FeignMockJsonPanel> {

    private static final Logger log = Logger.getInstance(FeignMockJsonPanel.class);

    private final JsonEditorPanel jsonEditorPanel;

    private final transient Project project;

    private final JButton applyButton;

    private final JButton cleanButton;

    private final Tree feignTree;

    public FeignMockJsonPanel(Project project, Tree feignTree) {
        super(new BorderLayout());
        this.project = project;
        this.feignTree = feignTree;
        jsonEditorPanel = new JsonEditorPanel(project);
        this.applyButton = new JButton("Apply");
        this.cleanButton = new JButton("Clean");
        this.applyButton.setEnabled(false);
        this.cleanButton.setEnabled(false);
        cleanButton.setEnabled(false);
        JBPanel buttonPanel = new JBPanel<>(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        buttonPanel.add(applyButton);
        buttonPanel.add(cleanButton);
        add(jsonEditorPanel, BorderLayout.CENTER);
        add(buttonPanel, BorderLayout.SOUTH);
        // 设置默认按钮
        SwingUtilities.invokeLater(() -> {
            JRootPane root = buttonPanel.getRootPane(); if (root != null) root.setDefaultButton(applyButton); });
        // 监听json编辑器内容变化
        jsonEditorPanel.getJsonEditor().addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(@NotNull DocumentEvent event) {
                DefaultMutableTreeNode selectedNode = (DefaultMutableTreeNode) feignTree.getLastSelectedPathComponent();
                // 如果不是FeignMethodNode节点 按钮全部禁用
                if (selectedNode == null || !(selectedNode.getUserObject() instanceof FeignMethodNode nodeData)) {
                    applyButton.setEnabled(false);
                    cleanButton.setEnabled(false);
                    return;
                }
                updateButtonStatus(nodeData.getMockData(), jsonEditorPanel.getJsonEditor().getText());
            }
        });
        // 监听按钮点击
        applyButton.addActionListener(e -> processJsonText(false));
        cleanButton.addActionListener(e -> processJsonText(true));
    }

    public JsonEditorPanel getJsonEditorPanel() {
        return jsonEditorPanel;
    }

    private void processJsonText(boolean cleanFlag) {
        // 1.获取json数据
        String json = null;
        if (!cleanFlag) {
            json = jsonEditorPanel.getJsonEditor().getText();
        }
        // 2.获取当前tree节点
        DefaultMutableTreeNode selectedNode = (DefaultMutableTreeNode) feignTree.getLastSelectedPathComponent();
        if (selectedNode == null || !(selectedNode.getUserObject() instanceof FeignMethodNode nodeData)) {
            return;
        }
        // 3.写入本地配置
        if (Objects.isNull(json) || json.isBlank()) {
            if (StringUtils.isNotBlank(nodeData.getMockData())) {
                FeignMockData.getInstance(project).remove(nodeData.getSignature());
                if (FeignMockRuntimeManager.getInstance(project).getStatus() == StartupStatus.RUNNING) {
                    log.info( "发送数据中...");
                    String result = AgentHttpClient.sendClear(project, nodeData.getSignature());
                    log.info( "发送结果: " + result);
                    if (!Objects.equals("Deleted", result)) {
                        // 提示信息
                        NotificationUtil.showError(project, "Apply failed!");
                        return;
                    }
                }
            }
            jsonEditorPanel.getJsonEditor().setText(null);
            nodeData.setMockData(null);
            updateButtonStatus(nodeData.getMockData(), json);
            // 重绘树以更新图标
            feignTree.repaint();
            return;
        }
        // 更新数据
        FeignMockData.getInstance(project).put(nodeData.getSignature(), json);
        if (FeignMockRuntimeManager.getInstance(project).getStatus() == StartupStatus.RUNNING) {
            log.info( "发送数据中...");
            String result = AgentHttpClient.sendUpdate(project, nodeData.getSignature(), json);
            log.info( "发送结果: " + result);
            if (!Objects.equals("OK", result)) {
                // 提示信息
                NotificationUtil.showError(project, "Apply failed!");
                return;
            }
        }
        nodeData.setMockData(json);
        updateButtonStatus(nodeData.getMockData(), json);
        // 重绘树以更新图标
        feignTree.repaint();
    }

    private void updateButtonStatus(String mockData, String jsonText) {
        if (StringUtils.isBlank(jsonText) && StringUtils.isBlank(mockData)) {
            applyButton.setEnabled(false);
            cleanButton.setEnabled(false);
            return;
        }
        // 如果json内容和树节点数据一致 按钮全部禁用
        applyButton.setEnabled(!Objects.equals(jsonText, mockData));
        cleanButton.setEnabled(!jsonText.isEmpty());
    }
}
