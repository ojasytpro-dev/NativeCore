#include "top_bar.h"

#include <QAction>
#include <QFont>
#include <QHBoxLayout>
#include <QIcon>
#include <QKeySequence>
#include <QLabel>
#include <QMenu>
#include <QPainter>
#include <QPixmap>
#include <QPushButton>
#include <QStyle>
#include <QToolButton>

namespace {
QIcon createMoreDotsIcon() {
    QPixmap pixmap(16, 16);
    pixmap.fill(Qt::transparent);

    QPainter painter(&pixmap);
    painter.setRenderHint(QPainter::Antialiasing, true);
    painter.setPen(Qt::NoPen);
    painter.setBrush(QColor(QStringLiteral("#AAB2BA")));

    constexpr qreal radius = 1.4;
    painter.drawEllipse(QPointF(3.5, 8.0), radius, radius);
    painter.drawEllipse(QPointF(8.0, 8.0), radius, radius);
    painter.drawEllipse(QPointF(12.5, 8.0), radius, radius);

    return QIcon(pixmap);
}

void repolish(QWidget *widget) {
    if (!widget) return;
    widget->style()->unpolish(widget);
    widget->style()->polish(widget);
    widget->update();
}
} // namespace

TopBar::TopBar(QWidget *parent) : QWidget(parent) {
    setObjectName(QStringLiteral("topBar"));
    setAttribute(Qt::WA_StyledBackground, true);
    setFixedHeight(38);

    auto *rootLayout = new QHBoxLayout(this);
    rootLayout->setContentsMargins(8, 5, 8, 5);
    rootLayout->setSpacing(6);

    // Left: NativeCore icon + project selector pill + Git branch pill + Expo SDK badge
    auto *leftGroup = new QWidget(this);
    auto *leftLayout = new QHBoxLayout(leftGroup);
    leftLayout->setContentsMargins(0, 0, 0, 0);
    leftLayout->setSpacing(6);

    auto *brandBadge = new QWidget(leftGroup);
    brandBadge->setObjectName(QStringLiteral("brandBadge"));
    auto *brandLayout = new QHBoxLayout(brandBadge);
    brandLayout->setContentsMargins(0, 0, 2, 0);
    brandLayout->setSpacing(6);

    auto *brandIcon = new QLabel(brandBadge);
    brandIcon->setPixmap(QIcon(QStringLiteral(":/icons/nativecore.svg")).pixmap(18, 18));
    brandIcon->setFixedSize(18, 18);
    brandLayout->addWidget(brandIcon);

    auto *brandLabel = new QLabel(tr("NativeCore"), brandBadge);
    brandLabel->setObjectName(QStringLiteral("brandLabel"));
    QFont brandFont = brandLabel->font();
    brandFont.setWeight(QFont::Bold);
    brandFont.setPixelSize(13);
    brandLabel->setFont(brandFont);
    brandLayout->addWidget(brandLabel);

    leftLayout->addWidget(brandBadge);

    m_workspaceButton = new QPushButton(QIcon(QStringLiteral(":/icons/folder.svg")), tr("Open Workspace"), leftGroup);
    m_workspaceButton->setObjectName(QStringLiteral("workspacePill"));
    m_workspaceButton->setIconSize(QSize(14, 14));
    m_workspaceButton->setCursor(Qt::PointingHandCursor);
    m_workspaceButton->setFixedHeight(24);
    m_workspaceButton->setFocusPolicy(Qt::StrongFocus);
    m_workspaceButton->setToolTip(tr("Project Selector"));

    auto *projectMenu = new QMenu(m_workspaceButton);
    auto *switchProjectAction = projectMenu->addAction(QIcon(QStringLiteral(":/icons/folder-open.svg")), tr("Switch Project…"));
    connect(switchProjectAction, &QAction::triggered, this, &TopBar::openWorkspaceRequested);

    auto *backToLaunchpadAction = projectMenu->addAction(QIcon(QStringLiteral(":/icons/nativecore.svg")), tr("Back to Launchpad"));
    connect(backToLaunchpadAction, &QAction::triggered, this, &TopBar::launchpadRequested);

    m_workspaceButton->setMenu(projectMenu);
    leftLayout->addWidget(m_workspaceButton);

    m_branchPill = new QLabel(leftGroup);
    m_branchPill->setObjectName(QStringLiteral("headerBranchPill"));
    m_branchPill->hide();
    leftLayout->addWidget(m_branchPill);

    m_expoBadge = new QLabel(leftGroup);
    m_expoBadge->setObjectName(QStringLiteral("expoBadge"));
    m_expoBadge->hide();
    leftLayout->addWidget(m_expoBadge);

    rootLayout->addWidget(leftGroup);
    rootLayout->addStretch(1);

    // Right: Compact React Native action pills + overflow menu
    auto *rightGroup = new QWidget(this);
    auto *rightLayout = new QHBoxLayout(rightGroup);
    rightLayout->setContentsMargins(0, 0, 0, 0);
    rightLayout->setSpacing(6);

    m_deviceBadge = new QLabel(tr("Device offline"), rightGroup);
    m_deviceBadge->setObjectName(QStringLiteral("headerDeviceBadge"));
    m_deviceBadge->setProperty("state", QStringLiteral("idle"));
    rightLayout->addWidget(m_deviceBadge);

    const auto makeActionPill = [rightGroup](const QString &iconPath, const QString &text,
                                             const QString &objectName, const QString &accent) {
        auto *button = new QPushButton(QIcon(iconPath), text, rightGroup);
        button->setObjectName(objectName);
        button->setProperty("accent", accent);
        button->setIconSize(QSize(13, 13));
        button->setCursor(Qt::PointingHandCursor);
        button->setFixedHeight(24);
        button->setFocusPolicy(Qt::StrongFocus);
        return button;
    };

    m_startMetroButton = makeActionPill(QStringLiteral(":/icons/play.svg"), tr("Start Metro"),
                                        QStringLiteral("metroStartButton"), QStringLiteral("success"));
    m_startMetroButton->setCheckable(true);
    m_startMetroButton->setChecked(false);
    m_startMetroButton->setProperty("running", false);
    m_startMetroButton->setProperty("active", false);
    m_startMetroButton->setToolTip(tr("Start Metro Bundler"));
    connect(m_startMetroButton, &QPushButton::clicked, this, [this] {
        m_startMetroButton->setChecked(m_metroRunning);
        emit startMetroRequested();
    });
    rightLayout->addWidget(m_startMetroButton);

    m_stopMetroButton = makeActionPill(QStringLiteral(":/icons/stop.svg"), tr("Stop Metro"),
                                       QStringLiteral("metroStopButton"), QStringLiteral("neutral"));
    m_stopMetroButton->setEnabled(false);
    m_stopMetroButton->setToolTip(tr("Stop Metro Bundler"));
    connect(m_stopMetroButton, &QPushButton::clicked, this, &TopBar::stopMetroRequested);
    rightLayout->addWidget(m_stopMetroButton);

    m_runAndroidButton = makeActionPill(QStringLiteral(":/icons/android.svg"), tr("Run Android"),
                                        QStringLiteral("primaryButton"), QStringLiteral("primary"));
    m_runAndroidButton->setToolTip(tr("Build and Run on Android"));
    connect(m_runAndroidButton, &QPushButton::clicked, this, &TopBar::runAndroidRequested);
    rightLayout->addWidget(m_runAndroidButton);

    m_overflowButton = new QToolButton(rightGroup);
    m_overflowButton->setObjectName(QStringLiteral("iconButton"));
    m_overflowButton->setIcon(createMoreDotsIcon());
    m_overflowButton->setIconSize(QSize(16, 16));
    m_overflowButton->setFixedSize(24, 24);
    m_overflowButton->setPopupMode(QToolButton::InstantPopup);
    m_overflowButton->setArrowType(Qt::NoArrow);
    m_overflowButton->setCursor(Qt::PointingHandCursor);
    m_overflowButton->setFocusPolicy(Qt::NoFocus);
    m_overflowButton->setToolTip(tr("More Expo & Workspace Actions"));

    auto *menu = new QMenu(m_overflowButton);

    auto *resetCacheAction = menu->addAction(QIcon(QStringLiteral(":/icons/refresh.svg")), tr("Reset Cache (--clear)"));
    connect(resetCacheAction, &QAction::triggered, this, &TopBar::resetCacheRequested);

    auto *doctorAction = menu->addAction(QIcon(QStringLiteral(":/icons/stethoscope.svg")), tr("Expo Doctor"));
    connect(doctorAction, &QAction::triggered, this, &TopBar::doctorRequested);

    auto *prebuildAction = menu->addAction(QIcon(QStringLiteral(":/icons/package.svg")), tr("Clean Prebuild…"));
    connect(prebuildAction, &QAction::triggered, this, &TopBar::prebuildRequested);

    auto *deepLinkAction = menu->addAction(QIcon(QStringLiteral(":/icons/link.svg")), tr("Open Deep Link…"));
    connect(deepLinkAction, &QAction::triggered, this, &TopBar::deepLinkRequested);

    menu->addSeparator();

    auto *saveAction = menu->addAction(QIcon(QStringLiteral(":/icons/save.svg")), tr("Save"));
    saveAction->setShortcut(QKeySequence::Save);
    connect(saveAction, &QAction::triggered, this, &TopBar::saveRequested);

    auto *closeTabAction = menu->addAction(QIcon(QStringLiteral(":/icons/close.svg")), tr("Close Tab"));
    closeTabAction->setShortcut(QKeySequence::Close);
    connect(closeTabAction, &QAction::triggered, this, &TopBar::closeTabRequested);

    menu->addSeparator();

    auto *launchpadAction = menu->addAction(QIcon(QStringLiteral(":/icons/nativecore.svg")), tr("Return to Launchpad"));
    connect(launchpadAction, &QAction::triggered, this, &TopBar::launchpadRequested);

    m_overflowButton->setMenu(menu);
    rightLayout->addWidget(m_overflowButton);

    rootLayout->addWidget(rightGroup);
}

void TopBar::setWorkspaceName(const QString &name) {
    const QString trimmed = name.trimmed();
    if (trimmed.isEmpty()) {
        m_workspaceButton->setText(tr("Open Workspace"));
        m_workspaceButton->setToolTip(tr("Project Selector"));
        return;
    }
    m_workspaceButton->setText(trimmed);
    m_workspaceButton->setToolTip(tr("Project: %1").arg(trimmed));
}

void TopBar::setBranchName(const QString &branch) {
    const QString trimmed = branch.trimmed();
    if (trimmed.isEmpty()) {
        m_branchPill->clear();
        m_branchPill->hide();
        return;
    }
    m_branchPill->setText(QStringLiteral("%1 %2").arg(QString::fromUtf8("\xE2\x8E\x87"), trimmed));
    m_branchPill->show();
}

void TopBar::setExpoSdk(const QString &sdkText) {
    const QString trimmed = sdkText.trimmed();
    if (trimmed.isEmpty()) {
        m_expoBadge->clear();
        m_expoBadge->hide();
        return;
    }
    m_expoBadge->setText(trimmed);
    m_expoBadge->show();
}

void TopBar::setMetroRunning(bool running) {
    m_metroRunning = running;
    m_startMetroButton->setEnabled(!running && !m_metroPending);
    m_startMetroButton->setChecked(running);
    m_startMetroButton->setProperty("running", running);
    m_startMetroButton->setProperty("active", running);
    m_startMetroButton->setIcon(QIcon(QStringLiteral(":/icons/play.svg")));
    m_startMetroButton->setText(running ? tr("Metro Live") : tr("Start Metro"));
    m_startMetroButton->setToolTip(running ? tr("Metro Bundler is running") : tr("Start Metro Bundler"));
    m_stopMetroButton->setEnabled(running && !m_metroPending);
    repolish(m_startMetroButton);
    repolish(m_stopMetroButton);
}

void TopBar::setMetroPending(bool pending) {
    m_metroPending = pending;
    setMetroRunning(m_metroRunning);
}

void TopBar::setDeviceStatus(const QString &text, const QString &state) {
    m_deviceBadge->setText(text);
    m_deviceBadge->setProperty("state", state);
    repolish(m_deviceBadge);
}
