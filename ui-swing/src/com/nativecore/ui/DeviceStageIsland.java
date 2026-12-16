package com.nativecore.ui;

import nativecore.BackendBridge.Device;
import nativecore.BackendBridge.AvdInfo;
import nativecore.BackendBridge.DeviceFrame;
import static com.nativecore.ui.DeviceChrome.*;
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


    private final Runnable onConnect;
    private final Runnable onDisconnect;
    private final Runnable onRefresh;
    private final Runnable onReloadJs;
    private final Runnable onRotate;
    private final Runnable onDevMenu;
    private final Runnable onToggleTheme;
    private final Consumer<Integer> onKeyEvent;
    private final TouchHandler onTouch;
    private final Consumer<String> onTelemetry;

    private final JPanel tabs = surface(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final java.util.Set<String> closed = new java.util.HashSet<>();
    private final JLabel resolution = label("", MUTED);
    private final JButton fit = button("Fit", "Fit display", () -> zoom(0));
    private boolean framed = true;
    private double scale, actualScale;
    private final JLabel fpsBadge = new JLabel("— FPS", SwingConstants.CENTER);
    private final List<JButton> overflow = new ArrayList<>();
    private final List<JButton> extras = new ArrayList<>();
    private Runnable restart = () -> {}, settings = () -> {}, collapse = () -> {};
    private final JButton selector;
    private final JPopupMenu deviceMenu = new JPopupMenu();
    private final List<JButton> hwButtons = new ArrayList<>();
    private final PhoneStageCanvas canvas = new PhoneStageCanvas();

    private List<Device> devices = new ArrayList<>();
    private List<String> avds = List.of();
    private Consumer<String> onLaunchAvd = name -> {};
    private Consumer<String> onStopEmulator = serial -> {};
    private Consumer<String> onConnectAdbTarget = target -> {};
    @FunctionalInterface public interface WheelHandler {
        boolean scroll(double x, double y, double rotation);
    }
    private WheelHandler onWheel = (x, y, rotation) -> false;
    private Consumer<String> onTextInput = text -> {};
    private Runnable repaintSurface = () -> {};
    private String selectedDeviceId;
    private String selectedAvdName;
    private nativecore.BackendBridge.SdkStatus sdkStatus;
    private List<AvdInfo> details = List.of();
    private StageState state = StageState.OFFLINE;
    private Dimension liveSize;
    private Dimension displaySize;

    private void updateDisplaySize() {
        displaySize = null;
        for (Device device : devices) {
            if (!device.id().equals(selectedDeviceId)) continue;
            for (AvdInfo avd : details) {
                if (!avd.matches(device)) continue;
                String[] size = avd.resolution().split(" ", 2)[0].split("x");
                if (size.length==2 && size[0].matches("[1-9][0-9]{0,4}") && size[1].matches("[1-9][0-9]{0,4}"))
                    displaySize = new Dimension(Integer.parseInt(size[0]), Integer.parseInt(size[1]));
                break;
            }
        }
        canvas.revalidate();
    }
    private java.util.function.Supplier<java.util.concurrent.CompletableFuture<BufferedImage>> screenshotSource;
    private boolean adbNotFound;
    private int scanAngle;
    private final Timer scanTimer;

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
        this.onDisconnect = onDisconnect;
        this.onRefresh = onRefresh;
        this.onReloadJs = onReloadJs;
        this.onRotate = onRotate;
        this.onDevMenu = onDevMenu;
        this.onToggleTheme = onToggleTheme;
        this.onKeyEvent = onKeyEvent;
        this.onTouch = onTouch;
        this.onTelemetry = onTelemetry;

        this.scanTimer = new Timer(45, e -> {
            scanAngle = (scanAngle + 14) % 360;
            canvas.repaint();

        });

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
        JButton overviewAction = hwIcon("icons/overview.svg", "Overview", () -> onKeyEvent.accept(187));
        hwButtons.add(overviewAction);

        inspectBtn = createInspectToggleButton();
        JButton devMenuBtn = hwIcon("icons/avd-dev.svg", "React Native Dev Menu", onDevMenu);
        hwButtons.add(devMenuBtn);
        JButton screenshotAction = hwIcon("icons/dock-camera.svg", "Take Screenshot", this::saveScreenshot);
        hwButtons.add(screenshotAction);
        JButton reloadAction = hwIcon("icons/refresh.svg", "Reload JS", this::triggerReload);
        hwButtons.add(reloadAction);

        JButton moreBtn = hwIcon("icons/avd-more.svg", "Extended Controls", null);
        moreBtn.addActionListener(e -> showActions(moreBtn));
        JButton theme = hwIcon("icons/appearance.svg", "Toggle Dark/Light Theme", onToggleTheme);
        hwButtons.add(theme);
        extras.addAll(List.of(reloadAction, theme, inspectBtn));
        JButton reboot = hwIcon("icons/restart.svg", "Restart AVD", () -> {
            if (JOptionPane.showConfirmDialog(this, "Restart the selected emulator?", "Restart AVD",
                    JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) restart.run();
        });
        JButton preferences = hwIcon("icons/settings.svg", "Open Android Settings", () -> settings.run());
        hwButtons.add(preferences);
        JButton hide = hwIcon("icons/chevron-right.svg", "Collapse device panel", () -> collapse.run());
        extras.addAll(List.of(reboot, preferences, hide));
        selector = button("+", "Select or launch device", this::openSelector);
        JButton frame = hwIcon("icons/smartphone.svg", "Toggle Device Frame", () -> {
            framed = !framed;
            zoom(scale);
        });
        List<JButton> actions = List.of(powerAction, volUpAction, volDownAction, rotateAction,
            backAction, homeAction, overviewAction, screenshotAction, frame, devMenuBtn);
        fpsBadge.setForeground(MUTED);
        fpsBadge.setFont(fpsBadge.getFont().deriveFont(11f));
        JPanel bar = new JPanel(null) {
            @Override public void doLayout() {
                overflow.clear();
                int x = 4;
                int width = Math.min(28, Math.max(22, (getWidth()-98)/10));
                for (int i=0; i<actions.size(); i++) {
                    int divider = i==4 || i==7 ? 8 : 0;
                    JButton b = actions.get(i);
                    boolean visible = overflow.isEmpty() && x+divider+width <= getWidth()-80;
                    b.setVisible(visible);
                    if (visible) {
                        x+=divider;
                        b.setBounds(x,4,width,24);
                        x+=width;
                    } else overflow.add(b);
                }
                moreBtn.setBounds(x,4,22,24);
                fpsBadge.setBounds(getWidth()-56,4,54,24);
            }
            @Override protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                g.setColor(LINE);
                for (int i : new int[]{4,7}) if (actions.get(i).isVisible())
                    g.drawLine(actions.get(i).getX()-4,8,actions.get(i).getX()-4,23);
            }
        };
        bar.setPreferredSize(new Dimension(0,32));
        bar.setBorder(BorderFactory.createMatteBorder(1,0,1,0,LINE));
        bar.setBackground(PANEL);
        actions.forEach(bar::add);
        bar.add(moreBtn);
        bar.add(fpsBadge);
        JPanel header = surface(new BorderLayout());
        JPanel strip = surface(new BorderLayout());
        JScrollPane tabScroll = scroll(tabs);
        tabScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        tabScroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        tabScroll.addMouseWheelListener(e -> {
            var h = tabScroll.getHorizontalScrollBar();
            h.setValue(h.getValue()+e.getWheelRotation()*48);
        });
        strip.add(tabScroll);
        strip.add(selector, BorderLayout.EAST);
        strip.setPreferredSize(new Dimension(0,30));
        header.add(strip);
        header.add(bar, BorderLayout.SOUTH);
        JPanel footer = surface(new BorderLayout());
        JPanel status = surface(new BorderLayout());
        status.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1,0,0,0,LINE),
            new EmptyBorder(0,8,0,3)));
        status.setPreferredSize(new Dimension(0,24));
        status.add(resolution);
        JPanel controls = surface(null);
        controls.setLayout(new BoxLayout(controls, BoxLayout.X_AXIS));
        controls.add(button("−", "Zoom out", () -> zoom(Math.max(.05,actualScale/1.2))));
        controls.add(fit);
        controls.add(button("+", "Zoom in", () -> zoom(Math.min(3,actualScale*1.2))));
        status.add(controls, BorderLayout.EAST);
        inspectorDrawer = buildInspectorDrawer();
        inspectorDrawer.setVisible(false);
        footer.add(inspectorDrawer);
        footer.add(status,BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        add(scroll(canvas), BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
        setStatus(StageState.OFFLINE, "Offline");
    }

    private void zoom(double value) {
        scale = value;
        canvas.revalidate();
        canvas.doLayout();
        canvas.repaint();
    }

    private void openSelector() {
        populateDeviceMenu();
        deviceMenu.show(selector, 0, selector.getHeight() + 4);
        onRefresh.run();
    }

    private void refreshSelector() {
        updateDisplaySize();
        tabs.removeAll();
        for (Device device : devices) {
            String id = device.id();
            if (closed.contains(id)) continue;
            boolean active = id.equals(selectedDeviceId);
            JPanel tab = surface(new BorderLayout());
            tab.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0,0,2,0,active ? AMBER : PANEL), new EmptyBorder(2,8,2,2)));
            tab.add(label("●", MINT),BorderLayout.WEST);
            tab.add(button(device.label(details), id, () -> {
                if (!active || !hasLiveFrame()) {
                    selectDevice(id);
                    onConnect.run();
                }
            }));
            tab.add(hwIcon("icons/close.svg","Close "+device.name(), () -> {
                closed.add(id);
                if (active) {
                    onDisconnect.run();
                    setStatus(StageState.OFFLINE,"Offline");
                    selectedDeviceId = null;
                    syncIdleDeviceSelection();
                    if (selectedDeviceId != null) onConnect.run();
                } else refreshSelector();
            }), BorderLayout.EAST);
            tabs.add(tab);
            if (active) SwingUtilities.invokeLater(() -> tab.scrollRectToVisible(new Rectangle(tab.getSize())));
        }
        tabs.revalidate();
        tabs.repaint();
        if (deviceMenu.isVisible()) populateDeviceMenu();
    }

    public void configureDock(Runnable restart, Runnable settings, Runnable collapse) {
        this.restart = restart;
        this.settings = settings;
        this.collapse = collapse;
    }

    private void showActions(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        for (var group : List.of(overflow, extras)) {
            if (group.isEmpty()) continue;
            if (menu.getComponentCount() > 0) menu.addSeparator();
            for (JButton button : group) {
                JMenuItem item = new JMenuItem(button.getToolTipText(), button.getIcon());
                item.setEnabled(button.isEnabled());
                item.addActionListener(e -> button.doClick(0));
                menu.add(item);
            }
        }
        if (state != StageState.OFFLINE) menu.add("Disconnect stream").addActionListener(e -> {
            closed.add(selectedDeviceId);
            onDisconnect.run();
            selectedDeviceId = null;
            setStatus(StageState.OFFLINE, "Offline");
            syncIdleDeviceSelection();
        });
        menu.show(anchor, 0, anchor.getHeight());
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
        extras.add(link);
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
        if (active && state == StageState.CONNECTING) scanTimer.start();
        else scanTimer.stop();
        if (!active) { canvas.endWheel(); telemetryTimer.stop(); frameCounter = 0; }
        else if (hasLiveFrame()) { fpsWindowStart = System.currentTimeMillis(); telemetryTimer.start(); }
    }
    public void setSurfaceRepaintHook(Runnable hook) { repaintSurface = hook; }
    public void setOnWheel(WheelHandler listener) { onWheel = listener; }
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
        closed.remove(serial);
        scale = 0;
        refreshSelector();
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
        return icon(res,tooltip,action);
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

    private void populateDeviceMenu() {
        JPopupMenu menu = deviceMenu;
        menu.removeAll();
        if (devices.isEmpty()) {
            JMenuItem none = new JMenuItem("No running ADB devices");
            none.setEnabled(false);
            menu.add(none);
        } else {
            for (Device d : devices) {
                JMenuItem item = new JMenuItem("Connect " + d.label(details) + " (" + d.id() + ")");
                item.addActionListener(e -> {
                    selectDevice(d.id());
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
                var info = details.stream().filter(a -> name.equals(a.name())).findFirst().orElse(null);
                if (info != null && devices.stream().anyMatch(info::matches)) continue;
                String label = info == null ? name : info.label();
                JMenuItem item = new JMenuItem("Launch " + label + (label.equals(name) ? "" : " (" + name + ")"));
                item.addActionListener(e -> {
                    selectedAvdName = name;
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
        if (menu.isVisible()) menu.pack();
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
        if (devices.equals(found)) return;
        this.devices = found == null ? List.of() : new ArrayList<>(found);
        syncIdleDeviceSelection();
    }

    private void syncIdleDeviceSelection() {
        closed.removeIf(id -> devices.stream().noneMatch(d -> id.equals(d.id())));
        if (state == StageState.OFFLINE && devices.stream().noneMatch(d -> d.id().equals(selectedDeviceId))) {
            selectedDeviceId = devices.stream().map(Device::id).filter(id -> !closed.contains(id)).findFirst().orElse(null);
        }
        refreshSelector();
    }

    public void connectOnlineDevice() {
        if (!workbenchActive || state == StageState.CONNECTING) return;
        if (state == StageState.OFFLINE && selectedDeviceId != null && devices.stream().noneMatch(d -> d.id().equals(selectedDeviceId))) syncIdleDeviceSelection();
        if (state == StageState.CONNECTED && devices.stream().noneMatch(d -> d.id().equals(selectedDeviceId))) {
            onDisconnect.run();
            setStatus(StageState.OFFLINE,"Disconnected");
            syncIdleDeviceSelection();
        }
        if (state == StageState.OFFLINE && selectedDeviceId != null &&
                devices.stream().anyMatch(d -> d.id().equals(selectedDeviceId))) onConnect.run();
    }

    public void syncDetailedAvds(nativecore.BackendBridge bridge, List<AvdInfo> detailed) {
        details = List.copyOf(detailed);
        setAvds(details.stream().map(AvdInfo::name).toList());
    }

    public String selectedDeviceId() {
        return selectedDeviceId;
    }

    public void setScanningAdb(boolean scanning) {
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
        if (scanTimer.isRunning()) scanTimer.stop();
        this.adbNotFound = true;
        setStatus(StageState.OFFLINE, "Offline");
    }

    public void setStatus(StageState state, String text) {
        this.state = state;
        fpsBadge.setToolTipText(text);
        if (workbenchActive && state == StageState.CONNECTING) scanTimer.start();
        else scanTimer.stop();
        boolean active = state == StageState.CONNECTED;
        for (JButton b : hwButtons) b.setEnabled(active);
        if (!active) {
            resolution.setText("");
            fit.setText("Fit");
            canvas.endWheel();
            liveSize = null;
            canvas.revalidate();
            telemetryTimer.stop();
            fpsBadge.setText("— FPS");
            lastFrameSequence = 0;
            frameCounter = 0;
            onTelemetry.accept(null);
        } else if (state == StageState.CONNECTED) {
            adbNotFound = false;
            if (scanTimer.isRunning()) scanTimer.stop();
        }
        refreshSelector();
        canvas.repaint();
        canvas.syncNativeSurfaceVisibility();
    }

    private boolean hasLiveFrame() { return liveSize != null; }

    public void setFrameInfo(DeviceFrame frame) {
        lastFrameNs = System.nanoTime();
        String sourceStatus = frame.status();
        boolean resized = liveSize == null || liveSize.width != frame.width() || liveSize.height != frame.height();
        if (frame.width() <= 0 || frame.height() <= 0) return;
        if (resized) {
            boolean turned = liveSize != null &&
                (liveSize.width > liveSize.height) != (frame.width() > frame.height());
            liveSize = new Dimension(frame.width(), frame.height());
            if (turned) {
                // Drop the old zoom and scroll offsets before placing the native child.
                scale = 0;
                canvas.endWheel();
                canvas.dragging = false;
                if (canvas.getParent() instanceof JViewport viewport) {
                    viewport.setViewPosition(new Point());
                    viewport.setViewSize(viewport.getExtentSize());
                }
            }
        }
        if (state != StageState.CONNECTED) setStatus(StageState.CONNECTED, "Live");
        if (!sourceStatus.equals(fpsBadge.getToolTipText())) fpsBadge.setToolTipText(sourceStatus);
        if (resized) {
            canvas.revalidate();
            canvas.doLayout();
            canvas.repaint();
            repaintSurface.run();
        }
        frameCounter += Math.max(0, frame.sequence() - lastFrameSequence);
        lastFrameSequence = frame.sequence();
        if (!workbenchActive) frameCounter = 0;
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
        fpsBadge.setText(idle ? "Idle" : measuredFps + " FPS");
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
        private boolean dragging;
        private Point wheelPoint;
        private double wheelTravel;
        private long lastWheelStep;
        private final Timer wheel = new Timer(8, event -> advanceWheel());

        private void endWheel() {
            wheel.stop();
            if (wheelPoint != null && hasLiveFrame()) dispatchTouch(1, wheelPoint);
            wheelPoint = null;
            wheelTravel = 0;
        }

        private void advanceWheel() {
            if (wheelPoint == null || !hasLiveFrame() || !isShowing() || Math.abs(wheelTravel) < 1) {
                endWheel();
                return;
            }
            // Pace gestures by elapsed time rather than assuming Swing timers fire at 60 Hz.
            long now = System.nanoTime();
            long elapsed = now - lastWheelStep;
            if (elapsed < 14_000_000L) return;
            lastWheelStep = now;
            double limit = screenBounds.height * Math.min(elapsed / 1e9, .04) * 1.35;
            int step = (int) Math.copySign(Math.ceil(Math.min(limit, Math.abs(wheelTravel))), wheelTravel);
            // Avoid Android's edge gestures when a long scroll reaches the navigation area.
            int inset = screenBounds.height / 10;
            int target = wheelPoint.y + step;
            wheelPoint.y = Math.clamp(target, screenBounds.y + inset,
                screenBounds.y + screenBounds.height - inset);
            wheelTravel -= step;
            dispatchTouch(2, wheelPoint);
            if (wheelPoint.y != target) endWheel();
        }


        PhoneStageCanvas() {
            super(null);
            setOpaque(false);

            addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) {
                    layoutPhone();
                }
            });

            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mouseWheelMoved(MouseWheelEvent e) {
                    Point p = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), PhoneStageCanvas.this);
                    if (dragging || !hasLiveFrame() || !screenBounds.contains(p)) return;
                    e.consume();
                    if (wheelPoint == null && onWheel.scroll((p.x - screenBounds.x) / (double) screenBounds.width,
                            (p.y - screenBounds.y) / (double) screenBounds.height, e.getPreciseWheelRotation())) return;
                    if (wheelPoint == null) {
                        int inset = screenBounds.height / 10;
                        p.y = Math.clamp(p.y, screenBounds.y + inset,
                            screenBounds.y + screenBounds.height - inset);
                        lastWheelStep = System.nanoTime();
                        wheelPoint = p;
                        dispatchTouch(0, p);
                    }
                    double h = screenBounds.height;
                    wheelTravel = Math.clamp(wheelTravel - e.getPreciseWheelRotation() * h * .12, -h * .4, h * .4);
                    if (!wheel.isRunning()) wheel.start();
                }

                @Override public void mousePressed(MouseEvent e) {
                    endWheel();
                    Point point = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), PhoneStageCanvas.this);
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
            addMouseWheelListener(mouse);
            nativeSurface.addMouseWheelListener(mouse);
            setLayout(null);
            nativeSurface.setVisible(false);
            nativeSurface.setBackground(CANVAS);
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

        @Override public Dimension getPreferredSize() {
            int gap = framed ? 44 : 32;
            return liveSize == null || scale == 0 ? new Dimension() :
                new Dimension((int)(liveSize.width*scale)+gap, (int)(liveSize.height*scale)+gap);
        }

        private void layoutPhone() {
            if (!hasLiveFrame()) return;
            int gap = framed ? 44 : 32;
            actualScale = scale > 0 ? scale : Math.max(0, Math.min(
                (getWidth()-gap)/(double)liveSize.width,(getHeight()-gap)/(double)liveSize.height));
            int w = (int)(liveSize.width*actualScale), h = (int)(liveSize.height*actualScale);
            screenBounds.setBounds((getWidth()-w)/2,(getHeight()-h)/2,w,h);
            Dimension size = displaySize == null ? liveSize : displaySize;
            boolean rotate = (size.width > size.height) != (liveSize.width > liveSize.height);
            resolution.setText(rotate ? size.height+" × "+size.width : size.width+" × "+size.height);
            resolution.setToolTipText(displaySize==null ? "Stream resolution" : "Device resolution");
            fit.setText(Math.round(100.0*w/(rotate ? size.height : size.width))+"% / Fit");
        }

        private void dispatchTouch(int action, Point p) {
            if (screenBounds.width <= 0 || screenBounds.height <= 0) return;
            double nx = Math.max(0.0, Math.min(1.0, (p.x - screenBounds.x) / (double) screenBounds.width));
            double ny = Math.max(0.0, Math.min(1.0, (p.y - screenBounds.y) / (double) screenBounds.height));
            if (!hasLiveFrame()) return;
            int devW = liveSize.width;
            int devH = liveSize.height;
            onTouch.onTouch(action, (int) Math.round(nx * (devW - 1)), (int) Math.round(ny * (devH - 1)));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D)graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(CANVAS);
            g.fillRect(0,0,getWidth(),getHeight());
            if (!hasLiveFrame()) {
                if (state == StageState.CONNECTING) {
                    g.setColor(AMBER);
                    g.setStroke(new BasicStroke(2));
                    g.drawArc(getWidth()/2-10,getHeight()/2-10,20,20,-scanAngle,245);
                } else {
                    g.setColor(MUTED);
                    String hint = adbNotFound ? "ADB unavailable" : "Select a device with +";
                    g.drawString(hint,(getWidth()-g.getFontMetrics().stringWidth(hint))/2,getHeight()/2);
                }
            } else if (framed) {
                Rectangle r = screenBounds;
                g.setColor(LINE);
                g.fillRoundRect(r.x-6,r.y-6,r.width+12,r.height+12,44,44);
                g.setColor(MUTED);
                g.drawRoundRect(r.x-6,r.y-6,r.width+11,r.height+11,44,44);
            }
            g.dispose();
        }
    }
}
