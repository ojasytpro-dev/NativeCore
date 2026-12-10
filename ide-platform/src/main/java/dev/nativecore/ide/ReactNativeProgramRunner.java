package dev.nativecore.ide;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.GenericProgramRunner;
import com.intellij.execution.ui.RunContentDescriptor;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Executes React Native Run Configurations through NativeCore Console and Android Running Devices.
 */
public final class ReactNativeProgramRunner extends GenericProgramRunner<com.intellij.execution.configurations.RunnerSettings> {
    @Override
    public @NotNull String getRunnerId() {
        return "NativeCoreReactNativeRunner";
    }

    @Override
    public boolean canRun(@NotNull String executorId, @NotNull RunProfile profile) {
        return DefaultRunExecutor.EXECUTOR_ID.equals(executorId)
            && profile instanceof ReactNativeConfigurationType.ReactNativeRunConfiguration;
    }

    @Override
    protected @Nullable RunContentDescriptor doExecute(
        @NotNull RunProfileState state,
        @NotNull ExecutionEnvironment environment
    ) throws ExecutionException {
        if (!(environment.getRunProfile() instanceof ReactNativeConfigurationType.ReactNativeRunConfiguration cfg)) {
            return null;
        }
        var project = environment.getProject();
        if (!com.intellij.ide.trustedProjects.TrustedProjects.isProjectTrusted(project)) {
            throw new ExecutionException("Trust this workspace before running its development tools.");
        }
        if (!ReactNativeWorkspace.of(project).isMobile()) {
            throw new ExecutionException("Open a React Native or Expo workspace.");
        }
        if (cfg.getMode() == ReactNativeConfigurationType.Mode.WEB && !ReactNativeWorkspace.of(project).isExpo()) {
            throw new ExecutionException("Expo Web requires an Expo workspace.");
        }
        var session = NativeCoreProjectService.get(project);
        session.showConsole();

        switch (cfg.getMode()) {
            case ANDROID -> session.runAndroid();
            case METRO -> {
                if (cfg.isClearCache()) {
                    session.run(b -> b.action("clear_cache", ""));
                } else {
                    session.run(BackendBridge::startMetro);
                }
            }
            case WEB -> session.run(BackendBridge::startExpoWeb);
        }
        return null;
    }
}
