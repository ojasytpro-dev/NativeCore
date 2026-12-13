package dev.nativecore.ide;

import com.intellij.execution.Executor;
import com.intellij.execution.configurations.*;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.components.BaseState;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import javax.swing.*;
import java.awt.*;

/**
 * Native IntelliJ Run Configuration type for React Native Android builds, Metro Bundler, and Expo Web.
 */
public final class ReactNativeConfigurationType extends ConfigurationTypeBase implements DumbAware {
    public static final String ID = "NativeCoreReactNativeRunConfig";

    public enum Mode {
        ANDROID("Android (Emulator / Device)"),
        METRO("Metro Bundler (Port 8081)"),
        WEB("Expo Web");

        final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public ReactNativeConfigurationType() {
        super(ID, "React Native / Expo", "Run Metro Bundler, Android app, or Expo Web",
            IconLoader.getIcon("/icons/nativecoreRun.svg", ReactNativeConfigurationType.class));
        addFactory(new Factory(this));
    }

    public static final class Factory extends ConfigurationFactory {
        Factory(@NotNull ConfigurationType type) { super(type); }
        @Override public @NotNull String getId() { return "NativeCoreReactNativeFactory"; }
        @Override public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
            return new ReactNativeRunConfiguration(project, this, "React Native: Android");
        }
        @Override public Class<? extends BaseState> getOptionsClass() { return Options.class; }
    }

    public static final class Options extends RunConfigurationOptions {
        private final com.intellij.openapi.components.StoredProperty<String> mode =
            string(Mode.ANDROID.name()).provideDelegate(this, "mode");
        private final com.intellij.openapi.components.StoredProperty<Boolean> clearCache =
            property(false).provideDelegate(this, "clearCache");

        public String getMode() { return mode.getValue(this); }
        public void setMode(String value) { mode.setValue(this, value == null ? Mode.ANDROID.name() : value); }
        public boolean isClearCache() { return clearCache.getValue(this); }
        public void setClearCache(boolean value) { clearCache.setValue(this, value); }
    }

    public static final class ReactNativeRunConfiguration extends RunConfigurationBase<Options> implements DumbAware {
        ReactNativeRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory, String name) {
            super(project, factory, name);
        }

        public Mode getMode() {
            try { return Mode.valueOf(getOptions().getMode()); }
            catch (Exception ignored) { return Mode.ANDROID; }
        }

        public void setMode(Mode mode) { getOptions().setMode((mode == null ? Mode.ANDROID : mode).name()); }
        public boolean isClearCache() { return getOptions().isClearCache(); }
        public void setClearCache(boolean value) { getOptions().setClearCache(value); }

        @Override
        protected @NotNull Options getOptions() {
            return (Options) super.getOptions();
        }

        @Override
        public @NotNull SettingsEditor<ReactNativeRunConfiguration> getConfigurationEditor() {
            return new SettingsEditor<ReactNativeRunConfiguration>() {
                private final JComboBox<Mode> modeBox = new JComboBox<>(Mode.values());
                private final JCheckBox clearCheck = new JCheckBox("Clear Metro cache on launch");

                @Override
                protected void resetEditorFrom(@NotNull ReactNativeRunConfiguration s) {
                    modeBox.setSelectedItem(s.getMode());
                    clearCheck.setSelected(s.isClearCache());
                }

                @Override
                protected void applyEditorTo(@NotNull ReactNativeRunConfiguration s) {
                    s.setMode((Mode) modeBox.getSelectedItem());
                    s.setClearCache(clearCheck.isSelected());
                }

                @Override
                protected @NotNull JComponent createEditor() {
                    JPanel p = new JPanel(new GridLayout(2, 2, 8, 8));
                    p.add(new JLabel("Target Mode:"));
                    p.add(modeBox);
                    p.add(new JLabel("Bundler Options:"));
                    p.add(clearCheck);
                    return p;
                }
            };
        }

        @Override
        public @Nullable RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment environment) {
            return (exec, runner) -> null;
        }
    }
}
