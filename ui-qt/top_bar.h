#pragma once

#include <QWidget>

class QLabel;
class QPushButton;
class QToolButton;

class TopBar final : public QWidget {
    Q_OBJECT

public:
    explicit TopBar(QWidget *parent = nullptr);

    void setWorkspaceName(const QString &name);
    void setBranchName(const QString &branch);
    void setExpoSdk(const QString &sdkText);
    void setMetroRunning(bool running);
    void setMetroPending(bool pending);
    void setDeviceStatus(const QString &text, const QString &state);
    bool isMetroRunning() const { return m_metroRunning; }

signals:
    void openWorkspaceRequested();
    void launchpadRequested();
    void startMetroRequested();
    void stopMetroRequested();
    void resetCacheRequested();
    void runAndroidRequested();
    void prebuildRequested();
    void doctorRequested();
    void deepLinkRequested();
    void saveRequested();
    void closeTabRequested();

private:
    QPushButton *m_workspaceButton = nullptr;
    QLabel *m_branchPill = nullptr;
    QLabel *m_expoBadge = nullptr;
    QLabel *m_deviceBadge = nullptr;

    QPushButton *m_startMetroButton = nullptr;
    QPushButton *m_stopMetroButton = nullptr;
    QPushButton *m_runAndroidButton = nullptr;
    QToolButton *m_overflowButton = nullptr;

    bool m_metroRunning = false;
    bool m_metroPending = false;
};
