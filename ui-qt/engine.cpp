#include "engine.h"

#include <QCoreApplication>
#include <QJsonArray>
#ifdef Q_OS_WIN
#include <qt_windows.h>
#endif
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkReply>
#include <QRandomGenerator>
#include <QTimer>

EngineClient::EngineClient(QObject *parent) : QObject(parent) {
    network.setTransferTimeout(20000);
    connect(&process, &QProcess::readyReadStandardOutput, this, [this] {
        if (port || !process.canReadLine()) return;
        bool ok = false;
        port = process.readLine().trimmed().toUShort(&ok);
        if (!ok || !port) { emit failed(tr("The engine did not report a valid port.")); return; }
        QNetworkRequest request(url("/ws/logs", true));
        request.setRawHeader("Authorization", "Bearer " + key);
        logs.open(request);
        emit connected();
    });
    connect(&process, &QProcess::readyReadStandardError, this, [this] {
        const auto message = QString::fromUtf8(process.readAllStandardError()).trimmed();
        if (!message.isEmpty() && !closing) emit failed(message);
    });
    connect(&process, &QProcess::errorOccurred, this, [this] {
        if (!closing) emit failed(process.errorString());
    });
    connect(&process, &QProcess::finished, this, [this] {
        port = 0;
        if (!closing) emit failed(tr("NativeCore engine exited."));
    });
    connect(&logs, &QWebSocket::textMessageReceived, this, [this](const QString &message) {
        const auto document = QJsonDocument::fromJson(message.toUtf8());
        if (document.isObject()) emit log(document.object());
    });
    connect(&logs, &QWebSocket::disconnected, this, [this] {
        if (closing || !port) return;
        QTimer::singleShot(1000, this, [this] {
            if (!ready() || closing) return;
            QNetworkRequest request(url("/ws/logs", true));
            request.setRawHeader("Authorization", "Bearer " + key);
            logs.open(request);
        });
    });
}

EngineClient::~EngineClient() {
    closing = true;
    logs.abort();
    for (auto *reply : network.findChildren<QNetworkReply *>()) reply->disconnect(this);
    process.closeWriteChannel();
    if (process.state() != QProcess::NotRunning && !process.waitForFinished(18000)) {
        process.kill();
        process.waitForFinished(1000);
    }
}

void EngineClient::start() {
    QByteArray random;
    for (int i = 0; i < 8; ++i) {
        const auto word = QRandomGenerator::system()->generate();
        random.append(reinterpret_cast<const char *>(&word), sizeof(word));
    }
    key = random.toHex();
    auto environment = QProcessEnvironment::systemEnvironment();
    environment.insert("NATIVECORE_SESSION_TOKEN", QString::fromLatin1(key));
    process.setProcessEnvironment(environment);
    auto executable = QCoreApplication::applicationDirPath() + "/core-server";
#ifdef Q_OS_WIN
    executable += ".exe";
    process.setCreateProcessArgumentsModifier([](QProcess::CreateProcessArguments *args) {
        args->flags |= CREATE_NO_WINDOW;
    });
#endif
    process.start(executable, {QString::number(QCoreApplication::applicationPid())});
}

QUrl EngineClient::url(const QString &path, bool ws) const {
    return QUrl(QStringLiteral("%1://127.0.0.1:%2%3").arg(ws ? "ws" : "http").arg(port).arg(path));
}

void EngineClient::request(const QString &path, const QByteArray &method, const QJsonObject &body,
                           Reply callback, std::function<void()> failure) {
    if (!ready()) {
        if (failure) failure();
        emit failed(tr("The NativeCore engine is unavailable."));
        return;
    }
    QNetworkRequest request(url(path));
    request.setRawHeader("Authorization", "Bearer " + key);
    request.setHeader(QNetworkRequest::ContentTypeHeader, "application/json");
    auto *reply = method == "GET" ? network.get(request) : network.post(request, QJsonDocument(body).toJson(QJsonDocument::Compact));
    connect(reply, &QNetworkReply::finished, this, [this, reply, callback = std::move(callback), failure = std::move(failure)] {
        const auto doc = QJsonDocument::fromJson(reply->readAll());
        const auto detail = doc.object().value("error").toString();
        if (reply->error() != QNetworkReply::NoError) {
            emit failed(detail.isEmpty() ? reply->errorString() : detail);
            if (failure) failure();
        } else if (callback) {
            callback(doc.isArray() ? QJsonValue(doc.array()) : QJsonValue(doc.object()));
        }
        reply->deleteLater();
    });
}
