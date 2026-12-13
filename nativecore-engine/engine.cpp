#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include "dock_renderer.hpp"
#endif
#include "device_manager.hpp"
#include <jni.h>
#include <jawt.h>
#include <jawt_md.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
using Socket = SOCKET;
constexpr Socket InvalidSocket = INVALID_SOCKET;
#ifdef NATIVECORE_HAS_FFMPEG
static void closeSocket(Socket socket) { closesocket(socket); }
#endif
#else
#include <arpa/inet.h>
#include <sys/socket.h>
#include <unistd.h>
using Socket = int;
constexpr Socket InvalidSocket = -1;
#ifdef NATIVECORE_HAS_FFMPEG
static void closeSocket(Socket socket) { close(socket); }
#endif
#endif

#ifdef NATIVECORE_HAS_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
}
#endif

namespace {
constexpr int MaxWidth = 1440;
constexpr int MaxHeight = 2560;
constexpr uint32_t MaxPacket = 4 * 1024 * 1024;
// scrcpy 5.x reserves bit 63 for session metadata.
constexpr uint64_t SessionFlag = uint64_t{1} << 63;
constexpr uint64_t ConfigFlag = uint64_t{1} << 62;
constexpr uint64_t KeyFlag = uint64_t{1} << 61;

#ifdef NATIVECORE_HAS_FFMPEG
uint32_t be32(const uint8_t *p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | p[3];
}
uint64_t be64(const uint8_t *p) { return (uint64_t(be32(p)) << 32) | be32(p + 4); }
#endif
void append32(std::vector<uint8_t> &out, uint32_t value) {
    out.push_back(uint8_t(value >> 24)); out.push_back(uint8_t(value >> 16));
    out.push_back(uint8_t(value >> 8)); out.push_back(uint8_t(value));
}
void append16(std::vector<uint8_t> &out, uint16_t value) {
    out.push_back(uint8_t(value >> 8)); out.push_back(uint8_t(value));
}
void append64(std::vector<uint8_t> &out, uint64_t value) {
    append32(out, uint32_t(value >> 32)); append32(out, uint32_t(value));
}
#ifdef NATIVECORE_HAS_FFMPEG
bool receiveAll(Socket socket, void *data, size_t count) {
    auto *bytes = static_cast<uint8_t *>(data);
    while (count > 0) {
        const int got = recv(socket, reinterpret_cast<char *>(bytes), int(std::min<size_t>(count, 65536)), 0);
        if (got <= 0) return false;
        bytes += got; count -= size_t(got);
    }
    return true;
}
#endif
bool sendAll(Socket socket, const uint8_t *bytes, size_t count) {
    while (count > 0) {
        const int sent = send(socket, reinterpret_cast<const char *>(bytes), int(std::min<size_t>(count, 65536)), 0);
        if (sent <= 0) return false;
        bytes += sent; count -= size_t(sent);
    }
    return true;
}

class Engine {
public:
    ~Engine() {
        stop();
#if defined(_WIN32) && defined(NATIVECORE_HAS_FFMPEG)
        sws_freeContext(viewportScaler);
#endif
    }
    void start(int port, std::string token) {
        stop();
        active.store(true);
        worker = std::jthread([this, port, token = std::move(token)](std::stop_token cancel) {
            if (port == 0) demo(cancel);
            else live(port, token, cancel);
        });
    }
    void stop() {
        active.store(false);
        if (worker.joinable()) worker.request_stop();
        {
            std::lock_guard guard(socketMutex);
            if (socket != InvalidSocket) {
#ifdef _WIN32
                shutdown(socket, SD_BOTH);
#else
                shutdown(socket, SHUT_RDWR);
#endif
            }
        }
        if (worker.joinable()) worker.join();
#ifdef _WIN32
        {
            std::lock_guard renderer(renderMutex);
            gpu.reset();
            failedWindow = nullptr;
        }
#endif
        std::lock_guard guard(frameMutex);
        frame.clear(); width = height = 0;
        state = "Idle";
    }
    void startExternal() {
        stop();
        active.store(true);
        setState("Connecting to EmulatorController");
    }
    bool submitFrame(JNIEnv *env, jobject source, int w, int h) {
        if (!active.load() || w < 1 || h < 1 || w > MaxHeight || h > MaxHeight ||
            int64_t(w) * h > int64_t(MaxWidth) * MaxHeight) return false;
        const auto *bytes = static_cast<const uint8_t *>(env->GetDirectBufferAddress(source));
        const size_t count = size_t(w) * h * 4;
        if (!bytes || env->GetDirectBufferCapacity(source) < jlong(count)) return false;
        {
            std::lock_guard guard(frameMutex);
            frame.resize(count);
            std::memcpy(frame.data(), bytes, count);
            width = w; height = h;
            sequence++;
            state = "Live · EmulatorController RGBA";
        }
        return true;
    }
    uint64_t frameInfo() {
        std::lock_guard guard(frameMutex);
        if (frame.empty()) return 0;
        return ((sequence & 0xffffffffULL) << 32) | (uint64_t(width) << 16) | uint64_t(height);
    }
    uint64_t copyFrame(JNIEnv *env, jobject target) {
        void *address = env->GetDirectBufferAddress(target);
        jlong capacity = env->GetDirectBufferCapacity(target);
        if (!address || capacity < 0) return 0;
        std::lock_guard guard(frameMutex);
        if (frame.empty() || capacity < jlong(frame.size())) return 0;
        std::memcpy(address, frame.data(), frame.size());
        return ((sequence & 0xffffffffULL) << 32) | (uint64_t(width) << 16) | uint64_t(height);
    }
    std::string status() {
        std::lock_guard guard(frameMutex);
        return state;
    }
    void pushLog(const std::string &line) {
        std::lock_guard guard(frameMutex);
        logLocked(line);
    }
    std::vector<std::string> drainLogs() {
        std::lock_guard guard(frameMutex);
        std::vector<std::string> result(logs.begin(), logs.end());
        logs.clear(); return result;
    }
    void touch(int action, int x, int y) {
        int w, h;
        { std::lock_guard guard(frameMutex); w = width; h = height; }
        if (w == 0 || h == 0) return;
        x = std::clamp(x, 0, w - 1); y = std::clamp(y, 0, h - 1);
        std::vector<uint8_t> packet{2, uint8_t(action)};
        append64(packet, UINT64_MAX);
        append32(packet, uint32_t(x)); append32(packet, uint32_t(y));
        append16(packet, uint16_t(w)); append16(packet, uint16_t(h));
        append16(packet, action == 1 ? 0 : UINT16_MAX);
        append32(packet, 0); append32(packet, 0);
        sendControl(packet);
    }
    void key(int code, int action) {
        std::vector<uint8_t> packet{0, uint8_t(action)};
        append32(packet, uint32_t(code)); append32(packet, 0); append32(packet, 0);
        sendControl(packet);
    }
    void rotate() { sendControl(std::vector<uint8_t>{11}); }
    void devMenu() { key(82, 0); key(82, 1); }
    void text(const uint8_t *utf8, size_t length) {
        if (length == 0 || length > 300) return;
        std::vector<uint8_t> packet{1};
        append32(packet, uint32_t(length));
        packet.insert(packet.end(), utf8, utf8 + length);
        sendControl(packet);
    }

    jlong attachCanvas(JNIEnv *env, jobject canvas) {
#ifdef _WIN32
        JAWT awt{};
        awt.version = JAWT_VERSION_9;
        if (!JAWT_GetAWT(env, &awt)) {
            awt.version = JAWT_VERSION_1_4;
            if (!JAWT_GetAWT(env, &awt)) return 0;
        }
        JAWT_DrawingSurface *ds = awt.GetDrawingSurface(env, canvas);
        if (!ds) return 0;
        HWND hwnd = nullptr;
        if ((ds->Lock(ds) & JAWT_LOCK_ERROR) == 0) {
            JAWT_DrawingSurfaceInfo *dsi = ds->GetDrawingSurfaceInfo(ds);
            if (dsi && dsi->platformInfo) {
                auto *win = static_cast<JAWT_Win32DrawingSurfaceInfo *>(dsi->platformInfo);
                hwnd = win->hwnd;
                ds->FreeDrawingSurfaceInfo(dsi);
            }
            ds->Unlock(ds);
        }
        awt.FreeDrawingSurface(ds);
        // AWT owns this child HWND. Never attach a top-level or detached surface.
        if (!hwnd || !(GetWindowLongPtr(hwnd, GWL_STYLE) & WS_CHILD) || !GetParent(hwnd)) return 0;
        targetHwnd.store(reinterpret_cast<uintptr_t>(hwnd));
        return static_cast<jlong>(reinterpret_cast<uintptr_t>(hwnd));
#else
        (void)env; (void)canvas; return 0;
#endif
    }

    void setSkinMask(const std::string &maskPath, int cornerRadius, int displayWidth) {
        std::vector<uint8_t> rgba;
        int mw = 0, mh = 0;
        if (!maskPath.empty()) {
            decodeImageFileRgba(maskPath, mw, mh, rgba);
        }
        std::lock_guard renderer(renderMutex);
#ifdef _WIN32
        if (gpu) gpu->invalidateMask();
#endif
        skinMaskRgba = std::move(rgba);
        skinMaskW = mw;
        skinMaskH = mh;
        skinCornerFraction = displayWidth > 0
            ? std::clamp(double(cornerRadius) / displayWidth, 0.0, 0.5) : 0.0;
#ifdef _WIN32
        regionHwnd = nullptr;
        preparedSequence = 0;
        maskFrameWidth = 0;
#endif
    }

    static bool decodeImageFileRgba(const std::string &path, int &outW, int &outH, std::vector<uint8_t> &outRgba) {
        outW = 0;
        outH = 0;
        outRgba.clear();
#ifdef NATIVECORE_HAS_FFMPEG
        const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_WEBP);
        if (!codec) return false;
#ifdef _WIN32
        int wlen = MultiByteToWideChar(CP_UTF8, 0, path.data(), int(path.size()), nullptr, 0);
        std::wstring wpath(size_t(std::max(0, wlen)), L'\0');
        if (wlen > 0) MultiByteToWideChar(CP_UTF8, 0, path.data(), int(path.size()), wpath.data(), wlen);
        std::ifstream in(std::filesystem::path(wpath), std::ios::binary);
#else
        std::ifstream in(std::filesystem::path(path), std::ios::binary);
#endif
        if (!in.is_open()) return false;
        std::vector<uint8_t> encoded((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
        if (encoded.empty()) return false;

        AVCodecContext *ctx = avcodec_alloc_context3(codec);
        if (!ctx) return false;
        AVPacket *pkt = av_packet_alloc();
        AVFrame *decoded = av_frame_alloc();
        bool ok = false;
        if (pkt && decoded && avcodec_open2(ctx, codec, nullptr) == 0) {
            pkt->data = encoded.data();
            pkt->size = int(encoded.size());
            if (avcodec_send_packet(ctx, pkt) == 0 && avcodec_receive_frame(ctx, decoded) == 0
                && decoded->width > 0 && decoded->height > 0) {
                outW = decoded->width;
                outH = decoded->height;
                outRgba.resize(size_t(outW) * size_t(outH) * 4);
                SwsContext *sws = sws_getContext(
                    outW, outH, static_cast<AVPixelFormat>(decoded->format),
                    outW, outH, AV_PIX_FMT_RGBA, SWS_BILINEAR, nullptr, nullptr, nullptr
                );
                if (sws) {
                    uint8_t *dst[4] = { outRgba.data(), nullptr, nullptr, nullptr };
                    int dstLines[4] = { outW * 4, 0, 0, 0 };
                    sws_scale(sws, decoded->data, decoded->linesize, 0, outH, dst, dstLines);
                    sws_freeContext(sws);
                    ok = true;
                }
            }
        }
        if (decoded) av_frame_free(&decoded);
        if (pkt) av_packet_free(&pkt);
        avcodec_free_context(&ctx);
        if (!ok) {
            outW = 0; outH = 0; outRgba.clear();
        }
        return ok;
#else
        (void)path;
        return false;
#endif
    }

    void detachCanvas() {
#ifdef _WIN32
        targetHwnd.store(0);
#endif
    }

#ifdef _WIN32
    void disableGpu(HWND hwnd) {
        gpu.reset();
        failedWindow = hwnd;
        pushLog("Device Preview: Direct3D unavailable, using GDI");
    }
#endif

    bool blitCurrentToHwnd() {
#ifdef _WIN32
        std::lock_guard renderer(renderMutex);
        HWND hwnd = reinterpret_cast<HWND>(targetHwnd.load());
        if (!hwnd || !IsWindow(hwnd) || !IsWindowVisible(hwnd)) return false;
        RECT rc{};
        if (!GetClientRect(hwnd, &rc)) return false;
        int cw = rc.right - rc.left;
        int ch = rc.bottom - rc.top;
        if (cw <= 0 || ch <= 0) return false;

        if (gpu && gpu->window != hwnd) gpu.reset();
        if (!gpu && failedWindow != hwnd) {
            gpu = std::make_unique<DockRenderer>();
            if (!gpu->open(hwnd)) disableGpu(hwnd);
            else pushLog("Device Preview: Direct3D 11 hardware renderer");
        }
        if (gpu && !gpu->resize(cw, ch)) disableGpu(hwnd);
        int w, h;
        bool uploadFailed = false;
        {
            std::lock_guard guard(frameMutex);
            if (frame.empty() || width <= 0 || height <= 0) return false;
            w = width; h = height;
            uploadFailed = gpu && !gpu->upload(frame.data(), w, h, sequence);
        }
        if (uploadFailed) disableGpu(hwnd);
        const bool portrait = w <= h;
        const bool hasMask = portrait && !skinMaskRgba.empty();
        int dpi = int(GetDpiForWindow(hwnd));
        int arc = portrait && skinCornerFraction > 0
            ? int(std::lround(2 * skinCornerFraction * cw))
            : MulDiv(32, dpi, 96);
        // The skin mask owns the visible edge. Leave its softened transition inside the HWND clip.
        if (hasMask && skinCornerFraction > 0) arc -= MulDiv(4, dpi, 96);
        arc = std::clamp(arc, 0, std::min(cw, ch));
        if (hwnd != regionHwnd || cw != regionWidth || ch != regionHeight || arc != regionArc) {
            HRGN region = CreateRoundRectRgn(0, 0, cw + 1, ch + 1, arc, arc);
            if (region && !SetWindowRgn(hwnd, region, FALSE)) DeleteObject(region);
            regionHwnd = hwnd; regionWidth = cw; regionHeight = ch; regionArc = arc;
        }
        if (reinterpret_cast<HWND>(targetHwnd.load()) != hwnd) return false;
        if (gpu) {
            HRESULT result = gpu->present(hasMask ? skinMaskRgba.data() : nullptr, skinMaskW, skinMaskH);
            if (result == S_OK) return true;
            if (result == DXGI_ERROR_WAS_STILL_DRAWING || result == DXGI_STATUS_OCCLUDED) return false;
            disableGpu(hwnd);
        }
        // GDI fallback: avoid conversion and scaling entirely on the GPU path.
        bool updated;
        {
            std::lock_guard guard(frameMutex);
            if (width != w || height != h || frame.empty()) return false;
            updated = preparedSequence != sequence;
            if (updated) {
                bgra.resize(frame.size() + 32);
                for (size_t i = 0; i < frame.size(); i += 4) {
                    bgra[i]     = frame[i + 2]; // B
                    bgra[i + 1] = frame[i + 1]; // G
                    bgra[i + 2] = frame[i];     // R
                    bgra[i + 3] = 255;
                }
                preparedSequence = sequence;
            }
        }
        if (updated && hasMask) {
            if (w != maskFrameWidth || h != maskFrameHeight) {
                maskPixels.clear();
                for (int y = 0; y < h; ++y) {
                    const size_t maskRow = size_t(y * skinMaskH / h) * skinMaskW;
                    for (int x = 0; x < w; ++x) {
                        const size_t source = (maskRow + x * skinMaskW / w) * 4;
                        if (skinMaskRgba[source + 3] != 0) {
                            maskPixels.push_back({(size_t(y) * w + x) * 4, source});
                        }
                    }
                }
                maskFrameWidth = w;
                maskFrameHeight = h;
            }
            for (const auto &pixel : maskPixels) {
                const uint8_t *mask = skinMaskRgba.data() + pixel.source;
                uint8_t *output = bgra.data() + pixel.destination;
                int alpha = mask[3], inverse = 255 - alpha;
                output[0] = uint8_t((mask[2] * alpha + output[0] * inverse) / 255);
                output[1] = uint8_t((mask[1] * alpha + output[1] * inverse) / 255);
                output[2] = uint8_t((mask[0] * alpha + output[2] * inverse) / 255);
            }
        }

        const uint8_t *displayPixels = bgra.data();
        int bitmapWidth = w, bitmapHeight = h, rowPixels = w;
#ifdef NATIVECORE_HAS_FFMPEG
        if ((cw != w || ch != h) && cw <= MaxHeight && ch <= MaxHeight) {
            viewportScaler = sws_getCachedContext(viewportScaler, w, h, AV_PIX_FMT_BGRA,
                cw, ch, AV_PIX_FMT_BGRA, SWS_BILINEAR, nullptr, nullptr, nullptr);
            if (viewportScaler) {
                // Keep the output rows aligned for swscale and Windows GDI.
                int stride = (cw * 4 + 31) & ~31;
                scaledBgra.resize(size_t(stride) * ch + 32);
                const uint8_t *source[] = {bgra.data(), nullptr, nullptr, nullptr};
                int sourceStrides[] = {w * 4, 0, 0, 0};
                uint8_t *destination[] = {scaledBgra.data(), nullptr, nullptr, nullptr};
                int destinationStrides[] = {stride, 0, 0, 0};
                if (sws_scale(viewportScaler, source, sourceStrides, 0, h, destination, destinationStrides) == ch) {
                    // The DIB width describes pitch. Blit just the unpadded source rectangle.
                    rowPixels = stride / 4;
                    displayPixels = scaledBgra.data();
                    bitmapWidth = cw;
                    bitmapHeight = ch;
                }
            }
        }
#endif
        HDC hdc = GetDC(hwnd);
        if (!hdc) return false;
        BITMAPINFO bmi{};
        bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
        bmi.bmiHeader.biWidth = rowPixels;
        bmi.bmiHeader.biHeight = -bitmapHeight; // top-down DIB
        bmi.bmiHeader.biPlanes = 1;
        bmi.bmiHeader.biBitCount = 32;
        bmi.bmiHeader.biCompression = BI_RGB;
        SetStretchBltMode(hdc, COLORONCOLOR);
        int rows = StretchDIBits(hdc, 0, 0, cw, ch, 0, 0, bitmapWidth, bitmapHeight, displayPixels, &bmi, DIB_RGB_COLORS, SRCCOPY);
        ReleaseDC(hwnd, hdc);
        return rows != 0 && rows != -1;
#else
        return false;
#endif
    }

private:
    void publish(std::vector<uint8_t> &pixels, int w, int h, const char *label) {
        if (!active.load()) return;
        {
            std::lock_guard guard(frameMutex);
            width = w; height = h; frame.swap(pixels);
            sequence++;
            if (state != label) { state = label; logLocked(state); }
        }
    }
    void setState(const char *message) {
        std::lock_guard guard(frameMutex);
        if (state != message) { state = message; logLocked(state); }
    }
    void logLocked(const std::string &line) {
        if (logs.size() == 256) logs.pop_front();
        logs.push_back(line);
    }
    void sendControl(const std::vector<uint8_t> &packet) {
        std::lock_guard guard(socketMutex);
        if (socket != InvalidSocket) sendAll(socket, packet.data(), packet.size());
    }
    void demo(std::stop_token cancel) {
        constexpr int w = 390, h = 844;
        int tick = 0;
        std::vector<uint8_t> pixels;
        while (!cancel.stop_requested() && active.load()) {
            pixels.resize(size_t(w) * h * 4);
            for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
                const size_t offset = (size_t(y) * w + x) * 4;
                const bool band = y > 168 && y < 268 && x > 26 && x < 364;
                const bool motion = y > 184 && y < 252 && x > 42 && x < 42 + ((tick * 7) % 300);
                pixels[offset] = uint8_t(motion ? 53 : band ? 34 : 19);
                pixels[offset + 1] = uint8_t(motion ? 116 : band ? 41 : 21);
                pixels[offset + 2] = uint8_t(motion ? 240 : band ? 51 : 26);
                pixels[offset + 3] = 255;
            }
            publish(pixels, w, h, "Demo frame — no Android device");
            tick++;
            std::this_thread::sleep_for(std::chrono::milliseconds(33));
        }
    }
    void live(int port, const std::string &token, std::stop_token cancel) {
#ifndef NATIVECORE_HAS_FFMPEG
        (void)port; (void)token; (void)cancel;
        setState("Live video requires an FFmpeg development SDK build");
#else
#ifdef _WIN32
        WSADATA data{};
        if (WSAStartup(MAKEWORD(2, 2), &data) != 0) { setState("Socket initialization failed"); return; }
#endif
        Socket connection = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        sockaddr_in address{}; address.sin_family = AF_INET; address.sin_port = htons(uint16_t(port));
        address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        if (connection == InvalidSocket || connect(connection, reinterpret_cast<sockaddr *>(&address), sizeof(address)) != 0) {
            if (connection != InvalidSocket) closeSocket(connection);
            setState("Device stream disconnected");
#ifdef _WIN32
            WSACleanup();
#endif
            return;
        }
        {
            std::lock_guard guard(socketMutex);
            socket = connection;
        }
        if (token.size() != 64 || !sendAll(connection, reinterpret_cast<const uint8_t *>(token.data()), token.size())) {
            setState("Device stream authentication failed");
        } else {
            decodeStream(connection, cancel);
        }
        {
            std::lock_guard guard(socketMutex);
            socket = InvalidSocket;
        }
        closeSocket(connection);
#ifdef _WIN32
        WSACleanup();
#endif
#endif
    }
#ifdef NATIVECORE_HAS_FFMPEG
    void decodeStream(Socket connection, std::stop_token cancel) {
        const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
        AVCodecContext *context = codec ? avcodec_alloc_context3(codec) : nullptr;
        if (context) {
            context->flags |= AV_CODEC_FLAG_LOW_DELAY;
            // Frame threading buffers future pictures and can stall an otherwise static screen.
            context->thread_count = 1;
            context->thread_type = FF_THREAD_SLICE;
        }
        if (!context || avcodec_open2(context, codec, nullptr) < 0) {
            setState("H.264 decoder unavailable"); avcodec_free_context(&context); return;
        }
        AVPacket *packet = av_packet_alloc();
        AVFrame *decoded = av_frame_alloc();
        if (!packet || !decoded) {
            setState("Video decoder allocation failed");
            av_frame_free(&decoded); av_packet_free(&packet); avcodec_free_context(&context); return;
        }
        SwsContext *scaler = nullptr;
        std::vector<uint8_t> parameters, pixels;
        bool needKey = true;
        setState("Connecting to Android video…");
        while (!cancel.stop_requested() && active.load()) {
            uint8_t header[12];
            if (!receiveAll(connection, header, sizeof(header))) break;
            uint64_t flags = be64(header);
            if (flags & SessionFlag) {
                parameters.clear();
                avcodec_flush_buffers(context);
                needKey = true;
                continue;
            }
            uint32_t length = be32(header + 8);
            if (!length || length > MaxPacket) { setState("Invalid video packet"); break; }
            if (flags & ConfigFlag) {
                parameters.resize(length);
                if (!receiveAll(connection, parameters.data(), length)) break;
                continue;
            }
            bool key = (flags & KeyFlag) != 0;
            size_t prefix = key ? parameters.size() : 0;
            av_packet_unref(packet);
            if (av_new_packet(packet, int(prefix + length)) < 0) break;
            if (prefix) std::memcpy(packet->data, parameters.data(), prefix);
            if (!receiveAll(connection, packet->data + prefix, length)) break;
            if (needKey && !key) continue;
            if (key) packet->flags |= AV_PKT_FLAG_KEY;
            if (avcodec_send_packet(context, packet) < 0) continue;
            needKey = false;
            while (avcodec_receive_frame(context, decoded) == 0) {
                if (decoded->width > 0 && decoded->height > 0 &&
                    decoded->width <= MaxHeight && decoded->height <= MaxHeight &&
                    int64_t(decoded->width) * decoded->height <= int64_t(MaxWidth) * MaxHeight) {
                    int w = decoded->width, h = decoded->height;
                    pixels.resize(size_t(w) * h * 4);
                    scaler = sws_getCachedContext(scaler, w, h, AVPixelFormat(decoded->format), w, h, AV_PIX_FMT_RGBA,
                        SWS_FAST_BILINEAR, nullptr, nullptr, nullptr);
                    if (!scaler) { setState("Video conversion failed"); break; }
                    uint8_t *planes[] = {pixels.data(), nullptr, nullptr, nullptr};
                    int strides[] = {w * 4, 0, 0, 0};
                    if (sws_scale(scaler, decoded->data, decoded->linesize, 0, h, planes, strides) > 0)
                        publish(pixels, w, h, "Live · H.264");
                }
                av_frame_unref(decoded);
            }
        }
        sws_freeContext(scaler);
        av_frame_free(&decoded); av_packet_free(&packet); avcodec_free_context(&context);
        if (active.load()) setState("Device stream disconnected");
    }
#endif
    std::mutex frameMutex, socketMutex, renderMutex;
    std::vector<uint8_t> frame;
    std::vector<uint8_t> bgra;
    std::vector<uint8_t> skinMaskRgba;
    int skinMaskW = 0, skinMaskH = 0;
    double skinCornerFraction = 0.0;
#ifdef _WIN32
    std::unique_ptr<DockRenderer> gpu;
    HWND failedWindow = nullptr;
    struct MaskPixel { size_t destination; size_t source; };
    std::vector<MaskPixel> maskPixels;
    int maskFrameWidth = 0, maskFrameHeight = 0;
#ifdef NATIVECORE_HAS_FFMPEG
    SwsContext *viewportScaler = nullptr;
    std::vector<uint8_t> scaledBgra;
#endif
    uint64_t preparedSequence = 0;
    HWND regionHwnd = nullptr;
    int regionWidth = 0, regionHeight = 0, regionArc = 0;
#endif
    int width = 0, height = 0;
    uint64_t sequence = 0;
    std::string state = "Idle";
    std::deque<std::string> logs;
    Socket socket = InvalidSocket;
    std::atomic_bool active{false};
    std::atomic<uintptr_t> targetHwnd{0};
    std::jthread worker;
};

Engine engine;
nativecore::DeviceManager deviceManager;

std::string jstringToStd(JNIEnv *env, jstring value) {
    if (!value) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring stdToJstring(JNIEnv *env, const std::string &value) {
    return env->NewStringUTF(value.c_str());
}

void ensureDeviceLogSink() {
    static std::once_flag flag;
    std::call_once(flag, []() {
        deviceManager.setLogCallback([](const std::string &line) {
            engine.pushLog(line);
        });
    });
}
}

extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nStart(JNIEnv *env, jclass, jint port, jstring token) {
    const char *chars = env->GetStringUTFChars(token, nullptr);
    if (!chars) return;
    std::string value(chars);
    env->ReleaseStringUTFChars(token, chars);
    engine.start(port, std::move(value));
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nStop(JNIEnv *, jclass) { engine.stop(); }
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nStartExternal(JNIEnv *, jclass) { engine.startExternal(); }
extern "C" JNIEXPORT jobject JNICALL Java_nativecore_NativeEngine_nMapEmulatorFrames(
    JNIEnv *env, jclass, jstring name, jint capacity, jlongArray handle) {
#ifdef _WIN32
    if (!name || capacity <= 0 || capacity > MaxWidth * MaxHeight * 4) return nullptr;
    std::string mappingName = "SHM_" + jstringToStd(env, name);
    HANDLE mapping = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE,
        0, DWORD(capacity), mappingName.c_str());
    if (!mapping) return nullptr;
    if (GetLastError() == ERROR_ALREADY_EXISTS) {
        CloseHandle(mapping);
        return nullptr;
    }
    void *view = MapViewOfFile(mapping, FILE_MAP_WRITE, 0, 0, capacity);
    if (!view) {
        CloseHandle(mapping);
        return nullptr;
    }
    jobject buffer = env->NewDirectByteBuffer(view, capacity);
    if (!buffer) {
        UnmapViewOfFile(view);
        CloseHandle(mapping);
        return nullptr;
    }
    // Retain the named object handle so the emulator can open that exact mapping.
    jlong value = static_cast<jlong>(reinterpret_cast<uintptr_t>(mapping));
    env->SetLongArrayRegion(handle, 0, 1, &value);
    return buffer;
#else
    return nullptr;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nUnmapEmulatorFrames(
    JNIEnv *env, jclass, jobject buffer, jlong handle) {
#ifdef _WIN32
    if (buffer) UnmapViewOfFile(env->GetDirectBufferAddress(buffer));
    if (handle) CloseHandle(reinterpret_cast<HANDLE>(static_cast<uintptr_t>(handle)));
#endif
}

extern "C" JNIEXPORT jboolean JNICALL Java_nativecore_NativeEngine_nSubmitFrame(JNIEnv *env, jclass, jobject pixels, jint w, jint h) {
    return engine.submitFrame(env, pixels, w, h) ? JNI_TRUE : JNI_FALSE;
}
extern "C" JNIEXPORT jlong JNICALL Java_nativecore_NativeEngine_nCopyFrame(JNIEnv *env, jclass, jobject target) {
    return jlong(engine.copyFrame(env, target));
}
extern "C" JNIEXPORT jlong JNICALL Java_nativecore_NativeEngine_nFrameInfo(JNIEnv *, jclass) {
    return jlong(engine.frameInfo());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nStatus(JNIEnv *env, jclass) {
    std::string value = engine.status(); return env->NewStringUTF(value.c_str());
}
extern "C" JNIEXPORT jobjectArray JNICALL Java_nativecore_NativeEngine_nDrainLogs(JNIEnv *env, jclass) {
    auto lines = engine.drainLogs();
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    jobjectArray result = env->NewObjectArray(jsize(lines.size()), stringClass, nullptr);
    for (jsize i = 0; i < jsize(lines.size()); i++) {
        jstring line = env->NewStringUTF(lines[size_t(i)].c_str());
        env->SetObjectArrayElement(result, i, line);
        env->DeleteLocalRef(line);
    }
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nTouch(JNIEnv *, jclass, jint action, jint x, jint y) {
    engine.touch(action, x, y);
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nKey(JNIEnv *, jclass, jint code, jint action) {
    engine.key(code, action);
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nText(JNIEnv *env, jclass, jbyteArray bytes) {
    jsize length = env->GetArrayLength(bytes);
    if (length <= 0 || length > 300) return;
    std::vector<uint8_t> text(size_t(length), 0);
    env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte *>(text.data()));
    engine.text(text.data(), text.size());
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nRotate(JNIEnv *, jclass) { engine.rotate(); }
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nDevMenu(JNIEnv *, jclass) { engine.devMenu(); }
extern "C" JNIEXPORT jlong JNICALL Java_nativecore_NativeEngine_nAttachCanvas(JNIEnv *env, jclass, jobject canvas) {
    return engine.attachCanvas(env, canvas);
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nDetachCanvas(JNIEnv *, jclass) {
    engine.detachCanvas();
}
extern "C" JNIEXPORT jboolean JNICALL Java_nativecore_NativeEngine_nBlitHwnd(JNIEnv *, jclass) {
    return engine.blitCurrentToHwnd();
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nSdkStatusJson(JNIEnv *env, jclass) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.sdkStatusJson());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nListDevicesJson(JNIEnv *env, jclass) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.listDevicesJson());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nListProfilesJson(JNIEnv *env, jclass) {
    return stdToJstring(env, deviceManager.listProfilesJson());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nListAvdsJson(JNIEnv *env, jclass) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.listAvdsJson());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nListSystemImagesJson(JNIEnv *env, jclass) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.listSystemImagesJson());
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nLaunchAvdJson(
    JNIEnv *env, jclass, jstring name, jboolean coldBoot, jboolean docked
) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.launchAvdJson(jstringToStd(env, name), coldBoot == JNI_TRUE, docked == JNI_TRUE));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nStopEmulatorJson(JNIEnv *env, jclass, jstring serial) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.stopEmulatorJson(jstringToStd(env, serial)));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nConnectAdbJson(JNIEnv *env, jclass, jstring target) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.connectAdbJson(jstringToStd(env, target)));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nWipeAvdJson(JNIEnv *env, jclass, jstring name) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.wipeAvdJson(jstringToStd(env, name)));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nCreateAvdJson(
    JNIEnv *env, jclass, jstring name, jstring sysImagePkg, jstring deviceProfile
) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.createAvdJson(
        jstringToStd(env, name),
        jstringToStd(env, sysImagePkg),
        jstringToStd(env, deviceProfile)
    ));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nDeleteAvdJson(JNIEnv *env, jclass, jstring name) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.deleteAvdJson(jstringToStd(env, name)));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nEmulatorEndpointJson(JNIEnv *env, jclass, jstring serial) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.emulatorEndpointJson(jstringToStd(env, serial)));
}
extern "C" JNIEXPORT jstring JNICALL Java_nativecore_NativeEngine_nSkinLayoutJson(JNIEnv *env, jclass, jstring skinPath) {
    ensureDeviceLogSink();
    return stdToJstring(env, deviceManager.skinLayoutJson(jstringToStd(env, skinPath)));
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nSetSkinMask(JNIEnv *env, jclass, jstring maskPath, jint cornerRadius, jint displayWidth) {
    engine.setSkinMask(jstringToStd(env, maskPath), cornerRadius, displayWidth);
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_nativecore_NativeEngine_nDecodeImageRgba(JNIEnv *env, jclass, jstring filePath, jintArray outDims) {
    std::vector<uint8_t> rgba;
    int w = 0, h = 0;
    if (!Engine::decodeImageFileRgba(jstringToStd(env, filePath), w, h, rgba) || rgba.empty()) {
        return nullptr;
    }
    if (outDims && env->GetArrayLength(outDims) >= 2) {
        jint dims[2] = { jint(w), jint(h) };
        env->SetIntArrayRegion(outDims, 0, 2, dims);
    }
    jbyteArray arr = env->NewByteArray(jsize(rgba.size()));
    if (!arr) return nullptr;
    env->SetByteArrayRegion(arr, 0, jsize(rgba.size()), reinterpret_cast<const jbyte *>(rgba.data()));
    return arr;
}
extern "C" JNIEXPORT void JNICALL Java_nativecore_NativeEngine_nShutdownEmulators(JNIEnv *, jclass) {
    deviceManager.shutdownAll();
}
