package com.nativecore.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

/** Quiet, interactive workspace telemetry. Breadcrumbs live with the editor. */
public final class StatusBarStrip extends JPanel {
    private final JLabel branch = new JLabel("No Git", NativeCoreTheme.svg("icons/git-branch.svg", 12, NativeCoreTheme.MUTED), SwingConstants.LEFT);
    private final JButton metro = item("Metro stopped");
    private final JButton device = item("No device");
    private final JButton cursor = item("Ln 1, Col 1");
    private final JButton indent = item("2 spaces");
    private final JLabel telemetry = new JLabel();

    public StatusBarStrip() {
        super(new BorderLayout(8, 0));
        setOpaque(false);
        setPreferredSize(new Dimension(1, 26));
        setBorder(new EmptyBorder(0, 12, 2, 12));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        branch.setFont(NativeCoreTheme.UI.deriveFont(11f));
        branch.setForeground(NativeCoreTheme.MUTED);
        branch.setIconTextGap(6);
        left.add(branch);
        left.add(metro);
        device.setIcon(NativeCoreTheme.svg("icons/smartphone.svg", 12, NativeCoreTheme.MUTED));
        left.add(device);
        add(left);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);
        telemetry.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
        telemetry.setForeground(NativeCoreTheme.MUTED);
        telemetry.setVisible(false);
        right.add(telemetry);
        right.add(cursor);
        JLabel encoding = new JLabel("UTF-8");
        encoding.setForeground(NativeCoreTheme.DIM);
        encoding.setFont(NativeCoreTheme.UI.deriveFont(11f));
        right.add(encoding);
        right.add(indent);
        add(right, BorderLayout.EAST);
    }

    private static JButton item(String text) {
        JButton button = new JButton(text);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.setFont(NativeCoreTheme.UI.deriveFont(11f));
        button.setForeground(NativeCoreTheme.MUTED);
        button.setMargin(new Insets(3, 4, 3, 4));
        return button;
    }

    public void setActions(Runnable onMetroToggle, Runnable onGoToLine, Runnable onToggleIndent, Runnable onDeviceToggle) {
        metro.setToolTipText("Start or stop Metro");
        metro.addActionListener(event -> onMetroToggle.run());
        cursor.setToolTipText("Go to line · Ctrl+G");
        cursor.addActionListener(event -> onGoToLine.run());
        indent.setToolTipText("Toggle 2 or 4 space indentation");
        indent.addActionListener(event -> onToggleIndent.run());
        device.setToolTipText("Show or hide Running Devices");
        device.addActionListener(event -> onDeviceToggle.run());
    }

    public void setBranch(String name) { branch.setText(name == null || name.isBlank() ? "No Git" : name); }
    public void setMetro(boolean running) {
        metro.setText(running ? "Metro running" : "Metro stopped");
        metro.setForeground(running ? NativeCoreTheme.EMERALD : NativeCoreTheme.MUTED);
    }
    public void setDeviceStatus(String status) {
        String value = status == null || status.isBlank() ? "No device" : status;
        device.setText(value.length() > 28 ? value.substring(0, 27) + "…" : value);
        device.setToolTipText(value + " · Toggle Running Devices");
    }
    public void setPosition(int line, int col) { cursor.setText("Ln " + line + ", Col " + col); }
    public void setIndent(int spaces) { indent.setText(spaces + " spaces"); }
    public void setStreamTelemetry(String value) {
        telemetry.setText(value == null ? "" : value);
        telemetry.setVisible(value != null && !value.isBlank());
    }
}
