#include "device.h"

#include <QDataStream>
#include <QIODevice>
#include <QWindow>
#include <functional>
#include <QKeyEvent>
#include <QMouseEvent>
#include <QTcpSocket>
#include <QTimer>
#include <QVideoFrame>
#include <QVideoSink>
#include <QtEndian>
#include <atomic>
#include <cstring>
#include <memory>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/hwcontext.h>
#include <libswscale/swscale.h>
}

namespace {
constexpr qsizetype HeaderSize = 12;
constexpr quint32 MaxPacketSize = 4 * 1024 * 1024;
constexpr quint64 ConfigFlag = quint64{1} << 62;
constexpr quint64 KeyFrameFlag = quint64{1} << 61;

class Decoder {
public:
    ~Decoder() { close(); }
    void close() {
        if (scaler) sws_freeContext(scaler);
        scaler = nullptr;
        avcodec_free_context(&context);
    }

    bool open(bool accelerated) {
        close();
        hardware = accelerated;
        const auto *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
        if (!codec) return false;
        context = avcodec_alloc_context3(codec);
        if (!context) return false;
        context->flags |= AV_CODEC_FLAG_LOW_DELAY;
        context->thread_count = 1;
#ifdef Q_OS_WIN
        if (hardware) {
            if (av_hwdevice_ctx_create(&context->hw_device_ctx, AV_HWDEVICE_TYPE_D3D11VA, nullptr, nullptr, 0) < 0)
                return false;
            context->get_format = [](AVCodecContext *, const AVPixelFormat *formats) {
                for (auto f = formats; *f != AV_PIX_FMT_NONE; ++f)
                    if (*f == AV_PIX_FMT_D3D11) return *f;
                return AV_PIX_FMT_NONE;
            };
        }
#else
        if (hardware) return false;
#endif
        return avcodec_open2(context, codec, nullptr) >= 0;
    }

    QString mode() const { return hardware ? QStringLiteral("D3D11VA") : QStringLiteral("software"); }

    bool decode(const QByteArray &bytes, bool key, const std::function<void(QImage)> &present) {
        if (!context) return false;
        auto deletePacket = [](AVPacket *p) { av_packet_free(&p); };
        std::unique_ptr<AVPacket, decltype(deletePacket)> packet(av_packet_alloc(), deletePacket);
        if (!packet || av_new_packet(packet.get(), int(bytes.size())) < 0) return false;
        std::memcpy(packet->data, bytes.constData(), size_t(bytes.size()));
        if (key) packet->flags |= AV_PKT_FLAG_KEY;
        if (avcodec_send_packet(context, packet.get()) < 0) return false;

        auto deleteFrame = [](AVFrame *f) { av_frame_free(&f); };
        std::unique_ptr<AVFrame, decltype(deleteFrame)> decoded(av_frame_alloc(), deleteFrame);
        if (!decoded) return false;
        for (;;) {
            const int result = avcodec_receive_frame(context, decoded.get());
            if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) return true;
            if (result < 0) return false;
            AVFrame *source = decoded.get();
            std::unique_ptr<AVFrame, decltype(deleteFrame)> transferred(nullptr, deleteFrame);
            if (source->format == AV_PIX_FMT_D3D11) {
                transferred.reset(av_frame_alloc());
                if (!transferred || av_hwframe_transfer_data(transferred.get(), source, 0) < 0) return false;
                source = transferred.get();
            }
            if (source->width <= 0 || source->height <= 0 || source->width > 4096 || source->height > 4096)
                return false;
            QImage image(source->width, source->height, QImage::Format_RGBA8888);
            if (image.isNull()) return false;
            scaler = sws_getCachedContext(scaler, source->width, source->height, AVPixelFormat(source->format),
                image.width(), image.height(), AV_PIX_FMT_RGBA, SWS_FAST_BILINEAR, nullptr, nullptr, nullptr);
            if (!scaler) return false;
            uint8_t *planes[] = {image.bits(), nullptr, nullptr, nullptr};
            int strides[] = {int(image.bytesPerLine()), 0, 0, 0};
            if (sws_scale(scaler, source->data, source->linesize, 0, source->height, planes, strides) <= 0)
                return false;
            present(std::move(image));
            av_frame_unref(decoded.get());
        }
    }

private:
    AVCodecContext *context = nullptr;
    SwsContext *scaler = nullptr;
    bool hardware = false;
};

int androidKey(int key) {
    switch (key) {
    case Qt::Key_Backspace: return 67;
    case Qt::Key_Delete: return 112;
    case Qt::Key_Return: case Qt::Key_Enter: return 66;
    case Qt::Key_Escape: return 4;
    case Qt::Key_Tab: return 61;
    case Qt::Key_Left: return 21;
    case Qt::Key_Right: return 22;
    case Qt::Key_Up: return 19;
    case Qt::Key_Down: return 20;
    default: return 0;
    }
}
}

class VideoWorker final : public QObject {
    Q_OBJECT
public:
    void open(quint16 port, const QByteArray &token, quint64 id) {
        stop();
        generation = id;
        if (!decoder.open(true) && !decoder.open(false)) {
            emit state(generation, tr("H.264 decoder unavailable"));
            return;
        }
        socket = new QTcpSocket(this);
        socket->setReadBufferSize(8 * 1024 * 1024);
        connect(socket, &QTcpSocket::connected, this, [this, token] {
            socket->setSocketOption(QAbstractSocket::LowDelayOption, 1);
            socket->write(token);
            emit state(generation, tr("Waiting for Android video"));
        });
        connect(socket, &QTcpSocket::readyRead, this, &VideoWorker::consume);
        connect(socket, &QTcpSocket::disconnected, this, [this] { emit state(generation, tr("Disconnected · press Connect")); });
        connect(socket, &QTcpSocket::errorOccurred, this, [this] { emit state(generation, socket->errorString()); });
        socket->connectToHost(QStringLiteral("127.0.0.1"), port);
    }

    void stop() {
        if (socket) {
            socket->disconnect(this);
            socket->abort();
            socket->deleteLater();
            socket = nullptr;
        }
        decoder.close();
        bytes.clear();
        parameters.clear();
        needKey = true;
    }

    void send(quint64 id, const QByteArray &packet) {
        if (id == generation && socket && socket->state() == QAbstractSocket::ConnectedState
            && socket->bytesToWrite() < 64 * 1024)
            socket->write(packet);
    }

    std::atomic_bool queued = false;

signals:
    void state(quint64 generation, const QString &message);
    void frame(quint64 generation, const QImage &image, const QString &codec);

private:
    void consume() {
        bytes += socket->readAll();
        qsizetype offset = 0;
        while (bytes.size() - offset >= HeaderSize) {
            const auto *header = bytes.constData() + offset;
            const auto flags = qFromBigEndian<quint64>(header);
            const auto size = qFromBigEndian<quint32>(header + 8);
            if (size == 0 || size > MaxPacketSize) {
                stop();
                emit state(generation, tr("Invalid video packet · press Connect"));
                return;
            }
            if (bytes.size() - offset < HeaderSize + size) break;
            QByteArray packet(header + HeaderSize, size);
            offset += HeaderSize + size;
            if (flags & ConfigFlag) {
                parameters = std::move(packet);
                continue;
            }
            const bool key = (flags & KeyFrameFlag) != 0;
            if (needKey && !key) continue;
            if (key) packet.prepend(parameters);
            const auto present = [this](QImage image) {
                if (!queued.exchange(true))
                    emit frame(generation, image, QStringLiteral("H.264 · ") + decoder.mode());
            };
            if (!decoder.decode(packet, key, present)) {
                if (decoder.mode() != QStringLiteral("software") && decoder.open(false)) {
                    needKey = !key || !decoder.decode(packet, true, present);
                    continue;
                }
                stop();
                emit state(generation, tr("H.264 decode failed · press Connect"));
                return;
            }
            needKey = false;
        }
        bytes.remove(0, offset);
    }

    quint64 generation = 0;
    QTcpSocket *socket = nullptr;
    QByteArray bytes;
    QByteArray parameters;
    Decoder decoder;
    bool needKey = true;
};

DeviceViewport::DeviceViewport(QWidget *parent) : QVideoWidget(parent), worker(new VideoWorker) {
    setAspectRatioMode(Qt::KeepAspectRatio);
    setFocusPolicy(Qt::StrongFocus);
    setMinimumSize(160, 180);
    installEventFilter(this);
    if (auto *surface = findChild<QWindow *>()) surface->installEventFilter(this);
    worker->moveToThread(&thread);
    connect(&thread, &QThread::finished, worker, &QObject::deleteLater);
    connect(worker, &VideoWorker::frame, this, [this](quint64 id, const QImage &image, const QString &mode) {
        worker->queued.store(false);
        if (id != generation) return;
        const bool firstFrame = codec.isEmpty();
        current = image;
        codec = mode;
        videoSink()->setVideoFrame(QVideoFrame(image));
        ++rendered;
        if (firstFrame) emit statusChanged(tr("Live"));
    });
    connect(worker, &VideoWorker::state, this, [this](quint64 id, const QString &message) {
        if (id != generation) return;
        codec.clear();
        emit statusChanged(message);
    });
    thread.start();
    auto *timer = new QTimer(this);
    timer->setInterval(1000);
    connect(timer, &QTimer::timeout, this, [this] {
        if (!codec.isEmpty()) {
            emit statusChanged(rendered ? tr("%1 FPS · %2").arg(rendered).arg(codec)
                                        : tr("Idle · %1").arg(codec));
        }
        rendered = 0;
    });
    timer->start();
}

DeviceViewport::~DeviceViewport() {
    QMetaObject::invokeMethod(worker, [w = worker] { w->stop(); }, Qt::BlockingQueuedConnection);
    thread.quit();
    thread.wait();
}

void DeviceViewport::connectStream(quint16 port, const QByteArray &token) {
    disconnectStream();
    QMetaObject::invokeMethod(worker, [w = worker, port, token, id = generation] { w->open(port, token, id); });
    emit statusChanged(tr("Connecting…"));
}

void DeviceViewport::disconnectStream() {
    ++generation;
    dragging = false;
    current = {};
    codec.clear();
    rendered = 0;
    videoSink()->setVideoFrame(QVideoFrame());
    QMetaObject::invokeMethod(worker, [w = worker] { w->stop(); });
}

void DeviceViewport::send(QByteArray packet) {
    QMetaObject::invokeMethod(worker, [w = worker, id = generation, packet = std::move(packet)] { w->send(id, packet); });
}

bool DeviceViewport::touch(const QPointF &position, int action) {
    if (current.isNull()) return false;
    const auto size = current.size().scaled(this->size(), Qt::KeepAspectRatio);
    const QRect area(QPoint((width() - size.width()) / 2, (height() - size.height()) / 2), size);
    if (size.isEmpty() || (action == 0 && !area.contains(position.toPoint()))) return false;
    const auto x = qBound(0, int((position.x() - area.x()) * current.width() / area.width()), current.width() - 1);
    const auto y = qBound(0, int((position.y() - area.y()) * current.height() / area.height()), current.height() - 1);
    QByteArray packet;
    QDataStream out(&packet, QIODevice::WriteOnly);
    out << quint8(2) << quint8(action) << quint64(-1) << quint32(x) << quint32(y)
        << quint16(current.width()) << quint16(current.height())
        << quint16(action == 1 ? 0 : 0xffff) << quint32(0) << quint32(0);
    send(std::move(packet));
    return true;
}

bool DeviceViewport::eventFilter(QObject *watched, QEvent *event) {
    switch (event->type()) {
    case QEvent::MouseButtonPress: {
        const auto *mouse = static_cast<QMouseEvent *>(event);
        if (mouse->button() != Qt::LeftButton) break;
        setFocus();
        dragging = touch(mapFromGlobal(mouse->globalPosition()), 0);
        return dragging;
    }
    case QEvent::MouseMove:
        if (dragging) return touch(mapFromGlobal(static_cast<QMouseEvent *>(event)->globalPosition()), 2);
        break;
    case QEvent::MouseButtonRelease:
        if (dragging) {
            dragging = false;
            return touch(mapFromGlobal(static_cast<QMouseEvent *>(event)->globalPosition()), 1);
        }
        break;
    case QEvent::KeyPress: case QEvent::KeyRelease: {
        if (current.isNull()) break;
        const auto *key = static_cast<QKeyEvent *>(event);
        QByteArray packet;
        QDataStream out(&packet, QIODevice::WriteOnly);
        if (const int code = androidKey(key->key())) {
            out << quint8(0) << quint8(event->type() == QEvent::KeyRelease) << quint32(code) << quint32(0) << quint32(0);
        } else if (event->type() == QEvent::KeyPress && !key->text().isEmpty() && key->text().front().isPrint()) {
            const auto text = key->text().toUtf8();
            out << quint8(1) << quint32(text.size());
            out.writeRawData(text.constData(), int(text.size()));
        }
        if (!packet.isEmpty()) { send(std::move(packet)); return true; }
        break;
    }
    default: break;
    }
    return QVideoWidget::eventFilter(watched, event);
}

#include "device.moc"
