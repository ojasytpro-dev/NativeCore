package com.nativecore.ui;

import nativecore.BackendBridge.RnProjectInfo;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Clean JetBrains-style React Native Scripts & Dependencies panel backed by workspace package.json.
 */
public final class ReactNativePanel extends IslandCard {
    public interface Controller {
        void loadProjectInfo(Consumer<RnProjectInfo> onLoaded, Consumer<String> onError);
        void runAction(String actionId, String value);
        void openConfigFile(String relativePath);
        void openNewScreenWizard();
        void launchDeepLink(String defaultScheme);
    }

    private final Controller controller;
    private final JLabel stackLabel = new JLabel("React Native");
    private final JLabel statusLabel = new JLabel("Ready");
    private final JTextField filterField = new JTextField();
    private final JPanel listBody = new JPanel();
    private final JPanel configLinks = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
    private RnProjectInfo currentInfo;

    public ReactNativePanel(Controller controller) {
        super(new BorderLayout(0, 0));
        this.controller = controller;

        JPanel toolbar = new JPanel(new BorderLayout(4, 0));
        toolbar.setOpaque(false);
        toolbar.setPreferredSize(new Dimension(1, 32));
        toolbar.setBorder(new EmptyBorder(0, 10, 0, 6));

        stackLabel.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12f));
        stackLabel.setForeground(NativeCoreTheme.TEXT);
        toolbar.add(stackLabel, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 2));
        actions.setOpaque(false);
        actions.add(NativeCoreTheme.iconButton("icons/file-tsx.svg", 14, "New React Native Screen / Component",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, controller::openNewScreenWizard));
        actions.add(NativeCoreTheme.iconButton("icons/package.svg", 14, "Install npm / Expo package...",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::promptInstallPackage));
        actions.add(NativeCoreTheme.iconButton("icons/stethoscope.svg", 14, "Check React Native setup (Doctor)",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> controller.runAction("doctor", "")));
        actions.add(NativeCoreTheme.iconButton("icons/refresh.svg", 14, "Refresh project dependencies",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::refresh));
        toolbar.add(actions, BorderLayout.EAST);

        filterField.putClientProperty("JTextField.placeholderText", "Filter scripts and packages...");
        filterField.setFont(NativeCoreTheme.UI.deriveFont(12f));
        filterField.setBorder(new EmptyBorder(4, 10, 4, 10));
        filterField.setBackground(NativeCoreTheme.CODE);
        filterField.setForeground(NativeCoreTheme.TEXT);
        filterField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { renderFiltered(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { renderFiltered(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { renderFiltered(); }
        });

        configLinks.setOpaque(false);
        configLinks.setBorder(new EmptyBorder(2, 6, 2, 6));

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(toolbar);
        top.add(divider());
        top.add(filterField);
        top.add(divider());
        top.add(configLinks);
        top.add(divider());
        add(top, BorderLayout.NORTH);

        listBody.setLayout(new BoxLayout(listBody, BoxLayout.Y_AXIS));
        listBody.setOpaque(false);

        JScrollPane scroll = new JScrollPane(listBody);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setPreferredSize(new Dimension(1, 24));
        footer.setBorder(new EmptyBorder(0, 10, 0, 10));
        statusLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        statusLabel.setForeground(NativeCoreTheme.MUTED);
        footer.add(statusLabel, BorderLayout.WEST);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.add(divider(), BorderLayout.NORTH);
        bottom.add(footer, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
    }

    public void refresh() {
        statusLabel.setText("Loading package.json...");
        controller.loadProjectInfo(
            info -> SwingUtilities.invokeLater(() -> {
                this.currentInfo = info;
                updateManifestBar(info);
                renderFiltered();
            }),
            err -> SwingUtilities.invokeLater(() -> {
                statusLabel.setText(err == null || err.isBlank() ? "No package.json workspace" : err);
            })
        );
    }

    private void updateManifestBar(RnProjectInfo info) {
        String fw = info.expo() ? "Expo " + info.expoVersion() : "RN " + info.reactNativeVersion();
        stackLabel.setText(fw.trim());

        configLinks.removeAll();
        configLinks.add(linkButton("package.json", () -> controller.openConfigFile("package.json")));
        if (info.expo()) {
            configLinks.add(linkButton("app.json", () -> controller.openConfigFile("app.json")));
        }
        if (info.typescript()) {
            configLinks.add(linkButton("tsconfig.json", () -> controller.openConfigFile("tsconfig.json")));
        }
        configLinks.revalidate();
        configLinks.repaint();
    }

    private void renderFiltered() {
        RnProjectInfo info = currentInfo;
        listBody.removeAll();
        if (info == null) {
            listBody.revalidate();
            listBody.repaint();
            return;
        }
        String q = filterField.getText() == null ? "" : filterField.getText().trim().toLowerCase(Locale.ROOT);

        Map<String, String> scripts = info.scripts() != null ? info.scripts() : Map.of();
        int scriptShown = 0;
        listBody.add(sectionHeader("Scripts", scripts.size()));
        for (var entry : scripts.entrySet()) {
            if (!q.isEmpty() && !entry.getKey().toLowerCase(Locale.ROOT).contains(q)
                    && !entry.getValue().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            listBody.add(scriptRow(entry.getKey(), entry.getValue()));
            scriptShown++;
        }
        if (scriptShown == 0) {
            listBody.add(quietRow("No matching scripts"));
        }

        Map<String, String> versions = info.dependencyVersions() != null ? info.dependencyVersions() : Map.of();
        listBody.add(sectionHeader("Dependencies", versions.size()));
        int depShown = 0;
        for (var entry : versions.entrySet()) {
            if (!q.isEmpty() && !entry.getKey().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            listBody.add(dependencyRow(entry.getKey(), entry.getValue()));
            depShown++;
        }
        if (depShown == 0) {
            listBody.add(quietRow("No matching dependencies"));
        }

        listBody.add(Box.createVerticalGlue());
        statusLabel.setText(scripts.size() + " scripts · " + versions.size() + " packages");
        listBody.revalidate();
        listBody.repaint();
    }

    private JPanel scriptRow(String name, String cmd) {
        JPanel row = hoverRow(() -> controller.runAction("npm_script", name));
        row.setLayout(new BorderLayout(6, 0));
        row.setBorder(new EmptyBorder(3, 12, 3, 8));

        JLabel icon = new JLabel(NativeCoreTheme.svg("icons/play.svg", 12, NativeCoreTheme.EMERALD));
        row.add(icon, BorderLayout.WEST);

        JLabel nameLbl = new JLabel(name);
        nameLbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
        nameLbl.setForeground(NativeCoreTheme.TEXT);

        JLabel cmdLbl = new JLabel("  " + cmd);
        cmdLbl.setFont(NativeCoreTheme.MONO.deriveFont(11f));
        cmdLbl.setForeground(NativeCoreTheme.DIM);

        JPanel text = new JPanel(new BorderLayout());
        text.setOpaque(false);
        text.add(nameLbl, BorderLayout.WEST);
        text.add(cmdLbl, BorderLayout.CENTER);
        row.add(text, BorderLayout.CENTER);
        row.setToolTipText("Click to run 'npm run " + name + "'");
        return row;
    }

    private JPanel dependencyRow(String pkg, String version) {
        JPanel row = hoverRow(null);
        row.setLayout(new BorderLayout(8, 0));
        row.setBorder(new EmptyBorder(3, 12, 3, 10));

        JLabel icon = new JLabel(NativeCoreTheme.svg("icons/package.svg", 12, NativeCoreTheme.ICON_DEFAULT));
        row.add(icon, BorderLayout.WEST);

        JLabel nameLbl = new JLabel(pkg);
        nameLbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
        nameLbl.setForeground(NativeCoreTheme.TEXT);
        row.add(nameLbl, BorderLayout.CENTER);

        JLabel verLbl = new JLabel(version);
        verLbl.setFont(NativeCoreTheme.MONO.deriveFont(11f));
        verLbl.setForeground(NativeCoreTheme.MUTED);
        row.add(verLbl, BorderLayout.EAST);
        return row;
    }

    private void promptInstallPackage() {
        String pkg = JOptionPane.showInputDialog(this,
            "Enter npm / Expo package name (e.g. react-native-reanimated, expo-image):",
            "Install Package",
            JOptionPane.QUESTION_MESSAGE);
        if (pkg != null && !pkg.isBlank()) {
            controller.runAction("install_rn_pkg", pkg.trim());
        }
    }

    private static JPanel hoverRow(Runnable onDoubleOrSingleClick) {
        final boolean[] hover = {false};
        JPanel row = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                if (hover[0]) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRect(0, 0, getWidth(), getHeight());
                }
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        if (onDoubleOrSingleClick != null) {
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        row.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { hover[0] = true; row.repaint(); }
            @Override public void mouseExited(MouseEvent e) { hover[0] = false; row.repaint(); }
            @Override public void mouseClicked(MouseEvent e) {
                if (onDoubleOrSingleClick != null && e.getClickCount() >= 1) onDoubleOrSingleClick.run();
            }
        });
        return row;
    }

    private static JPanel sectionHeader(String title, int count) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(new EmptyBorder(8, 10, 4, 10));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        JLabel lbl = new JLabel(title + " (" + count + ")");
        lbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11f));
        lbl.setForeground(NativeCoreTheme.DIM);
        p.add(lbl, BorderLayout.WEST);
        return p;
    }

    private static JPanel quietRow(String msg) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(new EmptyBorder(4, 14, 4, 10));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        JLabel l = new JLabel(msg);
        l.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        l.setForeground(NativeCoreTheme.DIM);
        p.add(l, BorderLayout.WEST);
        return p;
    }

    private static JButton linkButton(String label, Runnable action) {
        final boolean[] hover = {false};
        JButton b = new JButton(label);
        b.setFont(NativeCoreTheme.UI.deriveFont(11f));
        b.setForeground(NativeCoreTheme.MUTED);
        b.setOpaque(false);
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setBorder(new EmptyBorder(2, 6, 2, 6));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { hover[0] = true; b.setForeground(NativeCoreTheme.TEXT); }
            @Override public void mouseExited(MouseEvent e) { hover[0] = false; b.setForeground(NativeCoreTheme.MUTED); }
        });
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JComponent divider() {
        JPanel p = new JPanel();
        p.setOpaque(true);
        p.setBackground(NativeCoreTheme.HAIRLINE);
        p.setPreferredSize(new Dimension(1, 1));
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        return p;
    }
}
