package dev.nativecore.ide;

import com.intellij.ide.RecentProjectListActionProvider;
import com.intellij.ide.RecentProjectsManager;
import com.intellij.ide.ReopenProjectAction;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.wm.WelcomeScreenTab;
import com.intellij.openapi.wm.WelcomeScreen;
import com.intellij.openapi.wm.WelcomeTabFactory;
import com.intellij.openapi.wm.impl.welcomeScreen.TabbedWelcomeScreen.DefaultWelcomeScreenTab;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBColor;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.JBUI;
import nativecore.NodeToolchain;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class LaunchpadTabs {
    public static final class Projects implements WelcomeTabFactory {
        @Override public List<WelcomeScreenTab> createWelcomeTabs(WelcomeScreen screen, Disposable disposable) {
            return List.of(new DefaultWelcomeScreenTab("Projects") {
                @Override protected JComponent buildComponent() { return new ProjectList(); }
            });
        }
    }

    public static final class Tooling implements WelcomeTabFactory {
        @Override public List<WelcomeScreenTab> createWelcomeTabs(WelcomeScreen screen, Disposable disposable) {
            return List.of(new DefaultWelcomeScreenTab("SDK & Tooling") {
                @Override protected JComponent buildComponent() { return tooling(); }
            });
        }
    }

    private static final class ProjectList extends JPanel {
        private final SearchTextField search = new SearchTextField(false);
        private final DefaultListModel<ReopenProjectAction> model = new DefaultListModel<>();
        private final JBList<ReopenProjectAction> list = new JBList<>(model);
        private Map<String, ReactNativeWorkspace> frameworks = Map.of();
        private List<ReopenProjectAction> recent = List.of();
        private int hovered = -1;

        ProjectList() {
            super(new BorderLayout(0, JBUI.scale(12)));
            setBorder(JBUI.Borders.empty(18));
            search.getTextEditor().getAccessibleContext().setAccessibleName("Filter recent projects");
            var controls = new JPanel(new BorderLayout(0, JBUI.scale(12)));
            var actions = new JPanel(new FlowLayout(FlowLayout.LEADING, JBUI.scale(6), 0));
            actions.add(button("New React Native Project", "WelcomeScreen.CreateNewProject"));
            actions.add(button("Open Project", "WelcomeScreen.OpenProject", "OpenFile"));
            actions.add(button("Clone Repository", "Vcs.VcsClone", "WelcomeScreen.GetFromVcs"));
            controls.add(search, BorderLayout.SOUTH);
            var heading = new JLabel("NativeCore", com.intellij.openapi.util.IconLoader.getIcon(
                    "/icons/nativecoreRun.svg", LaunchpadTabs.class), SwingConstants.LEADING);
            heading.setFont(heading.getFont().deriveFont(Font.BOLD, (float) JBUI.scale(22)));
            controls.add(heading, BorderLayout.NORTH);
            controls.add(actions, BorderLayout.CENTER);
            add(controls, BorderLayout.NORTH);

            list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            list.setFixedCellHeight(JBUI.scale(49));
            list.getEmptyText().setText("No recent projects");
            list.setCellRenderer((view, project, index, selected, focus) -> {
                var row = new JPanel(new BorderLayout(JBUI.scale(10), 0));
                row.setBorder(JBUI.Borders.empty(3, 8));
                row.setBackground(selected ? view.getSelectionBackground() : view.getBackground());
                var title = new JLabel(project.getProjectNameToDisplay());
                var path = new JLabel(project.getProjectPathToDisplay());
                title.setForeground(selected ? view.getSelectionForeground() : view.getForeground());
                path.setForeground(selected ? view.getSelectionForeground() : JBColor.GRAY);
                var details = new JPanel(new GridLayout(2, 1));
                details.setOpaque(false);
                details.add(title);
                details.add(path);
                var icon = new JLabel(project.getProjectIcon());
                row.add(icon, BorderLayout.WEST);
                row.add(details, BorderLayout.CENTER);
                var metadata = new JPanel(new FlowLayout(FlowLayout.TRAILING, JBUI.scale(12), JBUI.scale(10)));
                metadata.setOpaque(false);
                var framework = frameworks.getOrDefault(project.getProjectPath(), ReactNativeWorkspace.OTHER);
                if (framework.isMobile()) metadata.add(new JLabel(framework.isExpo() ? "Expo" : "Bare RN"));
                Long lastOpened = project.getActivationTimestamp();
                if (lastOpened != null && lastOpened > 0) {
                    var date = DateTimeFormatter.ofPattern("MMM d, HH:mm").withZone(ZoneId.systemDefault());
                    metadata.add(new JLabel(date.format(Instant.ofEpochMilli(lastOpened))));
                }
                var remove = new JLabel(index == hovered || selected ? "×" : " ", SwingConstants.CENTER);
                remove.setPreferredSize(JBUI.size(18, 18));
                metadata.add(remove);
                row.add(metadata, BorderLayout.EAST);
                return row;
            });
            list.addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent event) {
                    int index = rowAt(event);
                    if (index != hovered) { hovered = index; list.repaint(); }
                }
            });
            list.addMouseListener(new MouseAdapter() {
                @Override public void mouseExited(MouseEvent event) { hovered = -1; list.repaint(); }
                @Override public void mouseClicked(MouseEvent event) {
                    int index = rowAt(event);
                    if (index < 0 || !SwingUtilities.isLeftMouseButton(event)) return;
                    if (event.getX() >= list.getWidth() - JBUI.scale(36)) remove(model.get(index));
                    else execute(model.get(index), list);
                }
            });
            list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-project");
            list.getActionMap().put("open-project", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) {
                    if (list.getSelectedValue() != null) execute(list.getSelectedValue(), list);
                }
            });
            list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove-project");
            list.getActionMap().put("remove-project", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) {
                    if (list.getSelectedValue() != null) remove(list.getSelectedValue());
                }
            });
            search.addDocumentListener(new DocumentAdapter() {
                @Override protected void textChanged(DocumentEvent event) { filter(); }
            });
            search.getTextEditor().addActionListener(event -> {
                if (!model.isEmpty()) execute(model.get(0), list);
            });
            var scroll = new JBScrollPane(list);
            scroll.setBorder(JBUI.Borders.customLine(JBColor.border()));
            add(scroll, BorderLayout.CENTER);
            refresh();
        }

        private int rowAt(MouseEvent event) {
            int index = list.locationToIndex(event.getPoint());
            return index >= 0 && list.getCellBounds(index, index).contains(event.getPoint()) ? index : -1;
        }

        private void remove(ReopenProjectAction action) {
            RecentProjectsManager.getInstance().removePath(action.getProjectPath());
            refresh();
        }

        private void refresh() {
            recent = RecentProjectListActionProvider.getInstance().getActions().stream()
                .filter(ReopenProjectAction.class::isInstance).map(ReopenProjectAction.class::cast).toList();
            filter();
            var projects = recent;
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                var detected = new HashMap<String, ReactNativeWorkspace>();
                for (var project : projects) {
                    try {
                        detected.put(project.getProjectPath(), ReactNativeWorkspace.detect(Path.of(project.getProjectPath())));
                    } catch (java.nio.file.InvalidPathException ignored) { }
                }
                SwingUtilities.invokeLater(() -> {
                    if (recent == projects) { frameworks = detected; list.repaint(); }
                });
            });
        }

        private void filter() {
            String query = search.getText().strip().toLowerCase(Locale.ROOT);
            model.clear();
            for (var project : recent) {
                String candidate = project.getProjectNameToDisplay() + " " + project.getProjectPath();
                if (candidate.toLowerCase(Locale.ROOT).contains(query)) model.addElement(project);
            }
        }
    }

    private static JButton button(String label, String... actionIds) {
        var button = new JButton(label);
        var manager = ActionManager.getInstance();
        for (String id : actionIds) {
            var action = manager.getAction(id);
            if (action != null) {
                button.addActionListener(event -> execute(action, button));
                return button;
            }
        }
        button.setEnabled(false);
        return button;
    }

    private static void execute(com.intellij.openapi.actionSystem.AnAction action, Component source) {
        ActionManager.getInstance().tryToExecute(action, null, source, "WelcomeScreen", true);
    }

    private static JComponent tooling() {
        var panel = new JPanel(new BorderLayout(0, JBUI.scale(12)));
        panel.setBorder(JBUI.Borders.empty(18));
        var checks = new JPanel(new GridLayout(0, 2, JBUI.scale(18), JBUI.scale(8)));
        var refresh = new JButton("Refresh");
        var header = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        header.add(refresh);
        panel.add(header, BorderLayout.NORTH);
        var body = new JPanel(new BorderLayout());
        body.add(checks, BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        Runnable scan = () -> {
            refresh.setEnabled(false);
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                var roots = System.getenv();
                boolean sdk = List.of(roots.getOrDefault("ANDROID_HOME", ""), roots.getOrDefault("ANDROID_SDK_ROOT", ""),
                        Path.of(roots.getOrDefault("LOCALAPPDATA", System.getProperty("user.home")), "Android", "Sdk").toString())
                    .stream().filter(path -> !path.isBlank()).anyMatch(path -> Files.isDirectory(Path.of(path, "platform-tools")));
                boolean expo = onPath("expo") || RecentProjectListActionProvider.getInstance().getActions().stream()
                    .filter(ReopenProjectAction.class::isInstance).map(ReopenProjectAction.class::cast)
                    .anyMatch(project -> Files.isDirectory(Path.of(project.getProjectPath(), "node_modules", "expo")));
                var results = new boolean[]{onPath("node") || NodeToolchain.windowsNpmDirectory().isPresent(),
                    onPath("watchman"), sdk || onPath("adb"), onPath("javac") ||
                        Files.isRegularFile(Path.of(roots.getOrDefault("JAVA_HOME", ""), "bin",
                            File.separatorChar == '\\' ? "javac.exe" : "javac")), expo};
                SwingUtilities.invokeLater(() -> {
                    checks.removeAll();
                    String[] names = {"Node.js", "Watchman", "Android SDK / ADB", "Java / JDK", "Expo CLI"};
                    for (int i = 0; i < names.length; i++) {
                        checks.add(new JLabel(names[i]));
                        var status = new JLabel(results[i] ? "●  Detected" : "●  Not detected");
                        status.setForeground(results[i] ? new JBColor(0x237A43, 0x73B983) : new JBColor(0x8C5D06, 0xD8AA56));
                        checks.add(status);
                    }
                    refresh.setEnabled(true);
                    checks.revalidate();
                    checks.repaint();
                });
            });
        };
        refresh.addActionListener(event -> scan.run());
        scan.run();
        return panel;
    }

    private static boolean onPath(String executable) {
        for (String directory : System.getenv().getOrDefault("PATH", "").split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            try {
                for (String suffix : List.of("", ".exe", ".cmd")) {
                    if (Files.isRegularFile(Path.of(directory.replace("\"", ""), executable + suffix))) return true;
                }
            } catch (java.nio.file.InvalidPathException ignored) { }
        }
        return false;
    }
}
