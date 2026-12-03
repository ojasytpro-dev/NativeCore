#pragma once

#include <QJsonValue>
#include <QJsonObject>
#include <QNetworkAccessManager>
#include <QProcess>
#include <QWebSocket>
#include <functional>

class EngineClient final : public QObject {
    Q_OBJECT
public:
    using Reply = std::function<void(const QJsonValue &)>;
    explicit EngineClient(QObject *parent = nullptr);
    ~EngineClient() override;
    void start();
    void request(const QString &path, const QByteArray &method = "GET", const QJsonObject &body = {},
                 Reply callback = {}, std::function<void()> failure = {});
    QByteArray token() const { return key; }
    bool ready() const { return port != 0; }

signals:
    void connected();
    void failed(const QString &message);
    void log(const QJsonObject &message);

private:
    QUrl url(const QString &path, bool ws = false) const;
    QProcess process;
    QNetworkAccessManager network;
    QWebSocket logs;
    QByteArray key;
    quint16 port = 0;
    bool closing = false;
};
