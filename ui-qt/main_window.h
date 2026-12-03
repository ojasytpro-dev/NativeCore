#pragma once

#include "engine.h"
#include <QMainWindow>
#include <QSet>
#include <functional>

class DeviceViewport;
class Editor;
class QFileSystemModel;
class QComboBox;
class QLabel;
class QLineEdit;
class QPlainTextEdit;
class QTabWidget;
class QTreeView;
class QTreeWidget;
class QTreeWidgetItem;

class MainWindow final : public QMainWindow {
    Q_OBJECT
public:
    MainWindow();

protected:
    void closeEvent(QCloseEvent *event) override;
    bool eventFilter(QObject *object, QEvent *event) override;

private:
    void chooseWorkspace();
    void openFile(const QString &path);
    void save(Editor *editor);
    bool canDiscard(const QString &text);
    void addRoutes(const QJsonArray &routes, QTreeWidgetItem *parent = nullptr);
    void launchRoute(QTreeWidgetItem *item);
    void refreshDevices(bool manual = false);
    void connectDevice();
    void action(const QString &name, const QString &value = {}, bool needsDevice = true);
    void appendLog(const QJsonObject &message);
    void startTerminal();
    QString serial() const;

    EngineClient *engine;
    QFileSystemModel *files;
    QTreeView *tree;
    QTreeWidget *routes;
    QTabWidget *editors;
    QTabWidget *consoles;
    QComboBox *devices;
    DeviceViewport *viewport;
    QLabel *connection;
    QLabel *branch;
    QLabel *metro;
    QLabel *cursor;
    QLabel *deviceStatus;
    QPlainTextEdit *metroLog;
    QPlainTextEdit *logcat;
    QPlainTextEdit *terminal;
    QLineEdit *terminalInput;
    QString workspace;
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
