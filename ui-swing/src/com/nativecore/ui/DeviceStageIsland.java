package com.nativecore.ui;

import nativecore.BackendBridge.Device;
import nativecore.BackendBridge.DeviceFrame;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.function.Consumer;

/**
 * Right Floating Island: Utilitarian Android Hardware Viewport.
 * Flat #0E0F12 screen when idle, single 32px device/action strip, edge-to-edge framebuffer or Expo Dev Client preview when active.
 */
public final class DeviceStageIsland extends IslandCard {
    public interface TouchHandler {
        void onTouch(int action, int x, int y);
    }

    public enum StageState { OFFLINE, CONNECTING, CONNECTED }

    private static final Color OLED_SCREEN = Color.decode("#141518");
    private static final Color VIEWPORT_BEZEL = Color.decode("#393B40");
    private static final Color IDLE_MUTED = NativeCoreTheme.DIM;
    private static final Color HEADER_MUTED = NativeCoreTheme.MUTED;

    private final Runnable onConnect;
    private final Runnable onDemo;
    private final Runnable onDisconnect;
    private final Runnable onRefresh;
    private final Runnable onReloadJs;
    private final Runnable onRotate;
    private final Runnable onDevMenu;
    private final Consumer<Boolean> onToggleTheme;
    private final Consumer<Integer> onKeyEvent;
    private final TouchHandler onTouch;
    private final Consumer<String> onTelemetry;

    private final JPanel statusBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
    private final JComponent statusDot;
    private final JLabel statusLabel = new JLabel("Offline");
    private final JLabel deviceNameLabel = new JLabel("Select device");
    private final JButton disconnectBtn;
    private final List<JButton> hwButtons = new ArrayList<>();
    private final PhoneStageCanvas canvas = new PhoneStageCanvas();

    private List<Device> devices = new ArrayList<>();
    private List<String> avds = List.of();
    private Consumer<String> onLaunchAvd = name -> {};
    private Consumer<String> onTextInput = text -> {};
    private Runnable repaintSurface = () -> {};
    private String selectedDeviceId;
    private StageState state = StageState.OFFLINE;
    private Dimension liveSize;
    private java.util.function.Supplier<java.util.concurrent.CompletableFuture<BufferedImage>> screenshotSource;
    private boolean demoPreviewActive;
    private boolean scanningAdb;
    private boolean adbNotFound;
    private int scanAngle;
    private final Timer scanTimer;
    private boolean rotated;
    private boolean darkAppearance = true;
    private String projectTitle = "NativeCore App";
    private String activeRoute = "/index";
    private boolean metroLive;
    private final String localBundleHost = detectLanIp();

    private long frameCounter;
    private long lastFrameSequence;
    private long fpsWindowStart = System.currentTimeMillis();
    private long lastFrameNs;
    private final Timer telemetryTimer = new Timer(1000, event -> updateTelemetry());
    private int measuredFps;
    private long reloadFlashUntil;

    private Consumer<Integer> onInspectLine = line -> {};
    private Runnable onClearCache = () -> {};
    private Consumer<java.awt.Canvas> attachSurfaceHook = c -> {};
    private Runnable detachSurfaceHook = () -> {};
    private boolean workbenchActive;
    private boolean inspectLayout;
    private final JButton inspectBtn;
    private final JPanel inspectorDrawer;
    private final DefaultListModel<RnCodeIntel.InspectedNode> inspectorModel = new DefaultListModel<>();
    private final JList<RnCodeIntel.InspectedNode> inspectorList = new JList<>(inspectorModel);
    private final JLabel inspectorSummary = new JLabel("Select a component to jump to JSX");
    private final JLabel inspectorTagBadge = new JLabel("JSX");
    private int inspectedIndex = -1;
    private boolean updatingInspectorModel;
    private boolean perfMonitorEnabled;

    public DeviceStageIsland(
        Runnable onConnect,
        Runnable onDemo,
        Runnable onDisconnect,
        Runnable onRefresh,
        Runnable onReloadJs,
        Runnable onRotate,
        Runnable onDevMenu,
        Consumer<Boolean> onToggleTheme,
        Consumer<Integer> onKeyEvent,
        TouchHandler onTouch,
        Consumer<String> onTelemetry
    ) {
        super(new BorderLayout(0, 0));
        this.onConnect = onConnect;
        this.onDemo = onDemo;
        this.onDisconnect = onDisconnect;
        this.onRefresh = onRefresh;
        this.onReloadJs = onReloadJs;
        this.onRotate = onRotate;
        this.onDevMenu = onDevMenu;
        this.onToggleTheme = onToggleTheme;
        this.onKeyEvent = onKeyEvent;
        this.onTouch = onTouch;
        this.onTelemetry = onTelemetry;

        statusDot = new JComponent() {
            { setPreferredSize(new Dimension(7, 7)); }
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(switch (state) {
                    case CONNECTED -> NativeCoreTheme.EMERALD;
                    case CONNECTING -> NativeCoreTheme.AMBER;
                    case OFFLINE -> NativeCoreTheme.META_GRAY;
                });
                g.fillOval(0, 0, 7, 7);
                g.dispose();
            }
        };
        statusDot.setVisible(false);

        this.scanTimer = new Timer(45, e -> {
            scanAngle = (scanAngle + 14) % 360;
            canvas.repaint();
            statusDot.repaint();
        });

        // Single 32px Island Header with quick-action toolbar buttons and flat 1px #2B2D30 divider
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.setPreferredSize(new Dimension(1, 34));
        header.setBorder(new EmptyBorder(0, 10, 0, 6));

        JPanel headerLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 6));
        headerLeft.setOpaque(false);
        JLabel title = new JLabel("Running Devices");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f));
        title.setForeground(NativeCoreTheme.TEXT);
        headerLeft.add(title);
        statusBox.setOpaque(false);
        statusBox.add(statusDot);
        statusLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        statusLabel.setForeground(NativeCoreTheme.META_GRAY);
        statusBox.add(statusLabel);
        header.add(headerLeft, BorderLayout.WEST);
        header.add(statusBox, BorderLayout.EAST);

        JButton devicePicker = new JButton();
        devicePicker.putClientProperty("JButton.buttonType", "borderless");
        devicePicker.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        devicePicker.setHorizontalAlignment(SwingConstants.LEFT);
        devicePicker.setMargin(new Insets(0, 4, 0, 4));
        devicePicker.setToolTipText("Choose an Android device");
        Runnable syncPicker = () -> {
            String name = deviceNameLabel.getText();
            devicePicker.setText((name.length() > 19 ? name.substring(0, 18) + "…" : name) + " ▾");
            devicePicker.getAccessibleContext().setAccessibleName("Choose Android device. " + name);
        };
        deviceNameLabel.addPropertyChangeListener("text", e -> syncPicker.run());
        syncPicker.run();
        devicePicker.addActionListener(e -> showDeviceMenu(devicePicker));


        JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        headerActions.setOpaque(false);
        headerActions.setBorder(new EmptyBorder(0, 6, 0, 6));
        headerActions.setPreferredSize(new Dimension(1, 28));

        JButton connectAdbBtn = hwIcon("icons/android.svg", "Connect ADB device", onConnect);
        headerActions.add(connectAdbBtn);

        disconnectBtn = hwIcon("icons/unplug.svg", "Disconnect Stream", onDisconnect);
        disconnectBtn.setVisible(false);
        headerActions.add(disconnectBtn);

        JButton reloadAction = hwIcon("icons/refresh.svg", "Reload JS (R)", this::triggerReload);
        hwButtons.add(reloadAction);
        headerActions.add(reloadAction);

        JButton screenshotAction = hwIcon("icons/screenshot.svg", "Save Screenshot", this::saveScreenshot);
        hwButtons.add(screenshotAction);
        headerActions.add(screenshotAction);

        JButton rotateAction = hwIcon("icons/rotate.svg", "Rotate device", onRotate);
        hwButtons.add(rotateAction);
        headerActions.add(rotateAction);
        JButton homeAction = hwIcon("icons/home.svg", "Android Home", () -> onKeyEvent.accept(3));
        hwButtons.add(homeAction);
        headerActions.add(homeAction);
        JButton backAction = hwIcon("icons/chevron-left.svg", "Android Back", () -> onKeyEvent.accept(4));
        hwButtons.add(backAction);
        headerActions.add(backAction);

        inspectBtn = createInspectToggleButton();
        headerActions.add(inspectBtn);

        JButton devMenuBtn = hwIcon("icons/dev-menu.svg", "Device & RN Dev Menu", this::showRnDevMenuPopup);
        hwButtons.add(devMenuBtn);
        headerActions.add(devMenuBtn);

        inspectorDrawer = buildInspectorDrawer();
        inspectorDrawer.setVisible(false);

        JPanel chrome = new JPanel(new BorderLayout());
        chrome.setOpaque(false);
        chrome.add(header, BorderLayout.NORTH);
        JPanel deviceBar = new JPanel(new BorderLayout(6, 0));
        deviceBar.setOpaque(false);
        deviceBar.setBorder(new EmptyBorder(0, 10, 6, 8));
        devicePicker.setPreferredSize(new Dimension(1, 28));
        devicePicker.setBackground(NativeCoreTheme.ELEVATED);
        devicePicker.setForeground(NativeCoreTheme.TEXT);
        devicePicker.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        deviceBar.add(devicePicker);
        JPanel connection = new JPanel(new FlowLayout(FlowLayout.RIGHT, 3, 0));
        connection.setOpaque(false);
        headerActions.remove(connectAdbBtn);
        headerActions.remove(disconnectBtn);
        connection.add(connectAdbBtn);
        connection.add(disconnectBtn);
        deviceBar.add(connection, BorderLayout.EAST);
        chrome.add(deviceBar, BorderLayout.SOUTH);
        add(chrome, BorderLayout.NORTH);
        add(canvas, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        headerActions.setPreferredSize(new Dimension(1, 32));
        headerActions.setLayout(new FlowLayout(FlowLayout.CENTER, 9, 5));
        footer.add(headerActions, BorderLayout.SOUTH);
        footer.add(inspectorDrawer, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        setStatus(StageState.OFFLINE, "Offline");
    }

    private JButton createInspectToggleButton() {
        JButton btn = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (inspectLayout) {
                    g.setColor(new Color(53, 116, 240, 48));
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 7, 7);
                } else if (getModel().isRollover()) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 7, 7);
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                Color c = inspectLayout ? Color.decode("#548AF7") : NativeCoreTheme.ICON_DEFAULT;
                g.setColor(c);
                g.setStroke(new BasicStroke(1.3f));
                g.drawOval(cx - 5, cy - 5, 10, 10);
                g.drawLine(cx - 7, cy, cx + 7, cy);
                g.drawLine(cx, cy - 7, cx, cy + 7);
                g.dispose();
            }
        };
        btn.setPreferredSize(new Dimension(22, 22));
        btn.setContentAreaFilled(false);
        btn.setBorderPainted(false);
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setToolTipText("Inspect React Native Layout Tree");
        btn.addActionListener(e -> toggleInspectLayout(!inspectLayout));
        return btn;
    }

    private void toggleInspectLayout(boolean on) {
        this.inspectLayout = on;
        inspectorDrawer.setVisible(on);
        inspectBtn.repaint();
        canvas.revalidate();
        canvas.repaint();
        revalidate();
        repaint();
    }

    private void showRnDevMenuPopup() {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem reload = new JMenuItem("Reload JS Bundle (R)");
        reload.addActionListener(e -> triggerReload());
        menu.add(reload);

        JMenuItem inspect = new JMenuItem((inspectLayout ? "Hide" : "Show") + " Element Inspector");
        inspect.addActionListener(e -> toggleInspectLayout(!inspectLayout));
        menu.add(inspect);

        JMenuItem perf = new JMenuItem((perfMonitorEnabled ? "Hide" : "Show") + " Perf Monitor HUD");
        perf.addActionListener(e -> {
            perfMonitorEnabled = !perfMonitorEnabled;
            canvas.repaint();
            onDevMenu.run();
        });
        menu.add(perf);

        JMenuItem cache = new JMenuItem("Clear Metro Cache (expo start -c)");
        cache.addActionListener(e -> onClearCache.run());
        menu.add(cache);

        menu.addSeparator();
        JMenuItem nativeMenu = new JMenuItem("Send Hardware Dev Menu (Ctrl+M)");
        nativeMenu.addActionListener(e -> onDevMenu.run());
        menu.add(nativeMenu);

        menu.show(this, Math.max(8, getWidth() - 220), 68);
    }

    private JPanel buildInspectorDrawer() {
        JPanel drawer = new JPanel(new BorderLayout(0, 0));
        drawer.setOpaque(false);
        drawer.setPreferredSize(new Dimension(1, 165));
        drawer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, NativeCoreTheme.HAIRLINE));

        JPanel head = new JPanel(new BorderLayout(6, 0));
        head.setOpaque(false);
        head.setPreferredSize(new Dimension(1, 28));
        head.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(0, 10, 0, 6)
        ));
        JLabel hdrLabel = new JLabel("Component Tree");
        hdrLabel.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11.5f));
        hdrLabel.setForeground(NativeCoreTheme.TEXT);
        head.add(hdrLabel, BorderLayout.WEST);

        JPanel headRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 4));
        headRight.setOpaque(false);
        inspectorTagBadge.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
        inspectorTagBadge.setForeground(Color.decode("#56B6C2"));
        headRight.add(inspectorTagBadge);

        JButton closeBtn = NativeCoreTheme.iconButton(
            "icons/close.svg", 11, "Close Inspector",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER,
            () -> toggleInspectLayout(false)
        );
        closeBtn.setPreferredSize(new Dimension(20, 20));
        headRight.add(closeBtn);
        head.add(headRight, BorderLayout.EAST);

        inspectorList.setBackground(NativeCoreTheme.ISLAND);
        inspectorList.setSelectionBackground(NativeCoreTheme.SELECTION_BG);
        inspectorList.setSelectionForeground(NativeCoreTheme.TEXT);
        inspectorList.setFixedCellHeight(22);
        inspectorList.setCellRenderer((list, value, index, isSelected, cellHasFocus) -> {
            JPanel row = new JPanel(new BorderLayout(6, 0));
            row.setOpaque(isSelected);
            row.setBackground(isSelected ? NativeCoreTheme.SELECTION_BG : NativeCoreTheme.ISLAND);
            row.setBorder(new EmptyBorder(0, 10 + Math.min(8, value.depth()) * 11, 0, 8));

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
            left.setOpaque(false);
            JLabel tagLbl = new JLabel("<" + value.tag() + ">");
            tagLbl.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
            boolean customComp = !value.tag().isEmpty() && Character.isUpperCase(value.tag().charAt(0));
            tagLbl.setForeground(customComp ? Color.decode("#56B6C2") : NativeCoreTheme.TEXT);
            left.add(tagLbl);

            if (value.attrs() != null && !value.attrs().isEmpty()) {
                String shortAttrs = value.attrs().length() > 26 ? value.attrs().substring(0, 25) + "\u2026" : value.attrs();
                JLabel attrLbl = new JLabel(shortAttrs);
                attrLbl.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
                attrLbl.setForeground(NativeCoreTheme.META_GRAY);
                left.add(attrLbl);
            }
            row.add(left, BorderLayout.CENTER);

            JLabel lineLbl = new JLabel("L" + value.line());
            lineLbl.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
            lineLbl.setForeground(NativeCoreTheme.DIM);
            row.add(lineLbl, BorderLayout.EAST);
            return row;
        });
        inspectorList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updatingInspectorModel) {
                inspectedIndex = inspectorList.getSelectedIndex();
                RnCodeIntel.InspectedNode node = inspectorList.getSelectedValue();
                if (node != null) {
                    inspectorTagBadge.setText("<" + node.tag() + ">");
                    String summary = (node.attrs() == null || node.attrs().isBlank())
                        ? "Line " + node.line() + "  \u00B7  depth " + node.depth()
                        : node.attrs() + "  (L" + node.line() + ")";
                    inspectorSummary.setText(summary);
                }
                canvas.repaint();
            }
        });
        inspectorList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int idx = inspectorList.locationToIndex(e.getPoint());
                if (idx >= 0) {
                    RnCodeIntel.InspectedNode node = inspectorModel.getElementAt(idx);
                    if (node != null) onInspectLine.accept(node.line());
                }
            }
        });

        JScrollPane scroll = new JScrollPane(inspectorList);
        NativeCoreTheme.styleScrollPane(scroll);

        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setPreferredSize(new Dimension(1, 24));
        footer.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(0, 10, 0, 10)
        ));
        inspectorSummary.setFont(NativeCoreTheme.UI.deriveFont(11f));
        inspectorSummary.setForeground(NativeCoreTheme.MUTED);
        footer.add(inspectorSummary, BorderLayout.CENTER);

        drawer.add(head, BorderLayout.NORTH);
        drawer.add(scroll, BorderLayout.CENTER);
        drawer.add(footer, BorderLayout.SOUTH);
        return drawer;
    }

    public void setInspectedNodes(List<RnCodeIntel.InspectedNode> nodes) {
        updatingInspectorModel = true;
        try {
            inspectorModel.clear();
            if (nodes != null) {
                for (RnCodeIntel.InspectedNode n : nodes) inspectorModel.addElement(n);
            }
            if (!inspectorModel.isEmpty()) {
                inspectedIndex = Math.min(Math.max(0, inspectedIndex), inspectorModel.size() - 1);
                inspectorList.setSelectedIndex(inspectedIndex);
                RnCodeIntel.InspectedNode node = inspectorModel.getElementAt(inspectedIndex);
                inspectorTagBadge.setText("<" + node.tag() + ">");
                inspectorSummary.setText(node.attrs().isBlank() ? "Line " + node.line() : node.attrs() + "  (L" + node.line() + ")");
            } else {
                inspectedIndex = -1;
                inspectorTagBadge.setText("JSX");
                inspectorSummary.setText("Open a TSX/JSX component to inspect hierarchy");
            }
        } finally {
            updatingInspectorModel = false;
        }
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    public void setOnInspectLine(Consumer<Integer> listener) {
        this.onInspectLine = listener != null ? listener : line -> {};
    }

    public void setOnClearCache(Runnable listener) {
        this.onClearCache = listener != null ? listener : () -> {};
    }

    public void setAttachSurfaceHook(Consumer<java.awt.Canvas> hook) {
        this.attachSurfaceHook = hook != null ? hook : c -> {};
    }
    public void setDetachSurfaceHook(Runnable hook) { detachSurfaceHook = hook; }
    public void setWorkbenchActive(boolean active) {
        workbenchActive = active;
        canvas.syncNativeSurfaceVisibility();
        if (!active) telemetryTimer.stop();
        else if (hasLiveFrame()) { fpsWindowStart = System.currentTimeMillis(); telemetryTimer.start(); }
    }
    public void setSurfaceRepaintHook(Runnable hook) { repaintSurface = hook; }
    public void setOnTextInput(Consumer<String> listener) { onTextInput = listener; }
    public void setScreenshotSource(java.util.function.Supplier<java.util.concurrent.CompletableFuture<BufferedImage>> source) {
        screenshotSource = source;
    }
    public void setOnLaunchAvd(Consumer<String> listener) { onLaunchAvd = listener; }
    public void setAvds(List<String> names) { avds = List.copyOf(names); }
    public void selectDevice(String serial) {
        selectedDeviceId = serial;
        devices.stream().filter(d -> d.id().equals(serial)).findFirst().ifPresent(d -> deviceNameLabel.setText(d.name()));
    }

    public void launchRoutePreview(String routePath) {
        if (routePath != null && !routePath.isBlank()) {
            this.activeRoute = routePath.startsWith("/") ? routePath : "/" + routePath;
        }
        if (!hasLiveFrame()) {
            enableVirtualDemoPreview();
        }
        reloadFlashUntil = System.currentTimeMillis() + 900;
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    private void triggerReload() {
        reloadFlashUntil = System.currentTimeMillis() + 650;
        onReloadJs.run();
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    private JButton hwIcon(String res, String tooltip, Runnable action) {
        JButton b = NativeCoreTheme.iconButton(res, 14, tooltip, new Color(0, 0, 0, 0),
            NativeCoreTheme.ELEVATED_HOVER, Color.decode("#9DA0A8"), Color.WHITE, action);
        b.setPreferredSize(new Dimension(22, 22));
        return b;
    }

    private void showDeviceMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        if (devices.isEmpty()) {
            JMenuItem none = new JMenuItem("No ADB devices detected");
            none.setEnabled(false);
            menu.add(none);
        } else {
            for (Device d : devices) {
                JMenuItem item = new JMenuItem(d.name() + " (" + d.id() + ")");
                item.addActionListener(e -> {
                    selectedDeviceId = d.id();
                    deviceNameLabel.setText(d.name());
                    onConnect.run();
                });
                menu.add(item);
            }
        }
        menu.addSeparator();
        JMenu launch = new JMenu("Launch AVD");
        for (String name : avds) {
            JMenuItem item = new JMenuItem(name);
            item.addActionListener(e -> onLaunchAvd.accept(name));
            launch.add(item);
        }
        if (avds.isEmpty()) {
            JMenuItem empty = new JMenuItem("No Android virtual devices found");
            empty.setEnabled(false);
            launch.add(empty);
        }
        menu.add(launch);
        JMenuItem demo = new JMenuItem("Launch Virtual Demo Frame");
        demo.addActionListener(e -> onDemo.run());
        menu.add(demo);
        JMenuItem themeItem = new JMenuItem("Toggle Device Dark / Light Theme");
        themeItem.addActionListener(e -> {
            darkAppearance = !darkAppearance;
            onToggleTheme.accept(darkAppearance);
            canvas.repaint();
        });
        menu.add(themeItem);
        JMenuItem scan = new JMenuItem("Refresh ADB Devices");
        scan.addActionListener(e -> onRefresh.run());
        menu.add(scan);
        menu.show(anchor, 0, anchor.getHeight() + 4);
    }

    public void setProjectContext(String projectName, String relFile, boolean metroRunning) {
        this.projectTitle = (projectName == null || projectName.isBlank()) ? "NativeCore App" : projectName;
        this.metroLive = metroRunning;
        if (relFile != null && !relFile.isBlank()) {
            String clean = relFile.replace('\\', '/').replaceFirst("^src/app/", "/").replaceFirst("^app/", "/");
            clean = clean.replaceAll("\\.(tsx|ts|jsx|js)$", "");
            this.activeRoute = clean.startsWith("/") ? clean : "/" + clean;
        }
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    public void setDevices(List<Device> found) {
        this.devices = found == null ? List.of() : new ArrayList<>(found);
        if (!devices.isEmpty()) {
            boolean match = selectedDeviceId != null && devices.stream().anyMatch(d -> d.id().equals(selectedDeviceId));
            Device active = match
                ? devices.stream().filter(d -> d.id().equals(selectedDeviceId)).findFirst().orElse(devices.get(0))
                : devices.get(0);
            selectedDeviceId = active.id();
            deviceNameLabel.setText(active.name());
        } else if (state == StageState.OFFLINE) {
            selectedDeviceId = null;
            deviceNameLabel.setText("Select device");
        }
    }

    public String selectedDeviceId() {
        return selectedDeviceId;
    }

    public void setScanningAdb(boolean scanning) {
        this.scanningAdb = scanning;
        if (scanning) {
            this.adbNotFound = false;
            setStatus(StageState.CONNECTING, "Scanning ADB...");
            if (!scanTimer.isRunning()) scanTimer.start();
        } else {
            if (scanTimer.isRunning()) scanTimer.stop();
        }
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    public void setAdbNotFound() {
        this.scanningAdb = false;
        if (scanTimer.isRunning()) scanTimer.stop();
        this.adbNotFound = true;
        setStatus(StageState.OFFLINE, "Offline");
    }

    public void setStatus(StageState state, String text) {
        this.state = state;
        statusLabel.setText(text);
        statusDot.setVisible(state != StageState.OFFLINE);
        statusLabel.setForeground(switch (state) {
            case CONNECTED -> NativeCoreTheme.EMERALD;
            case CONNECTING -> NativeCoreTheme.AMBER;
            case OFFLINE -> NativeCoreTheme.META_GRAY;
        });
        boolean active = state == StageState.CONNECTED;
        for (JButton b : hwButtons) b.setEnabled(active);
        disconnectBtn.setVisible(active || state == StageState.CONNECTING);
        if (state == StageState.OFFLINE) {
            liveSize = null;
            demoPreviewActive = false;
            telemetryTimer.stop();
            lastFrameSequence = 0;
            frameCounter = 0;
            onTelemetry.accept(null);
        } else if (state == StageState.CONNECTED) {
            scanningAdb = false;
            adbNotFound = false;
            if (scanTimer.isRunning()) scanTimer.stop();
        }
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    public void enableVirtualDemoPreview() {
        this.demoPreviewActive = true;
        this.liveSize = null;
        setStatus(StageState.CONNECTED, "Virtual Demo");
    }

    private boolean hasLiveFrame() { return liveSize != null; }

    public void setFrameInfo(DeviceFrame frame) {
        lastFrameNs = System.nanoTime();
        String sourceStatus = frame.status();
        boolean isCppDemoSurface = sourceStatus != null && sourceStatus.startsWith("Demo");
        if (isCppDemoSurface) {
            this.demoPreviewActive = true;
            this.liveSize = null;
            if (state != StageState.CONNECTED) setStatus(StageState.CONNECTED, "Virtual Demo");
        } else {
            this.demoPreviewActive = false;
            boolean resized = liveSize == null || liveSize.width != frame.width() || liveSize.height != frame.height();
            this.liveSize = new Dimension(frame.width(), frame.height());
            if (state != StageState.CONNECTED) setStatus(StageState.CONNECTED, "Live");
            statusLabel.setToolTipText(sourceStatus);
            if (resized) { canvas.revalidate(); canvas.doLayout(); canvas.repaint(); }
        }
        frameCounter += lastFrameSequence == 0 ? 1 : Math.max(0, frame.sequence() - lastFrameSequence);
        lastFrameSequence = frame.sequence();
        if (workbenchActive && !telemetryTimer.isRunning()) {
            fpsWindowStart = System.currentTimeMillis();
            telemetryTimer.start();
        }
        canvas.syncNativeSurfaceVisibility();
    }

    private void updateTelemetry() {
        long now = System.currentTimeMillis();
        measuredFps = (int) Math.round(frameCounter * 1000.0 / Math.max(1, now - fpsWindowStart));
        frameCounter = 0;
        fpsWindowStart = now;
        boolean idle = System.nanoTime() - lastFrameNs > 1_500_000_000L;
        onTelemetry.accept(idle ? "Live · idle" : measuredFps + " fps · " +
            (measuredFps > 0 ? Math.round(1000.0 / measuredFps) : 0) + " ms/frame");
    }

    private void saveScreenshot() {
        JFrame owner = SwingUtilities.getWindowAncestor(this) instanceof JFrame f ? f : null;
        if (!demoPreviewActive && !hasLiveFrame()) {
            Overlays.toast(owner, "Connect a device or launch Virtual Demo before taking a screenshot.", true);
            return;
        }
        java.util.concurrent.CompletableFuture<BufferedImage> image;
        if (hasLiveFrame() && screenshotSource != null) image = screenshotSource.get();
        else {
            BufferedImage capture = new BufferedImage(Math.max(1, canvas.getWidth()), Math.max(1, canvas.getHeight()), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = capture.createGraphics();
            canvas.paint(g);
            g.dispose();
            image = java.util.concurrent.CompletableFuture.completedFuture(capture);
        }
        image.thenApplyAsync(capture -> {
            if (capture == null) throw new IllegalStateException("No device frame available.");
            try {
            Path dir = Path.of(System.getProperty("user.home"), "Pictures", "NativeCore");
            Files.createDirectories(dir);
            String stamp = DateTimeFormatter.ofPattern("HHmmss").format(LocalTime.now());
            Path out = dir.resolve("nativecore-" + stamp + ".png");
            ImageIO.write(capture, "png", out.toFile());
                return out;
            } catch (Exception ex) { throw new java.util.concurrent.CompletionException(ex); }
        }).whenComplete((path, error) -> SwingUtilities.invokeLater(() -> Overlays.toast(owner,
            error == null ? "Saved screenshot: " + path.getFileName() : "Screenshot failed: " + error.getMessage(), error != null)));
    }

    private static String detectLanIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address v4 && v4.isSiteLocalAddress()) {
                        return v4.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "192.168.1.42";
    }

    /** Virtual Android 1080x2400 Hardware Bezel + Flat #0E0F12 Idle / Edge-to-Edge Live or Demo Surface. */
    private final class PhoneStageCanvas extends JPanel {
        private Rectangle screenBounds = new Rectangle();
        private Rectangle connectLinkBounds = new Rectangle();
        private Rectangle demoLinkBounds = new Rectangle();
        private boolean connectLinkHovered;
        private boolean demoLinkHovered;
        private boolean dragging;

        PhoneStageCanvas() {
            super(null);
            setOpaque(false);

            addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) {
                    layoutPhone();
                }
            });

            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    if (!demoPreviewActive && !hasLiveFrame() && !scanningAdb) {
                        boolean hitConnect = connectLinkBounds.contains(e.getPoint());
                        boolean hitDemo = adbNotFound && demoLinkBounds.contains(e.getPoint());
                        if (hitConnect != connectLinkHovered || hitDemo != demoLinkHovered) {
                            connectLinkHovered = hitConnect;
                            demoLinkHovered = hitDemo;
                            setCursor(Cursor.getPredefinedCursor((hitConnect || hitDemo) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                            repaint();
                        }
                    } else {
                        setCursor(Cursor.getDefaultCursor());
                    }
                }

                @Override public void mouseExited(MouseEvent e) {
                    if (connectLinkHovered || demoLinkHovered) {
                        connectLinkHovered = false;
                        demoLinkHovered = false;
                        setCursor(Cursor.getDefaultCursor());
                        repaint();
                    }
                }

                @Override public void mousePressed(MouseEvent e) {
                    Point point = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), PhoneStageCanvas.this);
                    if (!demoPreviewActive && !hasLiveFrame() && !scanningAdb && SwingUtilities.isLeftMouseButton(e)) {
                        if (connectLinkBounds.contains(e.getPoint())) {
                            onConnect.run();
                        } else if (adbNotFound && demoLinkBounds.contains(e.getPoint())) {
                            onDemo.run();
                        }
                        return;
                    }
                    if (hasLiveFrame() && screenBounds.contains(point)) {
                        e.getComponent().requestFocusInWindow();
                        dragging = true;
                        dispatchTouch(0, point);
                    }
                }

                @Override public void mouseDragged(MouseEvent e) {
                    if (dragging && hasLiveFrame())
                        dispatchTouch(2, SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), PhoneStageCanvas.this));
                }

                @Override public void mouseReleased(MouseEvent e) {
                    if (dragging) {
                        dragging = false;
                        dispatchTouch(1, SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), PhoneStageCanvas.this));
                    }
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            setLayout(null);
            nativeSurface.setVisible(false);
            nativeSurface.setBackground(OLED_SCREEN);
            nativeSurface.addMouseListener(mouse);
            nativeSurface.addMouseMotionListener(mouse);
            KeyAdapter keys = new KeyAdapter() {
                @Override public void keyPressed(KeyEvent event) {
                    if (!hasLiveFrame()) return;
                    int code = switch (event.getKeyCode()) {
                        case KeyEvent.VK_ESCAPE -> 4;
                        case KeyEvent.VK_ENTER -> 66;
                        case KeyEvent.VK_BACK_SPACE -> 67;
                        case KeyEvent.VK_TAB -> 61;
                        case KeyEvent.VK_UP -> 19;
                        case KeyEvent.VK_DOWN -> 20;
                        case KeyEvent.VK_LEFT -> 21;
                        case KeyEvent.VK_RIGHT -> 22;
                        default -> 0;
                    };
                    if (code != 0) { onKeyEvent.accept(code); event.consume(); }
                }
                @Override public void keyTyped(KeyEvent event) {
                    if (hasLiveFrame() && !event.isControlDown() && !event.isAltDown() &&
                        !Character.isISOControl(event.getKeyChar())) {
                        onTextInput.accept(String.valueOf(event.getKeyChar()));
                        event.consume();
                    }
                }
            };
            setFocusable(true);
            setFocusTraversalKeysEnabled(false);
            addKeyListener(keys);
            nativeSurface.setFocusable(true);
            nativeSurface.setFocusTraversalKeysEnabled(false);
            nativeSurface.addKeyListener(keys);
            add(nativeSurface);
            addHierarchyListener(event -> {
                if ((event.getChangeFlags() & (HierarchyEvent.SHOWING_CHANGED | HierarchyEvent.DISPLAYABILITY_CHANGED)) != 0)
                    syncNativeSurfaceVisibility();
            });
        }

        @Override public void doLayout() {
            layoutPhone();
            if (nativeSurface != null) {
                nativeSurface.setBounds(screenBounds);
                syncNativeSurfaceVisibility();
            }
        }

        private final java.awt.Canvas nativeSurface = new java.awt.Canvas() {
            @Override public void paint(Graphics graphics) { repaintSurface.run(); }
            @Override public void update(Graphics graphics) { paint(graphics); }
            @Override public void removeNotify() { detachSurface(); super.removeNotify(); }
        };
        private boolean surfaceAttached;

        private void detachSurface() {
            if (!surfaceAttached) return;
            surfaceAttached = false;
            detachSurfaceHook.run();
        }

        private void syncNativeSurfaceVisibility() {
            boolean showHw = workbenchActive && isShowing() && hasLiveFrame();
            if (!showHw) detachSurface();
            if (nativeSurface.isVisible() != showHw) {
                nativeSurface.setVisible(showHw);
                nativeSurface.setBounds(screenBounds);
            }
            if (showHw && !surfaceAttached && nativeSurface.isShowing()) {
                surfaceAttached = true;
                attachSurfaceHook.accept(nativeSurface);
            }
        }

        private void layoutPhone() {
            screenBounds = computeViewportBounds();
        }

        private Rectangle computeViewportBounds() {
            int padX = 12;
            int padY = 10;
            int availW = Math.max(120, getWidth() - padX * 2);
            int availH = Math.max(180, getHeight() - padY * 2);

            double targetRatio = hasLiveFrame()
                ? liveSize.width / (double) liveSize.height
                : rotated ? (2400.0 / 1080.0) : (1080.0 / 2400.0);
            int targetH = availH;
            int targetW = (int) Math.round(targetH * targetRatio);
            if (targetW > availW) {
                targetW = availW;
                targetH = (int) Math.round(targetW / targetRatio);
            }
            int x = (getWidth() - targetW) / 2;
            int y = (getHeight() - targetH) / 2;
            return new Rectangle(x, y, targetW, targetH);
        }

        private void dispatchTouch(int action, Point p) {
            if (screenBounds.width <= 0 || screenBounds.height <= 0) return;
            double nx = Math.max(0.0, Math.min(1.0, (p.x - screenBounds.x) / (double) screenBounds.width));
            double ny = Math.max(0.0, Math.min(1.0, (p.y - screenBounds.y) / (double) screenBounds.height));
            if (!hasLiveFrame()) return;
            int devW = liveSize.width;
            int devH = liveSize.height;
            onTouch.onTouch(action, (int) Math.round(nx * devW), (int) Math.round(ny * devH));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            if (!hasLiveFrame() && !demoPreviewActive) {
                paintIdleScreen(g);
                g.dispose();
                return;
            }

            // Sleek, minimal device viewport (#141518 screen, 16px corner radius, 1px #393B40 bezel)
            RoundRectangle2D screenShape = new RoundRectangle2D.Float(
                screenBounds.x, screenBounds.y, screenBounds.width, screenBounds.height, 32, 32
            );
            Shape prevClip = g.getClip();
            g.clip(screenShape);

            if (!hasLiveFrame()) {
                paintExpoDevClientDemo(g);
            }

            if (inspectLayout && inspectedIndex >= 0 && inspectedIndex < inspectorModel.size()) {
                drawInspectBoxOverlay(g, inspectorModel.getElementAt(inspectedIndex));
            }
            if (perfMonitorEnabled && (hasLiveFrame() || demoPreviewActive)) {
                drawPerfMonitorHud(g);
            }

            g.setClip(prevClip);
            g.setColor(VIEWPORT_BEZEL);
            g.setStroke(new BasicStroke(2f));
            g.draw(new RoundRectangle2D.Float(
                screenBounds.x - 2, screenBounds.y - 2,
                screenBounds.width + 4, screenBounds.height + 4, 36, 36
            ));
            g.dispose();
        }

        private void drawInspectBoxOverlay(Graphics2D g, RnCodeIntel.InspectedNode node) {
            int inset = 10 + Math.min(4, node.depth()) * 14;
            int boxX = screenBounds.x + inset;
            int boxY = screenBounds.y + 42 + Math.min(5, node.depth()) * 28;
            int boxW = Math.max(60, screenBounds.width - inset * 2);
            int boxH = Math.max(54, Math.min(screenBounds.height - 96, screenBounds.height / 3));
            g.setColor(new Color(53, 116, 240, 26));
            g.fillRoundRect(boxX, boxY, boxW, boxH, 8, 8);
            g.setColor(Color.decode("#548AF7"));
            g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{5f, 4f}, 0f));
            g.drawRoundRect(boxX, boxY, boxW, boxH, 8, 8);

            String label = "<" + node.tag() + ">  L" + node.line();
            g.setFont(NativeCoreTheme.MONO.deriveFont(10f));
            FontMetrics fm = g.getFontMetrics();
            int lw = fm.stringWidth(label) + 10;
            g.fillRoundRect(boxX, Math.max(screenBounds.y + 22, boxY - 16), lw, 15, 4, 4);
            g.setColor(Color.WHITE);
            g.drawString(label, boxX + 5, Math.max(screenBounds.y + 33, boxY - 5));
        }

        private void drawPerfMonitorHud(Graphics2D g) {
            int hudW = Math.min(138, screenBounds.width - 20);
            int hudX = screenBounds.x + 10;
            int hudY = screenBounds.y + 28;
            g.setColor(new Color(14, 15, 18, 215));
            g.fillRoundRect(hudX, hudY, hudW, 38, 6, 6);
            g.setColor(NativeCoreTheme.EMERALD);
            g.setFont(NativeCoreTheme.MONO.deriveFont(9.5f));
            g.drawString(measuredFps + " stream fps", hudX + 8, hudY + 15);
            g.setColor(NativeCoreTheme.MUTED);
            g.drawString(demoPreviewActive ? "Demo" : "Live Android", hudX + 8, hudY + 30);
        }

        private void drawAndroidSystemBar(Graphics2D g, Color iconColor) {
            int topY = screenBounds.y + 18;
            g.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(10.5f));
            g.setColor(iconColor);
            g.drawString("9:41", screenBounds.x + 18, topY);
            drawCameraDot(g);

            int rx = screenBounds.x + screenBounds.width - 18;
            g.setStroke(new BasicStroke(1.1f));
            g.drawRoundRect(rx - 18, topY - 8, 15, 8, 2, 2);
            g.fillRect(rx - 3, topY - 6, 2, 4);
            g.fillRect(rx - 16, topY - 6, 11, 4);

            int wx = rx - 29;
            g.setStroke(new BasicStroke(1.2f));
            g.draw(new Arc2D.Float(wx - 5, topY - 8, 10, 10, 45, 90, Arc2D.OPEN));
            g.draw(new Arc2D.Float(wx - 3, topY - 5, 6, 6, 45, 90, Arc2D.OPEN));
            g.fillOval(wx - 1, topY - 2, 2, 2);

            g.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(9f));
            g.drawString("5G", wx - 23, topY - 1);
        }

        private void drawCameraDot(Graphics2D g) {
            int cx = screenBounds.x + screenBounds.width / 2;
            int cy = screenBounds.y + 13;
            g.setColor(Color.decode("#08090B"));
            g.fill(new Ellipse2D.Float(cx - 5.5f, cy - 5.5f, 11f, 11f));
        }

        private void paintIdleScreen(Graphics2D g) {
            int cx = getWidth() / 2;
            int cy = getHeight() / 2;

            if (scanningAdb) {
                g.setColor(NativeCoreTheme.META_GRAY);
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Float(cx - 10, cy - 30, 20, 20, scanAngle, 260, Arc2D.OPEN));
                String scanning = "Scanning ADB...";
                g.setFont(NativeCoreTheme.UI.deriveFont(12f));
                g.setColor(NativeCoreTheme.ICON_DEFAULT);
                FontMetrics fm = g.getFontMetrics();
                g.drawString(scanning, cx - fm.stringWidth(scanning) / 2, cy + 10);
                connectLinkBounds = new Rectangle();
                demoLinkBounds = new Rectangle();
                return;
            }

            Icon outline = NativeCoreTheme.svg("icons/smartphone.svg", 16, IDLE_MUTED);
            outline.paintIcon(this, g, cx - 8, cy - 36);

            if (adbNotFound) {
                String line1 = "No ADB devices found";
                String line2 = "Start an AVD or enable USB debugging";
                g.setFont(NativeCoreTheme.UI.deriveFont(12f));
                g.setColor(NativeCoreTheme.ICON_DEFAULT);
                FontMetrics fm1 = g.getFontMetrics();
                g.drawString(line1, cx - fm1.stringWidth(line1) / 2, cy - 2);

                g.setFont(NativeCoreTheme.UI.deriveFont(11f));
                g.setColor(NativeCoreTheme.META_GRAY);
                FontMetrics fm2 = g.getFontMetrics();
                g.drawString(line2, cx - fm2.stringWidth(line2) / 2, cy + 15);

                String retry = "Retry";
                String demo = "Virtual Demo";
                g.setFont(NativeCoreTheme.UI.deriveFont(12f));
                FontMetrics fmLink = g.getFontMetrics();
                int rw = fmLink.stringWidth(retry);
                int dw = fmLink.stringWidth(demo);
                int totalW = rw + 16 + dw;
                int rx = cx - totalW / 2;
                int dx = rx + rw + 16;
                int ly = cy + 38;

                g.setColor(Color.decode("#548AF7"));
                g.drawString(retry, rx, ly);
                if (connectLinkHovered) g.drawLine(rx, ly + 2, rx + rw, ly + 2);
                connectLinkBounds = new Rectangle(rx - 6, ly - fmLink.getAscent() - 2, rw + 12, fmLink.getHeight() + 6);

                g.setColor(NativeCoreTheme.MUTED);
                g.drawString(demo, dx, ly);
                if (demoLinkHovered) g.drawLine(dx, ly + 2, dx + dw, ly + 2);
                demoLinkBounds = new Rectangle(dx - 6, ly - fmLink.getAscent() - 2, dw + 12, fmLink.getHeight() + 6);
                return;
            }

            String label = state == StageState.CONNECTING ? "Connecting..." : "No device connected";
            g.setFont(NativeCoreTheme.UI.deriveFont(12f));
            g.setColor(IDLE_MUTED);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(label, cx - fm.stringWidth(label) / 2, cy - 2);

            String link = "Connect ADB";
            g.setFont(NativeCoreTheme.UI.deriveFont(12f));
            g.setColor(Color.decode("#548AF7"));
            FontMetrics fmLink = g.getFontMetrics();
            int lw = fmLink.stringWidth(link);
            int lx = cx - lw / 2;
            int ly = cy + 20;
            g.drawString(link, lx, ly);
            if (connectLinkHovered) {
                g.drawLine(lx, ly + 2, lx + lw, ly + 2);
            }
            connectLinkBounds = new Rectangle(lx - 6, ly - fmLink.getAscent() - 2, lw + 12, fmLink.getHeight() + 6);
            demoLinkBounds = new Rectangle();
        }

        private void paintExpoDevClientDemo(Graphics2D g) {
            Color bg = darkAppearance ? OLED_SCREEN : Color.decode("#F8FAFC");
            Color titleFg = darkAppearance ? NativeCoreTheme.TEXT : Color.decode("#0F172A");
            Color mutedFg = darkAppearance ? NativeCoreTheme.DIM : Color.decode("#64748B");

            g.setColor(bg);
            g.fill(screenBounds);
            drawAndroidSystemBar(g, darkAppearance ? Color.decode("#6F737A") : Color.decode("#475569"));

            int cx = screenBounds.x + screenBounds.width / 2;
            int cy = screenBounds.y + (int) (screenBounds.height * 0.44);

            NativeCoreLogo mark = new NativeCoreLogo(34);
            mark.paintIcon(this, g, cx - 17, cy - 38);

            g.setColor(titleFg);
            g.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f));
            FontMetrics fmTitle = g.getFontMetrics();
            g.drawString(projectTitle, cx - fmTitle.stringWidth(projectTitle) / 2, cy + 16);

            String routeLine = "route: " + activeRoute + "  \u00B7  " + localBundleHost + ":8081";
            g.setColor(mutedFg);
            g.setFont(NativeCoreTheme.MONO.deriveFont(10f));
            FontMetrics fmSub = g.getFontMetrics();
            g.drawString(routeLine, cx - fmSub.stringWidth(routeLine) / 2, cy + 34);

            if (System.currentTimeMillis() < reloadFlashUntil) {
                String refreshed = "Reloaded JS Bundle";
                g.setColor(NativeCoreTheme.EMERALD);
                g.setFont(NativeCoreTheme.UI.deriveFont(11f));
                FontMetrics fmRef = g.getFontMetrics();
                g.drawString(refreshed, cx - fmRef.stringWidth(refreshed) / 2, cy + 56);
            }

            int pillW = Math.min(80, screenBounds.width / 3);
            g.setColor(darkAppearance ? new Color(255, 255, 255, 70) : new Color(15, 23, 42, 70));
            g.fillRoundRect(screenBounds.x + (screenBounds.width - pillW) / 2, screenBounds.y + screenBounds.height - 10, pillW, 3, 3, 3);
        }
    }
}
