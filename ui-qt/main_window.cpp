#include "main_window.h"

#include "bottom_panel.h"
#include "device.h"
#include "device_stage.h"
#include "editor.h"
#include "editor_workspace.h"
#include "file_icons.h"
#include "launchpad.h"
#include "route_map.h"
#include "top_bar.h"

#include <QAction>
#include <QApplication>
#include <QCloseEvent>
#include <QComboBox>
#include <QDir>
#include <QFile>
#include <QFileDialog>
#include <QFileInfo>
#include <QFileSystemModel>
#include <QFrame>
#include <QHBoxLayout>
#include <QInputDialog>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QKeySequence>
#include <QLabel>
#include <QLineEdit>
#include <QMenu>
#include <QMenuBar>
#include <QMessageBox>
#include <QPointer>
#include <QProcess>
#include <QProgressDialog>
#include <QRegularExpression>
#include <QScreen>
#include <QShortcut>
#include <QSignalBlocker>
#include <QSplitter>
#include <QStackedWidget>
#include <QStandardPaths>
#include <QStatusBar>
#include <QStyle>
#include <QStringDecoder>
#include <QTabBar>
#include <QTabWidget>
#include <QTextDocument>
#include <QTimer>
#include <QToolButton>
#include <QTreeView>
#include <QUrl>
#include <QVBoxLayout>

namespace {
QLabel *makeStatusPill(const QString &text = {}) {
    auto *label = new QLabel(text);
    label->setObjectName(QStringLiteral("statusPill"));
    return label;
}

QFrame *makeIslandCard(const QString &objectName, QWidget *parent) {
    auto *card = new QFrame(parent);
    card->setObjectName(objectName);
    card->setAttribute(Qt::WA_StyledBackground, true);
    card->setFrameShape(QFrame::NoFrame);
    return card;
}

QToolButton *makeRailButton(const QString &objectName, const QString &iconPath,
                            const QString &tooltip, QWidget *parent) {
    auto *btn = new QToolButton(parent);
    btn->setObjectName(objectName);
    btn->setIcon(QIcon(iconPath));
    btn->setIconSize(QSize(16, 16));
    btn->setCheckable(true);
    btn->setCursor(Qt::PointingHandCursor);
    btn->setFocusPolicy(Qt::NoFocus);
    btn->setToolTip(tooltip);
    return btn;
}

QString extractExpoSdk(const QString &workspacePath, bool isExpo) {
    QFile pkgFile(QDir(workspacePath).filePath(QStringLiteral("package.json")));
    if (!pkgFile.open(QIODevice::ReadOnly | QIODevice::Text)) {
        return isExpo ? QStringLiteral("Expo") : QString();
    }
    const QJsonDocument doc = QJsonDocument::fromJson(pkgFile.readAll());
    if (!doc.isObject()) {
        return isExpo ? QStringLiteral("Expo") : QString();
    }
    const QJsonObject root = doc.object();
    const QJsonObject deps = root.value(QStringLiteral("dependencies")).toObject();
    const QJsonObject devDeps = root.value(QStringLiteral("devDependencies")).toObject();

    if (!isExpo) {
        return {};
    }

    QString expoVer = deps.value(QStringLiteral("expo")).toString();
    if (expoVer.isEmpty()) expoVer = devDeps.value(QStringLiteral("expo")).toString();

    static const QRegularExpression majorRx(QStringLiteral("(\\d+)"));
    const QRegularExpressionMatch match = majorRx.match(expoVer);
    if (match.hasMatch()) {
        return QStringLiteral("Expo SDK %1").arg(match.captured(1));
    }
    return QStringLiteral("Expo");
}
} // namespace

MainWindow::MainWindow()
    : engine(new EngineClient(this)),
      fileIconProvider(std::make_unique<FileIconProvider>()) {
    setWindowTitle(tr("Welcome to NativeCore"));
    resize(1080, 680);
    setObjectName(QStringLiteral("workspace"));

    new QShortcut(QKeySequence(Qt::CTRL | Qt::Key_S), this, this, [this] {
        save(editorWorkspace->currentEditor());
    });
    new QShortcut(QKeySequence(Qt::CTRL | Qt::Key_W), this, this, [this] {
        if (rootStack->currentWidget() == ideView) {
            editorWorkspace->closeCurrentTab();
        }
    });

    rootStack = new QStackedWidget(this);
    setCentralWidget(rootStack);

    auto *fileMenu = menuBar()->addMenu(tr("&File"));
    auto *openWorkspaceAction = fileMenu->addAction(tr("&Open Workspace…"));
    openWorkspaceAction->setShortcut(QKeySequence(Qt::CTRL | Qt::Key_O));
    connect(openWorkspaceAction, &QAction::triggered, this, &MainWindow::chooseWorkspace);
    auto *closeWorkspaceAction = fileMenu->addAction(tr("&Close Workspace"));
    connect(closeWorkspaceAction, &QAction::triggered, this, &MainWindow::closeWorkspace);

    // Page 0: Launchpad Welcome Screen
    launchpad = new WelcomeWidget(rootStack);
    rootStack->addWidget(launchpad);
    connect(launchpad, &WelcomeWidget::openProjectRequested, this, &MainWindow::openWorkspacePath);
    connect(launchpad, &WelcomeWidget::chooseProjectRequested, this, &MainWindow::chooseWorkspace);
    connect(launchpad, &WelcomeWidget::createExpoRequested, this, &MainWindow::createExpoProject);
    connect(launchpad, &WelcomeWidget::cloneRepositoryRequested, this, &MainWindow::cloneRepository);
    connect(launchpad, &WelcomeWidget::editorFontSizeChanged, this, [this](int pixels) {
        for (int i = 0; i < editorWorkspace->count(); ++i) {
            if (auto *editor = editorWorkspace->editorAt(i)) editor->setEditorFontSize(pixels);
        }
    });

    // Page 1: NativeCore editor workspace.
    ideView = new QWidget(rootStack);
    ideView->setObjectName(QStringLiteral("centralCanvas"));
    ideView->setAttribute(Qt::WA_StyledBackground, true);
    rootStack->addWidget(ideView);
    rootStack->setCurrentWidget(launchpad);

    auto *canvasLayout = new QVBoxLayout(ideView);
    canvasLayout->setContentsMargins(6, 4, 6, 4);
    canvasLayout->setSpacing(6);

    // Row 1: compact workspace header.
    topBar = new TopBar(ideView);
    canvasLayout->addWidget(topBar);

    // Row 2: Outer Tool Rails + Floating Island Cards
    auto *bodyLayout = new QHBoxLayout;
    bodyLayout->setContentsMargins(0, 0, 0, 0);
    bodyLayout->setSpacing(6);
    canvasLayout->addLayout(bodyLayout, 1);

    // Left 36px Tool Rail
    auto *leftToolRail = new QFrame(ideView);
    leftToolRail->setObjectName(QStringLiteral("leftToolRail"));
    leftToolRail->setAttribute(Qt::WA_StyledBackground, true);
    leftToolRail->setFrameShape(QFrame::NoFrame);
    leftToolRail->setFixedWidth(34);
    auto *leftRailLayout = new QVBoxLayout(leftToolRail);
    leftRailLayout->setContentsMargins(3, 5, 3, 5);
    leftRailLayout->setSpacing(4);

    explorerRailBtn = makeRailButton(
        QStringLiteral("railButtonLeft"), QStringLiteral(":/icons/explorer.svg"),
        tr("Project  Alt+1"), leftToolRail);
    explorerRailBtn->setChecked(true);
    leftRailLayout->addWidget(explorerRailBtn);

    routesRailBtn = makeRailButton(
        QStringLiteral("railButtonLeft"), QStringLiteral(":/icons/route-screen.svg"),
        tr("Expo Router  Alt+2"), leftToolRail);
    routesRailBtn->setChecked(false);
    leftRailLayout->addWidget(routesRailBtn);

    leftRailLayout->addStretch(1);

    bottomRailBtn = makeRailButton(
        QStringLiteral("railButtonLeft"), QStringLiteral(":/icons/terminal.svg"),
        tr("Development Tools  Alt+4"), leftToolRail);
    bottomRailBtn->setChecked(true);
    leftRailLayout->addWidget(bottomRailBtn);

    bodyLayout->addWidget(leftToolRail);

    // Main vertical splitter with an adjustable development dock.
    mainSplitter = new QSplitter(Qt::Vertical, ideView);
    mainSplitter->setHandleWidth(6);
    mainSplitter->setChildrenCollapsible(false);
    bodyLayout->addWidget(mainSplitter, 1);

    topSplitter = new QSplitter(Qt::Horizontal, mainSplitter);
    topSplitter->setHandleWidth(6);
    topSplitter->setChildrenCollapsible(false);

    // Left Card: Project Explorer & Expo Router Map
    leftCard = makeIslandCard(QStringLiteral("leftCard"), topSplitter);
    auto *leftCardLayout = new QVBoxLayout(leftCard);
    leftCardLayout->setContentsMargins(1, 1, 1, 1);
    leftCardLayout->setSpacing(0);

    auto *leftHeader = new QFrame(leftCard);
    leftHeader->setObjectName(QStringLiteral("cardHeader"));
    leftHeader->setFrameShape(QFrame::NoFrame);
    auto *leftHeaderLayout = new QHBoxLayout(leftHeader);
    leftHeaderLayout->setContentsMargins(12, 0, 12, 0);
    leftHeader->setFixedHeight(34);
    leftCardTitle = new QLabel(tr("Project"), leftHeader);
    leftCardTitle->setObjectName(QStringLiteral("cardTitle"));
    leftHeaderLayout->addWidget(leftCardTitle);
    leftHeaderLayout->addStretch();
    leftCardLayout->addWidget(leftHeader);

    leftTabs = new QTabWidget(leftCard);
    leftTabs->tabBar()->hide();

    auto *filesPage = new QWidget(leftTabs);
    auto *filesLayout = new QVBoxLayout(filesPage);
    filesLayout->setContentsMargins(0, 0, 0, 0);
    filesLayout->setSpacing(0);

    leftProjectPathLabel = new QLabel(filesPage);
    leftProjectPathLabel->setObjectName(QStringLiteral("projectPathLabel"));
    leftProjectPathLabel->setTextFormat(Qt::RichText);
    leftProjectPathLabel->setWordWrap(false);
    leftProjectPathLabel->hide();
    filesLayout->addWidget(leftProjectPathLabel);

    tree = new QTreeView(filesPage);
    tree->setObjectName(QStringLiteral("fileTree"));
    tree->setIndentation(14);
    files = new QFileSystemModel(tree);
    files->setReadOnly(true);
    files->setIconProvider(fileIconProvider.get());
    tree->setModel(files);
    tree->setHeaderHidden(true);
    for (int column = 1; column < 4; ++column) tree->hideColumn(column);
    filesLayout->addWidget(tree, 1);
    leftTabs->addTab(filesPage, tr("Files"));

    routeMap = new RouteMapWidget(leftTabs);
    leftTabs->addTab(routeMap, tr("Expo Router"));
    leftCardLayout->addWidget(leftTabs, 1);

    connect(tree, &QTreeView::activated, this, [this](const QModelIndex &index) {
        if (switching || workspace.isEmpty() || files->isDir(index)) return;
        openFile(QDir(workspace).relativeFilePath(files->filePath(index)));
    });
    connect(routeMap, &RouteMapWidget::openFileRequested, this, &MainWindow::openFile);
    connect(routeMap, &RouteMapWidget::launchRouteRequested, this,
        [this](const QString &routePath, bool dynamic, const QString &) {
            launchRoute(routePath, dynamic);
        });
    topSplitter->addWidget(leftCard);

    // Center Card: Tabbed Editor + Empty State
    centerCard = makeIslandCard(QStringLiteral("centerCard"), topSplitter);
    auto *centerCardLayout = new QVBoxLayout(centerCard);
    centerCardLayout->setContentsMargins(2, 2, 2, 2);
    centerCardLayout->setSpacing(0);

    editorWorkspace = new EditorWorkspace(centerCard);
    centerCardLayout->addWidget(editorWorkspace, 1);
    connect(editorWorkspace, &EditorWorkspace::openWorkspaceRequested, this, &MainWindow::chooseWorkspace);
    connect(editorWorkspace, &EditorWorkspace::cursorInfoChanged, this, [this](const QString &text) {
        cursor->setText(text);
        cursor->setVisible(!text.isEmpty());
        updateStatusBreadcrumb();
    });
    connect(editorWorkspace, &EditorWorkspace::closeRequested, this, [this](Editor *editor, int index) {
        if (!editor || (editor->document()->isModified() && !canDiscard(editor->path))) return;
        editorWorkspace->closeTab(index);
    });
    topSplitter->addWidget(centerCard);

    // Right Card: Android Device Stage
    rightCard = makeIslandCard(QStringLiteral("rightCard"), topSplitter);
    auto *rightCardLayout = new QVBoxLayout(rightCard);
    rightCardLayout->setContentsMargins(2, 2, 2, 2);
    rightCardLayout->setSpacing(0);

    deviceStage = new DeviceStage(rightCard);
    viewport = deviceStage->deviceViewport();
    rightCardLayout->addWidget(deviceStage, 1);
    topSplitter->addWidget(rightCard);

    topSplitter->setStretchFactor(0, 0);
    topSplitter->setStretchFactor(1, 1);
    topSplitter->setStretchFactor(2, 0);
    topSplitter->setSizes({248, 850, 300});

    connect(deviceStage, &DeviceStage::refreshRequested, this, [this] { refreshDevices(true); });
    connect(deviceStage, &DeviceStage::connectToggled, this, [this](bool shouldConnect) {
        if (shouldConnect) {
            connectDevice();
        } else {
            disconnectDevice();
        }
    });
    connect(deviceStage, &DeviceStage::refreshAndConnectRequested, this, [this] {
        refreshDevices(true, true);
    });
    connect(deviceStage, &DeviceStage::deviceSelected, this, [this] {
        if (!pendingDevice.isEmpty() || (!connectedDevice.isEmpty() && serial() != connectedDevice)) {
            ++streamGeneration;
            pendingDevice.clear();
            connectedDevice.clear();
            viewport->disconnectStream();
            engine->request(QStringLiteral("/stream/stop"), "POST");
            engine->request(QStringLiteral("/rn/action"), "POST",
                {{QStringLiteral("action"), QStringLiteral("logcat_stop")}});
            deviceStage->setConnectedState(false, false);
            deviceStage->setConnectionText(tr("Press Connect to view this device."));
            deviceStatus->setText(tr("Device offline"));
            deviceStatus->hide();
            topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
        }
    });
    connect(deviceStage, &DeviceStage::actionRequested, this, [this](const QString &act) {
        action(act);
    });
    connect(deviceStage, &DeviceStage::screenshotRequested, this, [this] {
        const auto image = viewport->snapshot();
        if (image.isNull()) {
            statusBar()->showMessage(tr("Connect a device to capture a screenshot."), 4000);
            return;
        }
        const auto path = QFileDialog::getSaveFileName(
            this, tr("Save Screenshot"), QStringLiteral("NativeCore.png"), tr("PNG image (*.png)"));
        if (!path.isEmpty() && !image.save(path, "PNG")) {
            statusBar()->showMessage(tr("Could not save screenshot."), 5000);
        }
    });
    connect(deviceStage, &DeviceStage::installApkRequested, this, [this](const QString &optionalPath) {
        QString path = optionalPath;
        if (path.isEmpty()) {
            path = QFileDialog::getOpenFileName(
                this, tr("Install APK"), {}, tr("Android package (*.apk)"));
        }
        if (!path.isEmpty()) {
            action(QStringLiteral("install_apk"), path);
        }
    });
    connect(viewport, &DeviceViewport::statusChanged, this, &MainWindow::handleViewportStatus);

    // Bottom Card: Metro Bundler, Logcat, Terminal
    bottomCard = makeIslandCard(QStringLiteral("bottomCard"), mainSplitter);
    auto *bottomCardLayout = new QVBoxLayout(bottomCard);
    bottomCardLayout->setContentsMargins(2, 2, 2, 2);
    bottomCardLayout->setSpacing(0);

    bottomPanel = new BottomPanel(bottomCard);
    bottomCardLayout->addWidget(bottomPanel, 1);

    mainSplitter->addWidget(topSplitter);
    mainSplitter->addWidget(bottomCard);
    mainSplitter->setStretchFactor(0, 1);
    mainSplitter->setStretchFactor(1, 0);
    mainSplitter->setSizes({660, 185});

    // A single quiet focus cue follows keyboard focus across the three work panes.
    connect(qApp, &QApplication::focusChanged, this,
        [this, focusedPane = QPointer<QWidget>()](QWidget *, QWidget *now) mutable {
            QWidget *next = nullptr;
            for (QWidget *widget = now; widget; widget = widget->parentWidget()) {
                if (widget == leftCard || widget == centerCard || widget == rightCard ||
                    widget == bottomCard) {
                    next = widget;
                    break;
                }
            }
            if (next == focusedPane.data()) return;
            if (focusedPane) {
                focusedPane->setProperty("focused", false);
                focusedPane->style()->unpolish(focusedPane);
                focusedPane->style()->polish(focusedPane);
            }
            focusedPane = next;
            if (focusedPane) {
                focusedPane->setProperty("focused", true);
                focusedPane->style()->unpolish(focusedPane);
                focusedPane->style()->polish(focusedPane);
            }
        });

    // Right 36px Tool Rail
    auto *rightToolRail = new QFrame(ideView);
    rightToolRail->setObjectName(QStringLiteral("rightToolRail"));
    rightToolRail->setAttribute(Qt::WA_StyledBackground, true);
    rightToolRail->setFrameShape(QFrame::NoFrame);
    rightToolRail->setFixedWidth(34);
    auto *rightRailLayout = new QVBoxLayout(rightToolRail);
    rightRailLayout->setContentsMargins(3, 5, 3, 5);
    rightRailLayout->setSpacing(4);

    deviceRailBtn = makeRailButton(
        QStringLiteral("railButtonRight"), QStringLiteral(":/icons/smartphone.svg"),
        tr("Running Devices  Alt+3"), rightToolRail);
    deviceRailBtn->setChecked(true);
    rightRailLayout->addWidget(deviceRailBtn);
    rightRailLayout->addStretch(1);

    bodyLayout->addWidget(rightToolRail);

    new QShortcut(QKeySequence(Qt::ALT | Qt::Key_1), this, this, [this] {
        if (rootStack->currentWidget() == ideView) explorerRailBtn->click();
    });
    new QShortcut(QKeySequence(Qt::ALT | Qt::Key_2), this, this, [this] {
        if (rootStack->currentWidget() == ideView) routesRailBtn->click();
    });
    new QShortcut(QKeySequence(Qt::ALT | Qt::Key_3), this, this, [this] {
        if (rootStack->currentWidget() == ideView) deviceRailBtn->click();
    });
    new QShortcut(QKeySequence(Qt::ALT | Qt::Key_4), this, this, [this] {
        if (rootStack->currentWidget() == ideView) showBottomPanelTab(2);
    });

    // Tool Rail Toggles
    connect(explorerRailBtn, &QToolButton::clicked, this, [this] {
        if (!leftCard->isVisible() || leftTabs->currentIndex() != 0) {
            leftTabs->setCurrentIndex(0);
            leftCard->show();
        } else {
            leftCard->hide();
        }
        syncLeftRailButtons();
    });
    connect(routesRailBtn, &QToolButton::clicked, this, [this] {
        if (!leftCard->isVisible() || leftTabs->currentIndex() != 1) {
            leftTabs->setCurrentIndex(1);
            leftCard->show();
        } else {
            leftCard->hide();
        }
        syncLeftRailButtons();
    });
    connect(leftTabs, &QTabWidget::currentChanged, this, [this](int index) {
        if (leftCardTitle) {
            leftCardTitle->setText(index == 1 ? tr("Expo Router") : tr("Project"));
        }
        syncLeftRailButtons();
    });
    connect(deviceRailBtn, &QToolButton::toggled, rightCard, &QWidget::setVisible);
    connect(bottomRailBtn, &QToolButton::toggled, bottomCard, &QWidget::setVisible);

    // BottomPanel Wiring
    connect(bottomPanel, &BottomPanel::currentTabChanged, this, [this](int index) {
        if (index == 2 && !workspace.isEmpty()) startTerminal();
    });
    connect(bottomPanel, &BottomPanel::terminalCommandEntered, this, [this](const QString &cmd) {
        if (!terminalStarted) {
            startTerminal();
            return;
        }
        engine->request(QStringLiteral("/terminal/input"), "POST", {{QStringLiteral("data"), cmd + QLatin1Char('\r')}});
    });
    connect(bottomPanel, &BottomPanel::terminalStartRequested, this, &MainWindow::startTerminal);
    connect(bottomPanel, &BottomPanel::terminalStopRequested, this, [this] {
        engine->request(QStringLiteral("/terminal/stop"), "POST", {}, [this](const QJsonValue &) {
            terminalStarted = false;
            bottomPanel->setTerminalRunning(false);
        });
    });
    connect(bottomPanel, &BottomPanel::terminalCtrlCRequested, this, [this] {
        if (terminalStarted) {
            engine->request(QStringLiteral("/terminal/input"), "POST",
                {{QStringLiteral("data"), QString(QChar(3))}});
        }
    });

    // TopBar Workflow Wiring
    connect(topBar, &TopBar::openWorkspaceRequested, this, &MainWindow::chooseWorkspace);
    connect(topBar, &TopBar::launchpadRequested, this, &MainWindow::closeWorkspace);
    connect(topBar, &TopBar::startMetroRequested, this, [this] {
        showBottomPanelTab(0);
        topBar->setMetroPending(true);
        engine->request(QStringLiteral("/metro/start"), "POST", {}, [this](const QJsonValue &) {
            setMetroStatus(true);
            topBar->setMetroPending(false);
        }, [this] { topBar->setMetroPending(false); });
    });
    connect(topBar, &TopBar::stopMetroRequested, this, [this] {
        topBar->setMetroPending(true);
        engine->request(QStringLiteral("/metro/stop"), "POST", {}, [this](const QJsonValue &) {
            setMetroStatus(false);
            topBar->setMetroPending(false);
        }, [this] { topBar->setMetroPending(false); });
    });
    connect(topBar, &TopBar::resetCacheRequested, this, [this] {
        action(QStringLiteral("clear_cache"), {}, false);
    });
    connect(topBar, &TopBar::runAndroidRequested, this, [this] {
        action(QStringLiteral("run_android"));
    });
    connect(topBar, &TopBar::prebuildRequested, this, [this] {
        if (QMessageBox::question(this, tr("Clean Prebuild"),
            tr("Expo will delete and regenerate the native project directories. Continue?"),
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) == QMessageBox::Yes) {
            action(QStringLiteral("prebuild_clean"), {}, false);
        }
    });
    connect(topBar, &TopBar::doctorRequested, this, [this] {
        action(QStringLiteral("doctor"), {}, false);
    });
    connect(topBar, &TopBar::deepLinkRequested, this, [this] {
        bool ok = false;
        const auto uri = QInputDialog::getText(this, tr("Open Deep Link"), tr("URL"), QLineEdit::Normal, {}, &ok);
        if (ok && !uri.isEmpty()) action(QStringLiteral("deep_link"), uri);
    });
    connect(topBar, &TopBar::saveRequested, this, [this] {
        save(editorWorkspace->currentEditor());
    });
    connect(topBar, &TopBar::closeTabRequested, this, [this] {
        editorWorkspace->closeCurrentTab();
    });

    // Status Bar
    statusBreadcrumb = new QLabel(this);
    statusBreadcrumb->setObjectName(QStringLiteral("statusBreadcrumb"));
    statusBreadcrumb->hide();

    branch = makeStatusPill();
    branch->hide();
    metro = makeStatusPill();
    metro->setTextFormat(Qt::RichText);
    setMetroStatus(false);

    cursor = makeStatusPill();
    cursor->hide();

    deviceStatus = makeStatusPill(tr("Device offline"));

    statusBar()->addWidget(statusBreadcrumb);
    statusBar()->addWidget(branch);
    statusBar()->addPermanentWidget(metro);
    statusBar()->addPermanentWidget(cursor);
    statusBar()->addPermanentWidget(deviceStatus);
    deviceStatus->hide();
    statusBar()->hide();

    connect(engine, &EngineClient::failed, this, [this](const QString &message) {
        if (rootStack->currentWidget() == launchpad) {
            QMessageBox::warning(this, tr("NativeCore"), message);
        } else {
            statusBar()->showMessage(message, 7000);
        }
    });
    connect(engine, &EngineClient::log, this, &MainWindow::appendLog);
    connect(engine, &EngineClient::connected, this, [this] {
        refreshDevices();
        if (!pendingWorkspace.isEmpty()) {
            const QString path = pendingWorkspace;
            pendingWorkspace.clear();
            openWorkspacePath(path);
        }
    });

    auto *pulse = new QTimer(this);
    pulse->setInterval(4000);
    connect(pulse, &QTimer::timeout, this, [this] {
        if (!engine->ready()) return;
        engine->request(QStringLiteral("/health"), "GET", {}, [this, id = workspaceGeneration](const QJsonValue &info) {
            const QJsonObject obj = info.toObject();
            setMetroStatus(obj.value(QStringLiteral("metro")).toBool());
            if (!workspace.isEmpty() && id == workspaceGeneration) {
                const auto git = obj.value(QStringLiteral("branch")).toString();
                topBar->setBranchName(git);
                if (git.isEmpty()) {
                    branch->clear();
                    branch->hide();
                } else {
                    branch->setText(QString::fromUtf8("\u2387 ") + git);
                    branch->show();
                }
            }
        });
        refreshDevices();
    });
    pulse->start();

    engine->start();
}

MainWindow::~MainWindow() = default;

void MainWindow::syncLeftRailButtons() {
    const bool visible = leftCard->isVisible();
    const int tab = leftTabs->currentIndex();
    const QSignalBlocker b1(explorerRailBtn);
    const QSignalBlocker b2(routesRailBtn);
    explorerRailBtn->setChecked(visible && tab == 0);
    routesRailBtn->setChecked(visible && tab == 1);
}

void MainWindow::showBottomPanelTab(int tabIndex) {
    bottomPanel->setCurrentTab(tabIndex);
    if (!bottomCard->isVisible()) {
        bottomCard->show();
    }
    const QSignalBlocker blocker(bottomRailBtn);
    bottomRailBtn->setChecked(true);
}

bool MainWindow::canDiscard(const QString &text) {
    return QMessageBox::question(this, tr("Unsaved changes"), tr("Discard changes in %1?").arg(text),
        QMessageBox::Discard | QMessageBox::Cancel, QMessageBox::Cancel) == QMessageBox::Discard;
}

void MainWindow::closeEvent(QCloseEvent *event) {
    for (int i = 0; i < editorWorkspace->count(); ++i) {
        auto *editor = editorWorkspace->editorAt(i);
        if (editor && editor->document()->isModified() && !canDiscard(editor->path)) {
            event->ignore();
            return;
        }
    }
    QMainWindow::closeEvent(event);
}

void MainWindow::setMetroStatus(bool running) {
    topBar->setMetroRunning(running);
    bottomPanel->setMetroRunning(running);
    if (running) {
        metro->setText(QStringLiteral("<span style=\"color:#10B981;\">\u25CF</span> Metro :8081"));
    } else {
        metro->setText(QStringLiteral("<span style=\"color:#6B7280;\">\u25CF</span> Metro stopped"));
    }
}

void MainWindow::updateProjectMetadata(const QString &workspacePath, bool isExpo) {
    const QString name = QDir(workspacePath).dirName();
    const QString sdk = extractExpoSdk(workspacePath, isExpo);

    topBar->setWorkspaceName(name);
    topBar->setExpoSdk(sdk);

    const QString nativePath = QDir::toNativeSeparators(workspacePath);
    leftProjectPathLabel->setText(name.toHtmlEscaped());
    leftProjectPathLabel->setToolTip(nativePath);
    leftProjectPathLabel->show();

}

void MainWindow::updateStatusBreadcrumb() {
    auto *editor = editorWorkspace ? editorWorkspace->currentEditor() : nullptr;
    if (workspace.isEmpty() || !editor) {
        statusBreadcrumb->clear();
        statusBreadcrumb->hide();
        return;
    }

    QStringList parts;
    parts << QDir(workspace).dirName();
    parts << QDir::fromNativeSeparators(editor->path).split(QLatin1Char('/'), Qt::SkipEmptyParts);
    statusBreadcrumb->setText(parts.join(QStringLiteral(" > ")));
    statusBreadcrumb->show();
}

void MainWindow::handleViewportStatus(const QString &status) {
    deviceStatus->setToolTip(status);
    if (status == tr("Connecting…") || status == tr("Waiting for Android video")) {
        deviceStage->setConnectedState(false, true);
        deviceStage->setConnectionText(tr("Connecting to stream…"));
        deviceStatus->setText(tr("Device connecting"));
        deviceStatus->hide();
        topBar->setDeviceStatus(tr("Connecting"), QStringLiteral("connecting"));
        return;
    }

    if (status == tr("Live") || status.contains(QLatin1String("FPS"))) {
        deviceStage->setConnectedState(true, false);
        deviceStage->setStreamActive(true);
        deviceStage->setConnectionText(status == tr("Live") ? tr("Live · H.264 stream") : tr("Live · %1").arg(status));
        if (status == tr("Live")) {
            deviceStatus->hide();
        } else {
            deviceStatus->setText(status);
            deviceStatus->show();
        }
        topBar->setDeviceStatus(tr("Device live"), QStringLiteral("live"));
        return;
    }

    if (status.startsWith(QLatin1String("Idle"))) {
        deviceStage->setConnectedState(true, false);
        deviceStage->setStreamActive(true);
        deviceStage->setConnectionText(status);
        deviceStatus->setText(status);
        deviceStatus->show();
        topBar->setDeviceStatus(tr("Device idle"), QStringLiteral("live"));
        return;
    }

    connectedDevice.clear();
    pendingDevice.clear();
    deviceStage->setConnectedState(false, false);
    deviceStage->setConnectionText(status.startsWith(tr("Disconnected"))
        ? tr("Stream disconnected. Press Connect to retry.") : status);
    deviceStatus->setText(tr("Device offline"));
    deviceStatus->hide();
    topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
}

void MainWindow::chooseWorkspace() {
    if (switching) return;
    const auto path = QFileDialog::getExistingDirectory(this, tr("Open Workspace"), workspace);
    if (path.isEmpty()) return;
    openWorkspacePath(path);
}

void MainWindow::closeWorkspace() {
    if (rootStack->currentWidget() == launchpad) return;
    for (int i = 0; i < editorWorkspace->count(); ++i) {
        auto *editor = editorWorkspace->editorAt(i);
        if (editor && editor->document()->isModified() && !canDiscard(editor->path)) return;
    }
    ++workspaceGeneration;
    ++streamGeneration;
    opening.clear();
    pendingWorkspace.clear();
    pendingDevice.clear();
    connectedDevice.clear();
    viewport->disconnectStream();
    if (engine->ready()) {
        engine->request(QStringLiteral("/stream/stop"), "POST");
        engine->request(QStringLiteral("/metro/stop"), "POST");
        engine->request(QStringLiteral("/terminal/stop"), "POST");
    }
    terminalStarted = false;
    bottomPanel->setTerminalRunning(false);
    deviceStage->setConnectedState(false, false);
    deviceStage->setConnectionText(tr("Select a device to connect."));
    deviceStatus->setText(tr("Device offline"));
    deviceStatus->hide();
    topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
    setMetroStatus(false);
    editorWorkspace->clearAll();
    editorWorkspace->setWorkspaceOpen(false);
    routeMap->setRoutes(QJsonArray());
    workspace.clear();
    expoScheme.clear();
    topBar->setWorkspaceName({});
    topBar->setBranchName({});
    topBar->setExpoSdk({});
    leftProjectPathLabel->hide();
    branch->hide();
    updateStatusBreadcrumb();
    rootStack->setCurrentWidget(launchpad);
    statusBar()->hide();
    launchpad->refreshProjects();
    launchpad->refreshEnvironment();
    setWindowTitle(tr("Welcome to NativeCore"));
}

void MainWindow::createExpoProject() {
    bool accepted = false;
    const QString name = QInputDialog::getText(
        this, tr("New Expo Project"), tr("Project folder name"), QLineEdit::Normal, {}, &accepted).trimmed();
    if (!accepted || name.isEmpty()) return;
    static const QRegularExpression safeName(QStringLiteral("^[A-Za-z0-9][A-Za-z0-9._-]*$"));
    if (name == QLatin1String(".") || name == QLatin1String("..") || !safeName.match(name).hasMatch()) {
        QMessageBox::warning(this, tr("NativeCore"), tr("Use letters, numbers, dots, hyphens, or underscores for the folder name."));
        return;
    }
    const QString parentDir = QFileDialog::getExistingDirectory(this, tr("Choose Project Location"));
    if (parentDir.isEmpty()) return;
    const QString projectDir = QDir(parentDir).filePath(name);
    if (QFileInfo::exists(projectDir)) {
        QMessageBox::warning(this, tr("NativeCore"), tr("That project folder already exists."));
        return;
    }
    const QString npx = QStandardPaths::findExecutable(QStringLiteral("npx"));
    if (npx.isEmpty()) {
        QMessageBox::warning(this, tr("NativeCore"), tr("Node and npx are required to create an Expo app."));
        return;
    }
    runWelcomeCommand(npx, {QStringLiteral("--yes"), QStringLiteral("create-expo-app@latest"),
                            name, QStringLiteral("--yes")},
                      parentDir, projectDir, tr("Creating Expo project"));
}

void MainWindow::cloneRepository() {
    bool accepted = false;
    const QString url = QInputDialog::getText(
        this, tr("Clone Repository"), tr("Repository URL"), QLineEdit::Normal, {}, &accepted).trimmed();
    if (!accepted || url.isEmpty()) return;
    QString folderName = url.section(QLatin1Char('/'), -1).section(QLatin1Char(':'), -1);
    if (folderName.endsWith(QStringLiteral(".git"), Qt::CaseInsensitive)) folderName.chop(4);
    static const QRegularExpression safeName(QStringLiteral("^[A-Za-z0-9][A-Za-z0-9._-]*$"));
    if (folderName == QLatin1String(".") || folderName == QLatin1String("..") ||
        !safeName.match(folderName).hasMatch()) {
        QMessageBox::warning(this, tr("NativeCore"), tr("Could not derive a safe folder name from that URL."));
        return;
    }
    const QString parentDir = QFileDialog::getExistingDirectory(this, tr("Choose Clone Location"));
    if (parentDir.isEmpty()) return;
    const QString projectDir = QDir(parentDir).filePath(folderName);
    if (QFileInfo::exists(projectDir)) {
        QMessageBox::warning(this, tr("NativeCore"), tr("That destination folder already exists."));
        return;
    }
    const QString git = QStandardPaths::findExecutable(QStringLiteral("git"));
    if (git.isEmpty()) {
        QMessageBox::warning(this, tr("NativeCore"), tr("Git is required to clone a repository."));
        return;
    }
    runWelcomeCommand(git, {QStringLiteral("clone"), QStringLiteral("--"), url, folderName},
                      parentDir, projectDir, tr("Cloning repository"));
}

void MainWindow::runWelcomeCommand(const QString &program, const QStringList &args,
                                   const QString &parentDir, const QString &projectDir,
                                   const QString &label) {
    auto *progress = new QProgressDialog(label, tr("Cancel"), 0, 0, this);
    progress->setWindowTitle(tr("NativeCore"));
    progress->setWindowModality(Qt::WindowModal);
    progress->setMinimumDuration(0);
    auto *process = new QProcess(this);
    process->setWorkingDirectory(parentDir);
    process->setProcessChannelMode(QProcess::MergedChannels);
    connect(progress, &QProgressDialog::canceled, process, &QProcess::kill);
    connect(process, &QProcess::readyReadStandardOutput, this, [process, progress, label] {
        const QString output = QString::fromUtf8(process->readAllStandardOutput()).trimmed();
        if (!output.isEmpty()) {
            process->setProperty("recentOutput",
                (process->property("recentOutput").toString() + output).right(1200));
            progress->setLabelText(label + QStringLiteral("\n") + output.right(140));
        }
    });
    connect(process, &QProcess::errorOccurred, this, [this, process, progress](QProcess::ProcessError error) {
        if (error != QProcess::FailedToStart) return;
        progress->close();
        QMessageBox::warning(this, tr("NativeCore"), tr("Could not start the project command: %1").arg(process->errorString()));
        progress->deleteLater();
        process->deleteLater();
    });
    connect(process, &QProcess::finished, this,
        [this, process, progress, projectDir](int exitCode, QProcess::ExitStatus exitStatus) {
            const bool cancelled = progress->wasCanceled();
            const QString output = (process->property("recentOutput").toString() +
                                    QString::fromUtf8(process->readAllStandardOutput())).right(1200);
            progress->close();
            progress->deleteLater();
            process->deleteLater();
            if (cancelled) return;
            if (exitStatus == QProcess::NormalExit && exitCode == 0 && QDir(projectDir).exists()) {
                openWorkspacePath(projectDir);
            } else {
                QMessageBox::warning(this, tr("NativeCore"), tr("Project command failed.\n%1").arg(output));
            }
        });
    progress->show();
    process->start(program, args);
}

void MainWindow::openWorkspacePath(const QString &path) {
    if (switching || path.isEmpty()) return;
    if (!engine->ready()) {
        pendingWorkspace = path;
        return;
    }
    if (!workspace.isEmpty() && QDir(path) == QDir(workspace) && rootStack->currentWidget() == ideView) {
        return;
    }

    for (int i = 0; i < editorWorkspace->count(); ++i) {
        auto *editor = editorWorkspace->editorAt(i);
        if (editor && editor->document()->isModified() && !canDiscard(editor->path)) return;
    }

    switching = true;
    editorWorkspace->setSwitching(true);
    engine->request(QStringLiteral("/workspace"), "POST", {{QStringLiteral("path"), path}}, [this](const QJsonValue &reply) {
        switching = false;
        editorWorkspace->setSwitching(false);
        ++workspaceGeneration;
        opening.clear();
        editorWorkspace->clearAll();
        editorWorkspace->setWorkspaceOpen(true);

        const auto info = reply.toObject();
        workspace = QDir::fromNativeSeparators(info.value(QStringLiteral("path")).toString());
        expoScheme = info.value(QStringLiteral("scheme")).toString();
        const bool isExpo = info.value(QStringLiteral("expo")).toBool();

        const auto name = QDir(workspace).dirName();
        const auto git = info.value(QStringLiteral("branch")).toString();
        setWindowTitle(tr("%1 — NativeCore").arg(name));
        topBar->setBranchName(git);
        updateProjectMetadata(workspace, isExpo);
        updateStatusBreadcrumb();

        if (git.isEmpty()) {
            branch->clear();
            branch->hide();
        } else {
            branch->setText(QString::fromUtf8("\u2387 ") + git);
            branch->show();
        }

        launchpad->addRecentProject(workspace);

        tree->setRootIndex(files->setRootPath(workspace));
        routeMap->setRoutes(QJsonArray());
        bottomPanel->clearTerminal();
        terminalStarted = false;
        bottomPanel->setTerminalRunning(false);

        rootStack->setCurrentWidget(ideView);
        statusBar()->show();
        if (QScreen *display = screen()) {
            const QRect workArea = display->availableGeometry();
            const int frameWidth = qMax(0, frameGeometry().width() - width());
            const int frameHeight = qMax(0, frameGeometry().height() - height());
            const int targetWidth = qMin(width() < 1280 ? 1440 : width(), workArea.width() - frameWidth);
            const int targetHeight = qMin(height() < 800 ? 900 : height(), workArea.height() - frameHeight);
            if (size() != QSize(targetWidth, targetHeight)) resize(targetWidth, targetHeight);
        }

        const QStringList entryFiles = {
            QStringLiteral("app/_layout.tsx"),
            QStringLiteral("src/app/_layout.tsx"),
            QStringLiteral("App.tsx"),
            QStringLiteral("app/index.tsx"),
            QStringLiteral("src/App.tsx"),
            QStringLiteral("src/screens/HomeScreen.tsx")
        };
        for (const QString &candidate : entryFiles) {
            if (QFileInfo::exists(QDir(workspace).filePath(candidate))) {
                openFile(candidate);
                break;
            }
        }

        engine->request(QStringLiteral("/rn/routes"), "GET", {}, [this, id = workspaceGeneration](const QJsonValue &result) {
            if (id == workspaceGeneration) routeMap->setRoutes(result.toArray());
        });
        if (bottomPanel->currentTab() == 2) startTerminal();
    }, [this] {
        switching = false;
        editorWorkspace->setSwitching(false);
    });
}

void MainWindow::openFile(const QString &path) {
    if (path.isEmpty()) return;
    if (editorWorkspace->focusIfOpen(path)) return;
    if (opening.contains(path)) return;
    opening.insert(path);
    engine->request(QStringLiteral("/workspace/file?path=") + QString::fromLatin1(QUrl::toPercentEncoding(path)), "GET", {},
        [this, path, id = workspaceGeneration](const QJsonValue &reply) {
            if (id != workspaceGeneration || switching) {
                if (id == workspaceGeneration) opening.remove(path);
                return;
            }
            opening.remove(path);
            editorWorkspace->openEditor(path, reply.toObject().value(QStringLiteral("content")).toString());
        }, [this, path, id = workspaceGeneration] {
            if (id == workspaceGeneration) opening.remove(path);
        });
}

void MainWindow::save(Editor *editor) {
    if (!editor || switching) return;
    const auto text = editor->serializedText();
    const QPointer<Editor> guarded(editor);
    engine->request(QStringLiteral("/workspace/file"), "POST",
        {{QStringLiteral("workspace"), workspace}, {QStringLiteral("path"), editor->path}, {QStringLiteral("content"), text}},
        [this, guarded, text](const QJsonValue &) {
            if (guarded && guarded->serializedText() == text) guarded->document()->setModified(false);
            statusBar()->showMessage(tr("Saved file"), 2500);
        });
}

void MainWindow::launchRoute(const QString &routePath, bool dynamic) {
    const QString trimmedPath = routePath.startsWith(QLatin1Char('/')) ? routePath.sliced(1) : routePath;
    auto dispatchDeepLink = [this](const QString &uri) {
        if (serial().isEmpty()) {
            routeMap->showToast(tr("Select an online Android device first"));
            statusBar()->showMessage(tr("Select an online Android device first."), 4000);
            return;
        }
        action(QStringLiteral("deep_link"), uri);
        routeMap->showToast(tr("Launched %1").arg(uri));
        statusBar()->showMessage(tr("Launched %1").arg(uri), 3500);
    };

    if (!expoScheme.isEmpty() && !dynamic && !routePath.contains(QLatin1Char('['))) {
        dispatchDeepLink(expoScheme + QStringLiteral("://") + trimmedPath);
        return;
    }

    bool ok = false;
    const QString defaultUri = (expoScheme.isEmpty() ? QStringLiteral("myapp") : expoScheme)
        + QStringLiteral("://") + trimmedPath;
    const auto link = QInputDialog::getText(
        this,
        tr("Launch Expo Route"),
        tr("Deep link URL. Use your app’s scheme and fill any route parameters."),
        QLineEdit::Normal,
        defaultUri,
        &ok);
    if (ok && !link.contains(QLatin1Char('[')) && !link.isEmpty()) {
        dispatchDeepLink(link);
    }
}

QString MainWindow::serial() const {
    return deviceStage ? deviceStage->selectedSerial() : QString();
}

void MainWindow::refreshDevices(bool manual, bool autoConnect) {
    if (deviceQuery) return;
    deviceQuery = true;
    engine->request(QStringLiteral("/devices"), "GET", {}, [this, manual, autoConnect](const QJsonValue &reply) {
        deviceQuery = false;
        const auto online = reply.toArray();
        deviceStage->setDevices(online);
        launchpad->setOnlineDevices(online);

        const auto active = connectedDevice.isEmpty() ? pendingDevice : connectedDevice;
        if (!active.isEmpty() && deviceStage->comboBox()->findData(active) < 0) {
            ++streamGeneration;
            pendingDevice.clear();
            connectedDevice.clear();
            viewport->disconnectStream();
            engine->request(QStringLiteral("/stream/stop"), "POST");
            engine->request(QStringLiteral("/rn/action"), "POST",
                {{QStringLiteral("action"), QStringLiteral("logcat_stop")}});
            deviceStage->setConnectedState(false, false);
            deviceStage->setConnectionText(tr("Device went offline. Refresh and reconnect."));
            deviceStatus->setText(tr("Device offline"));
            deviceStatus->hide();
            topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
        }

        if (manual) {
            statusBar()->showMessage(tr("%1 online Android device(s)").arg(online.size()), 3000);
        }

        if (autoConnect && connectedDevice.isEmpty() && pendingDevice.isEmpty()) {
            if (!serial().isEmpty()) {
                connectDevice();
            } else {
                deviceStage->setConnectionText(tr("No online Android devices found."));
            }
        }
    }, [this] {
        deviceQuery = false;
    });
}

void MainWindow::connectDevice() {
    const auto target = serial();
    if (target.isEmpty()) {
        refreshDevices(true);
        return;
    }
    if (!pendingDevice.isEmpty()) return;

    pendingDevice = target;
    connectedDevice.clear();
    viewport->disconnectStream();
    deviceStage->setConnectedState(false, true);
    deviceStage->setConnectionText(tr("Connecting to %1…").arg(target));
    deviceStatus->setText(tr("Device connecting"));
    deviceStatus->hide();
    topBar->setDeviceStatus(tr("Connecting"), QStringLiteral("connecting"));

    const auto generation = ++streamGeneration;
    engine->request(QStringLiteral("/stream/start"), "POST", {{QStringLiteral("serial"), target}},
        [this, target, generation](const QJsonValue &reply) {
            if (generation != streamGeneration) return;
            pendingDevice.clear();
            connectedDevice = target;
            deviceStage->setConnectedState(false, true);
            viewport->connectStream(quint16(reply.toObject().value(QStringLiteral("port")).toInt()), engine->token());
            action(QStringLiteral("logcat"));
        }, [this, generation] {
            if (generation != streamGeneration) return;
            pendingDevice.clear();
            deviceStage->setConnectedState(false, false);
            deviceStage->setConnectionText(tr("Could not connect. Refresh and try again."));
            deviceStatus->setText(tr("Device offline"));
            deviceStatus->hide();
            topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
        });
}

void MainWindow::disconnectDevice() {
    ++streamGeneration;
    pendingDevice.clear();
    connectedDevice.clear();
    viewport->disconnectStream();
    engine->request(QStringLiteral("/stream/stop"), "POST");
    engine->request(QStringLiteral("/rn/action"), "POST",
        {{QStringLiteral("action"), QStringLiteral("logcat_stop")}});
    deviceStage->setConnectedState(false, false);
    deviceStage->setConnectionText(tr("Disconnected. Press Connect to stream again."));
    deviceStatus->setText(tr("Device offline"));
    deviceStatus->hide();
    topBar->setDeviceStatus(tr("Device offline"), QStringLiteral("idle"));
}

void MainWindow::action(const QString &name, const QString &value, bool needsDevice) {
    const auto target = serial();
    if (needsDevice && target.isEmpty()) {
        statusBar()->showMessage(tr("Select an online Android device first."), 4000);
        return;
    }
    if (name == QLatin1String("run_android") || name == QLatin1String("doctor")
        || name == QLatin1String("prebuild_clean") || name == QLatin1String("clear_cache")) {
        showBottomPanelTab(0);
    } else if (name == QLatin1String("install_apk")) {
        showBottomPanelTab(1);
    }
    engine->request(QStringLiteral("/rn/action"), "POST",
        {{QStringLiteral("action"), name}, {QStringLiteral("value"), value}, {QStringLiteral("serial"), target}},
        [this](const QJsonValue &reply) {
            const auto output = reply.toObject().value(QStringLiteral("output")).toString();
            if (!output.isEmpty()) bottomPanel->appendConsoleLine(1, output, QStringLiteral("info"));
        });
}

void MainWindow::startTerminal() {
    if (terminalStarted || switching) return;
    engine->request(QStringLiteral("/terminal/start"), "POST", {{QStringLiteral("cols"), 120}, {QStringLiteral("rows"), 24}},
        [this](const QJsonValue &) {
            terminalStarted = true;
            bottomPanel->setTerminalRunning(true);
            bottomPanel->terminalInput()->setFocus();
        });
}

void MainWindow::appendLog(const QJsonObject &message) {
    const auto channel = message.value(QStringLiteral("channel")).toString();
    if (channel == QLatin1String("terminal")) {
        if (message.value(QStringLiteral("ended")).toBool()) {
            terminalStarted = false;
            bottomPanel->setTerminalRunning(false);
            bottomPanel->appendConsoleLine(2, tr("Shell exited."), QStringLiteral("info"));
            return;
        }
        QByteArray bytes;
        for (const auto &byte : message.value(QStringLiteral("data")).toArray()) {
            bytes.append(char(byte.toInt()));
        }
        static QStringDecoder decoder(QStringDecoder::Utf8);
        auto text = QString(decoder(bytes));
        text.remove(QRegularExpression(QStringLiteral("\\x1b(?:\\[[0-?]*[ -/]*[@-~]|\\][^\\x07]*(?:\\x07|\\x1b\\\\))")));
        text.replace(QStringLiteral("\r\n"), QStringLiteral("\n"));
        text.remove(QLatin1Char('\r'));
        if (text.isEmpty()) return;
        bottomPanel->appendTerminalText(text);
        return;
    }

    const auto text = message.value(QStringLiteral("text")).toString();
    static const QRegularExpression droppedLogs(QStringLiteral("^Skipped [0-9]+ log messages[.]?$"));
    if (message.value(QStringLiteral("level")).toString() == QLatin1String("warn")
        && droppedLogs.match(text.trimmed()).hasMatch()) {
        return;
    }
    const auto level = message.value(QStringLiteral("level")).toString();
    bottomPanel->appendConsoleLine(channel == QLatin1String("metro") ? 0 : 1, text, level);
    if (channel == QLatin1String("device") && level == QLatin1String("error") && !connectedDevice.isEmpty()) {
        deviceStage->setConnectionText(text);
    }
}
