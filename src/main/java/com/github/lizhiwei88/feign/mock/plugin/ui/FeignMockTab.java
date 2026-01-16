package com.github.lizhiwei88.feign.mock.plugin.ui;

import com.github.lizhiwei88.feign.mock.plugin.model.FeignMethodNode;
import com.github.lizhiwei88.feign.mock.plugin.scanner.FeignClientScanner;
import com.github.lizhiwei88.feign.mock.plugin.settings.FeignMockData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPopupMenu;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.psi.PsiMethod;
import com.intellij.ui.PopupHandler;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * FeignMockTab 主面板
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2025/12/26
 */
public class FeignMockTab extends JBPanel<FeignMockTab> implements Disposable {

    private final transient Project project;

    private final Tree feignTree;

    private final FeignMockJsonPanel feignMockJsonPanel;

    public FeignMockTab(Project project) {
        this.project = project;
        // 构建UI
        setLayout(new BorderLayout());
        setBorder(JBUI.Borders.empty(0, -1));
        JBSplitter splitter = new JBSplitter();
        splitter.setOrientation(true);
        splitter.setProportion(0.4f);
        // 树形组件
        DefaultMutableTreeNode root = new DefaultMutableTreeNode("FeignClient (Loading...)");
        DefaultTreeModel treeModel = new DefaultTreeModel(root);
        feignTree = new Tree(treeModel);
        // 设置自定义渲染器
        feignTree.setCellRenderer(new NoSelectionTreeCellRenderer());

        // 添加右键菜单
        feignTree.addMouseListener(new PopupHandler() {
            @Override
            public void invokePopup(Component comp, int x, int y) {
                TreePath path = feignTree.getPathForLocation(x, y);
                if (path == null) return;

                // 选中当前点击的节点
                feignTree.setSelectionPath(path);

                DefaultMutableTreeNode node = (DefaultMutableTreeNode) path.getLastPathComponent();
                if (node.getUserObject() instanceof FeignMethodNode methodNode) {
                    DefaultActionGroup group = new DefaultActionGroup();
                    group.add(new AnAction("Jump to Source", "Navigate to source code", AllIcons.Actions.EditSource) {
                        @Override
                        public void actionPerformed(@NotNull AnActionEvent e) {
                            PsiMethod method = methodNode.getPsiMethod();
                            if (method != null && method.canNavigate()) {
                                method.navigate(true);
                            }
                        }
                    });

                    ActionPopupMenu popupMenu = ActionManager.getInstance()
                            .createActionPopupMenu("FeignMockTabTreePopup", group);
                    popupMenu.getComponent().show(comp, x, y);
                }
            }
        });

        splitter.setFirstComponent(new JBScrollPane(feignTree));
        // JSON 编辑器 (核心：指定 JsonLanguage)
        feignMockJsonPanel = new FeignMockJsonPanel(project, feignTree);
        splitter.setSecondComponent(feignMockJsonPanel);
        // 加入panel
        add(splitter);
        initAndRefreshTree();
    }

    private void initAndRefreshTree() {
        // 1. (可选) 如果树正在加载，可以显示一个加载态
        feignTree.getEmptyText().setText("Loading feign clients...");
        // 2. 使用非阻塞式读取 action
        ReadAction.nonBlocking(() -> {
                    // --- 核心：这部分在后台线程运行，不会阻塞 UI ---
                    // 创建一个简单的 POJO 或 Map 来暂存数据，避免在后台线程创建 Swing 节点
                    List<ClientData> clientDataList = new ArrayList<>();
                    List<PsiClass> clients = FeignClientScanner.findAllFeignClients(project);
                    // 提前获取 Mock 数据中心实例
                    FeignMockData mockDataStorage = FeignMockData.getInstance(project);
                    for (PsiClass client : clients) {
                        List<FeignMethodNode> methodNodes = Arrays.stream(client.getMethods())
                                .map(method -> {
                                    FeignMethodNode node = new FeignMethodNode(method);
                                    // 确保数据是最新的
                                    node.setMockData(mockDataStorage.get(node.getSignature()));
                                    return node;
                                })
                                .toList();
                        clientDataList.add(new ClientData(client.getName(), methodNodes));
                    }
                    return clientDataList;
                })
                .inSmartMode(project) // 确保索引已准备好
                .expireWith(this) // 如果当前 UI 组件销毁，自动取消任务
                .finishOnUiThread(ModalityState.defaultModalityState(), clientDatas -> {
                    // --- 核心：这部分回到 UI 线程执行，负责渲染 ---
                    DefaultMutableTreeNode root = new DefaultMutableTreeNode("Feign Clients");
                    for (ClientData data : clientDatas) {
                        DefaultMutableTreeNode clientNode = new DefaultMutableTreeNode(data.name);
                        for (FeignMethodNode methodNode : data.methods) {
                            clientNode.add(new DefaultMutableTreeNode(methodNode));
                        }
                        root.add(clientNode);
                    }
                    feignTree.setModel(new DefaultTreeModel(root));
                    feignTree.getEmptyText().setText("No feign clients found");
                    // 3. 注意：监听器建议只在初始化时添加一次，不要每次刷新都添加
                    if (feignTree.getTreeSelectionListeners().length == 0) {
                        addTreeSelectionListener();
                    }
                })
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    @Override
    public void dispose() {
        // 释放资源
    }

    // 定义一个轻量级内部类用于后台到前台的数据传递
    private static class ClientData {
        String name;
        List<FeignMethodNode> methods;

        ClientData(String name, List<FeignMethodNode> methods) {
            this.name = name;
            this.methods = methods;
        }
    }

    private void addTreeSelectionListener() {
        feignTree.addTreeSelectionListener(e -> {
            Object lastPathComponent = feignTree.getLastSelectedPathComponent();
            if (lastPathComponent instanceof DefaultMutableTreeNode selectedNode) {
                JsonEditorPanel jsonEditorPanel = feignMockJsonPanel.getJsonEditorPanel();
                jsonEditorPanel.setJsonEditorContent(selectedNode);
            }
        });
    }
}
