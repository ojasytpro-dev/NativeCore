#pragma once

#include <QImage>
#include <QThread>
#include <QVideoWidget>

class VideoWorker;

class DeviceViewport final : public QVideoWidget {
    Q_OBJECT
public:
    explicit DeviceViewport(QWidget *parent = nullptr);
    ~DeviceViewport() override;
    void connectStream(quint16 port, const QByteArray &token);
    void disconnectStream();
    QImage snapshot() const { return current; }

signals:
    void statusChanged(const QString &text);

protected:
    bool eventFilter(QObject *watched, QEvent *event) override;

private:
    void send(QByteArray packet);
    bool touch(const QPointF &position, int action);
    QThread thread;
    VideoWorker *worker;
    QImage current;
    QString codec;
    int rendered = 0;
    quint64 generation = 0;
    bool dragging = false;
};
