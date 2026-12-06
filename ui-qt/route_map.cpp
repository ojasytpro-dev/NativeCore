#include "route_map.h"

#include "file_icons.h"

#include <QApplication>
#include <QEasingCurve>
#include <QFont>
#include <QFontMetrics>
#include <QGraphicsOpacityEffect>
#include <QJsonObject>
#include <QKeyEvent>
#include <QLabel>
#include <QPainter>
#include <QPaintEvent>
#include <QPropertyAnimation>
#include <QResizeEvent>
#include <QShowEvent>
#include <QStyle>
#include <QStyleOptionViewItem>
#include <QStyledItemDelegate>
#include <QTimer>

namespace {

enum RouteDataRole {
    KindRole = Qt::UserRole,
    PathRole = Qt::UserRole + 1,
    FileRole = Qt::UserRole + 2,
    DynamicRole = Qt::UserRole + 3,
    NameRole = Qt::UserRole + 4,
    BadgeRole = Qt::UserRole + 5,
    BadgeKindRole = Qt::UserRole + 6,
};

enum class BadgeKind {
    None = 0,
    Layout = 1,
    Tabs = 2,
    Modal = 3,
    Dynamic = 4,
};

struct BadgePalette {
    QColor fill;
    QColor border;
    QColor text;
};

BadgePalette paletteForBadge(BadgeKind kind) {
    switch (kind) {
    case BadgeKind::Layout:
        return {QColor(139, 92, 246, 38), QColor(167, 139, 250, 96), QColor(196, 181, 253)};
    case BadgeKind::Tabs:
        return {QColor(59, 130, 246, 38), QColor(96, 165, 250, 96), QColor(147, 197, 253)};
    case BadgeKind::Modal:
        return {QColor(245, 158, 11, 38), QColor(251, 191, 36, 96), QColor(252, 211, 77)};
    case BadgeKind::Dynamic:
        return {QColor(16, 185, 129, 38), QColor(52, 211, 153, 96), QColor(110, 231, 183)};
    case BadgeKind::None:
        break;
    }
    return {};
}

QFont monospaceFont(int pixelSize) {
    QFont font(QStringLiteral("JetBrains Mono"));
    font.setFamilies({
        QStringLiteral("JetBrains Mono"),
        QStringLiteral("Cascadia Code"),
        QStringLiteral("Consolas"),
        QStringLiteral("monospace"),
    });
    font.setStyleHint(QFont::Monospace);
    font.setPixelSize(pixelSize);
    return font;
}

class RouteItemDelegate final : public QStyledItemDelegate {
public:
    using QStyledItemDelegate::QStyledItemDelegate;

    QSize sizeHint(const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        QSize hint = QStyledItemDelegate::sizeHint(option, index);
        hint.setHeight(28);
        return hint;
    }

    void paint(QPainter *painter, const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        QStyleOptionViewItem opt = option;
        initStyleOption(&opt, index);

        const QIcon itemIcon = opt.icon;
        const QString name = index.data(NameRole).toString();
        const QString routePath = index.data(PathRole).toString();
        const QString kind = index.data(KindRole).toString();
        const QString badgeText = index.data(BadgeRole).toString();
        const auto badgeKind = static_cast<BadgeKind>(index.data(BadgeKindRole).toInt());

        const QStyle *style = opt.widget ? opt.widget->style() : QApplication::style();
        opt.text.clear();
        opt.icon = QIcon();
        style->drawControl(QStyle::CE_ItemViewItem, &opt, painter, opt.widget);

        painter->save();
        painter->setRenderHint(QPainter::Antialiasing, true);
        painter->setRenderHint(QPainter::TextAntialiasing, true);

        const QRect rowRect = opt.rect;
        constexpr int leftPad = 4;
        constexpr int rightPad = 8;
        constexpr int iconSize = 16;

        const QRect iconRect(
            rowRect.left() + leftPad,
            rowRect.top() + (rowRect.height() - iconSize) / 2,
            iconSize,
            iconSize
        );
        if (!itemIcon.isNull()) {
            const QIcon::Mode mode = (opt.state & QStyle::State_Enabled)
                ? ((opt.state & QStyle::State_Selected) ? QIcon::Selected : QIcon::Normal)
                : QIcon::Disabled;
            const QIcon::State state = (opt.state & QStyle::State_Open) ? QIcon::On : QIcon::Off;
            itemIcon.paint(painter, iconRect, Qt::AlignCenter, mode, state);
        }

        int xLeft = iconRect.right() + 7;
        int xRight = rowRect.right() - rightPad;

        if (!badgeText.isEmpty() && badgeKind != BadgeKind::None) {
            QFont badgeFont = opt.font;
            badgeFont.setPixelSize(10);
            badgeFont.setWeight(QFont::DemiBold);
            const QFontMetrics badgeFm(badgeFont);

            const int pillW = badgeFm.horizontalAdvance(badgeText) + 12;
            constexpr int pillH = 18;
            if (xRight - xLeft > pillW + 32) {
                const QRect pillRect(
                    xRight - pillW,
                    rowRect.top() + (rowRect.height() - pillH) / 2,
                    pillW,
                    pillH
                );
                const BadgePalette palette = paletteForBadge(badgeKind);
                painter->setPen(QPen(palette.border, 1.0));
                painter->setBrush(palette.fill);
                painter->drawRoundedRect(QRectF(pillRect).adjusted(0.5, 0.5, -0.5, -0.5), 4.0, 4.0);

                painter->setFont(badgeFont);
                painter->setPen(palette.text);
                painter->drawText(pillRect, Qt::AlignCenter, badgeText);

                xRight = pillRect.left() - 6;
            }
        }

        const int avail = xRight - xLeft;
        if (avail > 8) {
            const bool selected = opt.state & QStyle::State_Selected;
            QFont nameFont = opt.font;
            if (nameFont.pixelSize() <= 0) {
                nameFont.setPixelSize(12);
            }
            if (kind == QLatin1String("group")) {
                nameFont.setWeight(QFont::Medium);
            }
            const QFontMetrics nameFm(nameFont);

            const QColor nameColor = selected
                ? QColor(248, 250, 252)
                : (kind == QLatin1String("layout") ? QColor(203, 213, 225) : QColor(229, 231, 235));

            const bool showRoutePath = (kind == QLatin1String("screen")) && !routePath.isEmpty();
            if (showRoutePath) {
                const QFont pathFont = monospaceFont(11);
                const QFontMetrics pathFm(pathFont);
                constexpr int gap = 8;
                const int nameW = nameFm.horizontalAdvance(name);
                const int pathW = pathFm.horizontalAdvance(routePath);

                if (nameW + gap + pathW <= avail) {
                    painter->setFont(nameFont);
                    painter->setPen(nameColor);
                    painter->drawText(QRect(xLeft, rowRect.top(), nameW, rowRect.height()),
                                      Qt::AlignVCenter | Qt::AlignLeft, name);

                    painter->setFont(pathFont);
                    painter->setPen(selected ? QColor(203, 213, 225) : QColor(139, 148, 158));
                    painter->drawText(QRect(xLeft + nameW + gap, rowRect.top(), avail - nameW - gap, rowRect.height()),
                                      Qt::AlignVCenter | Qt::AlignLeft, routePath);
                } else if (avail > 84) {
                    const int maxNameW = qMin(nameW, (avail * 55) / 100);
                    const QString elidedName = nameFm.elidedText(name, Qt::ElideRight, maxNameW);
                    const int actualNameW = nameFm.horizontalAdvance(elidedName);

                    painter->setFont(nameFont);
                    painter->setPen(nameColor);
                    painter->drawText(QRect(xLeft, rowRect.top(), actualNameW, rowRect.height()),
                                      Qt::AlignVCenter | Qt::AlignLeft, elidedName);

                    const int remW = avail - actualNameW - gap;
                    if (remW > 18) {
                        const QString elidedPath = pathFm.elidedText(routePath, Qt::ElideMiddle, remW);
                        painter->setFont(pathFont);
                        painter->setPen(selected ? QColor(203, 213, 225) : QColor(139, 148, 158));
                        painter->drawText(QRect(xLeft + actualNameW + gap, rowRect.top(), remW, rowRect.height()),
                                          Qt::AlignVCenter | Qt::AlignLeft, elidedPath);
                    }
                } else {
                    const QString elidedName = nameFm.elidedText(name, Qt::ElideRight, avail);
                    painter->setFont(nameFont);
                    painter->setPen(nameColor);
                    painter->drawText(QRect(xLeft, rowRect.top(), avail, rowRect.height()),
                                      Qt::AlignVCenter | Qt::AlignLeft, elidedName);
                }
            } else {
                const QString elidedName = nameFm.elidedText(name, Qt::ElideRight, avail);
                painter->setFont(nameFont);
                painter->setPen(nameColor);
                painter->drawText(QRect(xLeft, rowRect.top(), avail, rowRect.height()),
                                  Qt::AlignVCenter | Qt::AlignLeft, elidedName);
            }
        }

        painter->restore();
    }
};

} // namespace

RouteMapWidget::RouteMapWidget(QWidget *parent)
    : QTreeWidget(parent) {
    setObjectName(QStringLiteral("routeMap"));
    setHeaderHidden(true);
    setUniformRowHeights(true);
    setAnimated(true);
    setIndentation(14);
    setIconSize(QSize(16, 16));
    setSelectionMode(QAbstractItemView::SingleSelection);
    setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    setItemDelegate(new RouteItemDelegate(this));

    toastLabel = new QLabel(this);
    toastLabel->setObjectName(QStringLiteral("routeMapToast"));
    toastLabel->setAttribute(Qt::WA_TransparentForMouseEvents, true);
    toastLabel->setAlignment(Qt::AlignCenter);
    toastLabel->setWordWrap(true);
    toastLabel->setStyleSheet(QStringLiteral(
        "QLabel#routeMapToast {"
        "  background-color: rgba(22, 24, 30, 240);"
        "  color: #E5E7EB;"
        "  border: 1px solid #2A2E39;"
        "  border-radius: 14px;"
        "  padding: 6px 14px;"
        "  font-size: 11px;"
        "  font-weight: 500;"
        "}"
    ));
    toastLabel->hide();

    toastOpacity = new QGraphicsOpacityEffect(toastLabel);
    toastOpacity->setOpacity(0.0);
    toastLabel->setGraphicsEffect(toastOpacity);

    toastAnim = new QPropertyAnimation(toastOpacity, "opacity", this);
    toastTimer = new QTimer(this);
    toastTimer->setSingleShot(true);

    connect(toastTimer, &QTimer::timeout, this, [this] {
        toastFadingOut = true;
        toastAnim->stop();
        toastAnim->setDuration(250);
        toastAnim->setStartValue(toastOpacity->opacity());
        toastAnim->setEndValue(0.0);
        toastAnim->setEasingCurve(QEasingCurve::InCubic);
        toastAnim->start();
    });

    connect(toastAnim, &QPropertyAnimation::finished, this, [this] {
        if (toastFadingOut) {
            toastLabel->hide();
        }
    });

    connect(this, &QTreeWidget::itemClicked, this, [this](QTreeWidgetItem *item, int) {
        activateRouteItem(item);
    });
}

void RouteMapWidget::setRoutes(const QJsonArray &routes) {
    clear();
    populateRoutes(routes, nullptr);
    expandToDepth(1);
    viewport()->update();
}

void RouteMapWidget::populateRoutes(const QJsonArray &routes, QTreeWidgetItem *parent) {
    for (const QJsonValue &entry : routes) {
        const QJsonObject route = entry.toObject();
        auto *item = parent ? new QTreeWidgetItem(parent) : new QTreeWidgetItem(this);

        const QString name = route.value(QStringLiteral("name")).toString();
        const QString kind = route.value(QStringLiteral("kind")).toString();
        const QString routePath = route.value(QStringLiteral("path")).toString();
        const QString file = route.value(QStringLiteral("file")).toString();
        const bool isDynamic = route.value(QStringLiteral("dynamic")).toBool()
            || name.contains(QLatin1Char('['))
            || routePath.contains(QLatin1Char('['));
        const bool isModal = name.contains(QLatin1String("modal"), Qt::CaseInsensitive)
            || routePath.contains(QLatin1String("modal"), Qt::CaseInsensitive);
        const bool isTabs = (kind == QLatin1String("group"))
            && name.contains(QLatin1String("tabs"), Qt::CaseInsensitive);

        QString badgeText;
        BadgeKind badgeKind = BadgeKind::None;
        QIcon itemIcon;

        if (kind == QLatin1String("layout")) {
            badgeText = QStringLiteral("LAYOUT");
            badgeKind = BadgeKind::Layout;
            itemIcon = QIcon(QStringLiteral(":/icons/route-layout.svg"));
        } else if (kind == QLatin1String("group")) {
            if (isTabs) {
                badgeText = QStringLiteral("TABS");
                badgeKind = BadgeKind::Tabs;
                itemIcon = QIcon(QStringLiteral(":/icons/route-tabs.svg"));
            } else if (isDynamic) {
                badgeText = QStringLiteral("DYNAMIC");
                badgeKind = BadgeKind::Dynamic;
                itemIcon = QIcon(QStringLiteral(":/icons/route-dynamic.svg"));
            } else if (isModal) {
                badgeText = QStringLiteral("MODAL");
                badgeKind = BadgeKind::Modal;
                itemIcon = QIcon(QStringLiteral(":/icons/route-modal.svg"));
            } else {
                itemIcon = FileIconProvider::folderIcon();
            }
        } else {
            if (isModal) {
                badgeText = QStringLiteral("MODAL");
                badgeKind = BadgeKind::Modal;
                itemIcon = QIcon(QStringLiteral(":/icons/route-modal.svg"));
            } else if (isDynamic) {
                badgeText = QStringLiteral("DYNAMIC");
                badgeKind = BadgeKind::Dynamic;
                itemIcon = QIcon(QStringLiteral(":/icons/route-dynamic.svg"));
            } else {
                itemIcon = QIcon(QStringLiteral(":/icons/route-screen.svg"));
            }
        }

        item->setText(0, name);
        item->setIcon(0, itemIcon);

        QStringList tooltipLines;
        if (!routePath.isEmpty()) {
            tooltipLines << QStringLiteral("%1  (%2)").arg(name, routePath);
        } else {
            tooltipLines << name;
        }
        if (!file.isEmpty()) {
            tooltipLines << file;
        }
        item->setToolTip(0, tooltipLines.join(QLatin1Char('\n')));

        item->setData(0, KindRole, kind);
        item->setData(0, PathRole, routePath);
        item->setData(0, FileRole, file);
        item->setData(0, DynamicRole, isDynamic);
        item->setData(0, NameRole, name);
        item->setData(0, BadgeRole, badgeText);
        item->setData(0, BadgeKindRole, static_cast<int>(badgeKind));

        populateRoutes(route.value(QStringLiteral("children")).toArray(), item);
    }
}

void RouteMapWidget::activateRouteItem(QTreeWidgetItem *item) {
    if (!item) {
        return;
    }
    const QString kind = item->data(0, KindRole).toString();
    if (kind == QLatin1String("group")) {
        item->setExpanded(!item->isExpanded());
        return;
    }
    const QString file = item->data(0, FileRole).toString();
    if (kind == QLatin1String("layout")) {
        emit openFileRequested(file);
        return;
    }
    const QString routePath = item->data(0, PathRole).toString();
    const bool dynamic = item->data(0, DynamicRole).toBool();
    emit launchRouteRequested(routePath, dynamic, file);
}

void RouteMapWidget::showToast(const QString &message) {
    if (message.isEmpty()) {
        return;
    }
    toastTimer->stop();
    toastAnim->stop();
    toastFadingOut = false;

    toastLabel->setText(message);
    positionToast();
    toastLabel->show();
    toastLabel->raise();

    toastAnim->setDuration(150);
    toastAnim->setStartValue(toastOpacity->opacity());
    toastAnim->setEndValue(1.0);
    toastAnim->setEasingCurve(QEasingCurve::OutCubic);
    toastAnim->start();

    toastTimer->start(2500);
}

void RouteMapWidget::positionToast() {
    if (!toastLabel) {
        return;
    }
    const int availW = qMax(width() - 24, 120);
    toastLabel->setMaximumWidth(availW);
    toastLabel->adjustSize();
    const QSize sz = toastLabel->sizeHint().boundedTo(QSize(availW, height()));
    const int x = qMax(12, (width() - sz.width()) / 2);
    const int y = qMax(12, height() - sz.height() - 12);
    toastLabel->setGeometry(x, y, sz.width(), sz.height());
}

void RouteMapWidget::keyPressEvent(QKeyEvent *event) {
    if (event->key() == Qt::Key_Return || event->key() == Qt::Key_Enter) {
        if (QTreeWidgetItem *item = currentItem()) {
            activateRouteItem(item);
            event->accept();
            return;
        }
    }
    QTreeWidget::keyPressEvent(event);
}

void RouteMapWidget::paintEvent(QPaintEvent *event) {
    QTreeWidget::paintEvent(event);
    if (topLevelItemCount() == 0) {
        QPainter painter(viewport());
        painter.setPen(QColor(107, 114, 128));
        painter.drawText(viewport()->rect().adjusted(16, 16, -16, -16),
                         Qt::AlignCenter | Qt::TextWordWrap,
                         tr("No Expo Router routes detected"));
    }
}

void RouteMapWidget::resizeEvent(QResizeEvent *event) {
    QTreeWidget::resizeEvent(event);
    if (toastLabel && toastLabel->isVisible()) {
        positionToast();
    }
}

void RouteMapWidget::showEvent(QShowEvent *event) {
    QTreeWidget::showEvent(event);
    if (toastLabel && toastLabel->isVisible()) {
        positionToast();
    }
}
