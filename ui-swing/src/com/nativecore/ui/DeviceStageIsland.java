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
import java.awt.datatransfer.*;
import java.io.IOException;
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
    private final Runnable onToggleTheme;
    private final Consumer<Integer> onKeyEvent;
    private final TouchHandler onTouch;
    private final Consumer<String> onTelemetry;

    private final JPanel statusBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
    private final JComponent statusDot;
    private final JLabel statusLabel = new JLabel("Offline");
    private final JLabel deviceNameLabel = new JLabel("Select device");
    private final JPanel deviceTabStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JButton addDeviceTabBtn;
    private final JButton disconnectBtn;
    private final JButton stopEmulatorBtn;
    private final JButton connectAdbBtn;
    private final JButton devicePicker = new JButton();
    private final List<JButton> hwButtons = new ArrayList<>();
    private final PhoneStageCanvas canvas = new PhoneStageCanvas();

    private List<Device> devices = new ArrayList<>();
    private List<String> avds = List.of();
    private Consumer<String> onLaunchAvd = name -> {};
    private Consumer<String> onStopEmulator = serial -> {};
    private Consumer<String> onConnectAdbTarget = target -> {};
    private Consumer<String> onTextInput = text -> {};
    private Runnable repaintSurface = () -> {};
    private String selectedDeviceId;
    private String selectedAvdName;
    private nativecore.BackendBridge.SdkStatus sdkStatus;
    private nativecore.BackendBridge.DeviceSkin deviceSkin;
    private nativecore.BackendBridge.AvdInfo activeAvd;
    private StageState state = StageState.OFFLINE;
    private Dimension liveSize;
    private java.util.function.Supplier<java.util.concurrent.CompletableFuture<BufferedImage>> screenshotSource;
    private boolean scanningAdb;
    private boolean adbNotFound;
    private int scanAngle;
    private final Timer scanTimer;
    private final JPanel quickActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
    private Path screenshotRoot;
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
    private Runnable onOpenDeviceManager = () -> {};
    private Consumer<java.awt.Canvas> attachSurfaceHook = c -> {};
    private Runnable detachSurfaceHook = () -> {};
    private boolean workbenchActive;
    private boolean inspectLayout;
    private Consumer<Boolean> onInspectorVisibilityChanged = open -> { };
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
        Runnable onToggleTheme,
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

        // Row 1: Android Studio-style device tab strip ([phone+dot  Pixel 10 API 36.1  x]  +)
        deviceTabStrip.setOpaque(false);
        deviceTabStrip.setPreferredSize(new Dimension(1, 30));

        addDeviceTabBtn = createPlusIconButton("Add Device / Launch AVD / Wireless ADB", e -> showDeviceMenu((Component) e.getSource()));

        // Row 2: Android Studio-style top emulator action toolbar with hairline group separators
        JPanel toolbarLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2)) {
            @Override public Dimension getPreferredSize() {
                int parentW = getParent() != null && getParent().getWidth() > 0 ? getParent().getWidth() : getWidth();
                int w = Math.max(180, parentW - 32);
                int x = 2;
                int rows = 1;
                for (Component c : getComponents()) {
                    if (!c.isVisible()) continue;
                    int cw = c.getPreferredSize().width + 2;
                    if (x + cw > w && x > 2) {
                        rows++;
                        x = 2 + cw;
                    } else {
                        x += cw;
                    }
                }
                return new Dimension(w, rows * 26 + 4);
            }
        };
        toolbarLeft.setOpaque(false);

        JButton refreshDevicesBtn = hwIcon("icons/refresh.svg", "Refresh ADB devices and AVDs", onRefresh);
        connectAdbBtn = hwIcon("icons/android.svg", "Connect ADB device or launch AVD", () -> {
            if (devices.isEmpty() && selectedAvdName != null && !selectedAvdName.isBlank()) {
                onLaunchAvd.accept(selectedAvdName);
            } else if (!devices.isEmpty()) {
                onConnect.run();
            } else {
                promptConnectAdb();
            }
        });
        disconnectBtn = hwIcon("icons/unplug.svg", "Disconnect Stream", onDisconnect);
        disconnectBtn.setVisible(false);
        stopEmulatorBtn = hwIcon("icons/stop.svg", "Stop Emulator", () -> {
            if (selectedDeviceId != null && selectedDeviceId.startsWith("emulator-")) {
                onStopEmulator.accept(selectedDeviceId);
            }
        });
        stopEmulatorBtn.setVisible(false);

        JButton powerAction = hwIcon("icons/power.svg", "Power", () -> onKeyEvent.accept(26));
        hwButtons.add(powerAction);
        JButton volUpAction = hwIcon("icons/volume-up.svg", "Volume Up", () -> onKeyEvent.accept(24));
        hwButtons.add(volUpAction);
        JButton volDownAction = hwIcon("icons/volume-down.svg", "Volume Down", () -> onKeyEvent.accept(25));
        hwButtons.add(volDownAction);

        JButton rotateAction = hwIcon("icons/rotate.svg", "Rotate Left / Orientation", onRotate);
        hwButtons.add(rotateAction);

        JButton backAction = hwIcon("icons/chevron-left.svg", "Back", () -> onKeyEvent.accept(4));
        hwButtons.add(backAction);
        JButton homeAction = hwIcon("icons/home.svg", "Home", () -> onKeyEvent.accept(3));
        hwButtons.add(homeAction);
        JButton overviewAction = hwIcon("icons/route-screen.svg", "Overview", () -> onKeyEvent.accept(187));
        hwButtons.add(overviewAction);

        inspectBtn = createInspectToggleButton();
        JButton devMenuBtn = hwIcon("icons/dev-menu.svg", "Open Dev Menu", onDevMenu);
        hwButtons.add(devMenuBtn);
        JButton screenshotAction = hwIcon("icons/screenshot.svg", "Take Screenshot", this::saveScreenshot);
        hwButtons.add(screenshotAction);
        JButton reloadAction = hwIcon("icons/refresh.svg", "Reload JS", this::triggerReload);
        hwButtons.add(reloadAction);

        JButton moreBtn = createMoreMenuButton();
        JButton managerBtn = hwIcon("icons/smartphone.svg", "Device Manager", () -> onOpenDeviceManager.run());

        toolbarLeft.add(powerAction);
        toolbarLeft.add(volUpAction);
        toolbarLeft.add(volDownAction);
        toolbarLeft.add(toolbarSeparator());
        toolbarLeft.add(rotateAction);
        toolbarLeft.add(toolbarSeparator());
        toolbarLeft.add(backAction);
        toolbarLeft.add(homeAction);
        toolbarLeft.add(overviewAction);
        toolbarLeft.add(toolbarSeparator());
        quickActions.setOpaque(false);
        quickActions.add(devMenuBtn);
        quickActions.add(reloadAction);
        JButton theme = hwIcon("icons/appearance.svg", "Toggle Dark/Light Theme", onToggleTheme);
        hwButtons.add(theme);
        quickActions.add(theme);
        quickActions.add(screenshotAction);
        toolbarLeft.add(quickActions);
        toolbarLeft.add(inspectBtn);
        toolbarLeft.add(toolbarSeparator());
        toolbarLeft.add(refreshDevicesBtn);
        toolbarLeft.add(moreBtn);

        JPanel actionToolbar = new JPanel(new BorderLayout(0, 0));
        actionToolbar.setOpaque(false);
        actionToolbar.setBorder(new EmptyBorder(0, 4, 0, 6));
        actionToolbar.add(toolbarLeft, BorderLayout.CENTER);
        JPanel toolbarRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 2));
        toolbarRight.setOpaque(false);
        toolbarRight.add(managerBtn);
        actionToolbar.add(toolbarRight, BorderLayout.EAST);

        inspectorDrawer = buildInspectorDrawer();
        inspectorDrawer.setVisible(false);

        JPanel topTabRow = new JPanel(new BorderLayout());
        topTabRow.setOpaque(false);
        topTabRow.add(deviceTabStrip, BorderLayout.CENTER);
        topTabRow.add(hairlineDivider(), BorderLayout.SOUTH);

        JPanel topActionRow = new JPanel(new BorderLayout());
        topActionRow.setOpaque(false);
        topActionRow.add(actionToolbar, BorderLayout.CENTER);
        topActionRow.add(hairlineDivider(), BorderLayout.SOUTH);

        JPanel chrome = new JPanel(new BorderLayout());
        chrome.setOpaque(false);
        chrome.add(topTabRow, BorderLayout.NORTH);
        chrome.add(topActionRow, BorderLayout.SOUTH);

        add(chrome, BorderLayout.NORTH);
        add(canvas, BorderLayout.CENTER);
        add(inspectorDrawer, BorderLayout.SOUTH);

        rebuildDeviceTabs();
        setStatus(StageState.OFFLINE, "Offline");
    }

    private static Color themeColor(String key, Color fallback) {
        Color color = UIManager.getColor(key);
        return color != null ? color : fallback;
    }

    private Color stageSurface() {
        return isEmbeddedChrome() ? themeColor("ToolWindow.background", NativeCoreTheme.ISLAND) : NativeCoreTheme.ISLAND;
    }

    private static Color stageAccent() {
        return themeColor("Link.activeForeground", NativeCoreTheme.ACCENT);
    }

    private static Color stageDivider() {
        Color c = themeColor("Separator.foreground", NativeCoreTheme.HAIRLINE);
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), 110);
    }

    private static Color stageHover() {
        return themeColor("ActionButton.hoverBackground", NativeCoreTheme.ELEVATED_HOVER);
    }

    private static Color stageText() {
        return themeColor("Label.foreground", NativeCoreTheme.TEXT);
    }

    private static Color stageMuted() {
        return themeColor("Label.infoForeground", NativeCoreTheme.MUTED);
    }

    private static Color stageTabActive() {
        return themeColor("EditorTabs.underlinedTabBackground", NativeCoreTheme.TAB_ACTIVE_BG);
    }

    private static JComponent hairlineDivider() {
        JPanel p = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(stageDivider());
                g.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        p.setOpaque(false);
        p.setPreferredSize(new Dimension(1, 1));
        return p;
    }

    private static JComponent toolbarSeparator() {
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setOpaque(false);
        wrap.setPreferredSize(new Dimension(7, 22));
        JPanel line = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(stageDivider());
                g.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        line.setOpaque(false);
        line.setPreferredSize(new Dimension(1, 12));
        wrap.add(line);
        return wrap;
    }

    private JButton createPlusIconButton(String tooltip, ActionListener action) {
        JButton b = new JButton() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (getModel().isRollover()) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRoundRect(3, 4, getWidth() - 6, getHeight() - 8, 6, 6);
                }
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                g.setColor(getModel().isRollover() ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx - 4, cy, cx + 4, cy);
                g.drawLine(cx, cy - 4, cx, cy + 4);
                g.dispose();
            }
        };
        b.setPreferredSize(new Dimension(26, 29));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText(tooltip);
        b.addActionListener(action);
        return b;
    }

    private JButton createMoreMenuButton() {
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
                g.setColor(getModel().isRollover() ? Color.WHITE : Color.decode("#9DA0A8"));
                for (int dy : new int[]{-4, 0, 4}) {
                    g.fillOval(cx - 1, cy + dy - 1, 2, 2);
                }
                g.dispose();
            }
        };
        b.setPreferredSize(new Dimension(22, 22));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setToolTipText("Device & Emulator Options");
        b.addActionListener(e -> showDeviceMenu(b));
        return b;
    }

    private void rebuildDeviceTabs() {
        deviceTabStrip.removeAll();
        if (!devices.isEmpty()) {
            for (Device dev : devices) {
                boolean active = dev.id().equals(selectedDeviceId) || (selectedDeviceId == null && dev.equals(devices.get(0)));
                String label = dev.name();
                if (active && activeAvd != null) {
                    String api = (activeAvd.apiText() != null && !activeAvd.apiText().isBlank()) ? " API " + activeAvd.apiText() : "";
                    label = (activeAvd.displayName().isBlank() ? dev.name() : activeAvd.displayName()) + api;
                }
                boolean online = state == StageState.CONNECTED || "device".equalsIgnoreCase(dev.kind()) || !dev.id().isBlank();
                Color dotColor = state == StageState.CONNECTING ? NativeCoreTheme.AMBER
                    : (online ? NativeCoreTheme.EMERALD : null);
                deviceTabStrip.add(buildDeviceTabChip(
                    label, active, dotColor,
                    () -> {
                        if (!dev.id().equals(selectedDeviceId)) {
                            selectedDeviceId = dev.id();
                            deviceNameLabel.setText(dev.name());
                            rebuildDeviceTabs();
                            onConnect.run();
                        } else {
                            showDeviceMenu(deviceTabStrip);
                        }
                    },
                    () -> {
                        if (dev.id().startsWith("emulator-")) onStopEmulator.accept(dev.id());
                        else onDisconnect.run();
                    }
                ));
            }
        } else {
            String tabTitle = deviceNameLabel.getText();
            Color dotColor = state == StageState.CONNECTING ? NativeCoreTheme.AMBER : null;
            deviceTabStrip.add(buildDeviceTabChip(
                tabTitle, true, dotColor,
                () -> {
                    if (selectedAvdName != null && !selectedAvdName.isBlank()) {
                        onLaunchAvd.accept(selectedAvdName);
                    } else {
                        showDeviceMenu(deviceTabStrip);
                    }
                },
                () -> onDisconnect.run()
            ));
        }
        deviceTabStrip.add(addDeviceTabBtn);
        deviceTabStrip.revalidate();
        deviceTabStrip.repaint();
    }

    private JComponent buildDeviceTabChip(String title, boolean active, Color statusBadge, Runnable onClick, Runnable onClose) {
        JPanel chip = new JPanel(new BorderLayout(6, 0)) {
            @Override protected void paintComponent(Graphics g0) {
                if (!active) return;
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color bg = stageTabActive();
                if (bg == null) bg = stageSurface();
                g.setColor(bg);
                g.fillRoundRect(4, 3, getWidth() - 8, getHeight() - 6, 8, 8);
                Color border = themeColor("EditorTabs.underlinedBorderColor", stageDivider());
                g.setColor(new Color(border.getRed(), border.getGreen(), border.getBlue(), 140));
                g.setStroke(new BasicStroke(1f));
                g.drawRoundRect(4, 3, getWidth() - 9, getHeight() - 7, 8, 8);
                g.dispose();
            }
        };
        chip.setOpaque(false);
        chip.setBorder(new EmptyBorder(0, 12, 0, 10));
        chip.setPreferredSize(new Dimension(Math.min(220, Math.max(120, title.length() * 7 + 62)), 30));
        chip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JComponent devIcon = new JComponent() {
            private final Icon phone = NativeCoreTheme.svg("icons/smartphone.svg", 14,
                active ? stageText() : NativeCoreTheme.ICON_DEFAULT);
            { setPreferredSize(new Dimension(16, 16)); }
            @Override protected void paintComponent(Graphics g0) {
                int y = (getHeight() - 14) / 2;
                phone.paintIcon(this, g0, 0, y);
                if (statusBadge != null) {
                    Graphics2D g = (Graphics2D) g0.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(stageSurface());
                    g.fillOval(9, y + 8, 7, 7);
                    g.setColor(statusBadge);
                    g.fillOval(10, y + 9, 5, 5);
                    g.dispose();
                }
            }
        };

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
        titleLbl.setForeground(active ? stageText() : stageMuted());

        JButton closeTabBtn = new JButton() {
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int cx = getWidth() / 2;
                int cy = getHeight() / 2;
                if (getModel().isRollover()) {
                    g.setColor(stageHover());
                    g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 5, 5);
                }
                g.setColor(getModel().isRollover() ? stageText() : stageMuted());
                g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx - 3, cy - 3, cx + 3, cy + 3);
                g.drawLine(cx + 3, cy - 3, cx - 3, cy + 3);
                g.dispose();
            }
        };
        closeTabBtn.setPreferredSize(new Dimension(16, 16));
        closeTabBtn.setContentAreaFilled(false);
        closeTabBtn.setBorderPainted(false);
        closeTabBtn.setFocusPainted(false);
        closeTabBtn.setToolTipText("Stop & Close");
        closeTabBtn.addActionListener(e -> onClose.run());

        JPanel rightWrap = new JPanel(new GridBagLayout());
        rightWrap.setOpaque(false);
        rightWrap.add(closeTabBtn);

        chip.add(devIcon, BorderLayout.WEST);
        chip.add(titleLbl, BorderLayout.CENTER);
        chip.add(rightWrap, BorderLayout.EAST);

        MouseAdapter selectClick = new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { onClick.run(); }
        };
        chip.addMouseListener(selectClick);
        titleLbl.addMouseListener(selectClick);
        devIcon.addMouseListener(selectClick);
        return chip;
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
        onInspectorVisibilityChanged.accept(on);
        inspectorDrawer.setVisible(on);
        inspectBtn.repaint();
        canvas.revalidate();
        canvas.repaint();
        revalidate();
        repaint();
    }

    public void configureProjectActions(Path root, Runnable openLink) {
        screenshotRoot = root;
        JButton link = hwIcon("icons/link.svg", "Launch Deep Link", openLink);
        link.setEnabled(state == StageState.CONNECTED);
        hwButtons.add(link);
        quickActions.add(link, 3);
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

        JMenuItem cache = new JMenuItem("Restart Metro (Reset Cache)");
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

    public boolean isInspectorVisible() { return inspectLayout && isShowing(); }
    public void toggleInspector() { toggleInspectLayout(!inspectLayout); }
    public void setOnInspectorVisibilityChanged(Consumer<Boolean> listener) { onInspectorVisibilityChanged = listener; }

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
    public void setOnOpenDeviceManager(Runnable action) {
        this.onOpenDeviceManager = action != null ? action : () -> {};
    }
    public void setOnLaunchAvd(Consumer<String> listener) { onLaunchAvd = listener != null ? listener : name -> {}; }
    public void setOnStopEmulator(Consumer<String> listener) { onStopEmulator = listener != null ? listener : serial -> {}; }
    public void setOnConnectAdbTarget(Consumer<String> listener) { onConnectAdbTarget = listener != null ? listener : target -> {}; }
    public String selectedAvdName() { return selectedAvdName; }
    public void setSdkStatus(nativecore.BackendBridge.SdkStatus status) {
        this.sdkStatus = status;
        syncIdleDeviceSelection();
    }
    public void setAvds(List<String> names) {
        this.avds = names == null ? List.of() : List.copyOf(names);
        syncIdleDeviceSelection();
    }
    public void selectDevice(String serial) {
        selectedDeviceId = serial;
        devices.stream().filter(d -> d.id().equals(serial)).findFirst().ifPresent(d -> deviceNameLabel.setText(d.name()));
        rebuildDeviceTabs();
    }

    public void launchRoutePreview(String routePath) {
        if (routePath != null && !routePath.isBlank()) {
            this.activeRoute = routePath.startsWith("/") ? routePath : "/" + routePath;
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
        JButton b = NativeCoreTheme.iconButton(res, 16, tooltip, new Color(0, 0, 0, 0),
            NativeCoreTheme.ELEVATED_HOVER, Color.decode("#9DA0A8"), Color.WHITE, action);
        b.setPreferredSize(new Dimension(22, 22));
        return b;
    }

    private void promptConnectAdb() {
        String target = JOptionPane.showInputDialog(this,
            "Enter wireless ADB address (host:port):",
            "Connect ADB Device",
            JOptionPane.QUESTION_MESSAGE);
        if (target != null && !target.isBlank()) {
            onConnectAdbTarget.accept(target.trim());
        }
    }

    private void showDeviceMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        if (devices.isEmpty()) {
            JMenuItem none = new JMenuItem("No running ADB devices");
            none.setEnabled(false);
            menu.add(none);
        } else {
            for (Device d : devices) {
                JMenuItem item = new JMenuItem("Connect " + d.name() + " (" + d.id() + ")");
                item.addActionListener(e -> {
                    selectedDeviceId = d.id();
                    deviceNameLabel.setText(d.name());
                    onConnect.run();
                });
                menu.add(item);
            }
        }
        menu.addSeparator();
        if (avds.isEmpty()) {
            JMenuItem noAvd = new JMenuItem("No Android Virtual Devices (AVDs)");
            noAvd.setEnabled(false);
            menu.add(noAvd);
        } else {
            for (String name : avds) {
                JMenuItem item = new JMenuItem("Launch " + name + " (AVD)");
                item.addActionListener(e -> {
                    selectedAvdName = name;
                    deviceNameLabel.setText(name + " (AVD)");
                    onLaunchAvd.accept(name);
                });
                menu.add(item);
            }
        }
        menu.addSeparator();
        JMenuItem wirelessAdb = new JMenuItem("Connect Wireless ADB (host:port)...");
        wirelessAdb.addActionListener(e -> promptConnectAdb());
        menu.add(wirelessAdb);
        if (selectedDeviceId != null && selectedDeviceId.startsWith("emulator-")) {
            JMenuItem stopEmu = new JMenuItem("Stop " + selectedDeviceId);
            stopEmu.addActionListener(e -> onStopEmulator.accept(selectedDeviceId));
            menu.add(stopEmu);
        }
        JMenuItem dm = new JMenuItem("Open Android Device Manager...");
        dm.addActionListener(e -> onOpenDeviceManager.run());
        menu.add(dm);
        JMenuItem themeItem = new JMenuItem("Toggle Device Dark / Light Theme");
        themeItem.addActionListener(e -> onToggleTheme.run());
        JMenuItem controls = new JMenuItem("React Native controls…");
        controls.addActionListener(e -> showRnDevMenuPopup());
        menu.add(controls);
        menu.add(themeItem);
        JMenuItem scan = new JMenuItem("Refresh ADB & AVDs");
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
        syncIdleDeviceSelection();
    }

    private void syncIdleDeviceSelection() {
        if (!devices.isEmpty()) {
            boolean match = selectedDeviceId != null && devices.stream().anyMatch(d -> d.id().equals(selectedDeviceId));
            Device active = match
                ? devices.stream().filter(d -> d.id().equals(selectedDeviceId)).findFirst().orElse(devices.get(0))
                : devices.get(0);
            selectedDeviceId = active.id();
            deviceNameLabel.setText(active.name());
            connectAdbBtn.setToolTipText("Stream " + active.name());
            stopEmulatorBtn.setVisible(active.id().startsWith("emulator-"));
            if (state == StageState.OFFLINE) {
                statusLabel.setText("Online");
                statusLabel.setForeground(NativeCoreTheme.EMERALD);
            }
        } else {
            stopEmulatorBtn.setVisible(false);
            if (state == StageState.OFFLINE) {
                selectedDeviceId = null;
                if (!avds.isEmpty()) {
                    if (selectedAvdName == null || !avds.contains(selectedAvdName)) {
                        selectedAvdName = avds.get(0);
                    }
                    deviceNameLabel.setText(selectedAvdName + " (AVD)");
                    connectAdbBtn.setToolTipText("Launch " + selectedAvdName);
                    statusLabel.setText("AVD Ready");
                    statusLabel.setForeground(NativeCoreTheme.AMBER);
                } else if (sdkStatus != null && !sdkStatus.ready()) {
                    selectedAvdName = null;
                    deviceNameLabel.setText("SDK Missing");
                    connectAdbBtn.setToolTipText("Configure ANDROID_HOME / Device Manager");
                    statusLabel.setText("No SDK");
                    statusLabel.setForeground(NativeCoreTheme.ROSE);
                } else {
                    selectedAvdName = null;
                    deviceNameLabel.setText("Select device");
                    connectAdbBtn.setToolTipText("Connect wireless ADB");
                    statusLabel.setText("Offline");
                    statusLabel.setForeground(NativeCoreTheme.META_GRAY);
                }
            }
        }
        if (activeAvd != null && (!devices.isEmpty() || (selectedAvdName != null && selectedAvdName.equals(activeAvd.name())))) {
            String api = (activeAvd.apiText() != null && !activeAvd.apiText().isBlank()) ? " API " + activeAvd.apiText() : "";
            deviceNameLabel.setText(activeAvd.displayName() + api);
        }
        rebuildDeviceTabs();
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    public void setDeviceSkin(nativecore.BackendBridge.DeviceSkin skin) {
        if (java.util.Objects.equals(this.deviceSkin, skin)) return;
        this.deviceSkin = skin;
        canvas.revalidate();
        canvas.repaint();
    }

    public nativecore.BackendBridge.DeviceSkin deviceSkin() {
        return deviceSkin;
    }

    public void setActiveAvd(nativecore.BackendBridge.AvdInfo avd) {
        this.activeAvd = avd;
        if (avd != null && (!devices.isEmpty() || (selectedAvdName != null && selectedAvdName.equals(avd.name())))) {
            String api = (avd.apiText() != null && !avd.apiText().isBlank()) ? " API " + avd.apiText() : "";
            deviceNameLabel.setText(avd.displayName() + api);
            rebuildDeviceTabs();
        }
    }

    public void syncDetailedAvds(nativecore.BackendBridge bridge, List<nativecore.BackendBridge.AvdInfo> detailed) {
        if (detailed == null || detailed.isEmpty()) return;
        nativecore.BackendBridge.AvdInfo matched = null;
        if (selectedDeviceId != null) {
            matched = detailed.stream().filter(a -> selectedDeviceId.equals(a.runningSerial())).findFirst().orElse(null);
        }
        if (matched == null && selectedAvdName != null) {
            matched = detailed.stream().filter(a -> selectedAvdName.equals(a.name())).findFirst().orElse(null);
        }
        if (matched == null) matched = detailed.get(0);
        setActiveAvd(matched);
        String skinPath = matched.skinPath();
        if (bridge == null || skinPath == null || skinPath.isBlank()) return;
        if (deviceSkin != null && skinPath.equals(deviceSkin.skinPath())) return;
        bridge.loadSkin(skinPath).thenAccept(skin -> {
            if (skin == null || skin.backImage() == null) return;
            bridge.applyHardwareSkinMask(skin.maskPath(), skin.cornerRadius(), skin.displayW());
            SwingUtilities.invokeLater(() -> setDeviceSkin(skin));
        }).exceptionally(error -> null);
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
            telemetryTimer.stop();
            lastFrameSequence = 0;
            frameCounter = 0;
            onTelemetry.accept(null);
            if (!devices.isEmpty() || !avds.isEmpty() || (sdkStatus != null && !sdkStatus.ready())) {
                syncIdleDeviceSelection();
                return;
            }
        } else if (state == StageState.CONNECTED) {
            scanningAdb = false;
            adbNotFound = false;
            if (scanTimer.isRunning()) scanTimer.stop();
        }
        rebuildDeviceTabs();
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    private boolean hasLiveFrame() { return liveSize != null; }

    public void setFrameInfo(DeviceFrame frame) {
        lastFrameNs = System.nanoTime();
        String sourceStatus = frame.status();
        boolean resized = liveSize == null || liveSize.width != frame.width() || liveSize.height != frame.height();
        if (resized) liveSize = new Dimension(frame.width(), frame.height());
        if (state != StageState.CONNECTED) setStatus(StageState.CONNECTED, "Live");
        if (!sourceStatus.equals(statusLabel.getToolTipText())) statusLabel.setToolTipText(sourceStatus);
        if (resized) { canvas.revalidate(); canvas.doLayout(); canvas.repaint(); }
        frameCounter += lastFrameSequence == 0 ? 1 : Math.max(0, frame.sequence() - lastFrameSequence);
        lastFrameSequence = frame.sequence();
        if (workbenchActive && !telemetryTimer.isRunning()) {
            fpsWindowStart = System.currentTimeMillis();
            telemetryTimer.start();
        }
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
        if (!hasLiveFrame()) {
            Overlays.toast(owner, "Connect a running Android device before taking a screenshot.", true);
            return;
        }
        java.util.concurrent.CompletableFuture<BufferedImage> image;
        if (screenshotSource != null) image = screenshotSource.get();
        else {
            BufferedImage capture = new BufferedImage(Math.max(1, canvas.getWidth()), Math.max(1, canvas.getHeight()), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = capture.createGraphics();
            canvas.paint(g);
            g.dispose();
            image = java.util.concurrent.CompletableFuture.completedFuture(capture);
        }
        Path root = screenshotRoot;
        image.thenAcceptAsync(capture -> {
            if (capture == null) throw new IllegalStateException("No device frame available.");
            try {
                Path out = writeScreenshot(root, capture);
                SwingUtilities.invokeLater(() -> {
                    try {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new ClipboardImage(capture), null);
                        Overlays.toast(owner, "Copied and saved " + out.getFileName(), false);
                    } catch (IllegalStateException | SecurityException ex) {
                        Overlays.toast(owner, "Saved " + out.getFileName() + " but the clipboard is unavailable.", true);
                    }
                });
            } catch (IOException ex) { throw new java.util.concurrent.CompletionException(ex); }
        }).exceptionally(error -> {
            SwingUtilities.invokeLater(() -> Overlays.toast(owner, "Screenshot failed: " + error.getMessage(), true));
            return null;
        });
    }

    static Path writeScreenshot(Path root, BufferedImage image) throws IOException {
        Path dir;
        if (root == null) {
            dir = Files.createDirectories(Path.of(System.getProperty("user.home"), "Pictures", "NativeCore"));
        } else {
            dir = root.toRealPath();
            for (String part : List.of(".nativecore", "screenshots")) {
                Path child = dir.resolve(part);
                if (!Files.exists(child)) Files.createDirectory(child);
                if (!child.toRealPath().equals(child)) throw new IOException("Screenshot directories cannot be links.");
                dir = child;
            }
        }
        Path out = Files.createTempFile(dir, "nativecore-", ".png");
        try (var stream = Files.newOutputStream(out)) {
            if (!ImageIO.write(image, "png", stream)) throw new IOException("PNG encoder unavailable.");
        } catch (IOException ex) {
            Files.deleteIfExists(out);
            throw ex;
        }
        return out;
    }

    private record ClipboardImage(BufferedImage image) implements Transferable {
        public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{DataFlavor.imageFlavor}; }
        public boolean isDataFlavorSupported(DataFlavor flavor) { return DataFlavor.imageFlavor.equals(flavor); }
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) throw new UnsupportedFlavorException(flavor);
            return image;
        }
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
                    if (!hasLiveFrame() && !scanningAdb) {
                        boolean hitConnect = connectLinkBounds.contains(e.getPoint());
                        boolean hitDemo = demoLinkBounds.contains(e.getPoint());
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
                    if (!hasLiveFrame() && !scanningAdb && SwingUtilities.isLeftMouseButton(e)) {
                        if (connectLinkBounds.contains(e.getPoint())) {
                            if (devices.isEmpty() && selectedAvdName != null && !selectedAvdName.isBlank()) {
                                onLaunchAvd.accept(selectedAvdName);
                            } else if (!devices.isEmpty()) {
                                onConnect.run();
                            } else {
                                promptConnectAdb();
                            }
                        } else if (demoLinkBounds.contains(e.getPoint())) {
                            onOpenDeviceManager.run();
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

        private Rectangle skinOuterBounds = new Rectangle();
        private double lastSkinScale = 0.0;

        private void layoutPhone() {
            screenBounds = computeViewportBounds();
        }

        private Rectangle computeViewportBounds() {
            int padX = 12;
            int padY = 10;
            int availW = Math.max(1, getWidth() - padX * 2);
            int availH = Math.max(1, getHeight() - padY * 2);

            if ((!hasLiveFrame() || liveSize.width <= liveSize.height) &&
                    deviceSkin != null && deviceSkin.outerW() > 0 && deviceSkin.outerH() > 0) {
                double outerRatio = deviceSkin.outerW() / (double) deviceSkin.outerH();
                int outerH = availH;
                int outerW = (int) Math.round(outerH * outerRatio);
                if (outerW > availW) {
                    outerW = availW;
                    outerH = (int) Math.round(outerW / outerRatio);
                }
                int outerX = (getWidth() - outerW) / 2;
                int outerY = (getHeight() - outerH) / 2;
                skinOuterBounds = new Rectangle(outerX, outerY, outerW, outerH);

                double sx = outerW / (double) deviceSkin.outerW();
                double sy = outerH / (double) deviceSkin.outerH();
                lastSkinScale = Math.min(sx, sy);

                int dx = outerX + (int) Math.round(deviceSkin.displayX() * sx);
                int dy = outerY + (int) Math.round(deviceSkin.displayY() * sy);
                int dw = Math.max(1, outerX + (int) Math.round((deviceSkin.displayX() + deviceSkin.displayW()) * sx) - dx);
                int dh = Math.max(1, outerY + (int) Math.round((deviceSkin.displayY() + deviceSkin.displayH()) * sy) - dy);
                return new Rectangle(dx, dy, dw, dh);
            }

            skinOuterBounds = new Rectangle();
            double targetRatio = hasLiveFrame()
                ? liveSize.width / (double) liveSize.height
                : (1080.0 / 2400.0);
            int targetH = availH;
            int targetW = (int) Math.round(targetH * targetRatio);
            if (targetW > availW) {
                targetW = availW;
                targetH = (int) Math.round(targetW / targetRatio);
            }
            int x = (getWidth() - targetW) / 2;
            int y = (getHeight() - targetH) / 2;
            lastSkinScale = targetH / 2400.0;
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
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            layoutPhone();
            boolean hasSkinFrame = deviceSkin != null && deviceSkin.backImage() != null && skinOuterBounds.width > 0;
            if (hasSkinFrame) {
                g.drawImage(
                    deviceSkin.backImage(),
                    skinOuterBounds.x, skinOuterBounds.y,
                    skinOuterBounds.width, skinOuterBounds.height,
                    null
                );
            }

            if (!hasLiveFrame()) {
                paintIdleScreen(g, hasSkinFrame);
                paintZoomBadge(g);
                g.dispose();
                return;
            }

            float arc = (hasSkinFrame && deviceSkin.cornerRadius() > 0)
                ? (float) (2.0 * deviceSkin.cornerRadius() * screenBounds.width / deviceSkin.displayW())
                : 32f;
            RoundRectangle2D screenShape = new RoundRectangle2D.Float(
                screenBounds.x, screenBounds.y, screenBounds.width, screenBounds.height, arc, arc
            );
            Shape prevClip = g.getClip();
            g.clip(screenShape);

            if (inspectLayout && inspectedIndex >= 0 && inspectedIndex < inspectorModel.size()) {
                drawInspectBoxOverlay(g, inspectorModel.getElementAt(inspectedIndex));
            }
            if (perfMonitorEnabled && hasLiveFrame()) {
                drawPerfMonitorHud(g);
            }

            g.setClip(prevClip);
            if (!hasSkinFrame) {
                g.setColor(VIEWPORT_BEZEL);
                g.setStroke(new BasicStroke(2f));
                g.draw(new RoundRectangle2D.Float(
                    screenBounds.x - 2, screenBounds.y - 2,
                    screenBounds.width + 4, screenBounds.height + 4, 36, 36
                ));
            }
            paintZoomBadge(g);
            g.dispose();
        }

        private void paintZoomBadge(Graphics2D g) {
            if (lastSkinScale <= 0.0 || getWidth() < 160 || getHeight() < 200) return;
            String label = Math.max(5, Math.round(lastSkinScale * 100.0)) + "%";
            g.setFont(NativeCoreTheme.UI.deriveFont(11f));
            FontMetrics fm = g.getFontMetrics();
            int bw = fm.stringWidth(label) + 14;
            int bh = 22;
            int bx = getWidth() - bw - 12;
            int by = getHeight() - bh - 12;
            g.setColor(stageSurface());
            g.fillRoundRect(bx, by, bw, bh, 8, 8);
            g.setColor(stageDivider());
            g.setStroke(new BasicStroke(1f));
            g.drawRoundRect(bx, by, bw, bh, 8, 8);
            g.setColor(stageMuted());
            g.drawString(label, bx + 7, by + 15);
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
            g.drawString("Live Android", hudX + 8, hudY + 30);
        }

        private void paintIdleScreen(Graphics2D g, boolean hasSkinFrame) {
            Shape prevClip = g.getClip();
            if (hasSkinFrame && screenBounds.width > 0 && screenBounds.height > 0) {
                float arc = deviceSkin.cornerRadius() > 0
                    ? (float) (2.0 * deviceSkin.cornerRadius() * screenBounds.width / deviceSkin.displayW())
                    : 28f;
                RoundRectangle2D screenShape = new RoundRectangle2D.Float(
                    screenBounds.x, screenBounds.y, screenBounds.width, screenBounds.height, arc, arc
                );
                g.setColor(OLED_SCREEN);
                g.fill(screenShape);
                g.clip(screenShape);
            }

            int cx = hasSkinFrame ? (screenBounds.x + screenBounds.width / 2) : (getWidth() / 2);
            int cy = hasSkinFrame ? (screenBounds.y + screenBounds.height / 2) : (getHeight() / 2);
            int availTextW = hasSkinFrame ? Math.max(90, screenBounds.width - 16) : Math.max(120, getWidth() - 20);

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
                g.setClip(prevClip);
                if (hasSkinFrame && deviceSkin.maskImage() != null) {
                    g.drawImage(deviceSkin.maskImage(), screenBounds.x, screenBounds.y, screenBounds.width, screenBounds.height, null);
                }
                return;
            }

            Icon outline = NativeCoreTheme.svg("icons/smartphone.svg", 16, IDLE_MUTED);
            outline.paintIcon(this, g, cx - 8, cy - 42);

            String primary;
            String secondary;
            String link1;
            String link2;

            if (sdkStatus != null && !sdkStatus.ready()) {
                primary = "Android SDK / adb not found";
                secondary = "Set ANDROID_HOME or Device Manager";
                link1 = "Retry";
                link2 = "Device Manager";
            } else if (!devices.isEmpty()) {
                primary = deviceNameLabel.getText();
                secondary = "ADB device online and ready";
                link1 = "Stream Screen";
                link2 = "Device Manager";
            } else if (!avds.isEmpty() && selectedAvdName != null) {
                primary = "AVD Ready: " + selectedAvdName;
                secondary = "Boot virtual device";
                link1 = "Launch Emulator";
                link2 = "Device Manager";
            } else if (adbNotFound) {
                primary = "No ADB devices found";
                secondary = "Start AVD or wireless ADB";
                link1 = "Connect ADB";
                link2 = "Device Manager";
            } else {
                primary = state == StageState.CONNECTING ? "Booting / Connecting..." : "No device running";
                secondary = "Connect ADB or Device Manager";
                link1 = "Connect ADB";
                link2 = "Device Manager";
            }

            g.setFont(NativeCoreTheme.UI.deriveFont(12f));
            g.setColor(IDLE_MUTED);
            FontMetrics fm1 = g.getFontMetrics();
            String fitPrimary = fitText(fm1, primary, availTextW);
            g.drawString(fitPrimary, cx - fm1.stringWidth(fitPrimary) / 2, cy - 6);

            g.setFont(NativeCoreTheme.UI.deriveFont(11f));
            g.setColor(NativeCoreTheme.META_GRAY);
            FontMetrics fm2 = g.getFontMetrics();
            String fitSecondary = fitText(fm2, secondary, availTextW);
            g.drawString(fitSecondary, cx - fm2.stringWidth(fitSecondary) / 2, cy + 12);

            g.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
            FontMetrics fmLink = g.getFontMetrics();
            int w1 = fmLink.stringWidth(link1);
            int w2 = fmLink.stringWidth(link2);
            int padX = 12;
            int pillH = 26;
            int p1W = w1 + padX * 2;
            int p2W = w2 + padX * 2;
            int gap = 8;
            int totalW = p1W + gap + p2W;
            Color accent = stageAccent();
            if (totalW > availTextW) {
                int x1 = cx - p1W / 2;
                int x2 = cx - p2W / 2;
                int y1 = cy + 26;
                int y2 = cy + 58;
                connectLinkBounds = drawIdlePill(g, fmLink, link1, x1, y1, p1W, pillH, accent, true, connectLinkHovered);
                demoLinkBounds = drawIdlePill(g, fmLink, link2, x2, y2, p2W, pillH, stageMuted(), false, demoLinkHovered);
            } else {
                int x1 = cx - totalW / 2;
                int x2 = x1 + p1W + gap;
                int py = cy + 28;
                connectLinkBounds = drawIdlePill(g, fmLink, link1, x1, py, p1W, pillH, accent, true, connectLinkHovered);
                demoLinkBounds = drawIdlePill(g, fmLink, link2, x2, py, p2W, pillH, stageMuted(), false, demoLinkHovered);
            }

            g.setClip(prevClip);
            if (hasSkinFrame && deviceSkin.maskImage() != null) {
                g.drawImage(deviceSkin.maskImage(), screenBounds.x, screenBounds.y, screenBounds.width, screenBounds.height, null);
            }
        }

        private static Rectangle drawIdlePill(Graphics2D g, FontMetrics fm, String label,
                int x, int y, int w, int h, Color fg, boolean primary, boolean hovered) {
            int bgAlpha = primary ? (hovered ? 52 : 34) : (hovered ? 32 : 18);
            int borderAlpha = primary ? (hovered ? 170 : 110) : (hovered ? 95 : 55);
            Color base = primary ? fg : Color.WHITE;
            g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), bgAlpha));
            g.fillRoundRect(x, y, w, h, 10, 10);
            g.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), borderAlpha));
            g.setStroke(new BasicStroke(1f));
            g.drawRoundRect(x, y, w - 1, h - 1, 10, 10);
            g.setColor(hovered && !primary ? stageText() : fg);
            int tx = x + (w - fm.stringWidth(label)) / 2;
            int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
            g.drawString(label, tx, ty);
            return new Rectangle(x, y, w, h);
        }

        private static String fitText(FontMetrics fm, String text, int maxW) {
            if (text == null || fm.stringWidth(text) <= maxW) return text == null ? "" : text;
            String ell = "\u2026";
            int ellW = fm.stringWidth(ell);
            int end = text.length();
            while (end > 1 && fm.stringWidth(text.substring(0, end)) + ellW > maxW) end--;
            return text.substring(0, end) + ell;
        }
    }
}
