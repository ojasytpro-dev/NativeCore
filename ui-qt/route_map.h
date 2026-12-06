#pragma once

#include <QJsonArray>
#include <QString>
#include <QTreeWidget>

class QGraphicsOpacityEffect;
class QKeyEvent;
class QLabel;
class QPaintEvent;
class QPropertyAnimation;
class QResizeEvent;
class QShowEvent;
class QTimer;
class QTreeWidgetItem;

class RouteMapWidget final : public QTreeWidget {
    Q_OBJECT

public:
    explicit RouteMapWidget(QWidget *parent = nullptr);

    void setRoutes(const QJsonArray &routes);
    void showToast(const QString &message);

signals:
    void openFileRequested(const QString &file);
    void launchRouteRequested(const QString &routePath, bool dynamic, const QString &file);

protected:
    void keyPressEvent(QKeyEvent *event) override;
    void paintEvent(QPaintEvent *event) override;
    void resizeEvent(QResizeEvent *event) override;
    void showEvent(QShowEvent *event) override;

private:
    void populateRoutes(const QJsonArray &routes, QTreeWidgetItem *parent);
    void activateRouteItem(QTreeWidgetItem *item);
    void positionToast();

    QLabel *toastLabel = nullptr;
    QGraphicsOpacityEffect *toastOpacity = nullptr;
    QPropertyAnimation *toastAnim = nullptr;
    QTimer *toastTimer = nullptr;
    bool toastFadingOut = false;
};
