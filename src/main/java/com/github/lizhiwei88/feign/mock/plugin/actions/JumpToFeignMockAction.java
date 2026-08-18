package com.github.lizhiwei88.feign.mock.plugin.actions;

import com.github.lizhiwei88.feign.mock.plugin.notifications.NotificationUtil;
import com.github.lizhiwei88.feign.mock.plugin.ui.FeignMockTab;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.psi.*;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * Jump to Feign Mock Action
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2026/01/16
 */
public class JumpToFeignMockAction extends AnAction {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        PsiElement psiElement = e.getData(CommonDataKeys.PSI_ELEMENT);

        if (project == null || psiElement == null) {
            e.getPresentation().setEnabledAndVisible(false);
            return;
        }

        // 轻量检查：仅判断是否能解析出 PsiMethod，不做 FeignClient 注解查询
        // FeignClient 验证推迟到 actionPerformed()，避免 update() 中的 PSI 查询导致菜单卡顿
        PsiMethod method = resolveMethodLight(psiElement);
        e.getPresentation().setEnabledAndVisible(method != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        PsiElement psiElement = e.getData(CommonDataKeys.PSI_ELEMENT);
        if (project == null || psiElement == null) return;

        PsiMethod method = ApplicationManager.getApplication().runReadAction((Computable<PsiMethod>) () -> resolveMethod(psiElement));
        if (method == null) return;

        // 在 actionPerformed 中做 FeignClient 验证（只执行一次，不影响菜单响应速度）
        if (!ApplicationManager.getApplication().runReadAction((Computable<Boolean>) () -> isFeignClientMethod(method))) {
            NotificationUtil.showError(project, "This method does not belong to a Feign Client interface");
            return;
        }

        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow("Feign Client Mock");
        if (toolWindow != null) {
            toolWindow.activate(() -> {
                Content content = toolWindow.getContentManager().getContent(0);
                if (content != null) {
                    JComponent component = content.getComponent();
                    if (component instanceof FeignMockTab tab) {
                        boolean selected = tab.selectMethod(method);
                        if (!selected) {
                            tab.refreshTree(() -> {
                                if (!tab.selectMethod(method)) {
                                    NotificationUtil.showError(project, "Feign method not found");
                                }
                            });
                        }
                    }
                }
            });
        }
    }

    /**
     * 轻量级方法解析，仅用于 update() 快速判断是否显示菜单项。
     *
     * <p>不做方法调用解析（resolveMethod() 耗时），仅检查元素类型和父节点类型。
     * 可能产生少量误显示（非 FeignClient 方法也会显示菜单项），
     * 但 actionPerformed() 中会做完整验证，不会导致错误操作。</p>
     *
     * @param element 当前 PSI 元素
     * @return 如果元素可能是一个方法则返回非 null
     */
    private PsiMethod resolveMethodLight(PsiElement element) {
        if (element instanceof PsiMethod) {
            return (PsiMethod) element;
        }
        // PsiMethodCallExpression / PsiReferenceExpression 的 resolve() 耗时，
        // 在 update() 中不做，仅在 actionPerformed() 中做完整解析。
        // 但如果父节点是 PsiMethod，也算（光标在方法体内）
        if (element.getParent() instanceof PsiMethod) {
            return (PsiMethod) element.getParent();
        }
        return null;
    }

    private PsiMethod resolveMethod(PsiElement element) {
        if (element instanceof PsiMethod method) {
            return method;
        }
        if (element instanceof PsiMethodCallExpression callExpression) {
            return callExpression.resolveMethod();
        }
        // Handle case where cursor is on the method name call
        PsiElement parent = element.getParent();
        if (parent instanceof PsiMethodCallExpression callExpression) {
             return callExpression.resolveMethod();
        }
        // Handle method reference
        if (element instanceof PsiReferenceExpression expression) {
             PsiElement resolved = expression.resolve();
             if (resolved instanceof PsiMethod method) {
                 return method;
             }
        }

        return PsiTreeUtil.getParentOfType(element, PsiMethod.class);
    }

    private boolean isFeignClientMethod(PsiMethod method) {
        PsiClass containingClass = method.getContainingClass();
        if (containingClass == null) return false;
        return containingClass.hasAnnotation("org.springframework.cloud.openfeign.FeignClient");
    }
}
