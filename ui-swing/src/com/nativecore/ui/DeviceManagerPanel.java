package com.nativecore.ui;

import nativecore.BackendBridge.AvdInfo;
import nativecore.BackendBridge.DeviceInfo;
import nativecore.BackendBridge.SdkStatus;
import nativecore.BackendBridge.SystemImageInfo;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Android Studio-style Device Manager table displaying Name, API, Type, and Start/Stop/Overflow actions.
 */
public final class DeviceManagerPanel extends IslandCard {
    public record State(
        SdkStatus sdk,
        List<AvdInfo> avds,
        List<DeviceInfo> devices,
        List<SystemImageInfo> systemImages
    ) {}

    public interface Controller {
        void loadState(Consumer<State> onLoaded, Consumer<String> onError);
        CompletableFuture<String> launchAvd(String avdName, boolean coldBoot, boolean docked);
        CompletableFuture<Void> stopEmulator(String serial);
        CompletableFuture<Void> wipeAvd(String avdName);
        CompletableFuture<Void> createAvd(String avdName, String systemImagePkg, String deviceProfile);
        CompletableFuture<Void> deleteAvd(String avdName);
        void openInRunningDevices(String serial);
    }

    private sealed interface RowItem permits AvdRow, ConnectedRow {
        default boolean virtual() {
            return this instanceof AvdRow || this instanceof ConnectedRow(DeviceInfo d) && "emulator".equals(d.kind());
        }
    }
    private record AvdRow(AvdInfo avd) implements RowItem {}
    private record ConnectedRow(DeviceInfo dev) implements RowItem {}

    private final Controller controller;
    private final DeviceTableModel model = new DeviceTableModel();
    private final JTable table = new JTable(model);
    private final JLabel statusLabel = new JLabel("Ready");
    private final JPanel bottomBar = new JPanel(new BorderLayout());
    private final JButton createBtn;
    private final JButton refreshBtn;

    private List<SystemImageInfo> cachedImages = new ArrayList<>();
    private SdkStatus cachedSdk = new SdkStatus("", "", "", "", "", false);
    private int hoveredRow = -1;
    private int sortCol = 0;
    private boolean sortAsc = true;
    private boolean virtualFirst = true;
    private boolean busy;

    public DeviceManagerPanel(Controller controller) {
        super(new BorderLayout(0, 0));
        this.controller = controller;

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        toolbar.setOpaque(false);
        toolbar.setPreferredSize(new Dimension(1, 32));
        toolbar.setBorder(new EmptyBorder(1, 6, 1, 6));

        JButton groupBtn = createGroupToggleButton();
        createBtn = createAddDeviceButton();
        JButton wirelessBtn = createWifiPairButton();
        refreshBtn = NativeCoreTheme.iconButton("icons/refresh.svg", 14, "Refresh devices and AVDs",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.ICON_DEFAULT, Color.WHITE, this::refresh);

        toolbar.add(groupBtn);
        toolbar.add(toolbarDivider());
        toolbar.add(createBtn);
        toolbar.add(wirelessBtn);
        toolbar.add(refreshBtn);

        JPanel topWrap = new JPanel(new BorderLayout());
        topWrap.setOpaque(false);
        topWrap.add(toolbar, BorderLayout.CENTER);
        topWrap.add(divider(), BorderLayout.SOUTH);
        add(topWrap, BorderLayout.NORTH);

        configureTable();
        JScrollPane scroll = new JScrollPane(table);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBackground(NativeCoreTheme.ISLAND);
        scroll.getViewport().setBackground(NativeCoreTheme.ISLAND);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setPreferredSize(new Dimension(1, 22));
        footer.setBorder(new EmptyBorder(0, 10, 0, 10));
        statusLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        statusLabel.setForeground(NativeCoreTheme.MUTED);
        footer.add(statusLabel, BorderLayout.WEST);

        bottomBar.setOpaque(false);
        bottomBar.add(divider(), BorderLayout.NORTH);
        bottomBar.add(footer, BorderLayout.CENTER);
        bottomBar.setVisible(false);
        add(bottomBar, BorderLayout.SOUTH);
    }

    private JButton createGroupToggleButton() {
        JButton b = new JButton() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (virtualFirst || getModel().isRollover()) {
                    g.setColor(getModel().isRollover() ? NativeCoreTheme.ELEVATED_HOVER : NativeCoreTheme.ELEVATED);
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 6, 6);
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                g.setColor(NativeCoreTheme.ICON_DEFAULT);
                g.setStroke(new BasicStroke(1.2f));
                g.drawRoundRect(cx - 5, cy - 5, 4, 4, 1, 1);
                g.drawRoundRect(cx + 1, cy - 5, 4, 4, 1, 1);
                g.drawRoundRect(cx - 5, cy + 1, 4, 4, 1, 1);
                g.drawRoundRect(cx + 1, cy + 1, 4, 4, 1, 1);
                g.dispose();
            }
        };
        b.setPreferredSize(new Dimension(24, 24));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText("Group Virtual / Physical Devices");
        b.addActionListener(e -> { virtualFirst = !virtualFirst; b.repaint(); model.sortRows(sortCol, sortAsc, virtualFirst); });
        return b;
    }

    private JButton createAddDeviceButton() {
        JButton b = new JButton() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (getModel().isRollover()) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 6, 6);
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                g.setColor(isEnabled() ? (getModel().isRollover() ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT) : NativeCoreTheme.META_GRAY);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx - 5, cy, cx + 3, cy);
                g.drawLine(cx - 1, cy - 4, cx - 1, cy + 4);
                g.drawRoundRect(cx + 2, cy + 1, 4, 6, 1, 1);
                g.dispose();
            }
        };
        b.setPreferredSize(new Dimension(24, 24));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText("Create Virtual Device");
        b.addActionListener(e -> showCreateAvdDialog());
        return b;
    }

    private JButton createWifiPairButton() {
        JButton b = new JButton() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (getModel().isRollover()) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 6, 6);
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2 + 2;
                g.setColor(NativeCoreTheme.EMERALD);
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawArc(cx - 6, cy - 8, 12, 12, 38, 104);
                g.drawArc(cx - 4, cy - 5, 8, 8, 38, 104);
                g.fillOval(cx - 1, cy - 1, 3, 3);
                g.dispose();
            }
        };
        b.setPreferredSize(new Dimension(24, 24));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText("Pair / Connect Wireless ADB");
        b.addActionListener(e -> promptWirelessInfo());
        return b;
    }

    private static JComponent toolbarDivider() {
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setOpaque(false);
        wrap.setPreferredSize(new Dimension(6, 22));
        JPanel line = new JPanel();
        line.setOpaque(true);
        line.setBackground(NativeCoreTheme.HAIRLINE);
        line.setPreferredSize(new Dimension(1, 14));
        wrap.add(line);
        return wrap;
    }

    private void configureTable() {
        table.setRowHeight(46);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setBackground(NativeCoreTheme.ISLAND);
        table.setForeground(NativeCoreTheme.TEXT);
        table.setSelectionBackground(new Color(0x2E, 0x43, 0x6E));
        table.setSelectionForeground(Color.WHITE);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);

        JTableHeader header = table.getTableHeader();
        header.setReorderingAllowed(false);
        header.setBackground(NativeCoreTheme.ISLAND);
        header.setForeground(NativeCoreTheme.MUTED);
        header.setFont(NativeCoreTheme.UI.deriveFont(12f));
        header.setPreferredSize(new Dimension(1, 26));
        header.setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object val, boolean sel, boolean foc, int r, int c) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, val, false, false, r, c);
                lbl.setBackground(NativeCoreTheme.ISLAND);
                lbl.setForeground(NativeCoreTheme.MUTED);
                lbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
                String text = val == null ? "" : val.toString();
                if (c == sortCol && !text.isEmpty()) {
                    lbl.setText((sortAsc ? "^  " : "v  ") + text);
                } else {
                    lbl.setText(text);
                }
                lbl.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, c < 3 ? 1 : 0, NativeCoreTheme.HAIRLINE),
                    new EmptyBorder(0, c == 0 ? 12 : 8, 0, 8)
                ));
                return lbl;
            }
        });
        header.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int c = table.columnAtPoint(e.getPoint());
                if (c >= 0 && c <= 2) {
                    if (sortCol == c) sortAsc = !sortAsc;
                    else { sortCol = c; sortAsc = true; }
                    model.sortRows(sortCol, sortAsc, virtualFirst);
                    header.repaint();
                }
            }
        });

        var cm = table.getColumnModel();
        cm.getColumn(0).setPreferredWidth(220);
        cm.getColumn(1).setPreferredWidth(54);
        cm.getColumn(1).setMaxWidth(76);
        cm.getColumn(2).setPreferredWidth(64);
        cm.getColumn(2).setMaxWidth(84);
        cm.getColumn(3).setPreferredWidth(64);
        cm.getColumn(3).setMaxWidth(72);

        cm.getColumn(0).setCellRenderer(new NameRenderer());
        cm.getColumn(1).setCellRenderer(new TextColRenderer());
        cm.getColumn(2).setCellRenderer(new TextColRenderer());
        cm.getColumn(3).setCellRenderer(new ActionsRenderer());

        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int r = table.rowAtPoint(e.getPoint());
                if (r != hoveredRow) { hoveredRow = r; table.repaint(); }
                int c = table.columnAtPoint(e.getPoint());
                table.setCursor(c == 3 && r >= 0
                    ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    : Cursor.getDefaultCursor());
            }

            @Override public void mouseExited(MouseEvent e) {
                if (hoveredRow != -1) { hoveredRow = -1; table.repaint(); }
                table.setCursor(Cursor.getDefaultCursor());
            }

            @Override public void mouseClicked(MouseEvent e) {
                int row = table.rowAtPoint(e.getPoint());
                int col = table.columnAtPoint(e.getPoint());
                if (row < 0 || row >= model.rows.size()) return;
                table.setRowSelectionInterval(row, row);
                RowItem item = model.rows.get(row);

                if (SwingUtilities.isRightMouseButton(e)) {
                    showRowContextMenu(item, table, e.getX(), e.getY());
                    return;
                }
                if (col == 3 && SwingUtilities.isLeftMouseButton(e)) {
                    Rectangle cellRect = table.getCellRect(row, col, false);
                    int relX = e.getX() - cellRect.x;
                    if (relX < cellRect.width - 26) {
                        handlePrimaryAction(item);
                    } else {
                        showRowContextMenu(item, table, cellRect.x + cellRect.width - 10, cellRect.y + cellRect.height);
                    }
                    return;
                }
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    handlePrimaryAction(item);
                }
            }
        };
        table.addMouseListener(mouse);
        table.addMouseMotionListener(mouse);
    }

    public void refresh() {
        statusLabel.setText("Scanning Android SDK...");
        controller.loadState(state -> SwingUtilities.invokeLater(() -> renderState(state)),
            err -> SwingUtilities.invokeLater(() -> {
                statusLabel.setText("SDK error: " + err);
                statusLabel.setForeground(NativeCoreTheme.ROSE);
            }));
    }

    private void renderState(State state) {
        this.cachedSdk = state.sdk();
        this.cachedImages = state.systemImages() != null ? state.systemImages() : List.of();
        createBtn.setEnabled(!busy && state.sdk() != null && !state.sdk().avdmanager().isEmpty());

        List<RowItem> items = new ArrayList<>();
        List<AvdInfo> avds = state.avds() == null ? List.of() : state.avds();
        for (AvdInfo avd : avds) {
            items.add(new AvdRow(avd));
        }
        List<DeviceInfo> devs = state.devices() == null ? List.of() : state.devices();
        for (DeviceInfo dev : devs) {
            if (avds.stream().noneMatch(avd -> dev.id().equals(avd.runningSerial()))) {
                items.add(new ConnectedRow(dev));
            }
        }
        model.setRows(items);
        model.sortRows(sortCol, sortAsc, virtualFirst);

        if (state.sdk() == null || !state.sdk().ready()) {
            statusLabel.setText("Android SDK not found (check ANDROID_HOME)");
            statusLabel.setForeground(NativeCoreTheme.ROSE);
            bottomBar.setVisible(true);
        } else if (!busy) {
            statusLabel.setText("Ready");
            statusLabel.setForeground(NativeCoreTheme.MUTED);
            bottomBar.setVisible(false);
        }
    }

    private void handlePrimaryAction(RowItem item) {
        if (item instanceof AvdRow(AvdInfo avd)) {
            boolean running = "running".equalsIgnoreCase(avd.state()) && !avd.runningSerial().isEmpty();
            if (running) {
                controller.openInRunningDevices(avd.runningSerial());
            } else {
                launchAvd(avd, false, true);
            }
        } else if (item instanceof ConnectedRow(DeviceInfo dev)) {
            controller.openInRunningDevices(dev.id());
        }
    }

    private void showRowContextMenu(RowItem item, Component anchor, int x, int y) {
        JPopupMenu menu = new JPopupMenu();
        if (item instanceof AvdRow(AvdInfo avd)) {
            boolean running = "running".equalsIgnoreCase(avd.state()) && !avd.runningSerial().isEmpty();
            if (running) {
                JMenuItem focus = new JMenuItem("Open in Device Preview");
                focus.addActionListener(e -> controller.openInRunningDevices(avd.runningSerial()));
                menu.add(focus);

                JMenuItem stop = new JMenuItem("Stop");
                stop.addActionListener(e -> runAsyncOp("Stopping " + avd.runningSerial() + "...",
                    controller.stopEmulator(avd.runningSerial())));
                menu.add(stop);
            } else {
                JMenuItem start = new JMenuItem("Start");
                start.addActionListener(e -> launchAvd(avd, false, true));
                menu.add(start);

                JMenuItem cold = new JMenuItem("Cold Boot");
                cold.addActionListener(e -> launchAvd(avd, true, true));
                menu.add(cold);

                JMenuItem windowed = new JMenuItem("Start Standalone Window");
                windowed.addActionListener(e -> launchAvd(avd, false, false));
                menu.add(windowed);

                menu.addSeparator();

                JMenuItem wipe = new JMenuItem("Wipe Data");
                wipe.addActionListener(e -> {
                    if (JOptionPane.showConfirmDialog(this,
                        "Wipe user data for \"" + avd.displayName() + "\"?",
                        "Wipe Data", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                        runAsyncOp("Wiping " + avd.name() + "...", controller.wipeAvd(avd.name()));
                    }
                });
                menu.add(wipe);

                JMenuItem del = new JMenuItem("Delete");
                del.addActionListener(e -> {
                    if (JOptionPane.showConfirmDialog(this,
                        "Delete AVD \"" + avd.displayName() + "\"?",
                        "Delete Virtual Device", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                        runAsyncOp("Deleting " + avd.name() + "...", controller.deleteAvd(avd.name()));
                    }
                });
                menu.add(del);
            }
        } else if (item instanceof ConnectedRow(DeviceInfo dev)) {
            JMenuItem open = new JMenuItem("Open in Device Preview");
            open.addActionListener(e -> controller.openInRunningDevices(dev.id()));
            menu.add(open);
        }
        menu.show(anchor, x, y);
    }

    private void promptWirelessInfo() {
        JOptionPane.showMessageDialog(this,
            "Use Device Preview -> Connect Wireless ADB (host:port) or run `adb connect <ip>:<port>`.",
            "Wireless ADB", JOptionPane.INFORMATION_MESSAGE);
    }

    private void launchAvd(AvdInfo avd, boolean coldBoot, boolean docked) {
        if (busy) return;
        setBusy(true, "Booting " + avd.displayName() + "...");
        controller.launchAvd(avd.name(), coldBoot, docked).whenComplete((serial, err) -> SwingUtilities.invokeLater(() -> {
            setBusy(false, null);
            if (err != null) {
                statusLabel.setText("Boot failed: " + rootMessage(err));
                statusLabel.setForeground(NativeCoreTheme.ROSE);
                bottomBar.setVisible(true);
            } else {
                bottomBar.setVisible(false);
                if (serial != null && !serial.isEmpty()) {
                    controller.openInRunningDevices(serial);
                }
            }
            refresh();
        }));
    }

    private void runAsyncOp(String progressText, CompletableFuture<Void> op) {
        if (busy) return;
        setBusy(true, progressText);
        op.whenComplete((ignored, err) -> SwingUtilities.invokeLater(() -> {
            setBusy(false, null);
            if (err != null) {
                statusLabel.setText("Error: " + rootMessage(err));
                statusLabel.setForeground(NativeCoreTheme.ROSE);
                bottomBar.setVisible(true);
            } else {
                bottomBar.setVisible(false);
            }
            refresh();
        }));
    }

    private void showCreateAvdDialog() {
        if (cachedImages.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                "No Android system images found in:\n" + cachedSdk.sdkRoot() + "\\system-images",
                "System Image Required", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(owner, "Create Virtual Device", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout(0, 12));
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(new EmptyBorder(14, 16, 6, 16));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(5, 4, 5, 6);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;

        JTextField nameField = new JTextField(22);
        JComboBox<SystemImageInfo> imageCombo = new JComboBox<>(cachedImages.toArray(new SystemImageInfo[0]));
        imageCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                if (value instanceof SystemImageInfo img) setText(img.display());
                return this;
            }
        });
        JComboBox<String> profileCombo = new JComboBox<>();
        profileCombo.setEditable(true);
        profileCombo.setPrototypeDisplayValue("Android hardware profile");
        profileCombo.setToolTipText("Leave blank for the SDK default or enter a profile ID");
        CompletableFuture.supplyAsync(nativecore.AndroidEmulators::hardwareProfiles)
            .thenAccept(profiles -> SwingUtilities.invokeLater(() -> {
                if (!dialog.isDisplayable()) return;
                Object entered = profileCombo.getEditor().getItem();
                profileCombo.setModel(new DefaultComboBoxModel<>(profiles.toArray(String[]::new)));
                profileCombo.setSelectedItem(entered);
            }));

        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0; form.add(new JLabel("AVD Name:"), gc);
        gc.gridx = 1; gc.weightx = 1; form.add(nameField, gc);
        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0; form.add(new JLabel("System Image:"), gc);
        gc.gridx = 1; gc.weightx = 1; form.add(imageCombo, gc);
        gc.gridx = 0; gc.gridy = 2; gc.weightx = 0; form.add(new JLabel("Hardware Profile:"), gc);
        gc.gridx = 1; gc.weightx = 1; form.add(profileCombo, gc);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 10));
        btns.setBorder(new EmptyBorder(0, 12, 6, 12));
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        JButton create = new JButton("Create");
        create.addActionListener(e -> {
            String name = nameField.getText().trim();
            if (!name.matches("[A-Za-z0-9._-]+")) {
                JOptionPane.showMessageDialog(dialog, "AVD name must match [A-Za-z0-9._-]+");
                return;
            }
            SystemImageInfo img = (SystemImageInfo) imageCombo.getSelectedItem();
            String profile = java.util.Objects.toString(profileCombo.getEditor().getItem(), "").trim();
            dialog.dispose();
            runAsyncOp("Creating AVD " + name + "...", controller.createAvd(name, img.pkg(), profile));
        });
        btns.add(cancel);
        btns.add(create);

        dialog.add(form, BorderLayout.CENTER);
        dialog.add(btns, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void setBusy(boolean busyState, String message) {
        this.busy = busyState;
        createBtn.setEnabled(!busyState && cachedSdk.avdmanager() != null && !cachedSdk.avdmanager().isEmpty());
        refreshBtn.setEnabled(!busyState);
        if (message != null) {
            statusLabel.setText(message);
            statusLabel.setForeground(NativeCoreTheme.TEXT);
            bottomBar.setVisible(true);
        } else if (!busyState) {
            bottomBar.setVisible(false);
        }
    }

    private static final class DeviceTableModel extends AbstractTableModel {
        private static final String[] COLS = {"Name", "API", "Type", ""};
        private List<RowItem> rows = List.of();

        void setRows(List<RowItem> rows) {
            this.rows = new ArrayList<>(rows);
            fireTableDataChanged();
        }

        void sortRows(int col, boolean asc, boolean virtualFirst) {
            List<RowItem> copy = new ArrayList<>(rows);
            copy.sort((a, b) -> {
                if (virtualFirst) {
                    int ta = a.virtual() ? 0 : 1;
                    int tb = b.virtual() ? 0 : 1;
                    if (ta != tb) return Integer.compare(ta, tb);
                }
                String sa = String.valueOf(rowSortKey(a, col));
                String sb = String.valueOf(rowSortKey(b, col));
                int cmp = sa.compareToIgnoreCase(sb);
                return asc ? cmp : -cmp;
            });
            this.rows = copy;
            fireTableDataChanged();
        }

        private static String rowSortKey(RowItem item, int col) {
            if (item instanceof AvdRow(AvdInfo avd)) {
                return switch (col) {
                    case 1 -> !avd.apiText().isEmpty() ? avd.apiText() : String.valueOf(avd.apiLevel());
                    case 2 -> "Virtual";
                    default -> avd.displayName().isEmpty() ? avd.name() : avd.displayName();
                };
            }
            ConnectedRow p = (ConnectedRow) item;
            return switch (col) {
                case 1 -> "";
                case 2 -> p.virtual() ? "Virtual" : "Physical";
                default -> p.dev().name().isEmpty() ? p.dev().id() : p.dev().name();
            };
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int c) { return COLS[c]; }

        @Override public Object getValueAt(int r, int c) {
            RowItem item = rows.get(r);
            if (item instanceof AvdRow(AvdInfo avd)) {
                return switch (c) {
                    case 0 -> avd;
                    case 1 -> !avd.apiText().isEmpty() ? avd.apiText() : (avd.apiLevel() > 0 ? String.valueOf(avd.apiLevel()) : "-");
                    case 2 -> "Virtual";
                    default -> avd;
                };
            }
            ConnectedRow p = (ConnectedRow) item;
            return switch (c) {
                case 0 -> p.dev();
                case 1 -> "-";
                case 2 -> p.virtual() ? "Virtual" : "Physical";
                default -> p.dev();
            };
        }
    }

    private Color rowBackground(JTable tbl, int row, boolean selected) {
        if (selected) return tbl.getSelectionBackground();
        if (row == hoveredRow) return NativeCoreTheme.ELEVATED_HOVER;
        return NativeCoreTheme.ISLAND;
    }

    private final class NameRenderer extends JPanel implements TableCellRenderer {
        private final JComponent iconBadge = new JComponent() {
            private final Icon phoneIcon = NativeCoreTheme.svg("icons/smartphone.svg", 16, NativeCoreTheme.ICON_DEFAULT);
            private final Icon phoneSelectedIcon = NativeCoreTheme.svg("icons/smartphone.svg", 16, Color.WHITE);
            { setPreferredSize(new Dimension(20, 20)); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                (badgeSelected ? phoneSelectedIcon : phoneIcon).paintIcon(this, g, 0, 2);
                g.setColor(rowBackground(table, badgeRow, badgeSelected));
                g.fillRoundRect(9, 10, 9, 9, 3, 3);
                if (badgeRunning) {
                    g.setColor(NativeCoreTheme.EMERALD);
                    g.fillOval(11, 12, 6, 6);
                } else {
                    g.setColor(badgePhysical ? NativeCoreTheme.ACCENT : Color.decode("#9D7BF2"));
                    g.setStroke(new BasicStroke(1.2f));
                    g.drawRect(11, 12, 6, 5);
                }
                g.dispose();
            }
        };
        private final JLabel nameLbl = new JLabel();
        private final JLabel subLbl = new JLabel();
        private boolean badgeSelected;
        private boolean badgeRunning;
        private boolean badgePhysical;
        private int badgeRow;

        NameRenderer() {
            super(new BorderLayout(8, 0));
            setBorder(new EmptyBorder(4, 12, 4, 6));
            JPanel text = new JPanel();
            text.setOpaque(false);
            text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
            nameLbl.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            subLbl.setFont(NativeCoreTheme.UI.deriveFont(11f));
            text.add(nameLbl);
            text.add(subLbl);
            add(iconBadge, BorderLayout.WEST);
            add(text, BorderLayout.CENTER);
        }

        @Override
        public Component getTableCellRendererComponent(JTable tbl, Object val, boolean sel, boolean foc, int row, int col) {
            setBackground(rowBackground(tbl, row, sel));
            this.badgeSelected = sel;
            this.badgeRow = row;
            if (val instanceof AvdInfo avd) {
                boolean running = "running".equalsIgnoreCase(avd.state()) && !avd.runningSerial().isEmpty();
                this.badgeRunning = running;
                this.badgePhysical = false;
                nameLbl.setText(avd.displayName().isEmpty() ? avd.name() : avd.displayName());
                nameLbl.setForeground(sel ? Color.WHITE : NativeCoreTheme.TEXT);
                String androidVer = avd.androidVersion().isEmpty() ? "Android" : avd.androidVersion();
                String abi = avd.abi().isEmpty() ? "" : (" | " + avd.abi());
                subLbl.setText(androidVer + abi);
                subLbl.setForeground(sel ? new Color(220, 225, 235) : NativeCoreTheme.DIM);
            } else if (val instanceof DeviceInfo dev) {
                this.badgeRunning = true;
                this.badgePhysical = !"emulator".equals(dev.kind());
                nameLbl.setText(dev.name().isEmpty() ? dev.id() : dev.name());
                nameLbl.setForeground(sel ? Color.WHITE : NativeCoreTheme.TEXT);
                subLbl.setText(dev.id() + " | " + dev.state());
                subLbl.setForeground(sel ? new Color(220, 225, 235) : NativeCoreTheme.DIM);
            }
            return this;
        }
    }

    private final class TextColRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable tbl, Object val, boolean sel, boolean foc, int row, int col) {
            JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, val, sel, false, row, col);
            lbl.setBackground(rowBackground(tbl, row, sel));
            lbl.setForeground(sel ? Color.WHITE : NativeCoreTheme.TEXT);
            lbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
            lbl.setBorder(new EmptyBorder(0, 8, 0, 8));
            return lbl;
        }
    }

    private final class ActionsRenderer extends JPanel implements TableCellRenderer {
        private boolean runningState;
        private boolean selectedState;
        private final JComponent primaryGlyph = new JComponent() {
            { setPreferredSize(new Dimension(16, 16)); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (runningState) {
                    g.setColor(selectedState ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
                    g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.drawRoundRect(3, 3, 9, 9, 2, 2);
                } else {
                    g.setColor(selectedState ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
                    g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int[] xs = {4, 12, 4};
                    int[] ys = {2, 8, 14};
                    g.drawPolygon(xs, ys, 3);
                }
                g.dispose();
            }
        };
        private final JLabel moreIcon = new JLabel("⋮");

        ActionsRenderer() {
            super(new FlowLayout(FlowLayout.RIGHT, 8, 14));
            setBorder(new EmptyBorder(0, 4, 0, 10));
            moreIcon.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(14f));
            add(primaryGlyph);
            add(moreIcon);
        }

        @Override
        public Component getTableCellRendererComponent(JTable tbl, Object val, boolean sel, boolean foc, int row, int col) {
            setBackground(rowBackground(tbl, row, sel));
            this.selectedState = sel;
            this.runningState = val instanceof AvdInfo avd && "running".equalsIgnoreCase(avd.state()) && !avd.runningSerial().isEmpty();
            moreIcon.setForeground(sel ? Color.WHITE : NativeCoreTheme.MUTED);
            return this;
        }
    }

    private static JComponent divider() {
        JPanel p = new JPanel();
        p.setOpaque(true);
        p.setBackground(NativeCoreTheme.HAIRLINE);
        p.setPreferredSize(new Dimension(1, 1));
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        return p;
    }

    private static String rootMessage(Throwable err) {
        Throwable t = err;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
