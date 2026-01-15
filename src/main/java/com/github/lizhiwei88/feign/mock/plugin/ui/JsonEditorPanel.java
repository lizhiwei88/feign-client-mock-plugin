package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.github.lizhiwei88.feign.mock.plugin.model.FeignMethodNode;
import com.intellij.json.JsonLanguage;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.project.Project;
import com.intellij.ui.LanguageTextField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;

/**
 * JSON编辑面板
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2026/1/7
 */
public class JsonEditorPanel extends JBPanel<JsonEditorPanel> {

    private final LanguageTextField jsonEditor;

    public JsonEditorPanel(Project project) {
        super(new CardLayout());
        JBLabel emptyLabel = new JBLabel("");
        // 设置label内容剧中
        emptyLabel.setHorizontalAlignment(SwingConstants.CENTER);
        // 使用匿名内部类重写 createEditor 方法
        this.jsonEditor = new LanguageTextField(JsonLanguage.INSTANCE, project, "", false) {
            @Override
            protected @NotNull EditorEx createEditor() {
                // 1. 先调用父类创建默认 Editor
                EditorEx editor = super.createEditor();
                // 2. 在这里安全地配置 Editor 设置
                editor.setVerticalScrollbarVisible(true);
                editor.setHorizontalScrollbarVisible(true);
                // 配置 EditorSettings
                editor.getSettings().setLineNumbersShown(true);
                editor.getSettings().setFoldingOutlineShown(true);
                editor.getSettings().setIndentGuidesShown(true);
                editor.getSettings().setCaretRowShown(true);
                return editor;
            }
        };
        jsonEditor.setPlaceholder("Enter Mock JSON here...");
        add(emptyLabel, "empty");
        add(jsonEditor, "json");
        showEmptyPanel();
    }

    public LanguageTextField getJsonEditor() {
        return jsonEditor;
    }

    public void showEmptyPanel() {
        CardLayout layout = (CardLayout) getLayout();
        layout.show(this, "empty");
    }

    public void showJsonEditor() {
        CardLayout layout = (CardLayout) getLayout();
        layout.show(this, "json");
    }

    public void setJsonEditorContent(DefaultMutableTreeNode selectedNode) {
        if (selectedNode != null && selectedNode.getUserObject() instanceof FeignMethodNode nodeData) {
            showJsonEditor();
            jsonEditor.setText(nodeData.getMockData());
        } else {
            showEmptyPanel();
            jsonEditor.setText(null);

        }
    }
}
