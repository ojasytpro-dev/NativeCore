#include "main_window.h"
#include "device.h"
#include "editor.h"

#include <QCloseEvent>
#include <QComboBox>
#include <QDateTime>
#include <QDir>
#include <QDockWidget>
#include <QFileDialog>
#include <QFileInfo>
#include <QFileSystemModel>
#include <QFontDatabase>
#include <QInputDialog>
#include <QJsonArray>
#include <QKeyEvent>
#include <QKeySequence>
#include <QLabel>
#include <QLineEdit>
#include <QMenu>
#include <QMenuBar>
#include <QMessageBox>
#include <QPushButton>
#include <QPointer>
#include <QRegularExpression>
#include <QSplitter>
#include <QStatusBar>
#include <QStringDecoder>
#include <QTabWidget>
#include <QTextDocument>
#include <QTimer>
#include <QToolBar>
#include <QTreeView>
#include <QTreeWidget>
#include <QVBoxLayout>

namespace {
QPlainTextEdit *console() {
    auto *view = new QPlainTextEdit;
    view->setReadOnly(true);
    view->setMaximumBlockCount(4000);
    view->setFont(QFontDatabase::systemFont(QFontDatabase::FixedFont));
    return view;
}

QPushButton *button(const QString &text, QWidget *parent, const std::function<void()> &clicked) {
    auto *control = new QPushButton(text, parent);
    QObject::connect(control, &QPushButton::clicked, parent, clicked);
    return control;
}

void logLine(QPlainTextEdit *view, const QString &text, const QString &level) {
    const bool follow = view->textCursor().atEnd();
    QTextCursor position(view->document());
    position.movePosition(QTextCursor::End);
    if (!position.atStart()) position.insertBlock();
    QTextCharFormat format;
    format.setForeground(QColor(level == "error" ? "#e5928e" : level == "warn" ? "#e6b681" : "#c4cbd6"));
    position.insertText(text, format);
    if (follow) view->setTextCursor(position);
}
}

MainWindow::MainWindow() : engine(new EngineClient(this)) {
    setWindowTitle(tr("NativeCore"));
    resize(1440, 900);
    setDockNestingEnabled(true);
    setObjectName("workspace");

    auto *toolbar = addToolBar(tr("Workspace"));
    toolbar->setMovable(false);
    toolbar->addAction(tr("Open Workspace"), this, &MainWindow::chooseWorkspace);
    toolbar->addSeparator();
    toolbar->addAction(tr("Start Metro"), this, [this] {
        consoles->setCurrentIndex(0);
        engine->request("/metro/start", "POST");
    });
    toolbar->addAction(tr("Stop Metro"), this, [this] { engine->request("/metro/stop", "POST"); });
    toolbar->addAction(tr("Run Android"), this, [this] { action("run_android"); });

    auto *fileMenu = menuBar()->addMenu(tr("&File"));
    fileMenu->addAction(tr("Open Workspace"), QKeySequence::Open, this, &MainWindow::chooseWorkspace);
    fileMenu->addAction(tr("Save"), QKeySequence::Save, this, [this] { save(qobject_cast<Editor *>(editors->currentWidget())); });
    fileMenu->addAction(tr("Close Tab"), QKeySequence::Close, this, [this] {
        if (editors->currentIndex() >= 0) emit editors->tabCloseRequested(editors->currentIndex());
    });
    auto *expo = menuBar()->addMenu(tr("&Expo"));
    expo->addAction(tr("Reset Metro Cache"), this, [this] { action("clear_cache", {}, false); });
    expo->addAction(tr("Expo Doctor"), this, [this] { action("doctor", {}, false); });
    expo->addAction(tr("Clean Prebuild…"), this, [this] {
        if (QMessageBox::question(this, tr("Clean Prebuild"),
            tr("Expo will delete and regenerate the native project directories. Continue?"),
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) == QMessageBox::Yes)
            action("prebuild_clean", {}, false);
    });
    expo->addAction(tr("Open Deep Link…"), this, [this] {
        bool ok = false;
        const auto uri = QInputDialog::getText(this, tr("Open Deep Link"), tr("URL"), QLineEdit::Normal, {}, &ok);
        if (ok && !uri.isEmpty()) action("deep_link", uri);
    });
    auto *view = menuBar()->addMenu(tr("&View"));
    const auto dock = [this, view](const QString &name, Qt::DockWidgetArea area, QWidget *widget) {
        auto *result = new QDockWidget(name, this);
        result->setObjectName(name);
        result->setWidget(widget);
        addDockWidget(area, result);
        view->addAction(result->toggleViewAction());
        return result;
    };

    auto *left = new QTabWidget;
    tree = new QTreeView;
    files = new QFileSystemModel(tree);
    files->setReadOnly(true);
    files->setOption(QFileSystemModel::DontUseCustomDirectoryIcons);
    tree->setModel(files);
    tree->setHeaderHidden(true);
    for (int column = 1; column < 4; ++column) tree->hideColumn(column);
    left->addTab(tree, tr("Files"));
    routes = new QTreeWidget;
    routes->setHeaderHidden(true);
    left->addTab(routes, tr("Expo Router"));
    connect(tree, &QTreeView::activated, this, [this](const QModelIndex &index) {
        if (switching || workspace.isEmpty() || files->isDir(index)) return;
        openFile(QDir(workspace).relativeFilePath(files->filePath(index)));
    });
    connect(routes, &QTreeWidget::itemActivated, this, [this](QTreeWidgetItem *item) { launchRoute(item); });
    auto *projectDock = dock(tr("Workspace"), Qt::LeftDockWidgetArea, left);

    editors = new QTabWidget;
    editors->setTabsClosable(true);
    editors->setMovable(true);
    auto *empty = new QWidget;
    auto *emptyLayout = new QVBoxLayout(empty);
    emptyLayout->addStretch();
    auto *title = new QLabel(tr("Open an Expo or React Native workspace"));
    title->setObjectName("emptyTitle");
    emptyLayout->addWidget(title, 0, Qt::AlignHCenter);
    emptyLayout->addWidget(button(tr("Open Workspace"), empty, [this] { chooseWorkspace(); }), 0, Qt::AlignHCenter);
    emptyLayout->addStretch();
    auto *center = new QSplitter(Qt::Horizontal);
    center->setChildrenCollapsible(false);
    center->addWidget(empty);
    center->addWidget(editors);
    editors->hide();
    connect(editors, &QTabWidget::currentChanged, this, [this, empty] {
        empty->setVisible(editors->count() == 0);
        editors->setVisible(editors->count() != 0);
        auto *editor = qobject_cast<Editor *>(editors->currentWidget());
        cursor->setText(editor ? tr("Ln %1, Col %2").arg(editor->textCursor().blockNumber() + 1)
            .arg(editor->textCursor().positionInBlock() + 1) : QString());
    });
    connect(editors, &QTabWidget::tabCloseRequested, this, [this](int index) {
        auto *editor = qobject_cast<Editor *>(editors->widget(index));
        if (!editor || (editor->document()->isModified() && !canDiscard(editor->path))) return;
        editors->removeTab(index);
        editor->deleteLater();
    });
    setCentralWidget(center);

    auto *right = new QWidget;
    auto *rightLayout = new QVBoxLayout(right);
    rightLayout->setContentsMargins(6, 6, 6, 6);
    auto *select = new QHBoxLayout;
    devices = new QComboBox;
    devices->addItem(tr("No online Android devices"));
    select->addWidget(devices, 1);
    select->addWidget(button(tr("Refresh"), right, [this] { refreshDevices(true); }));
    select->addWidget(button(tr("Connect"), right, [this] { connectDevice(); }));
    rightLayout->addLayout(select);
    auto *hardware = new QToolBar;
    hardware->setMovable(false);
    hardware->addAction(tr("Dev Menu"), this, [this] { action("dev_menu"); });
    hardware->addAction(tr("Dark"), this, [this] { action("dark"); });
    hardware->addAction(tr("Light"), this, [this] { action("light"); });
    hardware->addAction(tr("Rotate"), this, [this] { action("rotate"); });
    hardware->addAction(tr("Screenshot"), this, [this] {
        const auto image = viewport->snapshot();
        if (image.isNull()) { statusBar()->showMessage(tr("Connect a device to capture a screenshot."), 4000); return; }
        const auto path = QFileDialog::getSaveFileName(this, tr("Save Screenshot"), "NativeCore.png", tr("PNG image (*.png)"));
        if (!path.isEmpty() && !image.save(path, "PNG")) statusBar()->showMessage(tr("Could not save screenshot."), 5000);
    });
    hardware->addAction(tr("Install APK"), this, [this] {
        const auto path = QFileDialog::getOpenFileName(this, tr("Install APK"), {}, tr("Android package (*.apk)"));
        if (!path.isEmpty()) action("install_apk", path);
    });
    hardware->setToolButtonStyle(Qt::ToolButtonTextOnly);
    rightLayout->addWidget(hardware);
    viewport = new DeviceViewport;
    rightLayout->addWidget(viewport, 1);
    connection = new QLabel(tr("Select an online device and press Connect."));
    connection->setWordWrap(true);
    rightLayout->addWidget(connection);
    auto *deviceDock = dock(tr("Running Devices"), Qt::RightDockWidgetArea, right);

    consoles = new QTabWidget;
    metroLog = console();
    logcat = console();
    terminal = console();
    consoles->addTab(metroLog, tr("Metro Bundler"));
    consoles->addTab(logcat, tr("Android Logcat"));
    auto *shell = new QWidget;
    auto *shellLayout = new QVBoxLayout(shell);
    shellLayout->setContentsMargins(0, 0, 0, 0);
    shellLayout->setSpacing(2);
    shellLayout->addWidget(terminal, 1);
    auto *shellActions = new QHBoxLayout;
    terminalInput = new QLineEdit;
    terminalInput->setPlaceholderText(tr("Type a command and press Enter"));
    terminalInput->setFont(QFontDatabase::systemFont(QFontDatabase::FixedFont));
    terminalInput->installEventFilter(this);
    shellActions->addWidget(terminalInput, 1);
    shellActions->addWidget(button(tr("Start Shell"), shell, [this] { startTerminal(); }));
    shellActions->addWidget(button(tr("Stop"), shell, [this] {
        engine->request("/terminal/stop", "POST", {}, [this](const QJsonValue &) { terminalStarted = false; });
    }));
    shellLayout->addLayout(shellActions);
    consoles->addTab(shell, tr("Terminal"));
    connect(consoles, &QTabWidget::currentChanged, this, [this](int index) { if (index == 2 && !workspace.isEmpty()) startTerminal(); });
    connect(terminalInput, &QLineEdit::returnPressed, this, [this] {
        if (!terminalStarted) { startTerminal(); return; }
        const auto data = terminalInput->text();
        terminalInput->clear();
        engine->request("/terminal/input", "POST", {{"data", data + "\r"}});
    });
    auto *logDock = dock(tr("Development Tools"), Qt::BottomDockWidgetArea, consoles);

    branch = new QLabel;
    metro = new QLabel(tr("Metro stopped"));
    cursor = new QLabel;
    deviceStatus = new QLabel(tr("Android disconnected"));
    statusBar()->addWidget(branch, 1);
    statusBar()->addPermanentWidget(metro);
    statusBar()->addPermanentWidget(cursor);
    statusBar()->addPermanentWidget(deviceStatus);
    connect(viewport, &DeviceViewport::statusChanged, this, [this](const QString &status) {
        connection->setText(status);
        deviceStatus->setText(status);
        if (status.startsWith(tr("Disconnected")) || status.contains(tr("failed"))) connectedDevice.clear();
    });
    connect(engine, &EngineClient::failed, this, [this](const QString &message) { statusBar()->showMessage(message, 7000); });
    connect(engine, &EngineClient::log, this, &MainWindow::appendLog);
    connect(engine, &EngineClient::connected, this, [this] { refreshDevices(); });
    connect(devices, &QComboBox::activated, this, [this] {
        if (!pendingDevice.isEmpty() || (!connectedDevice.isEmpty() && serial() != connectedDevice)) {
            ++streamGeneration;
            pendingDevice.clear();
            connectedDevice.clear();
            viewport->disconnectStream();
            engine->request("/stream/stop", "POST");
            engine->request("/rn/action", "POST", {{"action", "logcat_stop"}});
            connection->setText(tr("Press Connect to view this device."));
            deviceStatus->setText(tr("Android disconnected"));
        }
    });
    auto *pulse = new QTimer(this);
    pulse->setInterval(4000);
    connect(pulse, &QTimer::timeout, this, [this] {
        if (!engine->ready()) return;
        engine->request("/health", "GET", {}, [this, id = workspaceGeneration](const QJsonValue &info) {
            metro->setText(info.toObject().value("metro").toBool() ? tr("Metro running") : tr("Metro stopped"));
            if (!workspace.isEmpty() && id == workspaceGeneration) {
                const auto name = QDir(workspace).dirName();
                const auto git = info.toObject().value("branch").toString();
                branch->setText(git.isEmpty() ? name : name + "  /  " + git);
            }
        });
        refreshDevices();
    });
    pulse->start();
    resizeDocks({projectDock, deviceDock}, {250, 330}, Qt::Horizontal);
    resizeDocks({logDock}, {235}, Qt::Vertical);
    engine->start();
}

bool MainWindow::canDiscard(const QString &text) {
    return QMessageBox::question(this, tr("Unsaved changes"), tr("Discard changes in %1?").arg(text),
        QMessageBox::Discard | QMessageBox::Cancel, QMessageBox::Cancel) == QMessageBox::Discard;
}

void MainWindow::closeEvent(QCloseEvent *event) {
    for (int i = 0; i < editors->count(); ++i) {
        auto *editor = qobject_cast<Editor *>(editors->widget(i));
        if (editor && editor->document()->isModified() && !canDiscard(editor->path)) { event->ignore(); return; }
    }
    QMainWindow::closeEvent(event);
}

void MainWindow::chooseWorkspace() {
    if (switching) return;
    const auto path = QFileDialog::getExistingDirectory(this, tr("Open Workspace"), workspace);
    if (path.isEmpty() || QDir(path) == QDir(workspace)) return;
    for (int i = 0; i < editors->count(); ++i) {
        auto *editor = qobject_cast<Editor *>(editors->widget(i));
        if (editor && editor->document()->isModified() && !canDiscard(editor->path)) return;
    }
    switching = true;
    editors->setEnabled(false);
    engine->request("/workspace", "POST", {{"path", path}}, [this](const QJsonValue &reply) {
        switching = false;
        editors->setEnabled(true);
        ++workspaceGeneration;
        opening.clear();
        while (editors->count()) {
            auto *editor = editors->widget(0);
            editors->removeTab(0);
            editor->deleteLater();
        }
        const auto info = reply.toObject();
        workspace = QDir::fromNativeSeparators(info.value("path").toString());
        expoScheme = info.value("scheme").toString();
        const auto name = QDir(workspace).dirName();
        setWindowTitle(tr("%1 — NativeCore").arg(name));
        const auto git = info.value("branch").toString();
        branch->setText(git.isEmpty() ? name : name + "  /  " + git);
        tree->setRootIndex(files->setRootPath(workspace));
        routes->clear();
        terminal->clear();
        terminalStarted = false;
        engine->request("/rn/routes", "GET", {}, [this, id = workspaceGeneration](const QJsonValue &result) {
            if (id == workspaceGeneration) addRoutes(result.toArray());
        });
        if (consoles->currentIndex() == 2) startTerminal();
    }, [this] {
        switching = false;
        editors->setEnabled(true);
    });
}

void MainWindow::openFile(const QString &path) {
    for (int i = 0; i < editors->count(); ++i) {
        if (auto *editor = qobject_cast<Editor *>(editors->widget(i)); editor && editor->path == path) {
            editors->setCurrentIndex(i);
            return;
        }
    }
    if (opening.contains(path)) return;
    opening.insert(path);
    engine->request("/workspace/file?path=" + QString::fromLatin1(QUrl::toPercentEncoding(path)), "GET", {},
        [this, path, id = workspaceGeneration](const QJsonValue &reply) {
            if (id != workspaceGeneration || switching) { if (id == workspaceGeneration) opening.remove(path); return; }
            opening.remove(path);
            auto *editor = new Editor(path, reply.toObject().value("content").toString());
            const auto filename = QFileInfo(path).fileName();
            editors->setCurrentIndex(editors->addTab(editor, filename));
            connect(editor->document(), &QTextDocument::modificationChanged, editor, [this, editor, filename](bool dirty) {
                const int index = editors->indexOf(editor);
                if (index >= 0) editors->setTabText(index, filename + (dirty ? QStringLiteral("  •") : QString()));
            });
            connect(editor, &Editor::cursorPositionChanged, editor, [this, editor] {
                if (editors->currentWidget() == editor)
                    cursor->setText(tr("Ln %1, Col %2").arg(editor->textCursor().blockNumber() + 1).arg(editor->textCursor().positionInBlock() + 1));
            });
            editor->setFocus();
        }, [this, path, id = workspaceGeneration] { if (id == workspaceGeneration) opening.remove(path); });
}

void MainWindow::save(Editor *editor) {
    if (!editor || switching) return;
    const auto text = editor->serializedText();
    const QPointer<Editor> guarded(editor);
    engine->request("/workspace/file", "POST", {{"workspace", workspace}, {"path", editor->path}, {"content", text}},
        [this, guarded, text](const QJsonValue &) {
            if (guarded && guarded->serializedText() == text) guarded->document()->setModified(false);
            statusBar()->showMessage(tr("Saved file"), 2500);
        });
}

void MainWindow::addRoutes(const QJsonArray &list, QTreeWidgetItem *parent) {
    for (const auto &entry : list) {
        const auto route = entry.toObject();
        auto *item = parent ? new QTreeWidgetItem(parent) : new QTreeWidgetItem(routes);
        const auto kind = route.value("kind").toString();
        const auto path = route.value("path").toString();
        item->setText(0, route.value("name").toString() + (kind == "layout" ? tr("  ·  layout") : QString()));
        item->setToolTip(0, path);
        item->setData(0, Qt::UserRole, kind);
        item->setData(0, Qt::UserRole + 1, path);
        item->setData(0, Qt::UserRole + 2, route.value("file").toString());
        addRoutes(route.value("children").toArray(), item);
    }
    if (!parent) routes->expandToDepth(1);
}

void MainWindow::launchRoute(QTreeWidgetItem *item) {
    const auto kind = item->data(0, Qt::UserRole).toString();
    if (kind == "group") { item->setExpanded(!item->isExpanded()); return; }
    if (kind == "layout") { openFile(item->data(0, Qt::UserRole + 2).toString()); return; }
    const auto route = item->data(0, Qt::UserRole + 1).toString();
    bool ok = false;
    if (!expoScheme.isEmpty() && !route.contains('[')) {
        action("deep_link", expoScheme + "://" + route.sliced(1));
        return;
    }
    const auto link = QInputDialog::getText(this, tr("Launch Expo Route"), tr("Deep link URL. Use your app’s scheme and fill any route parameters."),
        QLineEdit::Normal, (expoScheme.isEmpty() ? QStringLiteral("myapp") : expoScheme) + "://" + route.sliced(1), &ok);
    if (ok && !link.contains('[') && !link.isEmpty()) action("deep_link", link);
}

QString MainWindow::serial() const { return devices->currentData().toString(); }

void MainWindow::refreshDevices(bool manual) {
    if (deviceQuery) return;
    deviceQuery = true;
    engine->request("/devices", "GET", {}, [this, manual](const QJsonValue &reply) {
        deviceQuery = false;
        const auto selected = serial();
        devices->clear();
        const auto online = reply.toArray();
        for (const auto &entry : online) {
            const auto item = entry.toObject();
            devices->addItem(item.value("name").toString(), item.value("id").toString());
        }
        if (devices->count() == 0) devices->addItem(tr("No online Android devices"));
        if (const int index = devices->findData(selected); index >= 0) devices->setCurrentIndex(index);
        const auto active = connectedDevice.isEmpty() ? pendingDevice : connectedDevice;
        if (!active.isEmpty() && devices->findData(active) < 0) {
            ++streamGeneration;
            pendingDevice.clear();
            connectedDevice.clear();
            viewport->disconnectStream();
            engine->request("/stream/stop", "POST");
            engine->request("/rn/action", "POST", {{"action", "logcat_stop"}});
            connection->setText(tr("Device went offline. Refresh and reconnect."));
            deviceStatus->setText(tr("Android disconnected"));
        }
        if (manual) statusBar()->showMessage(tr("%1 online Android device(s)").arg(online.size()), 3000);
    }, [this] { deviceQuery = false; });
}

void MainWindow::connectDevice() {
    const auto target = serial();
    if (target.isEmpty()) { refreshDevices(true); return; }
    if (!pendingDevice.isEmpty()) return;
    pendingDevice = target;
    connectedDevice.clear();
    viewport->disconnectStream();
    connection->setText(tr("Connecting to %1…").arg(target));
    const auto generation = ++streamGeneration;
    engine->request("/stream/start", "POST", {{"serial", target}}, [this, target, generation](const QJsonValue &reply) {
        if (generation != streamGeneration) return;
        pendingDevice.clear();
        connectedDevice = target;
        viewport->connectStream(quint16(reply.toObject().value("port").toInt()), engine->token());
        action("logcat");
    }, [this, generation] {
        if (generation != streamGeneration) return;
        pendingDevice.clear();
        connection->setText(tr("Could not connect. Refresh and try again."));
    });
}

void MainWindow::action(const QString &name, const QString &value, bool needsDevice) {
    const auto target = serial();
    if (needsDevice && target.isEmpty()) { statusBar()->showMessage(tr("Select an online Android device first."), 4000); return; }
    if (name == "run_android" || name == "doctor" || name == "prebuild_clean" || name == "clear_cache") consoles->setCurrentIndex(0);
    else if (name == "install_apk") consoles->setCurrentIndex(1);
    engine->request("/rn/action", "POST", {{"action", name}, {"value", value}, {"serial", target}},
        [this](const QJsonValue &reply) {
            const auto output = reply.toObject().value("output").toString();
            if (!output.isEmpty()) logLine(logcat, output, "info");
        });
}

void MainWindow::startTerminal() {
    if (terminalStarted || switching) return;
    engine->request("/terminal/start", "POST", {{"cols", 120}, {"rows", 24}}, [this](const QJsonValue &) {
        terminalStarted = true;
        terminalInput->setFocus();
    });
}

void MainWindow::appendLog(const QJsonObject &message) {
    const auto channel = message.value("channel").toString();
    if (channel == "terminal") {
        if (message.value("ended").toBool()) {
            terminalStarted = false;
            logLine(terminal, tr("Shell exited."), "info");
            return;
        }
        QByteArray bytes;
        for (const auto &byte : message.value("data").toArray()) bytes.append(char(byte.toInt()));
        static QStringDecoder decoder(QStringDecoder::Utf8);
        auto text = QString(decoder(bytes));
        text.remove(QRegularExpression(QStringLiteral("\\x1b(?:\\[[0-?]*[ -/]*[@-~]|\\][^\\x07]*(?:\\x07|\\x1b\\\\))")));
        text.replace("\r\n", "\n");
        text.remove('\r');
        if (text.isEmpty()) return;
        QTextCursor cursor(terminal->document());
        cursor.movePosition(QTextCursor::End);
        cursor.insertText(text);
        terminal->setTextCursor(cursor);
        return;
    }
    const auto text = message.value("text").toString();
    const auto level = message.value("level").toString();
    logLine(channel == "metro" ? metroLog : logcat, text, level);
    if (channel == "device" && level == "error" && !connectedDevice.isEmpty())
        connection->setText(text);
}

bool MainWindow::eventFilter(QObject *object, QEvent *event) {
    if (object == terminalInput && terminalStarted && event->type() == QEvent::KeyPress) {
        auto *key = static_cast<QKeyEvent *>(event);
        if (key->key() == Qt::Key_C && key->modifiers() == Qt::ControlModifier && !terminalInput->hasSelectedText()) {
            engine->request("/terminal/input", "POST", {{"data", QString(QChar(3))}});
            return true;
        }
    }
    return QMainWindow::eventFilter(object, event);
}
