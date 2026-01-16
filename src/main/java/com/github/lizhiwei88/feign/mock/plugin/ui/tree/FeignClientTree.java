package com.github.lizhiwei88.feign.mock.plugin.ui.tree;

import com.github.lizhiwei88.feign.mock.plugin.model.FeignMethodNode;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.*;
import com.intellij.psi.PsiMethod;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.treeStructure.Tree;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.function.Consumer;

/**
 * Feign客户端树形组件
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2026/01/16
 */
public class FeignClientTree extends Tree {

    public FeignClientTree() {
        super(new DefaultTreeModel(new DefaultMutableTreeNode("Loading...")));
        setCellRenderer(new NoSelectionTreeCellRenderer());
        initListeners();
    }

    private void initListeners() {
        // 右键菜单
        addMouseListener(new PopupHandler() {
            @Override
            public void invokePopup(Component comp, int x, int y) {
                TreePath path = getPathForLocation(x, y);
                if (path == null) return;
                setSelectionPath(path);

                DefaultMutableTreeNode node = (DefaultMutableTreeNode) path.getLastPathComponent();
                if (node.getUserObject() instanceof FeignMethodNode methodNode) {
                    showContextMenu(comp, x, y, methodNode);
                }
            }
        });
    }

    private void showContextMenu(Component comp, int x, int y, FeignMethodNode methodNode) {
        DefaultActionGroup group = new DefaultActionGroup();
        group.add(new AnAction("Jump to Source", "Navigate to source code", AllIcons.Actions.EditSource) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                PsiMethod method = methodNode.getPsiMethod();
                // 防御性检查
                if (method != null && method.isValid() && method.canNavigate()) {
                    method.navigate(true);
                }
            }
        });

        ActionPopupMenu popupMenu = ActionManager.getInstance()
                .createActionPopupMenu("FeignClientTreePopup", group);
        popupMenu.getComponent().show(comp, x, y);
    }

    public void setOnMethodSelected(Consumer<DefaultMutableTreeNode> listener) {
        addTreeSelectionListener(e -> {
            Object lastPathComponent = getLastSelectedPathComponent();
            if (lastPathComponent instanceof DefaultMutableTreeNode selectedNode
                && selectedNode.getUserObject() instanceof FeignMethodNode) {
                listener.accept(selectedNode);
            }
        });
    }
}

