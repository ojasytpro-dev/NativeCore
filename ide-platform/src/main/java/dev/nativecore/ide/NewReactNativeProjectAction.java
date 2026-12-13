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
import javax.swing.event.DocumentEvent;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import com.intellij.util.ui.JBUI;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class NewReactNativeProjectAction extends DumbAwareAction {
    private static final String[] CATEGORIES = {"Expo (Recommended)", "React Native CLI (Bare)",
        "Cross-Platform (Web + Mobile)", "Library / Module"};

    enum Template {
        EMPTY(0, "Empty App", "Expo", "Single screen with a minimal entry file.", "blank"),
        TABS(0, "Tabs Navigation", "Expo Router", "File-based navigation with bottom tabs.", "tabs"),
        DRAWER(0, "Drawer + Stack", "Expo Router", "A drawer with an Expo Router stack.", "blank-typescript"),
        NATIVEWIND(0, "NativeWind Starter", "Tailwind CSS", "Expo Router with NativeWind v4 and Tailwind CSS.", "default"),
        COMMUNITY(1, "Bare Android + iOS", "Community CLI", "Native Android and iOS source trees.", ""),
        WEB(2, "Web + Mobile", "Expo Web", "A minimal Expo app configured for Android, iOS, and web.", "blank"),
        LIBRARY(3, "React Native Library", "TypeScript", "A reusable React Native component package with an Expo example.", "");

        final String label;
        final String stack;
        final String description;
        final String expoTemplate;
        final int category;

        Template(int category, String label, String stack, String description, String expoTemplate) {
            this.category = category;
            this.label = label;
            this.stack = stack;
            this.description = description;
            this.expoTemplate = expoTemplate;
        }
        @Override public String toString() { return label; }

        boolean supportsJavaScript() { return this == EMPTY || this == WEB || this == DRAWER; }
        boolean isExpo() { return this != COMMUNITY && this != LIBRARY; }
    }

    @Override public void actionPerformed(@NotNull AnActionEvent event) {
        var dialog = new Wizard(event);
        if (!dialog.showAndGet()) return;

        var parent = Path.of(dialog.location.getText().trim()).toAbsolutePath().normalize();
        var name = dialog.name.getText().trim();
        var destination = parent.resolve(name);
        var settings = new ReactNativeScaffolder.Settings(dialog.template, name, dialog.packageId.getText().trim(),
            dialog.language.getSelectedIndex() == 1, (String) dialog.manager.getSelectedItem(),
            (String) dialog.minSdk.getSelectedItem());
        new Task.Backgroundable(event.getProject(), "Creating " + name, true) {
            @Override public void run(@NotNull ProgressIndicator indicator) {
                try {
                    if (Files.exists(destination)) throw new IOException("The project folder already exists.");
                    ReactNativeScaffolder.create(parent, settings, indicator);
                    if (!Files.isRegularFile(destination.resolve("package.json"))) {
                        throw new IOException("The generator did not create a package.json.");
                    }
                } catch (IOException error) {
                    ApplicationManager.getApplication().invokeLater(() ->
                        Messages.showErrorDialog(error.getMessage(), "Could Not Create Project"));
                    return;
                }
                ApplicationManager.getApplication().invokeLater(() -> {
                    com.intellij.ide.RecentProjectsManager.getInstance().setLastProjectCreationLocation(parent);
                    var created = ProjectUtil.openOrImport(destination, null, true);
                    if (created != null && settings.template() != Template.LIBRARY) {
                        NativeCoreStartupActivity.ensureReactNativeRunConfigurations(created);
                        var runManager = com.intellij.execution.RunManager.getInstance(created);
                        var android = runManager.findConfigurationByName("React Native: Android");
                        if (android != null) runManager.setSelectedConfiguration(android);
                    }
                });
            }
        }.queue();
    }

    static void configureNativeWind(Path project, String manager, ProgressIndicator indicator) throws IOException {
        ReactNativeScaffolder.add(project, manager, List.of("nativewind@^4", "babel-preset-expo", "tailwindcss@^3.4.17"), indicator);
        ReactNativeScaffolder.expoInstall(project, manager,
            List.of("react-native-reanimated", "react-native-safe-area-context"), indicator);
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

    static void runTool(Path cwd, String tool, List<String> args, ProgressIndicator indicator, String phase) throws IOException {
        indicator.checkCanceled();
        indicator.setText(phase);
        var command = new ArrayList<String>();
        Path nodeDirectory = null;
        if (System.getProperty("os.name").startsWith("Windows")) {
            nodeDirectory = NodeToolchain.windowsNpmDirectory().orElseThrow(() ->
                new IOException("NativeCore could not locate Node.js and npm. Install Node.js with npm or add its folder to Windows PATH."));
            if ("npm".equals(tool)) {
                command.addAll(List.of(nodeDirectory.resolve("node.exe").toString(), NodeToolchain.npmCli(nodeDirectory).toString()));
            } else {
                command.addAll(List.of("cmd.exe", "/d", "/c", tool));
            }
        } else {
            command.add(tool);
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
                long renderedLength = 0;
                while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                    indicator.checkCanceled();
                    try (var reader = new java.io.RandomAccessFile(log.toFile(), "r")) {
                        if (reader.length() == renderedLength) continue;
                        renderedLength = reader.length();
                        reader.seek(Math.max(0, renderedLength - 512));
                        String line = reader.readLine();
                        while (reader.getFilePointer() < reader.length()) {
                            String next = reader.readLine();
                            if (next != null && !next.isBlank()) line = next;
                        }
                        if (line != null) indicator.setText2(line.substring(0, Math.min(line.length(), 130)));
                    }
                }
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
        final JTextField location = new JTextField(com.intellij.ide.RecentProjectsManager.getInstance().suggestNewProjectLocation(), 26);
        final JTextField packageId = new JTextField(26);
        final JComboBox<String> language = new JComboBox<>(new String[]{"JavaScript (.js/.jsx)", "TypeScript (.ts/.tsx)"});
        final JComboBox<String> manager = new JComboBox<>(new String[]{"npm", "pnpm", "yarn", "bun"});
        final JComboBox<String> minSdk = new JComboBox<>(new String[]{"Template default", "24", "26", "28", "30", "33", "35"});
        Template template = Template.EMPTY;
        private final JBList<Template> gallery = new JBList<>();
        private boolean customId;
        private boolean suggestingId;
        private final CardLayout pages = new CardLayout();
        private final JPanel content = new JPanel(pages);
        private final JButton browse = new JButton("Browse…");
        private final JLabel selectedTemplate = new JLabel();
        private final Action back = new AbstractAction("Previous") {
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
            language.setSelectedIndex(1);
            name.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent event) { suggestId(); }
            });
            packageId.getDocument().addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent event) {
                    if (!suggestingId) customId = true;
                }
            });
            suggestId();
            init();
        }

        private void suggestId() {
            if (customId) return;
            suggestingId = true;
            String suffix = name.getText().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            packageId.setText("com.nativecore." + (suffix.matches("[a-z].*") ? suffix : "app" + suffix));
            suggestingId = false;
        }

        @Override protected Action[] createActions() {
            return new Action[]{back, getOKAction(), getCancelAction()};
        }

        @Override protected JComponent createCenterPanel() {
            content.setPreferredSize(JBUI.size(870, 475));
            content.add(templateGallery(), "templates");
            content.add(projectSetup(), "setup");
            return content;
        }

        private JPanel templateGallery() {
            gallery.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            gallery.setLayoutOrientation(JList.HORIZONTAL_WRAP);
            gallery.setVisibleRowCount(0);
            gallery.setFixedCellWidth(JBUI.scale(198));
            gallery.setFixedCellHeight(JBUI.scale(185));
            gallery.setBorder(JBUI.Borders.empty(4, 6));
            gallery.getAccessibleContext().setAccessibleName("Project templates");
            gallery.setCellRenderer((list, option, index, selected, focused) -> {
                var tile = new JPanel(new BorderLayout());
                tile.setBackground(list.getBackground());
                tile.setBorder(JBUI.Borders.empty(4));

                var preview = new JPanel(new BorderLayout());
                preview.setBackground(selected
                    ? JBColor.namedColor("NativeCore.Template.selection", new JBColor(0xE8F1F8, 0x263B49))
                    : list.getBackground());
                preview.setBorder(selected
                    ? JBUI.Borders.customLine(new JBColor(0x407A99, 0x629BB4))
                    : JBUI.Borders.empty(1));
                preview.add(new TemplatePreview(option), BorderLayout.CENTER);
                var caption = new JPanel(new GridLayout(2, 1, 0, JBUI.scale(2)));
                caption.setBackground(selected ? preview.getBackground() : list.getBackground());
                caption.setBorder(JBUI.Borders.empty(4, 4, 9, 4));
                var title = new JLabel(option.label, SwingConstants.CENTER);
                title.setFont(title.getFont().deriveFont(Font.BOLD));
                var stack = new JLabel(option.stack, SwingConstants.CENTER);
                stack.setForeground(new JBColor(0x525D66, 0xAAB7C1));
                caption.add(title);
                caption.add(stack);
                preview.add(caption, BorderLayout.SOUTH);
                tile.add(preview);
                return tile;
            });
            var description = new JLabel(template.description);
            description.setBorder(JBUI.Borders.empty(9, 13));
            var categories = new JBList<>(CATEGORIES);
            categories.setFixedCellHeight(JBUI.scale(34));
            categories.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            categories.setVisibleRowCount(CATEGORIES.length);
            categories.getAccessibleContext().setAccessibleName("Template categories");
            categories.setCellRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                        int index, boolean selected, boolean focused) {
                    super.getListCellRendererComponent(list, value, index, selected, focused);
                    setBorder(JBUI.Borders.empty(0, 13));
                    return this;
                }
            });
            categories.addListSelectionListener(event -> {
                if (event.getValueIsAdjusting() || categories.getSelectedIndex() < 0) return;
                gallery.setListData(java.util.Arrays.stream(Template.values())
                    .filter(option -> option.category == categories.getSelectedIndex()).toArray(Template[]::new));
                gallery.setSelectedIndex(0);
            });
            gallery.addListSelectionListener(event -> {
                if (event.getValueIsAdjusting() || gallery.getSelectedValue() == null) return;
                template = gallery.getSelectedValue();
                description.setText(template.description);
            });
            gallery.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    int index = gallery.locationToIndex(event.getPoint());
                    if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2 && index >= 0
                            && gallery.getCellBounds(index, index).contains(event.getPoint())) doOKAction();
                }
            });
            categories.setSelectedIndex(0);

            var categoryPanel = new JPanel(new BorderLayout());
            categoryPanel.setPreferredSize(JBUI.size(218, 0));
            categoryPanel.setBorder(JBUI.Borders.customLine(JBColor.border(), 0, 0, 0, 1));
            var categoryHeader = new JLabel("Templates");
            categoryHeader.setForeground(new JBColor(0x525D66, 0xAAB7C1));
            categoryHeader.setBorder(JBUI.Borders.empty(15, 13, 10, 13));
            var rail = new JPanel(new BorderLayout());
            rail.add(categoryHeader, BorderLayout.NORTH);
            rail.add(categories, BorderLayout.CENTER);
            categoryPanel.add(rail, BorderLayout.NORTH);
            var scroll = new JBScrollPane(gallery, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.setBorder(JBUI.Borders.empty());

            var panel = new JPanel(new BorderLayout());
            panel.setBorder(JBUI.Borders.customLine(JBColor.border(), 1, 0, 1, 0));
            panel.add(categoryPanel, BorderLayout.WEST);
            var previews = new JPanel(new BorderLayout());
            previews.add(scroll, BorderLayout.CENTER);
            var selectionDetails = new JPanel(new BorderLayout());
            selectionDetails.setBorder(JBUI.Borders.customLine(JBColor.border(), 1, 0, 0, 0));
            selectionDetails.add(description);
            previews.add(selectionDetails, BorderLayout.SOUTH);
            panel.add(previews, BorderLayout.CENTER);
            return panel;
        }

        private JPanel projectSetup() {
            var locationRow = new JPanel(new BorderLayout(JBUI.scale(8), 0));
            locationRow.add(location, BorderLayout.CENTER);
            locationRow.add(browse, BorderLayout.EAST);
            var labels = new JPanel(new GridLayout(0, 1, 0, JBUI.scale(12)));
            var fields = new JPanel(new GridLayout(0, 1, 0, JBUI.scale(12)));
            addField(labels, fields, "Project name", name, name);
            addField(labels, fields, "Package / bundle ID", packageId, packageId);
            addField(labels, fields, "Parent folder", locationRow, location);
            addField(labels, fields, "Language", language, language);
            addField(labels, fields, "Package manager", manager, manager);
            addField(labels, fields, "Minimum Android SDK", minSdk, minSdk);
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
                language.setEnabled(template.supportsJavaScript());
                if (!template.supportsJavaScript()) language.setSelectedIndex(1);
                language.setToolTipText(template.supportsJavaScript() ? null : "This starter provides TypeScript sources.");
                packageId.setEnabled(template != Template.LIBRARY);
                minSdk.setEnabled(template != Template.LIBRARY);
                if (template == Template.LIBRARY) minSdk.setSelectedIndex(0);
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
            if (template != Template.LIBRARY &&
                    !packageId.getText().trim().matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) {
                return new ValidationInfo("Enter a reverse-DNS identifier such as com.nativecore.myapp.", packageId);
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

    private static final class TemplatePreview extends JComponent {
        private static final Color PAPER = new Color(0xEAF1F5);
        private static final Color FRAME = new Color(0x718696);
        private static final Color INK = new Color(0x273D4B);
        private static final Color TINT = new Color(0xA8D6DB);
        private static final Color ACCENT = new Color(0x237984);
        private static final Color QUIET = new Color(0xCBD7DF);

        private final Template template;
        TemplatePreview(Template template) {
            this.template = template;
            setPreferredSize(JBUI.size(150, 132));
        }

        @Override protected void paintComponent(java.awt.Graphics graphics) {
            var g = (java.awt.Graphics2D) graphics.create();
            try {
                double scale = Math.min(Math.min(getWidth() / 140.0, getHeight() / 132.0), JBUI.scale(1.0f));
                if (scale <= 0) return;
                g.translate((getWidth() - 140 * scale) / 2, (getHeight() - 132 * scale) / 2);
                g.scale(scale, scale);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                switch (template) {
                    case EMPTY -> {
                        surface(g, 39, 6, 62, 120);
                        block(g, TINT, 59, 51, 22, 22);
                        block(g, FRAME, 56, 81, 28, 3);
                        block(g, QUIET, 61, 89, 18, 3);
                    }
                    case TABS -> {
                        surface(g, 39, 6, 62, 120);
                        block(g, ACCENT, 49, 36, 25, 4);
                        block(g, TINT, 49, 47, 42, 24);
                        block(g, QUIET, 49, 77, 42, 12);
                        block(g, QUIET, 44, 100, 52, 18);
                        for (int i = 0; i < 3; i++) {
                            block(g, i == 0 ? ACCENT : FRAME, 50 + 17 * i, 106, 6, 6);
                        }
                    }
                    case DRAWER -> {
                        surface(g, 39, 6, 62, 120);
                        block(g, INK, 46, 33, 23, 83);
                        block(g, TINT, 50, 42, 15, 11);
                        for (int i = 0; i < 3; i++) block(g, QUIET, 50, 61 + i * 12, 12, 2);
                        block(g, ACCENT, 74, 41, 16, 4);
                        block(g, TINT, 74, 53, 18, 17);
                        block(g, FRAME, 74, 78, 17, 3);
                        block(g, QUIET, 74, 86, 13, 3);
                    }
                    case NATIVEWIND -> {
                        surface(g, 39, 6, 62, 120);
                        block(g, ACCENT, 49, 36, 32, 4);
                        block(g, TINT, 49, 48, 42, 26);
                        block(g, ACCENT, 49, 81, 19, 16);
                        block(g, QUIET, 72, 81, 19, 16);
                        block(g, INK, 49, 104, 42, 9);
                    }
                    case COMMUNITY -> {
                        surface(g, 24, 22, 47, 92);
                        surface(g, 69, 12, 47, 92);
                        block(g, ACCENT, 33, 55, 24, 22);
                        block(g, TINT, 78, 43, 29, 31);
                        block(g, FRAME, 78, 83, 20, 3);
                    }
                    case WEB -> {
                        surface(g, 12, 24, 101, 72);
                        block(g, TINT, 20, 51, 56, 21);
                        block(g, FRAME, 20, 80, 35, 3);
                        surface(g, 91, 52, 36, 68);
                        block(g, TINT, 98, 78, 22, 15);
                        block(g, FRAME, 98, 100, 16, 3);
                    }
                    case LIBRARY -> {
                        surface(g, 29, 23, 82, 86);
                        block(g, TINT, 47, 53, 46, 34);
                        g.setColor(INK);
                        g.setFont(g.getFont().deriveFont(Font.BOLD, 15f));
                        g.drawString("</>", 56, 75);
                    }
                }
            } finally {
                g.dispose();
            }
        }

        private static void surface(java.awt.Graphics2D g, int x, int y, int width, int height) {
            g.setColor(PAPER);
            g.fillRoundRect(x, y, width, height, 12, 12);
            g.setColor(FRAME);
            g.drawRoundRect(x, y, width, height, 12, 12);
            block(g, INK, x + 5, y + 6, width - 10, 14);
            block(g, TINT, x + 9, y + 12, 7, 2);
        }

        private static void block(java.awt.Graphics2D g, Color color, int x, int y, int width, int height) {
            g.setColor(color);
            g.fillRoundRect(x, y, width, height, 4, 4);
        }
    }
}
