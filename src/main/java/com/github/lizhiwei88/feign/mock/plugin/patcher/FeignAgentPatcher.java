package com.github.lizhiwei88.feign.mock.plugin.patcher;

import com.intellij.execution.Executor;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.runners.JavaProgramPatcher;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.io.FileUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * FeignAgentPatcher
 *
 * @author lizhiwei
 * @version 1.0
 * @since 2025/12/25
 */
public class FeignAgentPatcher extends JavaProgramPatcher {

    private static final Logger log = Logger.getInstance(FeignAgentPatcher.class);

    @Override
    public void patchJavaParameters(Executor executor, RunProfile configuration, JavaParameters javaParameters) {
        // 1. 正确获取 Project 实例
        Project project = null;
        if (configuration instanceof RunConfiguration runConfiguration) {
            project = runConfiguration.getProject();
        }

        if (project == null) return;

        // 检查是否包含 Spring 相关依赖，如果没有则不注入 Agent
        if (!isSpringProject(javaParameters)) {
            return;
        }

        // 2. 提取并获取 Agent Jar 的物理路径
        String agentJarPath = getAgentJarPath();
        if (agentJarPath == null) return;

        // 3. 构造 JavaAgent 参数
        // 格式：-javaagent:/path/to/agent.jar
        javaParameters.getVMParametersList().add("-javaagent:" + agentJarPath);

        // 4. [关键] 将 Agent Jar 也加入 Classpath
        // 这样 Spring 的 ClassLoader 才能看到我们定义的 ApplicationContextInitializer
        javaParameters.getClassPath().add(agentJarPath);

        // 5. 针对 JDK 17+ (Spring Boot 3) 开启强行反射访问
        addOpensForJava17(javaParameters);

        log.info("[Feign-Mock-Plugin] Successfully patched agent to: " + configuration.getName());
    }

    /**
     * 将插件内置的 Agent Jar 拷贝到临时目录，并返回路径
     */
    private String getAgentJarPath() {
        try {
            // 使用 SystemPath 而不是 PluginsPath，避免 macOS 下的权限问题
            // system 目录通常位于 ~/Library/Caches/JetBrains/IntelliJIdea.../system (macOS)
            File baseDir = new File(PathManager.getSystemPath(), "feign-mock-helper");
            if (!baseDir.exists()) {
                if (!baseDir.mkdirs()) {
                    log.warn("Could not create directory: " + baseDir.getAbsolutePath());
                    // 如果创建失败，尝试使用系统临时目录
                    baseDir = new File(System.getProperty("java.io.tmpdir"), "feign-mock-helper");
                    if (!baseDir.exists()) baseDir.mkdirs();
                }
            }

            File agentJar = new File(baseDir, "feign-client-mock-agent.jar");
            String resourcePath = "/bin/feign-client-mock-agent-1.0.0.jar";

            // 每次启动都尝试覆盖，确保 Agent 是最新版
            try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
                if (is == null) {
                    log.error("Resource not found: " + resourcePath);
                    return null;
                }

                // 在 Windows 上，如果文件被占用，FileOutputStream 会抛出异常
                // 我们捕获这个异常，如果文件已存在，则复用旧文件
                try (FileOutputStream os = new FileOutputStream(agentJar)) {
                    FileUtil.copy(is, os);
                } catch (java.io.IOException e) {
                    if (agentJar.exists()) {
                        log.warn("Agent jar is in use (cannot overwrite), utilizing existing file: " + agentJar.getAbsolutePath());
                    } else {
                        // 如果文件不存在且无法写入，那就是真出错了
                        throw e;
                    }
                }
            }
            return agentJar.getAbsolutePath();
        } catch (Exception e) {
            log.error("Failed to copy agent jar", e);
            e.printStackTrace();
            return null;
        }
    }

    /**
     * 简单的通过 Classpath 检查是否包含 Spring 核心包
     */
    private boolean isSpringProject(JavaParameters javaParameters) {
        try {
            for (String path : javaParameters.getClassPath().getPathList()) {
                if (path.contains("spring-core") || path.contains("spring-boot")) {
                    return true;
                }
            }
        } catch (Exception e) {
            // 忽略检查异常
        }
        return false;
    }

    private void addOpensForJava17(JavaParameters javaParameters) {
        Sdk sdk = javaParameters.getJdk();
        if (sdk != null) {
            JavaSdkVersion version = JavaSdkVersion.fromVersionString(sdk.getVersionString());
            if (version != null && version.isAtLeast(JavaSdkVersion.JDK_17)) {
                javaParameters.getVMParametersList().add("--add-opens=java.base/java.lang=ALL-UNNAMED");
                javaParameters.getVMParametersList().add("--add-opens=java.base/java.util=ALL-UNNAMED");
            }
        }
    }
}
