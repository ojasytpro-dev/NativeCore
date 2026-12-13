package com.nativecore.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.nativecore.ui.CommandPaletteDialog.PaletteAction;
import com.nativecore.ui.CommandPaletteDialog.Scope;
import com.nativecore.ui.ConsoleIsland.Tab;
import com.nativecore.ui.DeviceStageIsland.StageState;
import nativecore.BackendBridge;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;

/**
 * Main NativeCore Studio Window: 4 independent floating IslandCards on #26282C WorkbenchCanvas,
 * flanked by 38px vertical ToolRails, 44px TopCommandBar, and 26px StatusBarStrip.
 */
public final class WorkbenchFrame extends JFrame {
    private static final Path STATE_FILE = Path.of(System.getProperty("user.home"), ".nativecore", "session.properties");

    private final BackendBridge bridge;
    private final TopCommandBar topBar;
    private final ToolRail leftRail = new ToolRail();
    private final ToolRail rightRail = new ToolRail();
    private final StatusBarStrip statusBar = new StatusBarStrip();

    private final ExplorerIsland explorerIsland;
    private final EditorIsland editorIsland;
    private final ConsoleIsland consoleIsland;
    private final DeviceStageIsland deviceStageIsland;

    private final WorkbenchGrid workbenchGrid;

    private final List<ToolRail.RailToggle> leftToggles = new ArrayList<>();
    private final ToolRail.RailToggle deviceToggle;

    private final CardLayout rootCards = new CardLayout();
    private final JPanel rootHost = new JPanel(rootCards);
    private final LaunchpadPanel launchpad;

    private Path workspace;
    private String currentBranch = "master";
    private String sdkBadge = "";
    private String activeTarget = "Android • sdk gphone64";
    private String lastInspectedSource = "";
    private long lastShiftPressMs;
    private boolean shiftClean;
    private final Timer pollTimer;
    private boolean attemptedDeviceAutoConnect;
    private boolean connectingDevice;

    public WorkbenchFrame() {
        super("NativeCore");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(980, 620));
        setSize(1080, 720);
        setLocationRelativeTo(null);
        setIconImages(List.of(new NativeCoreLogo(16).toImage(), new NativeCoreLogo(32).toImage(), new NativeCoreLogo(64).toImage()));

        BackendBridge created = null;
        String initError = null;
        try {
            created = new BackendBridge();
        } catch (IOException ex) {
            initError = ex.getMessage();
        }
        this.bridge = created;

        // Window chrome integration (#26282E canvas flush into integrated Windows 11 title bar)
        JRootPane root = getRootPane();
        root.putClientProperty(FlatClientProperties.USE_WINDOW_DECORATIONS, true);
        root.putClientProperty(FlatClientProperties.FULL_WINDOW_CONTENT, true);
        root.putClientProperty(FlatClientProperties.TITLE_BAR_SHOW_ICON, false);
        root.putClientProperty(FlatClientProperties.TITLE_BAR_SHOW_TITLE, false);
        root.putClientProperty(FlatClientProperties.TITLE_BAR_BACKGROUND, NativeCoreTheme.CANVAS);

        JPopupMenu appMenu = buildAppMenu();
        topBar = new TopCommandBar(
            appMenu,
            this::showWorkspaceMenu,
            this::showTargetMenu,
            () -> openCommandPalette(Scope.ALL),
            this::runAndroid,
            this::reloadJs,
            this::startMetro,
            this::stopMetro
        );

        root.addPropertyChangeListener(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_BOUNDS, e -> {
            if (e.getNewValue() instanceof Rectangle rect) {
                topBar.setWindowButtonsWidth(rect.width + 8);
            }
        });

        // Instantiate all 4 independent Floating Islands + JetBrains Launchpad
        editorIsland = new EditorIsland();
        explorerIsland = new ExplorerIsland(
            this::openRelativeFile,
            () -> editorIsland.current() == null ? null : editorIsland.current().path,
            this::runScriptInTerminal
        );
        consoleIsland = new ConsoleIsland(
            this::onConsoleTabActivated,
            text -> {
                if (bridge != null) bridge.terminalInput(text);
            },
            this::onTerminalResize,
            this::toggleConsoleCollapsed,
            this::openRelativeFileAtLine
        );
        deviceStageIsland = new DeviceStageIsland(
            this::connectSelectedDevice,
            this::launchDemoDevice,
            this::disconnectStream,
            this::connectSelectedDevice,
            this::reloadJs,
            () -> {
                if (bridge != null) bridge.rotate();
            },
            () -> {
                if (bridge != null) bridge.devMenu();
            },
            () -> {
                if (bridge != null) bridge.action("toggle_theme", selectedDeviceId());
            },
            keyCode -> {
                if (bridge != null) { bridge.key(keyCode, 0); bridge.key(keyCode, 1); }
            },
            (action, x, y) -> {
                if (bridge != null) bridge.touch(action, x, y);
            },
            telemetry -> statusBar.setStreamTelemetry(telemetry)
        );

        editorIsland.setSearchAction(() -> openCommandPalette(Scope.FILES));
        topBar.setOnOpenSettings(() -> Overlays.showSettings(this, editorIsland.editorPrefs(), editorIsland::applyEditorPrefs));
        editorIsland.setBridge(this.bridge);
        editorIsland.onCaretChanged(this::updateEditorStatus);
        editorIsland.onTabSelected(relPath -> {
            explorerIsland.locateFile(relPath);
            syncDeviceRoute();
        });
        editorIsland.onGoToDefinition(this::openRelativeFileAtLine);
        editorIsland.onTreeParsed(deviceStageIsland::setInspectedNodes);

        explorerIsland.setFileListeners(
            editorIsland::renamePath,
            editorIsland::closeByPath,
            this::launchDeepLink
        );

        deviceStageIsland.configureDock(() -> runAction("restart_avd"),
            () -> runAction("device_settings"), this::toggleDeviceStage);
        deviceStageIsland.setOnInspectLine(editorIsland::jumpToLine);
        deviceStageIsland.setOnClearCache(() -> runAction("clear_cache"));
        deviceStageIsland.setAttachSurfaceHook(c -> {
            if (bridge != null) bridge.attachCanvas(c);
        });
        deviceStageIsland.setDetachSurfaceHook(() -> { if (bridge != null) bridge.detachCanvas(); });
        deviceStageIsland.setSurfaceRepaintHook(() -> { if (bridge != null) bridge.requestCanvasRepaint(); });
        deviceStageIsland.setOnWheel((x, y, delta) -> bridge != null && bridge.wheel(x, y, delta));
        deviceStageIsland.setOnTextInput(text -> { if (bridge != null) bridge.text(text); });
        deviceStageIsland.setOnLaunchAvd(this::launchAvd);
        deviceStageIsland.setOnStopEmulator(serial -> {
            if (bridge == null) return;
            bridge.stopEmulator(serial).whenComplete((ok, err) -> SwingUtilities.invokeLater(() -> {
                refreshDevices();
                if (err != null) Overlays.toast(this, err.getMessage(), true);
            }));
        });
        deviceStageIsland.setOnConnectAdbTarget(target -> {
            if (bridge == null) return;
            deviceStageIsland.setStatus(StageState.CONNECTING, "Connecting ADB...");
            bridge.connectAdb(target).whenComplete((ok, err) -> SwingUtilities.invokeLater(() -> {
                refreshDevices();
                if (err != null) Overlays.toast(this, err.getMessage(), true);
            }));
        });

        // Configure Left & Right JetBrains Tool Window Stripes (#2B2D30)
        leftToggles.add(leftRail.addToggle("icons/explorer.svg", "Project (Alt+1)", true, () -> switchExplorerView("Explorer", 0)));
        leftToggles.add(leftRail.addToggle("icons/route-screen.svg", "Expo Routes", false, () -> switchExplorerView("Outline", 1)));
        leftToggles.add(leftRail.addToggle("icons/git-branch.svg", "Git", false, () -> switchExplorerView("Git", 2)));
        leftToggles.add(leftRail.addToggle("icons/package.svg", "npm Scripts", false, () -> switchExplorerView("Scripts", 3)));
        leftRail.addSpacer();
        leftRail.addAction("icons/terminal.svg", "Terminal (Alt+F12)", () -> toggleConsole(Tab.TERMINAL));
        leftRail.addAction("icons/package.svg", "Metro Bundler (Alt+4)", () -> toggleConsole(Tab.METRO));
        leftRail.addSeparator();
        leftRail.addAction("icons/settings.svg", "Settings", () ->
            Overlays.showSettings(this, editorIsland.editorPrefs(), editorIsland::applyEditorPrefs)
        );
        leftRail.addAction("icons/keyboard.svg", "Keymap", () -> Overlays.showShortcuts(this));

        deviceToggle = rightRail.addToggle("icons/smartphone.svg", "Device Preview", true, this::toggleDeviceStage);

        // One owner for column and row sizes keeps the center editor and console aligned.
        workbenchGrid = new WorkbenchGrid(explorerIsland, editorIsland, consoleIsland, deviceStageIsland);


        JPanel workbenchCanvas = new JPanel(new BorderLayout(0, 0));
        workbenchCanvas.setBackground(NativeCoreTheme.CANVAS);
        workbenchCanvas.add(topBar, BorderLayout.NORTH);

        JPanel middleRow = new JPanel(new BorderLayout(NativeCoreTheme.ISLAND_GAP, 0));
        middleRow.setOpaque(false);
        int inset = NativeCoreTheme.OUTER_PADDING;
        middleRow.setBorder(new EmptyBorder(inset, inset, inset, inset));
        middleRow.add(leftRail, BorderLayout.WEST);
        middleRow.add(workbenchGrid, BorderLayout.CENTER);
        middleRow.add(rightRail, BorderLayout.EAST);

        workbenchCanvas.add(middleRow, BorderLayout.CENTER);
        workbenchCanvas.add(statusBar, BorderLayout.SOUTH);

        launchpad = new LaunchpadPanel(
            this::openWorkspaceWithTabs,
            this::chooseWorkspace,
            this::newExpoApp,
            this::cloneGitRepo,
            this::removeRecentWorkspace,
            WorkbenchFrame::parseSdkBadge,
            prefs -> editorIsland.applyEditorPrefs(prefs)
        );
        launchpad.setEngineSummary(bridge != null && bridge.videoAvailable(), bridge != null);
        root.addPropertyChangeListener(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_BOUNDS, e -> {
            if (e.getNewValue() instanceof Rectangle rect) {
                launchpad.setWindowButtonsWidth(rect.width + 8);
            }
        });

        rootHost.setBackground(NativeCoreTheme.CANVAS);
        rootHost.add(launchpad, "launchpad");
        rootHost.add(workbenchCanvas, "workbench");
        showWorkbench(false);
        setContentPane(rootHost);

        statusBar.setActions(
            this::toggleMetro,
            () -> editorIsland.goToLineDialog(this),
            () -> statusBar.setIndent(editorIsland.toggleTabSize()),
            this::toggleDeviceStage
        );

        wireWindowListeners();
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("focusOwner", e -> {
            explorerIsland.repaint();
            editorIsland.repaint();
            consoleIsland.repaint();
        });
        installGlobalShortcuts();
        wireBackend(initError);

        pollTimer = new Timer(3500, e -> pollHealthAndDevices());
        pollTimer.start();

        restoreSavedSession();
    }

    private void wireWindowListeners() {
        addWindowFocusListener(new WindowFocusListener() {
            @Override public void windowGainedFocus(WindowEvent e) {
                NativeCoreTheme.setWindowFocused(true);
                repaint();
            }

            @Override public void windowLostFocus(WindowEvent e) {
                NativeCoreTheme.setWindowFocused(false);
                repaint();
            }
        });

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (!editorIsland.confirmClose(WorkbenchFrame.this)) return;
                deviceStageIsland.setWorkbenchActive(false);
                pollTimer.stop();
                saveSession();
                setEnabled(false);
                if (bridge == null) { dispose(); System.exit(0); return; }
                bridge.closeAsync().orTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .whenComplete((ok, error) -> SwingUtilities.invokeLater(() -> { dispose(); System.exit(0); }));
            }
        });
    }

    private void installGlobalShortcuts() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (e.getID() == KeyEvent.KEY_PRESSED) {
                if (e.getKeyCode() == KeyEvent.VK_SHIFT && !e.isControlDown() && !e.isAltDown()) {
                    shiftClean = true;
                } else {
                    shiftClean = false;
                }

                if (e.isControlDown() && !e.isAltDown()) {
                    switch (e.getKeyCode()) {
                        case KeyEvent.VK_K -> {
                            openCommandPalette(Scope.ALL);
                            return true;
                        }
                        case KeyEvent.VK_P -> {
                            if (e.isShiftDown()) {
                                openCommandPalette(Scope.ALL);
                                return true;
                            }
                        }
                        case KeyEvent.VK_A -> {
                            if (e.isShiftDown()) {
                                openCommandPalette(Scope.ACTIONS);
                                return true;
                            }
                        }
                        case KeyEvent.VK_O -> {
                            chooseWorkspace();
                            return true;
                        }
                        case KeyEvent.VK_COMMA -> {
                            Overlays.showSettings(this, editorIsland.editorPrefs(), editorIsland::applyEditorPrefs);
                            return true;
                        }
                        case KeyEvent.VK_S -> {
                            saveActiveTab();
                            return true;
                        }
                        case KeyEvent.VK_W -> {
                            editorIsland.closeCurrent(this);
                            return true;
                        }
                        case KeyEvent.VK_F -> {
                            editorIsland.openFindBar();
                            return true;
                        }
                        case KeyEvent.VK_G -> {
                            editorIsland.goToLineDialog(this);
                            return true;
                        }
                        case KeyEvent.VK_EQUALS, KeyEvent.VK_ADD -> {
                            editorIsland.adjustFontSize(1);
                            return true;
                        }
                        case KeyEvent.VK_MINUS, KeyEvent.VK_SUBTRACT -> {
                            editorIsland.adjustFontSize(-1);
                            return true;
                        }
                        case KeyEvent.VK_0 -> {
                            Overlays.EditorPrefs cur = editorIsland.editorPrefs();
                            editorIsland.applyEditorPrefs(new Overlays.EditorPrefs(
                                13, cur.tabSize(), cur.indentGuides(), cur.wordWrap(), cur.lineNumbers()
                            ));
                            return true;
                        }
                    }
                } else if (e.isAltDown() && !e.isControlDown()) {
                    if (e.getKeyCode() == KeyEvent.VK_1) {
                        toggleExplorerVisibility();
                        return true;
                    } else if (e.getKeyCode() == KeyEvent.VK_F12) {
                        toggleConsole(Tab.TERMINAL);
                        return true;
                    } else if (e.getKeyCode() == KeyEvent.VK_4) {
                        toggleConsole(Tab.METRO);
                        return true;
                    }
                } else if (e.isShiftDown() && e.getKeyCode() == KeyEvent.VK_F10) {
                    runAndroid();
                    return true;
                }
            } else if (e.getID() == KeyEvent.KEY_RELEASED && e.getKeyCode() == KeyEvent.VK_SHIFT && shiftClean) {
                long now = System.currentTimeMillis();
                if (now - lastShiftPressMs < 360) {
                    lastShiftPressMs = 0;
                    openCommandPalette(Scope.ALL);
                    return true;
                }
                lastShiftPressMs = now;
            }
            return false;
        });
    }

    private void wireBackend(String initError) {
        if (bridge == null) {
            Overlays.toast(this, "Backend server unavailable: " + initError, true);
            consoleIsland.appendMetro("error", "Backend initialization failed: " + initError);
            return;
        }

        bridge.onLogs(
            log -> SwingUtilities.invokeLater(() -> {
                switch (log.channel()) {
                    case "metro" -> consoleIsland.appendMetro(log.level(), log.text());
                    case "terminal" -> consoleIsland.appendTerminal(log.text());
                    default -> consoleIsland.appendLogcat(log.level(), log.text());
                }
            }),
            err -> SwingUtilities.invokeLater(() -> consoleIsland.appendMetro("error", err))
        );

        deviceStageIsland.setScreenshotSource(bridge::captureDeviceFrame);
        bridge.onDeviceFrame(frame -> {
            deviceStageIsland.setFrameInfo(frame);
            statusBar.setDeviceStatus("Live");
        });
        bridge.onVideoStatus(st -> SwingUtilities.invokeLater(() -> {
            String lower = st == null ? "" : st.toLowerCase();
            if (lower.contains("error") || lower.contains("disconnected") || lower.contains("unavailable") ||
                lower.contains("requires") || lower.contains("failed")) {
                deviceStageIsland.setStatus(StageState.OFFLINE, "Offline");
                statusBar.setDeviceStatus("Device Offline");
                Overlays.toast(this, st, true);
            }
        }));
    }

    private JPopupMenu buildAppMenu() {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem open = new JMenuItem("Open Workspace...   Ctrl+O");
        open.addActionListener(e -> chooseWorkspace());
        JMenuItem save = new JMenuItem("Save Active File   Ctrl+S");
        save.addActionListener(e -> saveActiveTab());
        JMenuItem palette = new JMenuItem("Command Palette...   Ctrl+K");
        palette.addActionListener(e -> openCommandPalette(Scope.ALL));
        JMenuItem doctor = new JMenuItem("Run React Native Doctor");
        doctor.addActionListener(e -> runAction("doctor"));
        JMenuItem cleanCache = new JMenuItem("Reset Metro Cache");
        cleanCache.addActionListener(e -> runAction("clear_cache"));
        JMenuItem settings = new JMenuItem("Editor Settings...");
        settings.addActionListener(e ->
            Overlays.showSettings(this, editorIsland.editorPrefs(), editorIsland::applyEditorPrefs)
        );
        JMenuItem shortcuts = new JMenuItem("Keyboard Shortcuts");
        shortcuts.addActionListener(e -> Overlays.showShortcuts(this));
        JMenuItem closeProj = new JMenuItem("Close Project (Welcome Launchpad)");
        closeProj.addActionListener(e -> closeProject());

        menu.add(open);
        menu.add(save);
        menu.add(palette);
        menu.addSeparator();
        menu.add(doctor);
        menu.add(cleanCache);
        menu.addSeparator();
        menu.add(settings);
        menu.add(shortcuts);
        menu.addSeparator();
        menu.add(closeProj);
        return menu;
    }

    private void showWorkspaceMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem open = new JMenuItem("Open Workspace Folder...   Ctrl+O");
        open.addActionListener(e -> chooseWorkspace());
        menu.add(open);
        if (workspace != null) {
            JMenuItem reload = new JMenuItem("Reload " + workspace.getFileName());
            reload.addActionListener(e -> openWorkspace(workspace));
            JMenuItem reveal = new JMenuItem("Open in File Explorer");
            reveal.addActionListener(e -> {
                try { Desktop.getDesktop().open(workspace.toFile()); } catch (Exception ignored) { }
            });
            JMenuItem welcome = new JMenuItem("Close Project (Welcome Launchpad)");
            welcome.addActionListener(e -> closeProject());
            menu.add(reload);
            menu.add(reveal);
            menu.addSeparator();
            menu.add(welcome);
        }
        menu.show(anchor, 0, anchor.getHeight() + 4);
    }

    private void showTargetMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();
        for (String target : List.of("Android • sdk gphone64", "Physical ADB Device", "Virtual Demo Stage")) {
            JMenuItem item = new JMenuItem(target);
            item.addActionListener(e -> {
                activeTarget = target;
                topBar.setTargetName(target);
            });
            menu.add(item);
        }
        menu.show(anchor, 0, anchor.getHeight() + 4);
    }

    public void openWorkspace(Path folder) {
        if (folder == null || !Files.isDirectory(folder)) return;
        this.workspace = folder;
        topBar.setProjectAccent(folder.toAbsolutePath().normalize());
        showWorkbench(true);
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) == 0 && getWidth() < 1180) {
            Rectangle desktop = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setSize(Math.min(1440, desktop.width), Math.min(880, desktop.height));
            setMinimumSize(new Dimension(980, 620));
            setLocationRelativeTo(null);
        }
        String name = folder.getFileName() == null ? folder.toString() : folder.getFileName().toString();
        this.sdkBadge = parseSdkBadge(folder);
        editorIsland.reset();
        editorIsland.setBreadcrumbContext(folder, name, explorerIsland::locateFile, this::openRelativeFile);
        explorerIsland.setWorkspace(folder, currentBranch);
        topBar.setWorkspace(name, sdkBadge, currentBranch, true);
        topBar.setMetroRunning(false, true);
        statusBar.setBranch(currentBranch);
        deviceStageIsland.setProjectContext(name, null, false);
        saveSession();

        if (bridge != null) {
            bridge.openWorkspace(folder).thenAccept(ws -> SwingUtilities.invokeLater(() -> {
                currentBranch = ws.branch();
                explorerIsland.setWorkspace(folder, currentBranch);
                topBar.setWorkspace(name, sdkBadge, currentBranch, true);
                statusBar.setBranch(currentBranch);
                loadRoutes();
                refreshDevices();
                ensureTerminalStarted();
            })).exceptionally(ex -> {
                SwingUtilities.invokeLater(() -> Overlays.toast(this, "Workspace sync warning: " + ex.getMessage(), true));
                return null;
            });
        }
    }

    private static String parseSdkBadge(Path folder) {
        try {
            Path pkg = folder.resolve("package.json");
            if (!Files.isRegularFile(pkg)) return "";
            var parsed = nativecore.Json.object(nativecore.Json.parse(Files.readString(pkg)));
            var deps = nativecore.Json.object(parsed.get("dependencies"));
            String expo = nativecore.Json.string(deps.get("expo")).replaceAll("[^0-9.]", "");
            String rn = nativecore.Json.string(deps.get("react-native")).replaceAll("[^0-9.]", "");
            List<String> parts = new ArrayList<>();
            if (!expo.isEmpty()) parts.add("SDK " + expo.split("\\.")[0]);
            if (!rn.isEmpty()) {
                String[] rnSeg = rn.split("\\.");
                parts.add("RN " + (rnSeg.length >= 2 ? rnSeg[0] + "." + rnSeg[1] : rn));
            }
            Path appJson = folder.resolve("app.json");
            if (Files.isRegularFile(appJson)) {
                var appParsed = nativecore.Json.object(nativecore.Json.parse(Files.readString(appJson)));
                var expoObj = nativecore.Json.object(appParsed.get("expo"));
                if (Boolean.TRUE.equals(expoObj.get("newArchEnabled"))) {
                    parts.add("New Arch ON");
                }
            }
            return String.join(" \u00B7 ", parts);
        } catch (Exception ignored) {
            return "";
        }
    }

    private void newExpoApp() {
        Path parent = workspace != null && workspace.getParent() != null
            ? workspace.getParent()
            : Path.of(System.getProperty("user.home"), "OneDrive", "Desktop");
        String appName = Overlays.prompt(this, "New Expo App", "Folder name inside " + parent, "my-expo-app");
        if (appName == null || appName.isBlank()) return;
        Path dest = parent.resolve(appName.trim());
        runScriptInTerminal("npx create-expo-app@latest \"" + dest + "\"\r");
    }

    private void cloneGitRepo() {
        String url = Overlays.prompt(this, "Clone Git Repository", "Repository HTTPS or SSH URL", "");
        if (url == null || url.isBlank()) return;
        Path targetParent = Overlays.chooseFolder(this, Path.of(System.getProperty("user.home"), "OneDrive", "Desktop"));
        if (targetParent == null) return;
        runScriptInTerminal("git -C \"" + targetParent + "\" clone \"" + url.trim() + "\"\r");
    }

    private void loadRoutes() {
        if (bridge == null) return;
        bridge.routes().thenAccept(routes -> SwingUtilities.invokeLater(() -> explorerIsland.setRoutes(routes)));
    }

    private void chooseWorkspace() {
        Path picked = Overlays.chooseFolder(this, workspace != null ? workspace : Path.of(System.getProperty("user.home"), "OneDrive", "Desktop"));
        if (picked != null) openWorkspace(picked);
    }

    public void openRelativeFile(String relPath) {
        openRelativeFileAtLine(relPath, 0);
    }

    public void openRelativeFileAtLine(String relPath, int line) {
        if (workspace == null || relPath == null || relPath.isBlank()) return;
        String normalized = relPath.replace('\\', '/').replaceFirst("^\\./", "");
        if (editorIsland.select(normalized)) {
            if (line > 0) editorIsland.jumpToLine(line);
            syncDeviceRoute();
            return;
        }

        Path resolved = workspace.resolve(normalized);
        if (Files.isRegularFile(resolved)) {
            readFileLocally(normalized, line);
            return;
        }

        if (bridge != null) {
            bridge.readFile(normalized).thenAccept(content -> SwingUtilities.invokeLater(() -> {
                editorIsland.open(normalized, content);
                if (line > 0) editorIsland.jumpToLine(line);
                updateEditorStatus();
                syncDeviceRoute();
            })).exceptionally(ex -> {
                readFileLocally(normalized, line);
                return null;
            });
        } else {
            readFileLocally(normalized, line);
        }
    }

    private void readFileLocally(String relPath, int line) {
        try {
            String content = Files.readString(workspace.resolve(relPath));
            Runnable apply = () -> {
                editorIsland.open(relPath, content);
                if (line > 0) editorIsland.jumpToLine(line);
                updateEditorStatus();
                syncDeviceRoute();
            };
            if (SwingUtilities.isEventDispatchThread()) apply.run();
            else SwingUtilities.invokeLater(apply);
        } catch (IOException ex) {
            SwingUtilities.invokeLater(() -> Overlays.toast(this, "Cannot read " + relPath + ": " + ex.getMessage(), true));
        }
    }

    private void syncDeviceRoute() {
        if (workspace == null) return;
        String name = workspace.getFileName() == null ? workspace.toString() : workspace.getFileName().toString();
        EditorIsland.Tab cur = editorIsland.current();
        String path = cur == null ? null : cur.path;
        deviceStageIsland.setProjectContext(name, path, false);
        syncInspectorNodes(cur);
    }

    private void syncInspectorNodes(EditorIsland.Tab cur) {
        if (cur == null || cur.isImage || cur.text == null) {
            if (!lastInspectedSource.isEmpty()) {
                lastInspectedSource = "";
                deviceStageIsland.setInspectedNodes(List.of());
            }
            return;
        }
        String src = cur.text.getText();
        String key = cur.path + ":" + src.length() + ":" + src.hashCode();
        if (!key.equals(lastInspectedSource)) {
            lastInspectedSource = key;
            deviceStageIsland.setInspectedNodes(RnCodeIntel.extractJsxTree(src));
        }
    }

    private void launchDeepLink(String routePath) {
        String cleanRoute = (routePath == null || routePath.isBlank()) ? "/" : (routePath.startsWith("/") ? routePath : "/" + routePath);
        deviceStageIsland.launchRoutePreview(cleanRoute);
        String deepLink = "exp://127.0.0.1:8081/--" + cleanRoute;
        consoleIsland.appendMetro("INFO", "[Expo Router] Launching deep link: " + deepLink);
        String devId = deviceStageIsland.selectedDeviceId();
        if (devId != null && !devId.isBlank()) {
            new SwingWorker<Void, Void>() {
                @Override protected Void doInBackground() {
                    try {
                        new ProcessBuilder("adb", "-s", devId, "shell", "am", "start", "-a",
                            "android.intent.action.VIEW", "-d", deepLink).start().waitFor();
                    } catch (Exception ignored) { }
                    return null;
                }
            }.execute();
        }
    }

    private void saveActiveTab() {
        EditorIsland.Tab tab = editorIsland.current();
        if (tab == null || workspace == null) return;
        String text = tab.text.getText();
        if (bridge != null) {
            bridge.saveFile(workspace, tab.path, text).thenRun(() -> SwingUtilities.invokeLater(() -> {
                editorIsland.markSaved(tab, text);
                Overlays.toast(this, "Saved " + Path.of(tab.path).getFileName(), false);
            })).exceptionally(ex -> {
                SwingUtilities.invokeLater(() -> Overlays.toast(this, "Save failed: " + ex.getMessage(), true));
                return null;
            });
        } else {
            try {
                Files.writeString(workspace.resolve(tab.path), text);
                editorIsland.markSaved(tab, text);
                Overlays.toast(this, "Saved " + Path.of(tab.path).getFileName(), false);
            } catch (IOException ex) {
                Overlays.toast(this, "Save failed: " + ex.getMessage(), true);
            }
        }
    }

    private void updateEditorStatus() {
        EditorIsland.Tab tab = editorIsland.current();
        if (tab == null) {
            statusBar.setPosition(1, 1);
        } else {
            int line = tab.text.getCaretLineNumber() + 1;
            int col = tab.text.getCaretOffsetFromLineStart() + 1;
            statusBar.setPosition(line, col);
        }
        statusBar.setIndent(editorIsland.editorPrefs().tabSize());
    }

    private void switchExplorerView(String view, int toggleIdx) {
        if (!explorerIsland.isVisible() || explorerIsland.getWidth() < 40) {
            explorerIsland.setVisible(true);
            workbenchGrid.setExplorerVisible(true);
        } else if (leftToggles.get(toggleIdx).isSelected() && isCurrentExplorerView(view)) {
            toggleExplorerVisibility();
            return;
        }
        for (int i = 0; i < leftToggles.size(); i++) {
            leftToggles.get(i).setSelected(i == toggleIdx);
        }
        explorerIsland.showView(view);
        if ("Outline".equals(view)) loadRoutes();
    }

    private String currentExplorerView = "Explorer";

    private boolean isCurrentExplorerView(String view) {
        boolean same = Objects.equals(currentExplorerView, view);
        currentExplorerView = view;
        return same;
    }

    private void toggleExplorerVisibility() {
        boolean show = !explorerIsland.isVisible();
        workbenchGrid.setExplorerVisible(show);
        if (show) {
            for (int i = 0; i < leftToggles.size(); i++) {
                leftToggles.get(i).setSelected(i == 0);
            }
            explorerIsland.showView("Explorer");
            currentExplorerView = "Explorer";
        } else {
            for (ToolRail.RailToggle t : leftToggles) t.setSelected(false);
        }
    }

    private void toggleDeviceStage() {
        boolean show = !deviceStageIsland.isVisible();
        workbenchGrid.setDeviceVisible(show);
        deviceToggle.setSelected(show);
    }

    private void toggleConsole(Tab tab) {
        boolean hide = !consoleIsland.isCollapsed() && consoleIsland.activeTab() == tab;
        toggleConsoleCollapsed(hide);
        if (!hide) consoleIsland.selectTab(tab);
    }

    private void toggleConsoleCollapsed(boolean collapse) {
        consoleIsland.setCollapsed(collapse);
        workbenchGrid.setConsoleVisible(!collapse);
    }

    private void onTerminalResize(int cols, int rows) {
        if (bridge != null && !consoleIsland.markTerminalStarted()) {
            bridge.resizeTerminal(cols, rows);
        }
    }

    private String selectedDeviceId() {
        return deviceStageIsland.selectedDeviceId();
    }

    private void onConsoleTabActivated(Tab tab) {
        if (tab == Tab.TERMINAL) {
            ensureTerminalStarted();
        } else if (tab == Tab.LOGCAT && bridge != null && deviceStageIsland.selectedDeviceId() != null) {
            bridge.action("logcat", deviceStageIsland.selectedDeviceId());
        }
    }

    private void ensureTerminalStarted() {
        if (bridge == null) return;
        if (consoleIsland.markTerminalStarted()) {
            bridge.startTerminal(consoleIsland.terminalColumns(), consoleIsland.terminalRows());
        }
    }

    private void runScriptInTerminal(String cmd) {
        showWorkbench(true);
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) == 0 && getWidth() < 1180) {
            Rectangle desktop = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setSize(Math.min(1440, desktop.width), Math.min(880, desktop.height));
            setMinimumSize(new Dimension(980, 620));
            setLocationRelativeTo(null);
        }
        if (consoleIsland.isCollapsed()) toggleConsoleCollapsed(false);
        consoleIsland.selectTab(Tab.TERMINAL);
        ensureTerminalStarted();
        if (bridge != null) {
            SwingUtilities.invokeLater(() -> {
                bridge.terminalInput(cmd + "\r");
                consoleIsland.focusTerminal();
            });
        }
    }

    private void startMetro() {
        if (workspace == null) {
            Overlays.toast(this, "Open a React Native / Expo workspace first.", true);
            return;
        }
        if (consoleIsland.isCollapsed()) toggleConsoleCollapsed(false);
        consoleIsland.selectTab(Tab.METRO);
        topBar.setMetroRunning(true, true);
        statusBar.setMetro(true);
        consoleIsland.appendMetro("info", "Starting Metro Bundler on port 8081...");
        if (bridge != null) {
            bridge.startMetro().exceptionally(ex -> {
                SwingUtilities.invokeLater(() -> {
                    topBar.setMetroRunning(false, true);
                    statusBar.setMetro(false);
                    consoleIsland.appendMetro("error", "Metro start failed: " + ex.getMessage());
                    Overlays.toast(this, "Metro start failed: " + ex.getMessage(), true);
                });
                return null;
            });
        }
    }

    private void stopMetro() {
        topBar.setMetroRunning(false, workspace != null);
        statusBar.setMetro(false);
        consoleIsland.appendMetro("warn", "Metro Bundler stopped.");
        if (bridge == null) return;
        bridge.stopMetro();
    }

    private void toggleMetro() {
        if (bridge == null) {
            startMetro();
            return;
        }
        bridge.health().thenAccept(h -> SwingUtilities.invokeLater(() -> {
            if (h.metro()) stopMetro(); else startMetro();
        }));
    }

    private void runAndroid() {
        if ("Virtual Demo Stage".equals(activeTarget)) {
            launchDemoDevice();
            return;
        }
        if (workspace == null) {
            Overlays.toast(this, "Open a workspace before running Android build.", true);
            return;
        }
        startMetro();
        if (bridge != null) {
            bridge.action("run_android", deviceStageIsland.selectedDeviceId())
                .exceptionally(ex -> {
                    SwingUtilities.invokeLater(() -> Overlays.toast(this, "Run Android failed: " + ex.getMessage(), true));
                    return null;
                });
        }
    }

    private void runAction(String name) {
        if (bridge == null) return;
        if (consoleIsland.isCollapsed()) toggleConsoleCollapsed(false);
        consoleIsland.selectTab(Tab.METRO);
        bridge.action(name, deviceStageIsland.selectedDeviceId());
    }

    private void connectSelectedDevice() {
        if (connectingDevice) return;
        connectingDevice = true;
        deviceStageIsland.setScanningAdb(true);
        statusBar.setDeviceStatus("Scanning ADB...");
        if (bridge == null) {
            new SwingWorker<List<BackendBridge.Device>, Void>() {
                private List<String> avdsFound = List.of();
                @Override protected List<BackendBridge.Device> doInBackground() {
                    avdsFound = listAvdsCliFallback();
                    return scanAdbCliFallback();
                }
                @Override protected void done() {
                    try {
                        deviceStageIsland.setAvds(avdsFound);
                        handleScannedDevices(get());
                    }
                    catch (Exception ex) { connectingDevice = false; deviceStageIsland.setAdbNotFound(); }
                }
            }.execute();
            return;
        }
        bridge.devices().thenAccept(list -> SwingUtilities.invokeLater(() -> handleScannedDevices(list)))
            .exceptionally(ex -> {
                SwingUtilities.invokeLater(() -> {
                    connectingDevice = false;
                    deviceStageIsland.setAdbNotFound();
                    statusBar.setDeviceStatus("No device connected");
                });
                return null;
            });
    }

    private void handleScannedDevices(List<BackendBridge.Device> list) {
        deviceStageIsland.setScanningAdb(false);
        deviceStageIsland.setDevices(list);
        if (list == null || list.isEmpty()) {
            connectingDevice = false;
            String avd = deviceStageIsland.selectedAvdName();
            if (avd != null && !avd.isBlank()) {
                launchAvd(avd);
                return;
            }
            deviceStageIsland.setAdbNotFound();
            statusBar.setDeviceStatus("No device connected");
            return;
        }
        String selectedId = deviceStageIsland.selectedDeviceId();
        BackendBridge.Device target = list.stream().filter(device -> device.id().equals(selectedId))
            .findFirst().orElse(list.get(0));
        if (bridge != null && bridge.videoAvailable()) {
            deviceStageIsland.setStatus(StageState.CONNECTING, "Connecting");
            statusBar.setDeviceStatus("Connecting " + target.name() + "...");
            bridge.startStream(target.id()).thenRun(() -> SwingUtilities.invokeLater(() -> {
                connectingDevice = false;
            })).exceptionally(ex -> {
                SwingUtilities.invokeLater(() -> {
                    connectingDevice = false;
                    deviceStageIsland.setStatus(StageState.OFFLINE, "Offline");
                    statusBar.setDeviceStatus("No device connected");
                    Overlays.toast(this, "Device stream failed: " + ex.getMessage(), true);
                });
                return null;
            });
        } else {
            connectingDevice = false;
            deviceStageIsland.setStatus(StageState.OFFLINE, "Renderer unavailable");
            statusBar.setDeviceStatus("Renderer unavailable");
        }
    }

    private void launchAvd(String name) {
        if (bridge == null || connectingDevice) return;
        connectingDevice = true;
        deviceStageIsland.setStatus(StageState.CONNECTING, "Booting AVD");
        bridge.launchAvd(name).whenComplete((serial, error) -> SwingUtilities.invokeLater(() -> {
            connectingDevice = false;
            if (error != null) {
                deviceStageIsland.setStatus(StageState.OFFLINE, "AVD launch failed");
                Overlays.toast(this, error.getMessage(), true);
            } else {
                deviceStageIsland.selectDevice(serial);
                connectSelectedDevice();
            }
        }));
    }

    private static String resolveAndroidTool(String folder, String baseName) {
        boolean win = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        String exe = win ? baseName + ".exe" : baseName;
        java.util.List<Path> roots = new java.util.ArrayList<>();
        for (String env : new String[]{"ANDROID_HOME", "ANDROID_SDK_ROOT"}) {
            String val = System.getenv(env);
            if (val != null && !val.isBlank()) roots.add(Path.of(val));
        }
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) roots.add(Path.of(local, "Android", "Sdk"));
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            roots.add(Path.of(home, "AppData", "Local", "Android", "Sdk"));
            roots.add(Path.of(home, "Android", "Sdk"));
            roots.add(Path.of(home, "Library", "Android", "sdk"));
        }
        for (Path r : roots) {
            Path p = r.resolve(folder).resolve(exe);
            if (Files.isRegularFile(p)) return p.toString();
        }
        return exe;
    }

    private static List<String> listAvdsCliFallback() {
        List<String> avds = new ArrayList<>();
        try {
            Process p = new ProcessBuilder(resolveAndroidTool("emulator", "emulator"), "-list-avds")
                .redirectErrorStream(true).start();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String t = line.trim();
                    if (!t.isEmpty() && t.matches("[A-Za-z0-9._-]+")) avds.add(t);
                }
            }
            p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) { }
        return avds;
    }

    private static List<BackendBridge.Device> scanAdbCliFallback() {
        List<BackendBridge.Device> found = new ArrayList<>();
        try {
            Process p = new ProcessBuilder(resolveAndroidTool("platform-tools", "adb"), "devices", "-l")
                .redirectErrorStream(true).start();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("List of")) continue;
                    String[] toks = line.trim().split("\\s+");
                    if (toks.length >= 2 && "device".equals(toks[1])) {
                        String model = toks[0];
                        for (String t : toks) if (t.startsWith("model:")) model = t.substring(6).replace('_', ' ');
                        found.add(new BackendBridge.Device(toks[0], model, toks[0].startsWith("emulator-") ? "emulator" : "physical"));
                    }
                }
            }
            p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) { }
        return found;
    }

    private void launchDemoDevice() {
        connectSelectedDevice();
    }

    private void reloadJs() {
        if (bridge != null) {
            bridge.reloadJs().whenComplete((ok, error) -> SwingUtilities.invokeLater(() ->
                consoleIsland.appendMetro(error == null ? "info" : "error",
                    error == null ? "Metro reloaded the JS bundle." : "Reload JS failed. Start Metro on port 8081.")));
        }
    }

    private void disconnectStream() {
        if (bridge == null) return;
        connectingDevice = false;
        bridge.stopStream().thenRun(() -> SwingUtilities.invokeLater(() -> {
            deviceStageIsland.setStatus(StageState.OFFLINE, "Offline");
            statusBar.setDeviceStatus("Device Offline");
        }));
    }

    private void refreshDevices() {
        if (bridge == null) return;
        bridge.sdkStatus().thenAccept(sdk -> SwingUtilities.invokeLater(() -> deviceStageIsland.setSdkStatus(sdk)))
            .exceptionally(error -> null);
        bridge.devices().thenAccept(list -> SwingUtilities.invokeLater(() -> {
            deviceStageIsland.setDevices(list);
            if (workspace != null && !attemptedDeviceAutoConnect && !list.isEmpty()) {
                attemptedDeviceAutoConnect = true;
                connectSelectedDevice();
            }
        })).exceptionally(error -> null);
        bridge.detailedAvds().thenAccept(detailed -> SwingUtilities.invokeLater(() ->
            deviceStageIsland.syncDetailedAvds(bridge, detailed)))
            .exceptionally(error -> null);
    }

    private void pollHealthAndDevices() {
        if (bridge == null) return;
        bridge.health().thenAccept(h -> SwingUtilities.invokeLater(() -> {
            if (workspace != null) {
                currentBranch = h.branch();
                String name = workspace.getFileName() == null ? workspace.toString() : workspace.getFileName().toString();
                topBar.setWorkspace(name, sdkBadge, currentBranch, true);
                topBar.setMetroRunning(h.metro(), true);
                statusBar.setBranch(currentBranch);
                statusBar.setMetro(h.metro());
                String cur = editorIsland.current() == null ? null : editorIsland.current().path;
                deviceStageIsland.setProjectContext(name, cur, h.metro());
            }
        }));
        refreshDevices();
    }

    private void openCommandPalette(Scope scope) {
        List<PaletteAction> actions = List.of(
            new PaletteAction("Open Workspace Folder", "Workspace", "Ctrl+O", this::chooseWorkspace),
            new PaletteAction("Save Active File", "Editor", "Ctrl+S", this::saveActiveTab),
            new PaletteAction("Start Metro Bundler", "Run", "", this::startMetro),
            new PaletteAction("Stop Metro Bundler", "Run", "", this::stopMetro),
            new PaletteAction("Run Android App", "Run", "Shift+F10", this::runAndroid),
            new PaletteAction("Launch Virtual Demo Device", "Device Stage", "", this::launchDemoDevice),
            new PaletteAction("Connect Physical / Emulator ADB Device", "Device Stage", "", this::connectSelectedDevice),
            new PaletteAction("Toggle Terminal", "Console", "Alt+F12", () -> {
                if (consoleIsland.isCollapsed()) toggleConsoleCollapsed(false);
                consoleIsland.selectTab(Tab.TERMINAL);
                ensureTerminalStarted();
            }),
            new PaletteAction("Toggle Project Explorer", "Layout", "Alt+1", this::toggleExplorerVisibility),
            new PaletteAction("Toggle Device Stage", "Layout", "", this::toggleDeviceStage),
            new PaletteAction("Find in Active File", "Editor", "Ctrl+F", editorIsland::openFindBar),
            new PaletteAction("Go to Line", "Editor", "Ctrl+G", () -> editorIsland.goToLineDialog(this)),
            new PaletteAction("Run React Native Doctor", "Diagnostics", "", () -> runAction("doctor")),
            new PaletteAction("Reset Metro Bundler Cache", "Diagnostics", "", () -> runAction("clear_cache")),
            new PaletteAction("Editor Preferences", "Settings", "", () ->
                Overlays.showSettings(this, editorIsland.editorPrefs(), editorIsland::applyEditorPrefs)
            ),
            new PaletteAction("Keyboard Shortcuts", "Help", "", () -> Overlays.showShortcuts(this))
        );
        CommandPaletteDialog.open(this, workspace, scope, actions, this::openRelativeFile);
    }

    private void saveSession() {
        try {
            Files.createDirectories(STATE_FILE.getParent());
            Properties p = new Properties();
            List<Path> recents = loadRecentWorkspaces();
            if (workspace != null) {
                p.setProperty("workspace", workspace.toString());
                recents.removeIf(path -> path.equals(workspace));
                recents.add(0, workspace);
            }
            if (recents.size() > 6) recents = recents.subList(0, 6);
            p.setProperty("recentWorkspaces", String.join(";", recents.stream().map(Path::toString).toList()));
            List<String> tabs = editorIsland.openTabPaths();
            if (!tabs.isEmpty()) p.setProperty("openTabs", String.join(";", tabs));
            if (editorIsland.current() != null) p.setProperty("activeFile", editorIsland.current().path);
            try (var out = Files.newOutputStream(STATE_FILE)) {
                p.store(out, "NativeCore Session");
            }
        } catch (IOException ignored) { }
    }

    private List<Path> loadRecentWorkspaces() {
        List<Path> list = new ArrayList<>();
        if (Files.exists(STATE_FILE)) {
            try (var in = Files.newInputStream(STATE_FILE)) {
                Properties p = new Properties();
                p.load(in);
                String raw = p.getProperty("recentWorkspaces", "");
                for (String s : raw.split(";")) {
                    if (!s.isBlank()) {
                        Path d = Path.of(s.trim());
                        if (Files.isDirectory(d) && !list.contains(d)) list.add(d);
                    }
                }
            } catch (IOException ignored) { }
        }
        Path desktop = Path.of(System.getProperty("user.home"), "OneDrive", "Desktop");
        if (Files.isDirectory(desktop)) {
            try (var entries = Files.list(desktop)) {
                entries.filter(Files::isDirectory).forEach(d -> {
                    Path pkg = d.resolve("package.json");
                    if (Files.isRegularFile(pkg) && !list.contains(d)) {
                        try {
                            String txt = Files.readString(pkg);
                            if (txt.contains("react-native") || txt.contains("\"expo\"")) list.add(d);
                        } catch (IOException ignored) { }
                    }
                });
            } catch (IOException ignored) { }
        }
        return list;
    }

    private void removeRecentWorkspace(Path target) {
        List<Path> updated = new ArrayList<>(loadRecentWorkspaces());
        updated.removeIf(p -> p.equals(target));
        try {
            Files.createDirectories(STATE_FILE.getParent());
            Properties p = new Properties();
            if (workspace != null) p.setProperty("workspace", workspace.toString());
            p.setProperty("recentWorkspaces", String.join(";", updated.stream().map(Path::toString).toList()));
            try (var out = Files.newOutputStream(STATE_FILE)) { p.store(out, "NativeCore Session"); }
        } catch (IOException ignored) { }
        launchpad.setProjects(updated);

    }

    private void openWorkspaceWithTabs(Path folder) {
        if (folder == null || !Files.isDirectory(folder)) return;
        openWorkspace(folder);
        List<String> filesToOpen = new ArrayList<>();
        for (String candidate : List.of("src/app/_layout.tsx", "src/app/index.tsx", "app/_layout.tsx", "app/index.tsx", "App.tsx", "package.json")) {
            if (Files.isRegularFile(folder.resolve(candidate))) filesToOpen.add(candidate);
        }
        SwingUtilities.invokeLater(() -> {
            for (String rel : filesToOpen) openRelativeFile(rel);
            if (!filesToOpen.isEmpty()) openRelativeFile(filesToOpen.get(0));
        });
    }

    private void closeProject() {
        if (!editorIsland.confirmClose(this)) return;
        saveSession();
        this.workspace = null;
        topBar.setProjectAccent(null);
        editorIsland.reset();
        topBar.setWorkspace("NativeCore", "", "master", true);
        topBar.setMetroRunning(false, false);
        launchpad.setProjects(loadRecentWorkspaces());
        showWorkbench(false);
        if ((getExtendedState() & Frame.MAXIMIZED_BOTH) == 0) {
            setMinimumSize(new Dimension(980, 620));
            setSize(1080, 720);
            setLocationRelativeTo(null);
        }
    }

    private void restoreSavedSession() {
        List<Path> recents = loadRecentWorkspaces();
        launchpad.setProjects(recents);
        launchpad.setEditorPrefs(editorIsland.editorPrefs());

        showWorkbench(false);
    }

    private void showWorkbench(boolean active) {
        deviceStageIsland.setWorkbenchActive(active);
        rootCards.show(rootHost, active ? "workbench" : "launchpad");
    }
}
