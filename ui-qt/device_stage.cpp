#include "device_stage.h"
#include "device.h"

#include <QComboBox>
#include <QDragEnterEvent>
#include <QDragMoveEvent>
#include <QDropEvent>
#include <QFrame>
#include <QHBoxLayout>
#include <QIcon>
#include <QJsonObject>
#include <QLabel>
#include <QMimeData>
#include <QPushButton>
#include <QResizeEvent>
#include <QSignalBlocker>
#include <QStackedWidget>
#include <QStyle>
#include <QToolButton>
#include <QUrl>
#include <QVBoxLayout>
#include <QtGlobal>

namespace {

constexpr double kPhoneAspectRatio = 9.0 / 18.5;
constexpr int kMaxPhoneWidth = 380;

QString firstApkPath(const QMimeData *mime) {
    if (!mime || !mime->hasUrls()) return {};
    for (const QUrl &url : mime->urls()) {
        if (!url.isLocalFile()) continue;
        const QString local = url.toLocalFile();
        if (local.endsWith(QStringLiteral(".apk"), Qt::CaseInsensitive)) return local;
    }
    return {};
}

void repolish(QWidget *widget) {
    if (!widget || !widget->style()) return;
    widget->style()->unpolish(widget);
    widget->style()->polish(widget);
    widget->update();
}

/**
 * @brief Centers a phone bezel child while preserving realistic smartphone proportions.
 */
class PhoneStageContainer final : public QWidget {
public:
    explicit PhoneStageContainer(QFrame *bezel, QWidget *parent = nullptr)
        : QWidget(parent), m_bezel(bezel) {
        m_bezel->setParent(this);
        setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Expanding);
        setMinimumSize(210, 260);
    }

    QSize sizeHint() const override { return {300, 560}; }

protected:
    void resizeEvent(QResizeEvent *event) override {
        QWidget::resizeEvent(event);
        updateBezelGeometry();
    }

private:
    void updateBezelGeometry() {
        if (!m_bezel) return;
        const QRect bounds = contentsRect();
        const int availW = qMax(0, bounds.width() - 16);
        const int availH = qMax(0, bounds.height() - 8);
        if (availW <= 0 || availH <= 0) return;

        const int maxW = qMin(availW, kMaxPhoneWidth);
        int h = availH;
        int w = qRound(h * kPhoneAspectRatio);
        if (w > maxW) {
            w = maxW;
            h = qRound(w / kPhoneAspectRatio);
        }

        const QSize minBezel = m_bezel->minimumSizeHint();
        w = qBound(qMin(availW, minBezel.width()), w, availW);
        h = qBound(qMin(availH, minBezel.height()), h, availH);

        const int x = bounds.x() + (bounds.width() - w) / 2;
        const int y = bounds.y() + (bounds.height() - h) / 2;
        m_bezel->setGeometry(x, y, w, h);
    }

    QFrame *m_bezel = nullptr;
};

QToolButton *makeHardwareToolButton(const QString &iconPath, const QString &tooltip, QWidget *parent,
                                    bool checkable = false) {
    auto *btn = new QToolButton(parent);
    btn->setObjectName(QStringLiteral("hardwareToolBtn"));
    btn->setFixedSize(26, 26);
    btn->setIcon(QIcon(iconPath));
    btn->setIconSize(QSize(15, 15));
    btn->setToolButtonStyle(Qt::ToolButtonIconOnly);
    btn->setAutoRaise(true);
    btn->setCheckable(checkable);
    btn->setToolTip(tooltip);
    btn->setCursor(Qt::PointingHandCursor);
    return btn;
}

} // namespace

DeviceStage::DeviceStage(QWidget *parent) : QWidget(parent) {
    setObjectName(QStringLiteral("deviceStage"));
    setAcceptDrops(true);

    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->setSpacing(0);

    // Device card header.
    m_cardHeader = new QFrame(this);
    m_cardHeader->setObjectName(QStringLiteral("cardHeader"));
    auto *cardHeaderLayout = new QHBoxLayout(m_cardHeader);
    cardHeaderLayout->setContentsMargins(12, 0, 12, 0);
    cardHeaderLayout->setSpacing(6);
    m_cardHeader->setFixedHeight(34);

    auto *cardTitle = new QLabel(tr("Running Devices"), m_cardHeader);
    cardTitle->setObjectName(QStringLiteral("cardTitle"));
    cardHeaderLayout->addWidget(cardTitle);
    cardHeaderLayout->addStretch();
    rootLayout->addWidget(m_cardHeader);

    auto *bodyLayout = new QVBoxLayout;
    bodyLayout->setContentsMargins(8, 6, 8, 6);
    bodyLayout->setSpacing(5);
    rootLayout->addLayout(bodyLayout, 1);

    // 1. Device Header Bar
    auto *headerLayout = new QHBoxLayout;
    headerLayout->setContentsMargins(0, 0, 0, 0);
    headerLayout->setSpacing(6);

    m_deviceSelector = new QComboBox(this);
    m_deviceSelector->setObjectName(QStringLiteral("deviceSelector"));
    m_deviceSelector->setFixedHeight(26);
    m_deviceSelector->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);
    m_deviceSelector->setMinimumContentsLength(12);
    m_deviceSelector->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Fixed);
    m_deviceSelector->addItem(tr("No online Android devices"));
    headerLayout->addWidget(m_deviceSelector, 1);

    m_refreshButton = new QToolButton(this);
    m_refreshButton->setObjectName(QStringLiteral("iconButton"));
    m_refreshButton->setFixedSize(26, 26);
    m_refreshButton->setIcon(QIcon(QStringLiteral(":/icons/refresh.svg")));
    m_refreshButton->setIconSize(QSize(16, 16));
    m_refreshButton->setToolTip(tr("Refresh Android devices"));
    m_refreshButton->setCursor(Qt::PointingHandCursor);
    headerLayout->addWidget(m_refreshButton);

    m_connectButton = new QPushButton(tr("Connect"), this);
    m_connectButton->setFixedHeight(26);
    m_connectButton->setCursor(Qt::PointingHandCursor);
    headerLayout->addWidget(m_connectButton);

    bodyLayout->addLayout(headerLayout);

    // 2. Compact Hardware Icon Toolbar directly above phone bezel
    m_hardwareIconBar = new QFrame(this);
    m_hardwareIconBar->setObjectName(QStringLiteral("hardwareIconBar"));
    auto *iconBarLayout = new QHBoxLayout(m_hardwareIconBar);
    iconBarLayout->setContentsMargins(4, 2, 4, 2);
    iconBarLayout->setSpacing(4);
    iconBarLayout->addStretch();

    m_devMenuButton = makeHardwareToolButton(QStringLiteral(":/icons/dev-menu.svg"),
        tr("Dev Menu — Open React Native developer menu"), m_hardwareIconBar);
    m_themeButton = makeHardwareToolButton(QStringLiteral(":/icons/moon.svg"),
        tr("Switch device to Dark theme"), m_hardwareIconBar, true);
    m_rotateButton = makeHardwareToolButton(QStringLiteral(":/icons/rotate.svg"),
        tr("Rotate device orientation"), m_hardwareIconBar);
    m_screenshotButton = makeHardwareToolButton(QStringLiteral(":/icons/screenshot.svg"),
        tr("Screenshot — Capture PNG screenshot"), m_hardwareIconBar);
    m_installApkButton = makeHardwareToolButton(QStringLiteral(":/icons/apk.svg"),
        tr("Install APK (or drop .apk onto stage)"), m_hardwareIconBar);

    iconBarLayout->addWidget(m_devMenuButton);
    iconBarLayout->addWidget(m_themeButton);
    iconBarLayout->addWidget(m_rotateButton);
    iconBarLayout->addWidget(m_screenshotButton);
    iconBarLayout->addWidget(m_installApkButton);
    iconBarLayout->addStretch();

    bodyLayout->addWidget(m_hardwareIconBar);

    // The offline state uses the full panel; the bezel appears only for a live stream.
    m_screenStack = new QStackedWidget(this);
    m_screenStack->setContentsMargins(0, 0, 0, 0);

    m_phoneBezel = new QFrame(this);
    m_phoneBezel->setObjectName(QStringLiteral("phoneBezel"));

    auto *bezelLayout = new QVBoxLayout(m_phoneBezel);
    bezelLayout->setContentsMargins(10, 10, 10, 14);
    bezelLayout->setSpacing(8);

    // Top camera punch-hole dot centered in top bezel
    auto *topHardwareRow = new QHBoxLayout;
    topHardwareRow->setContentsMargins(0, 2, 0, 2);
    topHardwareRow->addStretch();

    auto *cameraDot = new QFrame(m_phoneBezel);
    cameraDot->setObjectName(QStringLiteral("phoneCameraDot"));
    cameraDot->setFixedSize(10, 10);
    topHardwareRow->addWidget(cameraDot, 0, Qt::AlignCenter);

    topHardwareRow->addStretch();
    bezelLayout->addLayout(topHardwareRow);

    // Page 0: actionable offline state
    m_emptyStatePage = new QFrame(m_screenStack);
    m_emptyStatePage->setObjectName(QStringLiteral("deviceEmptyState"));
    auto *emptyLayout = new QVBoxLayout(m_emptyStatePage);
    emptyLayout->setContentsMargins(18, 16, 18, 16);
    emptyLayout->setSpacing(10);
    emptyLayout->addStretch();

    auto *illustration = new QLabel(m_emptyStatePage);
    illustration->setAlignment(Qt::AlignCenter);
    illustration->setPixmap(QIcon(QStringLiteral(":/icons/phone-empty.svg")).pixmap(36, 54));
    emptyLayout->addWidget(illustration, 0, Qt::AlignHCenter);

    m_emptyTitle = new QLabel(tr("No device connected"), m_emptyStatePage);
    m_emptyTitle->setObjectName(QStringLiteral("deviceEmptyTitle"));
    m_emptyTitle->setAlignment(Qt::AlignCenter);
    m_emptyTitle->setWordWrap(true);
    QFont titleFont = m_emptyTitle->font();
    titleFont.setWeight(QFont::DemiBold);
    titleFont.setPointSizeF(qMax(10.0, titleFont.pointSizeF() + 1.0));
    m_emptyTitle->setFont(titleFont);
    emptyLayout->addWidget(m_emptyTitle);

    m_emptyHint = new QLabel(tr("Start an emulator or connect an Android device, then refresh."), m_emptyStatePage);
    m_emptyHint->setObjectName(QStringLiteral("deviceEmptyHint"));
    m_emptyHint->setAlignment(Qt::AlignCenter);
    m_emptyHint->setWordWrap(true);
    emptyLayout->addWidget(m_emptyHint);

    emptyLayout->addSpacing(4);

    m_emptyCtaButton = new QPushButton(QIcon(QStringLiteral(":/icons/refresh.svg")),
        tr("Find devices"), m_emptyStatePage);
    m_emptyCtaButton->setObjectName(QStringLiteral("secondaryButton"));
    m_emptyCtaButton->setCursor(Qt::PointingHandCursor);
    emptyLayout->addWidget(m_emptyCtaButton, 0, Qt::AlignHCenter);

    emptyLayout->addStretch();
    m_screenStack->addWidget(m_emptyStatePage);

    // Page 1: live device viewport in the phone frame
    m_viewport = new DeviceViewport(m_phoneBezel);
    m_viewport->setAcceptDrops(false);
    bezelLayout->addWidget(m_viewport, 1);

    auto *stageContainer = new PhoneStageContainer(m_phoneBezel, m_screenStack);
    m_screenStack->addWidget(stageContainer);
    bodyLayout->addWidget(m_screenStack, 1);

    // 5. Compact telemetry/status footer label
    m_connectionLabel = new QLabel(tr("Select an online device and press Connect."), this);
    m_connectionLabel->setObjectName(QStringLiteral("deviceConnectionLabel"));
    m_connectionLabel->setAlignment(Qt::AlignCenter);
    m_connectionLabel->setWordWrap(true);
    bodyLayout->addWidget(m_connectionLabel);

    // Signal wiring
    connect(m_refreshButton, &QToolButton::clicked, this, &DeviceStage::refreshRequested);
    connect(m_connectButton, &QPushButton::clicked, this, [this] {
        emit connectToggled(!m_connected && !m_connecting);
    });
    connect(m_emptyCtaButton, &QPushButton::clicked, this, &DeviceStage::refreshRequested);
    connect(m_deviceSelector, &QComboBox::activated, this, [this](int) {
        emit deviceSelected();
    });

    connect(m_devMenuButton, &QToolButton::clicked, this, [this] {
        emit actionRequested(QStringLiteral("dev_menu"));
    });
    connect(m_themeButton, &QToolButton::clicked, this, [this] {
        setDarkMode(!m_darkMode);
        emit actionRequested(m_darkMode ? QStringLiteral("dark") : QStringLiteral("light"));
    });
    connect(m_rotateButton, &QToolButton::clicked, this, [this] {
        emit actionRequested(QStringLiteral("rotate"));
    });
    connect(m_screenshotButton, &QToolButton::clicked, this, &DeviceStage::screenshotRequested);
    connect(m_installApkButton, &QToolButton::clicked, this, [this] {
        emit installApkRequested(QString());
    });


    updateThemeButton();
    updateStageState();
}

QComboBox *DeviceStage::comboBox() const { return m_deviceSelector; }

DeviceViewport *DeviceStage::deviceViewport() const { return m_viewport; }

void DeviceStage::setDevices(const QJsonArray &devices) {
    QList<QPair<QString, QString>> entries;
    entries.reserve(devices.size());
    for (const QJsonValue &entry : devices) {
        const QJsonObject obj = entry.toObject();
        const QString id = obj.value(QStringLiteral("id")).toString();
        const QString name = obj.value(QStringLiteral("name")).toString();
        if (!id.isEmpty()) entries.append({name.isEmpty() ? id : name, id});
    }
    setDevices(entries);
}

void DeviceStage::setDevices(const QList<QPair<QString, QString>> &devices) {
    const QString previous = selectedSerial();
    const QSignalBlocker blocker(m_deviceSelector);
    m_deviceSelector->clear();
    for (const auto &entry : devices) {
        m_deviceSelector->addItem(entry.first, entry.second);
    }
    if (m_deviceSelector->count() == 0) {
        m_deviceSelector->addItem(tr("No online Android devices"));
    }
    if (!previous.isEmpty()) {
        if (const int index = m_deviceSelector->findData(previous); index >= 0) {
            m_deviceSelector->setCurrentIndex(index);
        }
    }
    updateStageState();
}

QString DeviceStage::selectedSerial() const {
    return m_deviceSelector ? m_deviceSelector->currentData().toString() : QString();
}

void DeviceStage::setConnected(bool connected) {
    m_connected = connected;
    if (connected) {
        m_connecting = false;
    } else {
        m_connecting = false;
        m_streamActive = false;
    }
    updateStageState();
}

void DeviceStage::setStreamActive(bool active) {
    m_streamActive = active;
    updateStageState();
}

void DeviceStage::setConnectedState(bool connected, bool connecting) {
    m_connected = connected;
    m_connecting = connecting;
    if (!connected) m_streamActive = false;
    updateStageState();
}

void DeviceStage::setConnectionText(const QString &text) {
    if (!m_connectionLabel) return;
    m_connectionLabel->setText(text);
    m_connectionLabel->setToolTip(text);
    if (m_emptyHint && !text.isEmpty()) m_emptyHint->setText(text);
}

void DeviceStage::setDarkMode(bool dark) {
    if (m_darkMode == dark) return;
    m_darkMode = dark;
    updateThemeButton();
}

bool DeviceStage::isDarkMode() const { return m_darkMode; }

void DeviceStage::setHeaderVisible(bool visible) {
    if (m_cardHeader) m_cardHeader->setVisible(visible);
}

void DeviceStage::dragEnterEvent(QDragEnterEvent *event) {
    if (!firstApkPath(event->mimeData()).isEmpty()) {
        event->acceptProposedAction();
        return;
    }
    event->ignore();
}

void DeviceStage::dragMoveEvent(QDragMoveEvent *event) {
    if (!firstApkPath(event->mimeData()).isEmpty()) {
        event->acceptProposedAction();
        return;
    }
    event->ignore();
}

void DeviceStage::dropEvent(QDropEvent *event) {
    const QString apkPath = firstApkPath(event->mimeData());
    if (apkPath.isEmpty()) {
        event->ignore();
        return;
    }
    event->acceptProposedAction();
    emit installApkFileRequested(apkPath);
    emit installApkRequested(apkPath);
}

void DeviceStage::updateStageState() {
    const bool showViewport = m_streamActive;
    if (m_screenStack) {
        m_screenStack->setCurrentIndex(showViewport ? 1 : 0);
    }
    if (m_emptyTitle) {
        m_emptyTitle->setText(m_connecting ? tr("Connecting to device") : tr("No device connected"));
    }
    if (m_hardwareIconBar) m_hardwareIconBar->setVisible(m_streamActive);
    if (m_connectionLabel) m_connectionLabel->setVisible(showViewport);
    updateConnectButton();
}

void DeviceStage::updateConnectButton() {
    const bool active = m_connected || m_connecting;
    const bool selected = !selectedSerial().isEmpty();
    m_connectButton->setText(active ? tr("Disconnect") : tr("Connect"));
    m_connectButton->setObjectName(QStringLiteral("secondaryButton"));
    m_connectButton->setProperty("accent", QStringLiteral("neutral"));
    m_connectButton->setEnabled(active || selected);
    m_connectButton->setToolTip(m_connecting ? tr("Cancel the pending video connection")
        : active ? tr("Disconnect the Android video stream") : tr("Connect to the selected Android device"));
    m_emptyCtaButton->setEnabled(!active);
    m_devMenuButton->setEnabled(selected);
    m_themeButton->setEnabled(selected);
    m_rotateButton->setEnabled(selected);
    m_installApkButton->setEnabled(selected);
    m_screenshotButton->setEnabled(m_streamActive);
    repolish(m_connectButton);
}

void DeviceStage::updateThemeButton() {
    if (!m_themeButton) return;
    const QSignalBlocker blocker(m_themeButton);
    m_themeButton->setChecked(m_darkMode);
    if (m_darkMode) {
        m_themeButton->setIcon(QIcon(QStringLiteral(":/icons/sun.svg")));
        m_themeButton->setToolTip(tr("Switch device to Light theme"));
    } else {
        m_themeButton->setIcon(QIcon(QStringLiteral(":/icons/moon.svg")));
        m_themeButton->setToolTip(tr("Switch device to Dark theme"));
    }
}
