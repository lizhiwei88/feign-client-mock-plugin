package com.github.lizhiwei88.feign.mock.plugin.settings;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * FeignMockSettings 持久化设置
 *
 * <p>关键变更（JMX 迁移）：移除了 {@code lastKnownPort} 字段，
 * JMX URL 由 Agent 通过 stdout 协议行动态输出，不再需要持久化端口。</p>
 *
 * <p>当前为空壳预留，后续可扩展为 Mock 开关、全局配置等。</p>
 *
 * @author lizhiwei
 * @version 1.1
 * @since 2025/12/25
 */
@Service(Service.Level.PROJECT)
@State(name = "FeignMockSettings", storages = @Storage("feign_mock_settings.xml"))
public final class FeignMockSettings implements PersistentStateComponent<FeignMockSettings.State> {

    public static class State {
        // 预留字段，当前无持久化内容
    }

    private State myState = new State();

    @Override
    public @Nullable State getState() { return myState; }

    @Override
    public void loadState(@NotNull State state) { this.myState = state; }

    public static FeignMockSettings getInstance(Project project) {
        return project.getService(FeignMockSettings.class);
    }
}
