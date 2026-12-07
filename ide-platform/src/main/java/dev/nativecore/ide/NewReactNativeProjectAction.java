package dev.nativecore.ide;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import org.jetbrains.annotations.NotNull;
import nativecore.NodeToolchain;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import com.intellij.openapi.util.IconLoader;
import com.intellij.util.ui.JBUI;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class NewReactNativeProjectAction extends DumbAwareAction {
    private enum Template {
        COMMUNITY("React Native", "Community CLI", "file-tsx.svg",
            "Start with native Android and iOS projects and manage the native build directly.", ""),
        EXPO("React Native + Expo", "Expo Router", "route-screen.svg",
            "Start with TypeScript and file-based navigation. Run in Expo Go or build a development app.", "default"),
        NATIVEWIND("Expo + Tailwind CSS", "NativeWind", "package.svg",
            "Start with Expo Router and TypeScript, with Tailwind utilities configured for native screens.", "default");

        final String label;
        final String stack;
        final String icon;
        final String description;
        final String expoTemplate;

        Template(String label, String stack, String icon, String description, String expoTemplate) {
            this.label = label;
            this.stack = stack;
            this.icon = icon;
            this.description = description;
            this.expoTemplate = expoTemplate;
        }
        @Override public String toString() { return label; }

        List<String> command(String name) {
            if (this == COMMUNITY) {
                return List.of("exec", "--yes", "--", "@react-native-community/cli@latest", "init", name);
            }
            return List.of("exec", "--yes", "--", "create-expo-app@latest", name, "--template", expoTemplate, "--yes");
        }
    }

    @Override public void actionPerformed(@NotNull AnActionEvent event) {
        var dialog = new Wizard(event);
        if (!dialog.showAndGet()) return;

        var parent = Path.of(dialog.location.getText().trim()).toAbsolutePath().normalize();
        var name = dialog.name.getText().trim();
        var destination = parent.resolve(name);
        var template = dialog.template;
        new Task.Backgroundable(event.getProject(), "Creating " + name, true) {
            @Override public void run(@NotNull ProgressIndicator indicator) {
                try {
                    if (Files.exists(destination)) throw new IOException("The project folder already exists.");
                    runNpm(parent, template.command(name), indicator, "Scaffolding " + template.label);
                    if (template == Template.NATIVEWIND) configureNativeWind(destination, indicator);
                    if (!Files.isRegularFile(destination.resolve("package.json"))) {
                        throw new IOException("The generator did not create a package.json.");
                    }
                } catch (IOException error) {
                    ApplicationManager.getApplication().invokeLater(() ->
                        Messages.showErrorDialog(error.getMessage(), "Could Not Create Project"));
                    return;
                }
                ApplicationManager.getApplication().invokeLater(() ->
                    ProjectUtil.openOrImport(destination, null, true));
            }
        }.queue();
    }

    private static void configureNativeWind(Path project, ProgressIndicator indicator) throws IOException {
        runNpm(project, List.of("install", "nativewind@^4"), indicator, "Installing NativeWind");
        runNpm(project, List.of("exec", "--", "expo", "install", "react-native-reanimated", "react-native-safe-area-context"),
            indicator, "Installing Expo-compatible native dependencies");
        runNpm(project, List.of("install", "--save-dev", "tailwindcss@^3.4.17"), indicator, "Installing Tailwind CSS");
        Path layout = project.resolve("app/_layout.tsx");
        if (!Files.isRegularFile(layout)) layout = project.resolve("src/app/_layout.tsx");
        if (!Files.isRegularFile(layout)) throw new IOException("The Expo Router root layout is missing.");
        Files.writeString(project.resolve("tailwind.config.js"), """
            module.exports = {
              content: ['./app/**/*.{js,jsx,ts,tsx}', './components/**/*.{js,jsx,ts,tsx}', './src/**/*.{js,jsx,ts,tsx}'],
              presets: [require('nativewind/preset')],
            };
            """);
        Files.writeString(project.resolve("babel.config.js"), """
            module.exports = function (api) {
              api.cache(true);
              return { presets: [['babel-preset-expo', { jsxImportSource: 'nativewind' }], 'nativewind/babel'] };
            };
            """);
        Files.writeString(project.resolve("metro.config.js"), """
            const { getDefaultConfig } = require('expo/metro-config');
            const { withNativeWind } = require('nativewind/metro');
            module.exports = withNativeWind(getDefaultConfig(__dirname), { input: './global.css' });
            """);
        var css = project.resolve("global.css");
        Files.writeString(css, "@tailwind base;\n@tailwind components;\n@tailwind utilities;\n");
        Files.writeString(project.resolve("nativewind-env.d.ts"), "/// <reference types=\"nativewind/types\" />\n");
        String cssImport = layout.getParent().relativize(css).toString().replace('\\', '/');
        Files.writeString(layout, "import '" + cssImport + "';\n" + Files.readString(layout));
    }

    private static void runNpm(Path cwd, List<String> args, ProgressIndicator indicator, String phase) throws IOException {
        indicator.checkCanceled();
        indicator.setText(phase);
        var command = new ArrayList<String>();
        Path nodeDirectory = null;
        if (System.getProperty("os.name").startsWith("Windows")) {
            nodeDirectory = NodeToolchain.windowsNpmDirectory().orElseThrow(() ->
                new IOException("NativeCore could not locate Node.js and npm. Install Node.js with npm or add its folder to Windows PATH."));
            command.addAll(List.of(nodeDirectory.resolve("node.exe").toString(),
                NodeToolchain.npmCli(nodeDirectory).toString()));
        } else {
            command.add("npm");
        }
        command.addAll(args);
        Path log = Files.createTempFile("nativecore-project-", ".log");
        try {
            var builder = new ProcessBuilder(command).directory(cwd.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
            if (nodeDirectory != null) NodeToolchain.addToPath(builder, nodeDirectory);
            builder.environment().put("CI", "1");
            Process process = builder.start();
            try {
                process.getOutputStream().close();
                while (!process.waitFor(250, TimeUnit.MILLISECONDS)) indicator.checkCanceled();
                indicator.checkCanceled();
                if (process.exitValue() != 0) {
                    try (var reader = new java.io.RandomAccessFile(log.toFile(), "r")) {
                        reader.seek(Math.max(0, reader.length() - 3000));
                        byte[] output = new byte[(int) (reader.length() - reader.getFilePointer())];
                        reader.readFully(output);
                        throw new IOException(phase + " failed (exit " + process.exitValue() + ").\n"
                            + new String(output, java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("Project creation was interrupted.", error);
            } finally {
                if (process.isAlive()) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                }
            }
        } finally {
            try { Files.deleteIfExists(log); } catch (IOException ignored) { log.toFile().deleteOnExit(); }
        }
    }

    private static final class Wizard extends DialogWrapper {
        final JTextField name = new JTextField("my-app", 26);
        final JTextField location = new JTextField(System.getProperty("user.home"), 26);
        Template template = Template.EXPO;
        private final JList<Template> gallery = new JList<>(Template.values());
        private final CardLayout pages = new CardLayout();
        private final JPanel content = new JPanel(pages);
        private final JButton browse = new JButton("Browse…");
        private final JLabel selectedTemplate = new JLabel();
        private final Action back = new AbstractAction("Back") {
            @Override public void actionPerformed(ActionEvent event) { showSetup(false); }
        };
        private boolean configuring;

        Wizard(AnActionEvent event) {
            super(event.getProject());
            setTitle("New React Native Project");
            setOKButtonText("Next");
            back.setEnabled(false);
            browse.addActionListener(ignored -> FileChooser.chooseFile(
                FileChooserDescriptorFactory.createSingleFolderDescriptor(), event.getProject(), null,
                file -> location.setText(file.getPath())));
            init();
        }

        @Override protected Action[] createActions() {
            return new Action[]{getCancelAction(), back, getOKAction()};
        }

        @Override protected JComponent createCenterPanel() {
            content.setPreferredSize(JBUI.size(720, 325));
            content.add(templateGallery(), "templates");
            content.add(projectSetup(), "setup");
            return content;
        }

        private JPanel templateGallery() {
            gallery.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            gallery.setLayoutOrientation(JList.HORIZONTAL_WRAP);
            gallery.setVisibleRowCount(1);
            gallery.setFixedCellWidth(JBUI.scale(222));
            gallery.setFixedCellHeight(JBUI.scale(112));
            gallery.setSelectedValue(template, true);
            gallery.getAccessibleContext().setAccessibleName("Project templates");
            gallery.setCellRenderer((list, option, index, selected, focused) -> {
                var tile = new JPanel(new BorderLayout(0, JBUI.scale(6)));
                tile.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
                tile.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
                tile.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(selected
                        ? list.getSelectionForeground() : com.intellij.ui.JBColor.border()),
                    JBUI.Borders.empty(12, 12)));
                var title = new JLabel(option.label, IconLoader.getIcon("/icons/" + option.icon,
                    NewReactNativeProjectAction.class), SwingConstants.LEADING);
                title.setForeground(tile.getForeground());
                title.setFont(title.getFont().deriveFont(Font.BOLD));
                title.setIconTextGap(JBUI.scale(8));
                var stack = new JLabel(option.stack);
                stack.setForeground(tile.getForeground());
                tile.add(title, BorderLayout.CENTER);
                tile.add(stack, BorderLayout.SOUTH);
                return tile;
            });
            var description = new JLabel(template.description);
            gallery.addListSelectionListener(event -> {
                if (event.getValueIsAdjusting() || gallery.getSelectedValue() == null) return;
                template = gallery.getSelectedValue();
                description.setText(template.description);
            });
            gallery.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    int index = gallery.locationToIndex(event.getPoint());
                    if (event.getClickCount() == 2 && index >= 0
                            && gallery.getCellBounds(index, index).contains(event.getPoint())) doOKAction();
                }
            });

            var panel = new JPanel(new BorderLayout(0, JBUI.scale(18)));
            panel.setBorder(JBUI.Borders.empty(12, 14, 8, 14));
            panel.add(heading("Choose a template", "Select the starting point for your React Native project."), BorderLayout.NORTH);
            var choices = new JPanel(new BorderLayout(0, JBUI.scale(16)));
            var templates = new JPanel(new BorderLayout());
            templates.add(gallery, BorderLayout.NORTH);
            choices.add(templates, BorderLayout.NORTH);
            choices.add(description);
            panel.add(choices, BorderLayout.CENTER);
            return panel;
        }

        private JPanel projectSetup() {
            var locationRow = new JPanel(new BorderLayout(JBUI.scale(8), 0));
            locationRow.add(location, BorderLayout.CENTER);
            locationRow.add(browse, BorderLayout.EAST);
            var labels = new JPanel(new GridLayout(0, 1, 0, JBUI.scale(12)));
            var fields = new JPanel(new GridLayout(0, 1, 0, JBUI.scale(12)));
            addField(labels, fields, "Project name", name, name);
            addField(labels, fields, "Parent folder", locationRow, location);
            var details = new JPanel(new BorderLayout(JBUI.scale(16), 0));
            details.add(labels, BorderLayout.WEST);
            details.add(fields, BorderLayout.CENTER);

            var panel = new JPanel(new BorderLayout(0, JBUI.scale(18)));
            panel.setBorder(JBUI.Borders.empty(12, 14, 8, 14));
            panel.add(heading("Configure your project", selectedTemplate), BorderLayout.NORTH);
            var form = new JPanel(new BorderLayout());
            form.add(details, BorderLayout.NORTH);
            panel.add(form);
            return panel;
        }

        private static void addField(JPanel labels, JPanel fields, String title,
                                     Component field, JComponent input) {
            var label = new JLabel(title);
            label.setLabelFor(input);
            labels.add(label);
            fields.add(field);
        }

        private static JPanel heading(String text, String description) {
            return heading(text, new JLabel(description));
        }

        private static JPanel heading(String text, JLabel description) {
            var heading = new JPanel(new BorderLayout(0, JBUI.scale(6)));
            var title = new JLabel(text);
            title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 5));
            heading.add(title, BorderLayout.NORTH);
            heading.add(description, BorderLayout.SOUTH);
            return heading;
        }

        private void showSetup(boolean setup) {
            configuring = setup;
            if (setup) {
                if (template == Template.COMMUNITY && name.getText().equals("my-app")) name.setText("MyApp");
                if (template != Template.COMMUNITY && name.getText().equals("MyApp")) name.setText("my-app");
                selectedTemplate.setText(template.label + "  /  " + template.stack);
            }
            pages.show(content, setup ? "setup" : "templates");
            setOKButtonText(setup ? "Create & Open" : "Next");
            back.setEnabled(setup);
            if (setup) {
                name.selectAll();
                name.requestFocusInWindow();
            } else {
                setOKActionEnabled(true);
                gallery.requestFocusInWindow();
            }
        }

        @Override protected void doOKAction() {
            if (configuring) super.doOKAction();
            else showSetup(true);
        }

        @Override public JComponent getPreferredFocusedComponent() { return gallery; }
        @Override protected ValidationInfo doValidate() {
            if (!configuring) return null;
            String value = name.getText().trim();
            boolean community = template == Template.COMMUNITY;
            if (!value.matches(community ? "[A-Za-z][A-Za-z0-9]*" : "[a-z0-9][a-z0-9_-]*")) {
                return new ValidationInfo(community ? "Use an identifier such as MyApp."
                    : "Use lowercase letters, digits, hyphens, or underscores.", name);
            }
            if (value.matches("(?i)con|prn|aux|nul|com[1-9]|lpt[1-9]")) {
                return new ValidationInfo("Choose a name that Windows can use as a folder.", name);
            }
            try {
                String directory = location.getText().trim();
                if (directory.isEmpty() || !Files.isDirectory(Path.of(directory))) {
                    return new ValidationInfo("Choose an existing parent folder.", location);
                }
                if (Files.exists(Path.of(directory).resolve(value))) {
                    return new ValidationInfo("A file or folder already uses that name.", name);
                }
            } catch (java.nio.file.InvalidPathException error) {
                return new ValidationInfo("Choose a valid folder path.", location);
            }
            return null;
        }
    }
}
