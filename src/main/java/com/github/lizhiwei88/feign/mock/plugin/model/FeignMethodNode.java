package com.github.lizhiwei88.feign.mock.plugin.model;

import com.intellij.psi.PsiMethod;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.util.TypeConversionUtil;

import java.util.Arrays;
import java.util.Objects;

/**
 * Feign方法节点
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2025/12/25
 */
public class FeignMethodNode {

    private final SmartPsiElementPointer<PsiMethod> psiMethodPointer;
    private final String signature;
    private final String methodName;

    private String mockData;

    public FeignMethodNode(PsiMethod method) {
        this(method, null);
    }

    /**
     * 带 Mock 数据的构造函数
     *
     * <p>避免在构造函数中逐个查询 Mock 数据服务，
     * 由 {@code FeignClientDataLoader} 批量预取后传入，减少服务查找开销。</p>
     *
     * @param method   PSI 方法
     * @param mockData 已有的 Mock JSON，可为 null
     */
    public FeignMethodNode(PsiMethod method, String mockData) {
        this.psiMethodPointer = SmartPointerManager.getInstance(method.getProject()).createSmartPsiElementPointer(method);
        this.methodName = method.getName();
        this.signature = Objects.requireNonNull(method.getContainingClass()).getQualifiedName() + "#" + method.getName() + "(" +
                String.join(",", Arrays.stream(method.getParameterList().getParameters())
                        .map(param -> {
                            try {
                                return TypeConversionUtil.erasure(param.getType()).getCanonicalText();
                            } catch (Exception e) {
                                // 如果无法获取类型规范文本，则使用类型表示文本作为备选
                                return param.getType().getPresentableText();
                            }
                        })
                        .toArray(String[]::new)) + ")";
        this.mockData = mockData;
    }

    @Override
    public String toString() {
        return methodName;
    }

    public String getSignature() {
        return signature;
    }

    public String getMockData() {
        return mockData;
    }

    public void setMockData(String mockData) {
        this.mockData = mockData;
    }

    public PsiMethod getPsiMethod() {
        PsiMethod method = psiMethodPointer.getElement();
        if (method != null && method.isValid()) {
            return method;
        }
        return null;
    }
}
