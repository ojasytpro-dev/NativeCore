#pragma once

#include "engine.h"

#include <QMainWindow>
#include <QSet>
#include <QStringList>
#include <memory>

class BottomPanel;
class DeviceStage;
class DeviceViewport;
class Editor;
class EditorWorkspace;
class FileIconProvider;
class WelcomeWidget;
class QFileSystemModel;
class QFrame;
class QLabel;
class QSplitter;
class QStackedWidget;
class QTabWidget;
class QToolButton;
class QTreeView;
class QWidget;
class RouteMapWidget;
class TopBar;

class MainWindow final : public QMainWindow {
    Q_OBJECT
public:
    MainWindow();
    ~MainWindow() override;

    void openWorkspacePath(const QString &path);

protected:
    void closeEvent(QCloseEvent *event) override;

private:
    void chooseWorkspace();
    void closeWorkspace();
    void createExpoProject();
    void cloneRepository();
    void runWelcomeCommand(const QString &program, const QStringList &args,
                           const QString &parentDir, const QString &projectDir,
                           const QString &label);
    void openFile(const QString &path);
    void save(Editor *editor);
    bool canDiscard(const QString &text);
    void launchRoute(const QString &routePath, bool dynamic);
    void refreshDevices(bool manual = false, bool autoConnect = false);
    void connectDevice();
    void disconnectDevice();
    void action(const QString &name, const QString &value = {}, bool needsDevice = true);
    void appendLog(const QJsonObject &message);
    void startTerminal();
    void setMetroStatus(bool running);
    void showBottomPanelTab(int tabIndex);
    void syncLeftRailButtons();
    void updateProjectMetadata(const QString &workspacePath, bool isExpo);
    void updateStatusBreadcrumb();
    void handleViewportStatus(const QString &status);
    QString serial() const;

    EngineClient *engine = nullptr;
    QStackedWidget *rootStack = nullptr;
    WelcomeWidget *launchpad = nullptr;
    QWidget *ideView = nullptr;
    TopBar *topBar = nullptr;

    QFrame *leftCard = nullptr;
    QFrame *centerCard = nullptr;
    QFrame *rightCard = nullptr;
    QFrame *bottomCard = nullptr;
    QSplitter *mainSplitter = nullptr;
    QSplitter *topSplitter = nullptr;

    QToolButton *explorerRailBtn = nullptr;
    QToolButton *routesRailBtn = nullptr;
    QToolButton *bottomRailBtn = nullptr;
    QToolButton *deviceRailBtn = nullptr;

    QLabel *leftCardTitle = nullptr;
    QLabel *leftProjectPathLabel = nullptr;
    QTabWidget *leftTabs = nullptr;
    QFileSystemModel *files = nullptr;
    std::unique_ptr<FileIconProvider> fileIconProvider;
    QTreeView *tree = nullptr;
    RouteMapWidget *routeMap = nullptr;
    EditorWorkspace *editorWorkspace = nullptr;
    DeviceStage *deviceStage = nullptr;
    DeviceViewport *viewport = nullptr;
    BottomPanel *bottomPanel = nullptr;

    QLabel *statusBreadcrumb = nullptr;
    QLabel *branch = nullptr;
    QLabel *metro = nullptr;
    QLabel *cursor = nullptr;
    QLabel *deviceStatus = nullptr;

    QString workspace;
    QString pendingWorkspace;
    QString expoScheme;
    QString connectedDevice;
    QString pendingDevice;
    QSet<QString> opening;
    quint64 workspaceGeneration = 0;
    quint64 streamGeneration = 0;
    bool switching = false;
    bool deviceQuery = false;
    bool terminalStarted = false;
};
