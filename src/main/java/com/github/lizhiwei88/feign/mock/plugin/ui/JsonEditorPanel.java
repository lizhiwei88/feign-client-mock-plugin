package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.github.lizhiwei88.feign.mock.plugin.model.FeignMethodNode;
import com.intellij.json.JsonLanguage;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.project.Project;
import com.intellij.psi.*;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.ui.LanguageTextField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanel;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.github.lizhiwei88.feign.mock.plugin.generator.MockDataGenerator;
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
    private transient FeignMethodNode currentNode;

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

        // 创建工具栏
        DefaultActionGroup group = new DefaultActionGroup();

        // 使用自定义 Action 包装内置格式化能力，解决工具栏点击时的焦点丢失问题
        group.add(new AnAction("Reformat", "Reformat JSON data", AllIcons.Diff.MagicResolveToolbar) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                Project project = jsonEditor.getProject();
                Document document = jsonEditor.getDocument();
                PsiFile psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document);
                if (psiFile != null) {
                    WriteCommandAction.runWriteCommandAction(project, () -> {
                        CodeStyleManager.getInstance(project).reformat(psiFile);
                    });
                }
            }
        });

        group.add(new AnAction("Auto Generate", "Generate mock data based on return type", AllIcons.Actions.Lightning) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (currentNode != null && currentNode.getPsiMethod() != null) {
                    ApplicationManager.getApplication().executeOnPooledThread(() -> {
                        String json = ReadAction.compute(() -> {
                            PsiMethod method = currentNode.getPsiMethod();
                            if (!method.isValid()) return null;
                            PsiType returnType = method.getReturnType();
                            if (returnType == null) return null;
                            return MockDataGenerator.generateJson(returnType);
                        });

                        if (json != null) {
                            ApplicationManager.getApplication().invokeLater(() -> {
                                jsonEditor.setText(json);
                            });
                        }
                    });
                }
            }
        });

        // vertical = false for vertical toolbar (it's 'horizontal' parameter)
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("FeignMockJsonPanel", group, false);
        toolbar.setTargetComponent(jsonEditor);
        // Optimize toolbar appearance: don't reserve space for popup icons if not needed
        toolbar.setReservePlaceAutoPopupIcon(false);

        JBPanel<?> editorPanel = new JBPanel<>(new BorderLayout());
        editorPanel.add(toolbar.getComponent(), BorderLayout.EAST);
        editorPanel.add(jsonEditor, BorderLayout.CENTER);

        add(emptyLabel, "empty");
        add(editorPanel, "json");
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
            this.currentNode = nodeData;
            showJsonEditor();
            jsonEditor.setText(nodeData.getMockData());
        } else {
            this.currentNode = null;
            showEmptyPanel();
            jsonEditor.setText(null);

        }
    }
}
