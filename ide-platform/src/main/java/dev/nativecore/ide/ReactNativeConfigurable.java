package dev.nativecore.ide;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindowManager;
import nativecore.BackendBridge;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import javax.swing.*;
import java.awt.*;

/**
 * Native Settings -> Tools -> React Native & Expo page backed by the C++20 SDK Detector.
 */
public final class ReactNativeConfigurable implements SearchableConfigurable {
    private static final String KEY_METRO_PORT = "nativecore.metro.port";
    private final Project project;
    private JTextField metroPortField;
    private JLabel sdkRootVal;
    private JLabel adbVal;
    private JLabel emulatorVal;
    private JLabel avdHomeVal;

    public ReactNativeConfigurable(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public @NotNull String getId() {
        return "dev.nativecore.settings";
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Title) String getDisplayName() {
        return "React Native & Expo";
    }

    @Override
    public @Nullable JComponent createComponent() {
        JPanel root = new JPanel(new BorderLayout(0, 12));
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(5, 6, 5, 8);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;

        metroPortField = new JTextField(PropertiesComponent.getInstance(project).getValue(KEY_METRO_PORT, "8081"), 10);
        sdkRootVal = new JLabel("Checking via C++20 DeviceManager...");
        adbVal = new JLabel("...");
        emulatorVal = new JLabel("...");
        avdHomeVal = new JLabel("...");

        int row = 0;
        addRow(form, gc, row++, "Metro Bundler Port:", metroPortField);
        addRow(form, gc, row++, "Android SDK Root (C++):", sdkRootVal);
        addRow(form, gc, row++, "ADB Executable:", adbVal);
        addRow(form, gc, row++, "Emulator Binary:", emulatorVal);
        addRow(form, gc, row++, "AVD Home Directory:", avdHomeVal);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        JButton openDm = new JButton("Open Android Device Manager");
        openDm.addActionListener(e -> {
            var w = ToolWindowManager.getInstance(project).getToolWindow("Device Manager");
            if (w != null) w.activate(null, true);
        });
        JButton runDoctor = new JButton("Run Project Setup Check");
        runDoctor.addActionListener(e -> {
            var s = NativeCoreProjectService.get(project);
            s.showConsole();
            s.run(b -> b.action("doctor", ""));
        });
        actions.add(openDm);
        actions.add(runDoctor);

        root.add(form, BorderLayout.NORTH);
        root.add(actions, BorderLayout.CENTER);

        NativeCoreProjectService.get(project).engine().thenCompose(BackendBridge::sdkStatus).thenAccept(sdk ->
            SwingUtilities.invokeLater(() -> {
                sdkRootVal.setText(sdk.sdkRoot().isBlank() ? "Not found" : sdk.sdkRoot());
                adbVal.setText(sdk.adb().isBlank() ? "Not found" : sdk.adb());
                emulatorVal.setText(sdk.emulator().isBlank() ? "Not found" : sdk.emulator());
                avdHomeVal.setText(sdk.avdHome().isBlank() ? "Not found" : sdk.avdHome());
            })
        );
        return root;
    }

    private static void addRow(JPanel form, GridBagConstraints gc, int row, String label, JComponent value) {
        gc.gridx = 0; gc.gridy = row; gc.weightx = 0;
        form.add(new JLabel(label), gc);
        gc.gridx = 1; gc.weightx = 1;
        form.add(value, gc);
    }

    @Override
    public boolean isModified() {
        String current = PropertiesComponent.getInstance(project).getValue(KEY_METRO_PORT, "8081");
        return metroPortField != null && !metroPortField.getText().trim().equals(current);
    }

    @Override
    public void apply() {
        if (metroPortField != null) {
            PropertiesComponent.getInstance(project).setValue(KEY_METRO_PORT, metroPortField.getText().trim(), "8081");
        }
    }
}
