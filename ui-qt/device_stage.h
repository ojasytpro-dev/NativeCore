#pragma once

#include <QJsonArray>
#include <QList>
#include <QPair>
#include <QWidget>

class DeviceViewport;
class QComboBox;
class QDragEnterEvent;
class QDragMoveEvent;
class QDropEvent;
class QFrame;
class QLabel;
class QPushButton;
class QStackedWidget;
class QToolButton;

/**
 * @brief Android device controls with a full-width offline state and a live phone viewport.
 */
class DeviceStage : public QWidget {
    Q_OBJECT
public:
    explicit DeviceStage(QWidget *parent = nullptr);

    QComboBox *comboBox() const;
    DeviceViewport *deviceViewport() const;

    void setDevices(const QJsonArray &devices);
    void setDevices(const QList<QPair<QString, QString>> &devices);
    QString selectedSerial() const;

    void setConnected(bool connected);
    void setStreamActive(bool active);
    void setConnectedState(bool connected, bool connecting = false);
    void setConnectionText(const QString &text);

    void setDarkMode(bool dark);
    bool isDarkMode() const;
    void setHeaderVisible(bool visible);

signals:
    void refreshRequested();
    void connectToggled(bool connect);
    void refreshAndConnectRequested();
    void deviceSelected();
    void actionRequested(const QString &action);
    void screenshotRequested();
    void installApkRequested(const QString &optionalPath = QString());
    void installApkFileRequested(const QString &filePath);

protected:
    void dragEnterEvent(QDragEnterEvent *event) override;
    void dragMoveEvent(QDragMoveEvent *event) override;
    void dropEvent(QDropEvent *event) override;

private:
    void updateStageState();
    void updateConnectButton();
    void updateThemeButton();

    QComboBox *m_deviceSelector = nullptr;
    QFrame *m_cardHeader = nullptr;
    QToolButton *m_refreshButton = nullptr;
    QPushButton *m_connectButton = nullptr;

    QFrame *m_hardwareIconBar = nullptr;
    QToolButton *m_devMenuButton = nullptr;
    QToolButton *m_themeButton = nullptr;
    QToolButton *m_rotateButton = nullptr;
    QToolButton *m_screenshotButton = nullptr;
    QToolButton *m_installApkButton = nullptr;

    QFrame *m_phoneBezel = nullptr;
    QStackedWidget *m_screenStack = nullptr;
    QFrame *m_emptyStatePage = nullptr;
    QLabel *m_emptyTitle = nullptr;
    QLabel *m_emptyHint = nullptr;
    QPushButton *m_emptyCtaButton = nullptr;
    DeviceViewport *m_viewport = nullptr;
    QLabel *m_connectionLabel = nullptr;

    bool m_connected = false;
    bool m_connecting = false;
    bool m_streamActive = false;
    bool m_darkMode = false;
};
