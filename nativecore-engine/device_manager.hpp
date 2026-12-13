#pragma once

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#else
#include <arpa/inet.h>
#include <netinet/in.h>
#include <signal.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <functional>
#include <mutex>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>
#include <vector>

namespace nativecore {

namespace fs = std::filesystem;

struct ProcessResult {
    int exitCode = -1;
    std::string output;
    bool timedOut = false;
};

struct EmulatorEndpointInfo {
    std::string serial;
    std::string avdName;
    int grpcPort = 0;
    std::string grpcToken;
    unsigned long pid = 0;
};

struct AdbDeviceInfo {
    std::string id;
    std::string name;
    std::string kind;
    std::string state;
    std::string avdName;
    int grpcPort = 0;
    bool managed = false;
};

struct AvdInfo {
    std::string name;
    std::string displayName;
    std::string abi;
    std::string target;
    int apiLevel = 0;
    std::string apiText;
    std::string androidVersion;
    std::string device;
    std::string resolution;
    int ramMb = 0;
    bool playStore = false;
    std::string runningSerial;
    int grpcPort = 0;
    std::string state = "stopped";
    std::string iniPath;
    std::string skinName;
    std::string skinPath;
};

struct SystemImageInfo {
    std::string pkg;
    std::string api;
    std::string tag;
    std::string abi;
    std::string display;
};

class DeviceManager {
public:
    using LogCallback = std::function<void(const std::string&)>;

    DeviceManager() = default;
    ~DeviceManager() {
        shutdownAll();
    }

    DeviceManager(const DeviceManager&) = delete;
    DeviceManager& operator=(const DeviceManager&) = delete;

    void setLogCallback(LogCallback cb) {
        std::lock_guard<std::mutex> lock(logMutex_);
        logCb_ = std::move(cb);
    }

    std::string sdkStatusJson() const {
        const fs::path sdk = resolveSdkRoot();
        const fs::path adb = resolveAdbPath(sdk);
        const fs::path emu = resolveEmulatorPath(sdk);
        const fs::path avdm = resolveAvdManagerPath(sdk);
        const fs::path avdHome = resolveAvdHome();

        std::ostringstream os;
        os << '{'
           << "\"sdkRoot\":" << jsonQuote(pathUtf8(sdk)) << ','
           << "\"adb\":" << jsonQuote(pathUtf8(adb)) << ','
           << "\"emulator\":" << jsonQuote(pathUtf8(emu)) << ','
           << "\"avdmanager\":" << jsonQuote(pathUtf8(avdm)) << ','
           << "\"avdHome\":" << jsonQuote(pathUtf8(avdHome)) << ','
           << "\"ready\":" << ((!adb.empty() && !emu.empty()) ? "true" : "false")
           << '}';
        return os.str();
    }

    std::string listDevicesJson() {
        pruneDeadProcesses();
        const fs::path sdk = resolveSdkRoot();
        const fs::path adb = resolveAdbPath(sdk);
        const auto endpoints = scanRunningEndpoints();

        std::vector<AdbDeviceInfo> items;
        if (!adb.empty()) {
            const ProcessResult res = runProcess(adb, {"devices", "-l"}, {}, 8000);
            if (res.exitCode == 0) {
                items = parseAdbDevices(res.output, endpoints, adb);
            }
        }

        std::lock_guard<std::mutex> lock(procMutex_);
        for (auto& d : items) {
            if (!d.avdName.empty() && tracked_.find(d.avdName) != tracked_.end()) {
                d.managed = true;
            }
        }

        std::ostringstream os;
        os << '[';
        for (size_t i = 0; i < items.size(); ++i) {
            if (i > 0) os << ',';
            const auto& d = items[i];
            os << '{'
               << "\"id\":" << jsonQuote(d.id) << ','
               << "\"name\":" << jsonQuote(d.name) << ','
               << "\"kind\":" << jsonQuote(d.kind) << ','
               << "\"state\":" << jsonQuote(d.state) << ','
               << "\"avdName\":" << jsonQuote(d.avdName) << ','
               << "\"grpcPort\":" << d.grpcPort << ','
               << "\"managed\":" << (d.managed ? "true" : "false")
               << '}';
        }
        os << ']';
        return os.str();
    }

    std::string listProfilesJson() {
        const auto manager = resolveAvdManagerPath(resolveSdkRoot());
        if (manager.empty()) return "[]";
        const auto result = runProcess(manager, {"list", "device", "-c"}, {}, 20000);
        if (result.exitCode != 0) return "[]";
        std::string json = "[";
        for (const auto& line : splitLines(result.output)) {
            const auto profile = trim(line);
            if (!isValidDeviceProfile(profile)) continue;
            if (json.size() > 1) json += ',';
            json += jsonQuote(profile);
        }
        return json + "]";
    }

    std::string listAvdsJson() {
        pruneDeadProcesses();
        const fs::path sdk = resolveSdkRoot();
        const fs::path avdHome = resolveAvdHome();
        const fs::path emu = resolveEmulatorPath(sdk);
        const auto endpoints = scanRunningEndpoints();

        std::vector<AvdInfo> avds;
        std::unordered_map<std::string, size_t> indexByName;

        std::error_code ec;
        if (!avdHome.empty() && fs::exists(avdHome, ec)) {
            for (const auto& entry : fs::directory_iterator(avdHome, ec)) {
                if (ec) break;
                const fs::path p = entry.path();
                if (entry.is_regular_file(ec) && p.extension() == ".ini") {
                    const std::string name = pathUtf8(p.stem());
                    if (!isValidAvdName(name)) continue;

                    const auto rootIni = parseIniFile(p);
                    fs::path avdDir = avdHome / (name + ".avd");
                    // Android Studio may move the data folder independently of its registration.
                    for (const char* key : {"path", "path.rel"}) {
                        const auto value = getOrEmpty(rootIni, key);
                        if (value.empty()) continue;
                        auto candidate = utf8Path(value);
                        if (candidate.is_relative()) candidate = avdHome.parent_path() / candidate;
                        if (fs::is_regular_file(candidate / "config.ini", ec)) {
                            avdDir = candidate;
                            break;
                        }
                    }

                    AvdInfo info;
                    info.name = name;
                    info.displayName = name;
                    info.iniPath = pathUtf8(p);

                    auto itTarget = rootIni.find("target");
                    if (itTarget != rootIni.end()) {
                        info.target = itTarget->second;
                        info.apiLevel = parseApiLevel(info.target);
                        info.apiText = parseApiText(info.target);
                    }

                    const fs::path cfgPath = avdDir / "config.ini";
                    std::string rawSkinPath;
                    if (fs::exists(cfgPath, ec)) {
                        const auto cfg = parseIniFile(cfgPath);
                        if (auto it = cfg.find("avd.ini.displayname"); it != cfg.end() && !it->second.empty()) {
                            info.displayName = it->second;
                        }
                        if (auto it = cfg.find("abi.type"); it != cfg.end()) {
                            info.abi = it->second;
                        }
                        if (auto it = cfg.find("hw.device.name"); it != cfg.end()) {
                            info.device = it->second;
                        }
                        if (auto it = cfg.find("skin.name"); it != cfg.end()) {
                            info.skinName = it->second;
                        }
                        if (auto it = cfg.find("skin.path"); it != cfg.end()) {
                            rawSkinPath = it->second;
                        }
                        if (auto it = cfg.find("PlayStore.enabled"); it != cfg.end()) {
                            info.playStore = (toLower(it->second) == "true" || it->second == "yes");
                        }
                        if (auto it = cfg.find("hw.ramSize"); it != cfg.end()) {
                            info.ramMb = parseInt(it->second, 0);
                        }
                        std::string w = getOrEmpty(cfg, "hw.lcd.width");
                        std::string h = getOrEmpty(cfg, "hw.lcd.height");
                        std::string dpi = getOrEmpty(cfg, "hw.lcd.density");
                        if (!w.empty() && !h.empty()) {
                            info.resolution = w + "x" + h + (dpi.empty() ? "" : (" @ " + dpi + "dpi"));
                        }
                        std::string sysDir = getOrEmpty(cfg, "image.sysdir.1");
                        if (info.apiLevel == 0) {
                            info.apiLevel = parseApiLevel(sysDir);
                        }
                        std::string cfgApiText = parseApiText(sysDir);
                        if (!cfgApiText.empty()) {
                            info.apiText = cfgApiText;
                        }
                    }
                    if (info.apiText.empty() && info.apiLevel > 0) {
                        info.apiText = std::to_string(info.apiLevel);
                    }
                    info.androidVersion = formatAndroidVersion(info.apiLevel);
                    if (info.skinName.empty()) {
                        info.skinName = info.device;
                    }
                    info.skinPath = pathUtf8(resolveSkinDir(sdk, rawSkinPath, info.skinName, info.device));

                    indexByName[name] = avds.size();
                    avds.push_back(std::move(info));
                }
            }
        }

        if (!emu.empty()) {
            const ProcessResult res = runProcess(emu, {"-list-avds"}, {}, 8000);
            if (res.exitCode == 0) {
                for (const auto& rawLine : splitLines(res.output)) {
                    const std::string name = trim(rawLine);
                    if (!isValidAvdName(name)) continue;
                    if (indexByName.find(name) == indexByName.end()) {
                        AvdInfo info;
                        info.name = name;
                        info.displayName = name;
                        indexByName[name] = avds.size();
                        avds.push_back(std::move(info));
                    }
                }
            }
        }

        for (auto& avd : avds) {
            for (const auto& ep : endpoints) {
                if (ep.avdName == avd.name ||
                    replaceChar(ep.avdName, ' ', '_') == avd.name ||
                    ep.avdName == avd.displayName) {
                    avd.runningSerial = ep.serial;
                    avd.grpcPort = ep.grpcPort;
                    avd.state = "running";
                    break;
                }
            }
        }

        std::sort(avds.begin(), avds.end(), [](const AvdInfo& a, const AvdInfo& b) {
            if (a.state != b.state) return a.state == "running";
            return toLower(a.displayName) < toLower(b.displayName);
        });

        std::ostringstream os;
        os << '[';
        for (size_t i = 0; i < avds.size(); ++i) {
            if (i > 0) os << ',';
            const auto& a = avds[i];
            os << '{'
               << "\"name\":" << jsonQuote(a.name) << ','
               << "\"displayName\":" << jsonQuote(a.displayName) << ','
               << "\"abi\":" << jsonQuote(a.abi) << ','
               << "\"target\":" << jsonQuote(a.target) << ','
               << "\"apiLevel\":" << a.apiLevel << ','
               << "\"apiText\":" << jsonQuote(a.apiText) << ','
               << "\"androidVersion\":" << jsonQuote(a.androidVersion) << ','
               << "\"device\":" << jsonQuote(a.device) << ','
               << "\"resolution\":" << jsonQuote(a.resolution) << ','
               << "\"ramMb\":" << a.ramMb << ','
               << "\"playStore\":" << (a.playStore ? "true" : "false") << ','
               << "\"runningSerial\":" << jsonQuote(a.runningSerial) << ','
               << "\"grpcPort\":" << a.grpcPort << ','
               << "\"state\":" << jsonQuote(a.state) << ','
               << "\"skinName\":" << jsonQuote(a.skinName) << ','
               << "\"skinPath\":" << jsonQuote(a.skinPath)
               << '}';
        }
        os << ']';
        return os.str();
    }

    std::string listSystemImagesJson() const {
        const fs::path sdk = resolveSdkRoot();
        std::vector<SystemImageInfo> images;
        std::error_code ec;
        const fs::path sysRoot = sdk / "system-images";
        if (!sdk.empty() && fs::exists(sysRoot, ec)) {
            for (const auto& apiDir : fs::directory_iterator(sysRoot, ec)) {
                if (!apiDir.is_directory(ec)) continue;
                const std::string api = pathUtf8(apiDir.path().filename());
                for (const auto& tagDir : fs::directory_iterator(apiDir.path(), ec)) {
                    if (!tagDir.is_directory(ec)) continue;
                    const std::string tag = pathUtf8(tagDir.path().filename());
                    for (const auto& abiDir : fs::directory_iterator(tagDir.path(), ec)) {
                        if (!abiDir.is_directory(ec)) continue;
                        const std::string abi = pathUtf8(abiDir.path().filename());
                        const fs::path p = abiDir.path();
                        if (!fs::exists(p / "system.img", ec) && !fs::exists(p / "source.properties", ec)) {
                            continue;
                        }
                        SystemImageInfo img;
                        img.api = api;
                        img.tag = tag;
                        img.abi = abi;
                        img.pkg = "system-images;" + api + ";" + tag + ";" + abi;
                        img.display = formatSystemImageDisplay(api, tag, abi);
                        images.push_back(std::move(img));
                    }
                }
            }
        }

        std::sort(images.begin(), images.end(), [](const SystemImageInfo& a, const SystemImageInfo& b) {
            return a.pkg > b.pkg;
        });

        std::ostringstream os;
        os << '[';
        for (size_t i = 0; i < images.size(); ++i) {
            if (i > 0) os << ',';
            const auto& img = images[i];
            os << '{'
               << "\"pkg\":" << jsonQuote(img.pkg) << ','
               << "\"api\":" << jsonQuote(img.api) << ','
               << "\"tag\":" << jsonQuote(img.tag) << ','
               << "\"abi\":" << jsonQuote(img.abi) << ','
               << "\"display\":" << jsonQuote(img.display)
               << '}';
        }
        os << ']';
        return os.str();
    }

    std::string emulatorEndpointJson(const std::string& serial) const {
        if (!isValidSerial(serial)) {
            return "{}";
        }
        for (const auto& ep : scanRunningEndpoints()) {
            if (ep.serial == serial) {
                std::ostringstream os;
                os << '{'
                   << "\"serial\":" << jsonQuote(ep.serial) << ','
                   << "\"avdName\":" << jsonQuote(ep.avdName) << ','
                   << "\"port\":" << ep.grpcPort << ','
                   << "\"token\":" << jsonQuote(ep.grpcToken)
                   << '}';
                return os.str();
            }
        }
        return "{}";
    }

    std::string launchAvdJson(const std::string& avdName, bool coldBoot, bool docked) {
        if (!isValidAvdName(avdName)) {
            return resultJson(false, "", 0, "Invalid AVD name");
        }
        pruneDeadProcesses();

        const fs::path sdk = resolveSdkRoot();
        const fs::path adb = resolveAdbPath(sdk);
        const fs::path emu = resolveEmulatorPath(sdk);
        if (emu.empty() || adb.empty()) {
            return resultJson(false, "", 0, "Android SDK emulator or adb not found");
        }

        // The gRPC endpoint appears before Android can accept shell commands.
        auto booted = [&](const std::string& serial) {
            return !serial.empty() && trim(runProcess(adb, {"-s", serial, "shell", "getprop", "sys.boot_completed"}, {}, 4000).output) == "1";
        };
        // Check if already running.
        for (const auto& ep : scanRunningEndpoints()) {
            if (ep.avdName == avdName || replaceChar(ep.avdName, ' ', '_') == avdName) {
                emitLog("device-manager: AVD already running at " + ep.serial);
                const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(90);
                while (!booted(ep.serial)) {
                    if (std::chrono::steady_clock::now() >= deadline)
                        return resultJson(false, ep.serial, ep.grpcPort, "Timed out waiting for Android emulator boot");
                    std::this_thread::sleep_for(std::chrono::seconds(1));
                }
                return resultJson(true, ep.serial, ep.grpcPort, "");
            }
        }

        const int grpcPort = findFreeLoopbackPort();
        if (grpcPort <= 0) {
            return resultJson(false, "", 0, "Failed to reserve gRPC port");
        }

        std::vector<std::string> args = {
            "-avd", avdName,
            "-grpc", std::to_string(grpcPort),
            "-grpc-use-token",
            "-accel", "on",
            "-gpu", "host",
            "-feature", "-Vulkan",
            "-no-boot-anim",
            "-no-audio",
            "-cores", std::thread::hardware_concurrency() >= 8 ? "4" : "2",
            "-memory", "2048",
            "-netfast"
        };
        if (coldBoot) {
            args.emplace_back("-no-snapshot-load");
        }
        if (docked) {
            args.emplace_back("-qt-hide-window");
        }

        emitLog("device-manager: launching AVD " + avdName +
                (coldBoot ? " [cold-boot]" : "") +
                (docked ? " [docked]" : " [windowed]") +
                " on gRPC :" + std::to_string(grpcPort));

        unsigned long spawnedPid = 0;
        if (!spawnDetachedEmulator(avdName, emu, args, spawnedPid)) {
            return resultJson(false, "", 0, "Failed to spawn Android emulator process");
        }

        const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(90);
        std::string resolvedSerial;
        int resolvedGrpcPort = grpcPort;

        while (std::chrono::steady_clock::now() < deadline) {
            if (!isPidAlive(spawnedPid)) {
                removeTracked(avdName);
                return resultJson(false, "", 0, "Emulator process exited during boot");
            }

            for (const auto& ep : scanRunningEndpoints()) {
                if (ep.pid == spawnedPid || ep.avdName == avdName || replaceChar(ep.avdName, ' ', '_') == avdName) {
                    resolvedSerial = ep.serial;
                    if (ep.grpcPort > 0) resolvedGrpcPort = ep.grpcPort;
                    break;
                }
            }

            if (resolvedSerial.empty()) {
                const ProcessResult devRes = runProcess(adb, {"devices"}, {}, 4000);
                for (const auto& line : splitLines(devRes.output)) {
                    const auto tab = line.find('\t');
                    if (tab == std::string::npos) continue;
                    const std::string id = trim(line.substr(0, tab));
                    const std::string st = trim(line.substr(tab + 1));
                    if (id.rfind("emulator-", 0) == 0 && st == "device") {
                        const ProcessResult nameRes = runProcess(adb, {"-s", id, "emu", "avd", "name"}, {}, 4000);
                        const auto nameLines = splitLines(nameRes.output);
                        if (!nameLines.empty() && trim(nameLines[0]) == avdName) {
                            resolvedSerial = id;
                            break;
                        }
                    }
                }
            }

            if (booted(resolvedSerial)) {
                emitLog("device-manager: " + resolvedSerial + " booted cleanly");
                return resultJson(true, resolvedSerial, resolvedGrpcPort, "");
            }

            std::this_thread::sleep_for(std::chrono::milliseconds(1000));
        }

        return resultJson(false, resolvedSerial, resolvedGrpcPort, "Timed out waiting for Android emulator boot");
    }

    std::string stopEmulatorJson(const std::string& serial) {
        if (!isValidSerial(serial)) {
            return opJson(false, "Invalid device serial");
        }
        const fs::path sdk = resolveSdkRoot();
        const fs::path adb = resolveAdbPath(sdk);
        if (adb.empty()) {
            return opJson(false, "adb not found");
        }

        emitLog("device-manager: stopping " + serial);
        std::string avdName;
        unsigned long runningPid = 0;
        for (const auto& ep : scanRunningEndpoints()) {
            if (ep.serial == serial) {
                avdName = ep.avdName;
                runningPid = ep.pid;
                break;
            }
        }

        const ProcessResult res = runProcess(adb, {"-s", serial, "emu", "kill"}, {}, 8000);
        if (runningPid != 0) {
            const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(5);
            while (std::chrono::steady_clock::now() < deadline && isPidAlive(runningPid)) {
                std::this_thread::sleep_for(std::chrono::milliseconds(150));
            }
            if (isPidAlive(runningPid)) {
                terminatePid(runningPid);
            }
        }
        if (!avdName.empty()) {
            removeTracked(avdName);
        }
        pruneDeadProcesses();

        const bool ok = (res.exitCode == 0 || runningPid == 0 || !isPidAlive(runningPid));
        return opJson(ok, ok ? "" : ("adb emu kill failed: " + trim(res.output)));
    }

    std::string connectAdbJson(const std::string& target) {
        if (!isValidSerial(target) || target.rfind("-", 0) == 0) {
            return opJson(false, "Enter a valid ADB target such as 192.168.1.50:5555");
        }
        const fs::path sdk = resolveSdkRoot();
        const fs::path adb = resolveAdbPath(sdk);
        if (adb.empty()) {
            return opJson(false, "adb not found. Set ANDROID_HOME or install Android SDK platform-tools.");
        }
        emitLog("device-manager: adb connect " + target);
        const ProcessResult res = runProcess(adb, {"connect", target}, {}, 10000);
        const std::string out = trim(res.output);
        const std::string lower = toLower(out);
        const bool ok = (res.exitCode == 0) &&
            (lower.find("connected to") != std::string::npos || lower.find("already connected") != std::string::npos);
        std::ostringstream os;
        os << "{\"ok\":" << (ok ? "true" : "false")
           << ",\"output\":" << jsonQuote(out)
           << ",\"error\":" << jsonQuote(ok ? "" : (out.empty() ? "adb connect failed" : out))
           << '}';
        return os.str();
    }

    std::string wipeAvdJson(const std::string& avdName) {
        if (!isValidAvdName(avdName)) {
            return opJson(false, "Invalid AVD name");
        }
        for (const auto& ep : scanRunningEndpoints()) {
            if (ep.avdName == avdName || replaceChar(ep.avdName, ' ', '_') == avdName) {
                return opJson(false, "Stop the running emulator before wiping data");
            }
        }

        const fs::path avdDir = resolveAvdHome() / (avdName + ".avd");
        std::error_code ec;
        if (!fs::exists(avdDir, ec)) {
            return opJson(false, "AVD directory not found");
        }

        const char* targets[] = {
            "userdata-qemu.img",
            "userdata-qemu.img.qcow2",
            "cache.img",
            "cache.img.qcow2",
            "encryptionkey.img",
            "encryptionkey.img.qcow2",
            "sdcard.img.qcow2",
            "read-snapshot.txt",
            "hardware-qemu.ini.lock",
            "multiinstance.lock"
        };
        for (const char* name : targets) {
            fs::remove(avdDir / name, ec);
        }
        fs::remove_all(avdDir / "snapshots", ec);
        emitLog("device-manager: wiped user data for AVD " + avdName);
        return opJson(true, "");
    }

    std::string createAvdJson(const std::string& avdName, const std::string& sysImagePkg, const std::string& deviceProfile) {
        if (!isValidAvdName(avdName)) {
            return opJson(false, "AVD name must match [A-Za-z0-9._-]+");
        }
        if (!isValidSystemImagePkg(sysImagePkg)) {
            return opJson(false, "Invalid system image package ID");
        }
        if (!deviceProfile.empty() && !isValidDeviceProfile(deviceProfile)) {
            return opJson(false, "Invalid device profile");
        }

        const fs::path sdk = resolveSdkRoot();
        const fs::path avdm = resolveAvdManagerPath(sdk);
        if (avdm.empty()) {
            return opJson(false, "avdmanager not found in Android SDK cmdline-tools");
        }

        std::vector<std::string> args = {"create", "avd", "-n", avdName, "-k", sysImagePkg};
        if (!deviceProfile.empty()) {
            args.emplace_back("-d");
            args.emplace_back(deviceProfile);
        }

        emitLog("device-manager: creating AVD " + avdName + " (" + sysImagePkg + ")");
        const ProcessResult res = runProcess(avdm, args, "no\n", 30000);
        if (res.exitCode != 0) {
            return opJson(false, trim(res.output).empty() ? "avdmanager create failed" : trim(res.output));
        }

        // Ensure hardware keyboard + matching SDK skin defaults exist cleanly.
        const fs::path cfgPath = resolveAvdHome() / (avdName + ".avd") / "config.ini";
        std::error_code ec;
        if (fs::exists(cfgPath, ec)) {
            std::ofstream out(cfgPath, std::ios::app | std::ios::binary);
            if (out.is_open()) {
                out << "\nhw.keyboard = yes\n";
                fs::path skinDir = resolveSkinDir(sdk, "", deviceProfile, deviceProfile);
                if (!skinDir.empty()) {
                    std::string sname = pathUtf8(skinDir.filename());
                    out << "skin.name = " << sname << "\n";
                    out << "skin.path = " << pathUtf8(skinDir) << "\n";
                    out << "skin.dynamic = yes\n";
                }
            }
        }
        emitLog("device-manager: created AVD " + avdName);
        return opJson(true, "");
    }

    std::string skinLayoutJson(const std::string& rawSkinPath) const {
        if (rawSkinPath.empty()) return "{}";
        std::error_code ec;
        fs::path dir = utf8Path(rawSkinPath);
        if (!fs::exists(dir, ec) || !fs::is_directory(dir, ec)) {
            dir = resolveSkinDir(resolveSdkRoot(), "", rawSkinPath, rawSkinPath);
        }
        if (dir.empty() || !fs::exists(dir / "layout", ec)) {
            return "{}";
        }
        std::ifstream in(dir / "layout", std::ios::binary);
        if (!in.is_open()) return "{}";

        int displayW = 0, displayH = 0, cornerRadius = 32;
        int outerW = 0, outerH = 0, displayX = 0, displayY = 0;
        std::string backName, maskName;

        std::vector<std::string> stack;
        std::string line;
        while (std::getline(in, line)) {
            std::string t = trim(line);
            if (t.empty() || t[0] == '#') continue;
            if (t.back() == '{') {
                std::string name = trim(t.substr(0, t.size() - 1));
                stack.push_back(name);
                continue;
            }
            if (t == "}") {
                if (!stack.empty()) stack.pop_back();
                continue;
            }
            std::istringstream ss(t);
            std::string key, val;
            if (!(ss >> key >> val)) continue;

            std::string ctx;
            for (const auto& s : stack) ctx += s + ".";
            if (ctx == "parts.device.display.") {
                if (key == "width") displayW = parseInt(val, displayW);
                else if (key == "height") displayH = parseInt(val, displayH);
                else if (key == "corner_radius") cornerRadius = parseInt(val, cornerRadius);
            } else if (ctx == "parts.portrait.background." && key == "image") {
                backName = val;
            } else if (ctx == "parts.portrait.foreground." && key == "mask") {
                maskName = val;
            } else if (ctx == "layouts.portrait.") {
                if (key == "width") outerW = parseInt(val, outerW);
                else if (key == "height") outerH = parseInt(val, outerH);
            } else if (ctx == "layouts.portrait.part2.") {
                if (key == "x") displayX = parseInt(val, displayX);
                else if (key == "y") displayY = parseInt(val, displayY);
            }
        }

        fs::path backPath = backName.empty() ? fs::path() : (dir / backName);
        fs::path maskPath = maskName.empty() ? fs::path() : (dir / maskName);
        if (!backPath.empty() && !fs::exists(backPath, ec)) backPath.clear();
        if (!maskPath.empty() && !fs::exists(maskPath, ec)) maskPath.clear();

        std::ostringstream os;
        os << '{'
           << "\"skinPath\":" << jsonQuote(pathUtf8(dir)) << ','
           << "\"outerW\":" << outerW << ','
           << "\"outerH\":" << outerH << ','
           << "\"displayX\":" << displayX << ','
           << "\"displayY\":" << displayY << ','
           << "\"displayW\":" << displayW << ','
           << "\"displayH\":" << displayH << ','
           << "\"cornerRadius\":" << cornerRadius << ','
           << "\"backImage\":" << jsonQuote(pathUtf8(backPath)) << ','
           << "\"maskImage\":" << jsonQuote(pathUtf8(maskPath))
           << '}';
        return os.str();
    }

    std::string deleteAvdJson(const std::string& avdName) {
        if (!isValidAvdName(avdName)) {
            return opJson(false, "Invalid AVD name");
        }
        for (const auto& ep : scanRunningEndpoints()) {
            if (ep.avdName == avdName || replaceChar(ep.avdName, ' ', '_') == avdName) {
                return opJson(false, "Stop the running emulator before deleting this AVD");
            }
        }

        const fs::path sdk = resolveSdkRoot();
        const fs::path avdm = resolveAvdManagerPath(sdk);
        if (!avdm.empty()) {
            const ProcessResult res = runProcess(avdm, {"delete", "avd", "-n", avdName}, {}, 15000);
            if (res.exitCode == 0) {
                emitLog("device-manager: deleted AVD " + avdName);
                return opJson(true, "");
            }
        }

        const fs::path avdHome = resolveAvdHome();
        std::error_code ec;
        bool removedAny = fs::remove(avdHome / (avdName + ".ini"), ec);
        removedAny = (fs::remove_all(avdHome / (avdName + ".avd"), ec) > 0) || removedAny;
        if (removedAny) {
            emitLog("device-manager: deleted AVD " + avdName);
            return opJson(true, "");
        }
        return opJson(false, "Failed to delete AVD " + avdName);
    }

    void shutdownAll() {
        std::vector<TrackedProc> copy;
        {
            std::lock_guard<std::mutex> lock(procMutex_);
            for (auto& kv : tracked_) {
                copy.push_back(kv.second);
            }
            tracked_.clear();
        }
        const fs::path adb = resolveAdbPath(resolveSdkRoot());
        for (auto& tp : copy) {
            if (!adb.empty()) {
                for (const auto& ep : scanRunningEndpoints()) {
                    if (ep.pid == tp.pid) {
                        runProcess(adb, {"-s", ep.serial, "emu", "kill"}, {}, 3000);
                        break;
                    }
                }
            }
            if (isPidAlive(tp.pid)) {
                terminatePid(tp.pid);
            }
#ifdef _WIN32
            if (tp.processHandle != nullptr) {
                CloseHandle(tp.processHandle);
                tp.processHandle = nullptr;
            }
#endif
        }
    }

private:
    struct TrackedProc {
        std::string avdName;
        unsigned long pid = 0;
#ifdef _WIN32
        HANDLE processHandle = nullptr;
#endif
    };

    mutable std::mutex logMutex_;
    LogCallback logCb_;
    mutable std::mutex procMutex_;
    std::unordered_map<std::string, TrackedProc> tracked_;

    void emitLog(const std::string& line) const {
        LogCallback cb;
        {
            std::lock_guard<std::mutex> lock(logMutex_);
            cb = logCb_;
        }
        if (cb) {
            cb(line);
        }
    }

    static std::string envVar(const char* name) {
#ifdef _WIN32
        std::wstring wname = utf8ToWide(name);
        DWORD needed = GetEnvironmentVariableW(wname.c_str(), nullptr, 0);
        if (needed == 0) return {};
        std::wstring buf(needed, L'\0');
        DWORD written = GetEnvironmentVariableW(wname.c_str(), buf.data(), needed);
        if (written == 0) return {};
        buf.resize(written);
        return wideToUtf8(buf);
#else
        const char* val = std::getenv(name);
        return val ? std::string(val) : std::string{};
#endif
    }

#ifdef _WIN32
    static std::wstring utf8ToWide(std::string_view s) {
        if (s.empty()) return {};
        int len = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
        if (len <= 0) return {};
        std::wstring out(static_cast<size_t>(len), L'\0');
        MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), len);
        return out;
    }

    static std::string wideToUtf8(std::wstring_view ws) {
        if (ws.empty()) return {};
        int len = WideCharToMultiByte(CP_UTF8, 0, ws.data(), static_cast<int>(ws.size()), nullptr, 0, nullptr, nullptr);
        if (len <= 0) return {};
        std::string out(static_cast<size_t>(len), '\0');
        WideCharToMultiByte(CP_UTF8, 0, ws.data(), static_cast<int>(ws.size()), out.data(), len, nullptr, nullptr);
        return out;
    }
#endif

    static std::string pathUtf8(const fs::path& p) {
        if (p.empty()) return {};
#ifdef _WIN32
        return wideToUtf8(p.wstring());
#else
        return p.string();
#endif
    }

    static fs::path utf8Path(const std::string& s) {
#ifdef _WIN32
        return fs::path(utf8ToWide(s));
#else
        return fs::path(s);
#endif
    }

    static fs::path userHome() {
#ifdef _WIN32
        std::string home = envVar("USERPROFILE");
        if (home.empty()) home = envVar("HOME");
#else
        std::string home = envVar("HOME");
#endif
        return home.empty() ? fs::path() : utf8Path(home);
    }

    static fs::path resolveAvdHome() {
        if (auto value = envVar("ANDROID_AVD_HOME"); !value.empty()) return utf8Path(value);
        for (const char* key : {"ANDROID_EMULATOR_HOME", "ANDROID_USER_HOME"}) {
            if (auto value = envVar(key); !value.empty()) return utf8Path(value) / "avd";
        }
        auto legacy = envVar("ANDROID_SDK_HOME");
        auto home = legacy.empty() ? userHome() : utf8Path(legacy);
        return home.empty() ? fs::path{} : home / ".android" / "avd";
    }

#ifdef _WIN32
    // SDK versions differ in how they interpret ANDROID_USER_HOME. Pass an explicit
    // AVD directory only to child tools, never change the IDE process environment.
    static std::vector<wchar_t> avdEnvironment() {
        if (!envVar("ANDROID_AVD_HOME").empty()) return {};
        const auto home = resolveAvdHome();
        if (home.empty()) return {};
        auto block = GetEnvironmentStringsW();
        if (!block) return {};
        std::wstring entry = L"ANDROID_AVD_HOME=" + home.wstring();
        std::vector<wchar_t> result;
        bool inserted = false;
        auto append = [&](const wchar_t* value) {
            result.insert(result.end(), value, value + wcslen(value) + 1);
        };
        for (auto p = block; *p; p += wcslen(p) + 1) {
            if (_wcsnicmp(p, L"ANDROID_AVD_HOME=", 17) == 0) continue;
            if (!inserted && _wcsicmp(entry.c_str(), p) < 0) {
                append(entry.c_str());
                inserted = true;
            }
            append(p);
        }
        FreeEnvironmentStringsW(block);
        if (!inserted) append(entry.c_str());
        result.push_back(0);
        return result;
    }
#endif

    static fs::path findOnPath(const std::string& exe) {
#ifdef _WIN32
        std::wstring wexe = utf8ToWide(exe);
        wchar_t buf[MAX_PATH * 4]{};
        DWORD n = SearchPathW(nullptr, wexe.c_str(), nullptr, static_cast<DWORD>(std::size(buf)), buf, nullptr);
        if (n > 0 && n < std::size(buf)) {
            return fs::path(std::wstring(buf, n));
        }
        return {};
#else
        std::string pathEnv = envVar("PATH");
        std::istringstream ss(pathEnv);
        std::string dir;
        std::error_code ec;
        while (std::getline(ss, dir, ':')) {
            if (dir.empty()) continue;
            fs::path candidate = fs::path(dir) / exe;
            if (fs::exists(candidate, ec) && !fs::is_directory(candidate, ec)) {
                return candidate;
            }
        }
        return {};
#endif
    }

    static fs::path resolveSdkRoot() {
        std::error_code ec;
        const char* envKeys[] = {"ANDROID_HOME", "ANDROID_SDK_ROOT"};
        for (const char* key : envKeys) {
            if (std::string v = envVar(key); !v.empty()) {
                fs::path p = utf8Path(v);
                if (fs::exists(p, ec)) return p;
            }
        }

        std::vector<fs::path> candidates;
#ifdef _WIN32
        if (std::string local = envVar("LOCALAPPDATA"); !local.empty()) {
            candidates.push_back(utf8Path(local) / "Android" / "Sdk");
        }
        if (fs::path h = userHome(); !h.empty()) {
            candidates.push_back(h / "AppData" / "Local" / "Android" / "Sdk");
        }
#else
        if (fs::path h = userHome(); !h.empty()) {
            candidates.push_back(h / "Android" / "Sdk");
            candidates.push_back(h / "Library" / "Android" / "sdk");
        }
#endif
        for (const auto& c : candidates) {
            if (fs::exists(c, ec)) return c;
        }

#ifdef _WIN32
        if (fs::path adb = findOnPath("adb.exe"); !adb.empty()) {
            return adb.parent_path().parent_path();
        }
#else
        if (fs::path adb = findOnPath("adb"); !adb.empty()) {
            return adb.parent_path().parent_path();
        }
#endif
        return {};
    }

    static fs::path resolveAdbPath(const fs::path& sdk) {
        std::error_code ec;
#ifdef _WIN32
        const std::string bin = "adb.exe";
#else
        const std::string bin = "adb";
#endif
        if (!sdk.empty()) {
            fs::path p = sdk / "platform-tools" / bin;
            if (fs::exists(p, ec)) return p;
        }
        return findOnPath(bin);
    }

    static fs::path resolveEmulatorPath(const fs::path& sdk) {
        std::error_code ec;
#ifdef _WIN32
        const std::string bin = "emulator.exe";
#else
        const std::string bin = "emulator";
#endif
        if (!sdk.empty()) {
            fs::path p = sdk / "emulator" / bin;
            if (fs::exists(p, ec)) return p;
        }
        return findOnPath(bin);
    }

    static fs::path resolveAvdManagerPath(const fs::path& sdk) {
        std::error_code ec;
#ifdef _WIN32
        const std::string bin = "avdmanager.bat";
#else
        const std::string bin = "avdmanager";
#endif
        if (!sdk.empty()) {
            fs::path latest = sdk / "cmdline-tools" / "latest" / "bin" / bin;
            if (fs::exists(latest, ec)) return latest;
            fs::path cmdRoot = sdk / "cmdline-tools";
            if (fs::exists(cmdRoot, ec)) {
                for (const auto& entry : fs::directory_iterator(cmdRoot, ec)) {
                    if (!entry.is_directory(ec)) continue;
                    fs::path p = entry.path() / "bin" / bin;
                    if (fs::exists(p, ec)) return p;
                }
            }
            fs::path legacy = sdk / "tools" / "bin" / bin;
            if (fs::exists(legacy, ec)) return legacy;
        }
        return findOnPath(bin);
    }

    static bool isValidAvdName(std::string_view s) {
        if (s.empty() || s.size() > 128) return false;
        for (unsigned char c : s) {
            if (!std::isalnum(c) && c != '.' && c != '_' && c != '-') return false;
        }
        return true;
    }

    static bool isValidSerial(std::string_view s) {
        if (s.empty() || s.size() > 128) return false;
        for (unsigned char c : s) {
            if (!std::isalnum(c) && c != '.' && c != '_' && c != '-' && c != ':') return false;
        }
        return true;
    }

    static bool isValidSystemImagePkg(std::string_view s) {
        if (s.empty() || s.size() > 192) return false;
        for (unsigned char c : s) {
            if (!std::isalnum(c) && c != '.' && c != '_' && c != '-' && c != ';') return false;
        }
        return true;
    }

    static bool isValidDeviceProfile(std::string_view s) {
        if (s.empty() || s.size() > 128) return false;
        for (unsigned char c : s) {
            if (!std::isalnum(c) && c != '.' && c != '_' && c != '-' && c != ' ') return false;
        }
        return true;
    }

    static std::string trim(std::string_view sv) {
        size_t b = 0;
        while (b < sv.size() && (sv[b] == ' ' || sv[b] == '\t' || sv[b] == '\r' || sv[b] == '\n')) ++b;
        size_t e = sv.size();
        while (e > b && (sv[e - 1] == ' ' || sv[e - 1] == '\t' || sv[e - 1] == '\r' || sv[e - 1] == '\n')) --e;
        return std::string(sv.substr(b, e - b));
    }

    static std::string toLower(std::string s) {
        for (char& c : s) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        return s;
    }

    static std::string replaceChar(std::string s, char from, char to) {
        for (char& c : s) if (c == from) c = to;
        return s;
    }

    static std::vector<std::string> splitLines(std::string_view text) {
        std::vector<std::string> out;
        size_t start = 0;
        while (start <= text.size()) {
            size_t end = text.find('\n', start);
            if (end == std::string_view::npos) {
                std::string tail = std::string(text.substr(start));
                if (!tail.empty() && tail.back() == '\r') tail.pop_back();
                if (!tail.empty()) out.push_back(std::move(tail));
                break;
            }
            std::string line = std::string(text.substr(start, end - start));
            if (!line.empty() && line.back() == '\r') line.pop_back();
            out.push_back(std::move(line));
            start = end + 1;
        }
        return out;
    }

    static std::unordered_map<std::string, std::string> parseIniFile(const fs::path& p) {
        std::unordered_map<std::string, std::string> map;
        std::ifstream in(p, std::ios::binary);
        if (!in.is_open()) return map;
        std::string line;
        while (std::getline(in, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            std::string t = trim(line);
            if (t.empty() || t[0] == '#' || t[0] == ';') continue;
            size_t eq = t.find('=');
            if (eq == std::string::npos) continue;
            std::string k = trim(t.substr(0, eq));
            std::string v = trim(t.substr(eq + 1));
            map[std::move(k)] = std::move(v);
        }
        return map;
    }

    static std::string getOrEmpty(const std::unordered_map<std::string, std::string>& m, const std::string& key) {
        auto it = m.find(key);
        return it == m.end() ? std::string{} : it->second;
    }

    static int parseInt(const std::string& s, int fallback) {
        if (s.empty()) return fallback;
        char* end = nullptr;
        long val = std::strtol(s.c_str(), &end, 10);
        if (end == s.c_str()) return fallback;
        return static_cast<int>(val);
    }

    static int parseApiLevel(std::string_view s) {
        size_t pos = s.find("android-");
        if (pos == std::string_view::npos) return 0;
        pos += 8;
        int api = 0;
        while (pos < s.size() && std::isdigit(static_cast<unsigned char>(s[pos]))) {
            api = api * 10 + (s[pos] - '0');
            ++pos;
        }
        return api;
    }

    static std::string parseApiText(std::string_view s) {
        size_t pos = s.find("android-");
        if (pos == std::string_view::npos) return {};
        pos += 8;
        std::string out;
        while (pos < s.size() && (std::isdigit(static_cast<unsigned char>(s[pos])) || s[pos] == '.')) {
            out.push_back(s[pos]);
            ++pos;
        }
        return out;
    }

    static std::string formatAndroidVersion(int api) {
        switch (api) {
            case 37: return "Android 17.0";
            case 36: return "Android 16.0 (\"Baklava\")";
            case 35: return "Android 15.0 (\"VanillaIceCream\")";
            case 34: return "Android 14.0 (\"UpsideDownCake\")";
            case 33: return "Android 13.0 (\"Tiramisu\")";
            case 32: return "Android 12L";
            case 31: return "Android 12.0";
            case 30: return "Android 11.0";
            default: return api > 0 ? ("Android API " + std::to_string(api)) : "Android";
        }
    }

    static fs::path resolveSkinDir(
        const fs::path& sdk,
        const std::string& rawSkinPath,
        const std::string& skinName,
        const std::string& deviceName
    ) {
        std::error_code ec;
        if (!rawSkinPath.empty() && rawSkinPath != "_no_skin") {
            fs::path p = utf8Path(rawSkinPath);
            if (fs::exists(p / "layout", ec)) return p;
        }
        std::vector<std::string> names;
        if (!skinName.empty() && skinName != "_no_skin") names.push_back(skinName);
        if (!deviceName.empty() && deviceName != skinName) names.push_back(deviceName);
        for (const auto& n : names) {
            if (!sdk.empty()) {
                fs::path sdkSkin = sdk / "skins" / n;
                if (fs::exists(sdkSkin / "layout", ec)) return sdkSkin;
            }
#ifdef _WIN32
            fs::path studioSkin = fs::path("C:/Program Files/Android/Android Studio/plugins/android/resources/device-art-resources") / n;
            if (fs::exists(studioSkin / "layout", ec)) return studioSkin;
#endif
        }
        return {};
    }

    static std::string formatSystemImageDisplay(const std::string& api, const std::string& tag, const std::string& abi) {
        std::string prettyTag = tag;
        if (tag == "google_apis_playstore") prettyTag = "Google Play";
        else if (tag == "google_apis") prettyTag = "Google APIs";
        else if (tag == "default") prettyTag = "AOSP";
        else if (tag == "google_apis_playstore_ps16k") prettyTag = "Google Play (16KB)";
        std::string prettyApi = api;
        if (api.rfind("android-", 0) == 0) {
            prettyApi = "API " + api.substr(8);
        }
        return prettyApi + " - " + prettyTag + " (" + abi + ")";
    }

    static std::string jsonQuote(std::string_view s) {
        std::string out = "\"";
        out.reserve(s.size() + 4);
        for (unsigned char c : s) {
            switch (c) {
                case '\"': out += "\\\""; break;
                case '\\': out += "\\\\"; break;
                case '\b': out += "\\b"; break;
                case '\f': out += "\\f"; break;
                case '\n': out += "\\n"; break;
                case '\r': out += "\\r"; break;
                case '\t': out += "\\t"; break;
                default:
                    if (c < 0x20) {
                        char buf[8];
                        std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                        out += buf;
                    } else {
                        out.push_back(static_cast<char>(c));
                    }
                    break;
            }
        }
        out.push_back('\"');
        return out;
    }

    static std::string opJson(bool ok, const std::string& error) {
        std::ostringstream os;
        os << "{\"ok\":" << (ok ? "true" : "false")
           << ",\"error\":" << jsonQuote(error) << '}';
        return os.str();
    }

    static std::string resultJson(bool ok, const std::string& serial, int grpcPort, const std::string& error) {
        std::ostringstream os;
        os << "{\"ok\":" << (ok ? "true" : "false")
           << ",\"serial\":" << jsonQuote(serial)
           << ",\"grpcPort\":" << grpcPort
           << ",\"error\":" << jsonQuote(error) << '}';
        return os.str();
    }

    static bool isPidAlive(unsigned long pid) {
        if (pid == 0) return false;
#ifdef _WIN32
        HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
        if (!h) return false;
        DWORD code = 0;
        BOOL ok = GetExitCodeProcess(h, &code);
        CloseHandle(h);
        return ok && code == STILL_ACTIVE;
#else
        return kill(static_cast<pid_t>(pid), 0) == 0;
#endif
    }

    static void terminatePid(unsigned long pid) {
        if (pid == 0) return;
#ifdef _WIN32
        HANDLE h = OpenProcess(PROCESS_TERMINATE, FALSE, pid);
        if (h) {
            TerminateProcess(h, 0);
            CloseHandle(h);
        }
#else
        kill(static_cast<pid_t>(pid), SIGTERM);
#endif
    }

    static int findFreeLoopbackPort() {
#ifdef _WIN32
        WSADATA wsa{};
        WSAStartup(MAKEWORD(2, 2), &wsa);
        SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (s == INVALID_SOCKET) return 0;
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = 0;
        int port = 0;
        if (bind(s, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0) {
            int len = sizeof(addr);
            if (getsockname(s, reinterpret_cast<sockaddr*>(&addr), &len) == 0) {
                port = ntohs(addr.sin_port);
            }
        }
        closesocket(s);
        return port;
#else
        int s = socket(AF_INET, SOCK_STREAM, 0);
        if (s < 0) return 0;
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = 0;
        int port = 0;
        if (bind(s, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0) {
            socklen_t len = sizeof(addr);
            if (getsockname(s, reinterpret_cast<sockaddr*>(&addr), &len) == 0) {
                port = ntohs(addr.sin_port);
            }
        }
        close(s);
        return port;
#endif
    }

    std::vector<EmulatorEndpointInfo> scanRunningEndpoints() const {
        std::vector<fs::path> dirs;
        std::error_code ec;
#ifdef _WIN32
        if (std::string local = envVar("LOCALAPPDATA"); !local.empty()) {
            dirs.push_back(utf8Path(local) / "Temp" / "avd" / "running");
        }
        if (std::string tmp = envVar("TEMP"); !tmp.empty()) {
            dirs.push_back(utf8Path(tmp) / "avd" / "running");
        }
#endif
        if (fs::path avdHome = resolveAvdHome(); !avdHome.empty()) {
            dirs.push_back(avdHome / "running");
        }
        if (fs::path home = userHome(); !home.empty()) {
            dirs.push_back(home / ".android" / "avd" / "running");
        }

        std::vector<EmulatorEndpointInfo> out;
        std::unordered_map<std::string, bool> seenSerial;

        for (const auto& dir : dirs) {
            if (!fs::exists(dir, ec)) continue;
            for (const auto& entry : fs::directory_iterator(dir, ec)) {
                if (!entry.is_regular_file(ec)) continue;
                const fs::path p = entry.path();
                const std::string fn = pathUtf8(p.filename());
                if (fn.rfind("pid_", 0) != 0 || p.extension() != ".ini") continue;

                unsigned long pid = 0;
                const std::string pidStr = fn.substr(4, fn.size() - 8);
                pid = static_cast<unsigned long>(parseInt(pidStr, 0));
                if (pid != 0 && !isPidAlive(pid)) continue;

                const auto kv = parseIniFile(p);
                const std::string portSerial = getOrEmpty(kv, "port.serial");
                const int grpcPort = parseInt(getOrEmpty(kv, "grpc.port"), 0);
                const std::string grpcToken = getOrEmpty(kv, "grpc.token");
                if (portSerial.empty()) continue;

                EmulatorEndpointInfo ep;
                ep.serial = "emulator-" + portSerial;
                if (seenSerial.count(ep.serial)) continue;
                seenSerial[ep.serial] = true;

                ep.avdName = getOrEmpty(kv, "avd.name");
                if (ep.avdName.empty()) ep.avdName = getOrEmpty(kv, "avd.id");
                ep.grpcPort = grpcPort;
                ep.grpcToken = grpcToken;
                ep.pid = pid;
                out.push_back(std::move(ep));
            }
        }
        return out;
    }

    std::vector<AdbDeviceInfo> parseAdbDevices(
        const std::string& output,
        const std::vector<EmulatorEndpointInfo>& endpoints,
        const fs::path& adbPath
    ) const {
        std::vector<AdbDeviceInfo> out;
        for (const auto& rawLine : splitLines(output)) {
            const std::string line = trim(rawLine);
            if (line.empty() || line.rfind("List of devices", 0) == 0 || line.rfind("*", 0) == 0) {
                continue;
            }
            std::istringstream ss(line);
            std::string id;
            std::string state;
            if (!(ss >> id >> state)) continue;
            if (!isValidSerial(id)) continue;

            std::string model;
            std::string token;
            while (ss >> token) {
                if (token.rfind("model:", 0) == 0) {
                    model = replaceChar(token.substr(6), '_', ' ');
                }
            }

            AdbDeviceInfo info;
            info.id = id;
            info.state = state;
            info.kind = (id.rfind("emulator-", 0) == 0) ? "emulator" : "physical";
            info.name = model.empty() ? id : model;

            for (const auto& ep : endpoints) {
                if (ep.serial == id) {
                    info.avdName = ep.avdName;
                    info.grpcPort = ep.grpcPort;
                    if (!ep.avdName.empty() && model.empty()) {
                        info.name = replaceChar(ep.avdName, '_', ' ');
                    }
                    break;
                }
            }

            if (info.kind == "emulator" && info.avdName.empty() && state == "device" && !adbPath.empty()) {
                const ProcessResult avdRes = runProcess(adbPath, {"-s", id, "emu", "avd", "name"}, {}, 2500);
                const auto lines = splitLines(avdRes.output);
                if (!lines.empty()) {
                    const std::string cand = trim(lines[0]);
                    if (isValidAvdName(cand)) {
                        info.avdName = cand;
                        if (model.empty()) info.name = replaceChar(cand, '_', ' ');
                    }
                }
            }

            out.push_back(std::move(info));
        }
        return out;
    }

    void pruneDeadProcesses() {
        std::lock_guard<std::mutex> lock(procMutex_);
        for (auto it = tracked_.begin(); it != tracked_.end();) {
            if (!isPidAlive(it->second.pid)) {
#ifdef _WIN32
                if (it->second.processHandle != nullptr) {
                    CloseHandle(it->second.processHandle);
                }
#endif
                it = tracked_.erase(it);
            } else {
                ++it;
            }
        }
    }

    void removeTracked(const std::string& avdName) {
        std::lock_guard<std::mutex> lock(procMutex_);
        auto it = tracked_.find(avdName);
        if (it != tracked_.end()) {
#ifdef _WIN32
            if (it->second.processHandle != nullptr) {
                CloseHandle(it->second.processHandle);
            }
#endif
            tracked_.erase(it);
        }
    }

#ifdef _WIN32
    static std::wstring quoteWinArg(std::wstring_view arg) {
        if (!arg.empty() && arg.find_first_of(L" \t\n\v\"") == std::wstring_view::npos) {
            return std::wstring(arg);
        }
        std::wstring out = L"\"";
        unsigned backslashes = 0;
        for (wchar_t ch : arg) {
            if (ch == L'\\') {
                ++backslashes;
            } else if (ch == L'"') {
                out.append(backslashes * 2 + 1, L'\\');
                out.push_back(L'"');
                backslashes = 0;
            } else {
                out.append(backslashes, L'\\');
                out.push_back(ch);
                backslashes = 0;
            }
        }
        out.append(backslashes * 2, L'\\');
        out.push_back(L'"');
        return out;
    }

    static bool isBatchFile(const fs::path& exe) {
        std::string ext = toLower(pathUtf8(exe.extension()));
        return ext == ".bat" || ext == ".cmd";
    }
#endif

    static ProcessResult runProcess(
        const fs::path& exe,
        const std::vector<std::string>& args,
        const std::string& stdinData,
        int timeoutMs
    ) {
        ProcessResult res;
#ifdef _WIN32
        SECURITY_ATTRIBUTES sa{};
        sa.nLength = sizeof(sa);
        sa.bInheritHandle = TRUE;

        HANDLE outRead = nullptr, outWrite = nullptr;
        HANDLE inRead = nullptr, inWrite = nullptr;
        if (!CreatePipe(&outRead, &outWrite, &sa, 0)) return res;
        SetHandleInformation(outRead, HANDLE_FLAG_INHERIT, 0);

        if (!CreatePipe(&inRead, &inWrite, &sa, 0)) {
            CloseHandle(outRead);
            CloseHandle(outWrite);
            return res;
        }
        SetHandleInformation(inWrite, HANDLE_FLAG_INHERIT, 0);

        std::wstring cmdLine;
        std::wstring appName;
        if (isBatchFile(exe)) {
            std::wstring comspec = utf8ToWide(envVar("COMSPEC"));
            if (comspec.empty()) comspec = L"C:\\Windows\\System32\\cmd.exe";
            appName = comspec;
            cmdLine = quoteWinArg(comspec) + L" /d /c \"";
            cmdLine += quoteWinArg(exe.wstring());
            for (const auto& a : args) {
                cmdLine += L" " + quoteWinArg(utf8ToWide(a));
            }
            cmdLine += L"\"";
        } else {
            appName = exe.wstring();
            cmdLine = quoteWinArg(exe.wstring());
            for (const auto& a : args) {
                cmdLine += L" " + quoteWinArg(utf8ToWide(a));
            }
        }

        STARTUPINFOW si{};
        si.cb = sizeof(si);
        si.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
        si.wShowWindow = SW_HIDE;
        si.hStdOutput = outWrite;
        si.hStdError = outWrite;
        si.hStdInput = inRead;

        const auto tool = toLower(pathUtf8(exe.stem()));
        auto environment = (tool == "emulator" || tool == "avdmanager")
            ? avdEnvironment() : std::vector<wchar_t>{};
        PROCESS_INFORMATION pi{};
        BOOL created = CreateProcessW(
            appName.c_str(),
            cmdLine.data(),
            nullptr,
            nullptr,
            TRUE,
            CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT,
            environment.empty() ? nullptr : environment.data(),
            nullptr,
            &si,
            &pi
        );

        CloseHandle(outWrite);
        CloseHandle(inRead);

        if (!created) {
            CloseHandle(outRead);
            CloseHandle(inWrite);
            return res;
        }

        if (!stdinData.empty()) {
            DWORD written = 0;
            WriteFile(inWrite, stdinData.data(), static_cast<DWORD>(stdinData.size()), &written, nullptr);
        }
        CloseHandle(inWrite);

        std::string collected;
        std::thread reader([&]() {
            char buf[4096];
            DWORD readBytes = 0;
            while (ReadFile(outRead, buf, sizeof(buf), &readBytes, nullptr) && readBytes > 0) {
                collected.append(buf, buf + readBytes);
            }
        });

        DWORD waitRes = WaitForSingleObject(pi.hProcess, static_cast<DWORD>(timeoutMs));
        if (waitRes == WAIT_TIMEOUT) {
            res.timedOut = true;
            TerminateProcess(pi.hProcess, 1);
            WaitForSingleObject(pi.hProcess, 2000);
        }

        DWORD exitCode = 1;
        GetExitCodeProcess(pi.hProcess, &exitCode);
        res.exitCode = static_cast<int>(exitCode);

        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        CloseHandle(outRead);
        if (reader.joinable()) reader.join();

        res.output = std::move(collected);
        return res;
#else
        int pipeOut[2];
        int pipeIn[2];
        if (pipe(pipeOut) != 0 || pipe(pipeIn) != 0) return res;
        pid_t pid = fork();
        if (pid == 0) {
            dup2(pipeOut[1], STDOUT_FILENO);
            dup2(pipeOut[1], STDERR_FILENO);
            dup2(pipeIn[0], STDIN_FILENO);
            close(pipeOut[0]);
            close(pipeOut[1]);
            close(pipeIn[0]);
            close(pipeIn[1]);
            std::vector<char*> argv;
            std::string exeStr = exe.string();
            argv.push_back(exeStr.data());
            std::vector<std::string> copy = args;
            for (auto& a : copy) argv.push_back(a.data());
            argv.push_back(nullptr);
            execvp(exeStr.c_str(), argv.data());
            _exit(127);
        }
        close(pipeOut[1]);
        close(pipeIn[0]);
        if (!stdinData.empty()) {
            (void)write(pipeIn[1], stdinData.data(), stdinData.size());
        }
        close(pipeIn[1]);
        char buf[4096];
        ssize_t n = 0;
        while ((n = read(pipeOut[0], buf, sizeof(buf))) > 0) {
            res.output.append(buf, static_cast<size_t>(n));
        }
        close(pipeOut[0]);
        int status = 0;
        (void)waitpid(pid, &status, 0);
        res.exitCode = WIFEXITED(status) ? WEXITSTATUS(status) : 1;
        return res;
#endif
    }

    bool spawnDetachedEmulator(
        const std::string& avdName,
        const fs::path& exe,
        const std::vector<std::string>& args,
        unsigned long& outPid
    ) {
#ifdef _WIN32
        SECURITY_ATTRIBUTES sa{};
        sa.nLength = sizeof(sa);
        sa.bInheritHandle = TRUE;

        HANDLE outRead = nullptr, outWrite = nullptr;
        if (!CreatePipe(&outRead, &outWrite, &sa, 0)) return false;
        SetHandleInformation(outRead, HANDLE_FLAG_INHERIT, 0);

        std::wstring cmdLine = quoteWinArg(exe.wstring());
        for (const auto& a : args) {
            cmdLine += L" " + quoteWinArg(utf8ToWide(a));
        }

        STARTUPINFOW si{};
        si.cb = sizeof(si);
        si.dwFlags = STARTF_USESTDHANDLES | STARTF_USESHOWWINDOW;
        si.wShowWindow = SW_HIDE;
        si.hStdOutput = outWrite;
        si.hStdError = outWrite;

        auto environment = avdEnvironment();
        PROCESS_INFORMATION pi{};
        BOOL created = CreateProcessW(
            exe.wstring().c_str(),
            cmdLine.data(),
            nullptr,
            nullptr,
            TRUE,
            CREATE_NO_WINDOW | CREATE_NEW_PROCESS_GROUP | CREATE_UNICODE_ENVIRONMENT,
            environment.empty() ? nullptr : environment.data(),
            exe.parent_path().wstring().c_str(),
            &si,
            &pi
        );
        CloseHandle(outWrite);

        if (!created) {
            CloseHandle(outRead);
            return false;
        }

        outPid = pi.dwProcessId;
        CloseHandle(pi.hThread);

        {
            std::lock_guard<std::mutex> lock(procMutex_);
            TrackedProc tp;
            tp.avdName = avdName;
            tp.pid = outPid;
            tp.processHandle = pi.hProcess;
            tracked_[avdName] = tp;
        }

        std::thread([this, outRead, avdName]() {
            char buf[2048];
            DWORD readBytes = 0;
            std::string pending;
            while (ReadFile(outRead, buf, sizeof(buf), &readBytes, nullptr) && readBytes > 0) {
                pending.append(buf, buf + readBytes);
                size_t pos = 0;
                while ((pos = pending.find('\n')) != std::string::npos) {
                    std::string line = trim(pending.substr(0, pos));
                    pending.erase(0, pos + 1);
                    if (!line.empty() && line.find("grpc.token") == std::string::npos) {
                        emitLog("emu[" + avdName + "]: " + line);
                    }
                }
            }
            CloseHandle(outRead);
        }).detach();

        return true;
#else
        pid_t pid = fork();
        if (pid == 0) {
            setsid();
            std::vector<char*> argv;
            std::string exeStr = exe.string();
            argv.push_back(exeStr.data());
            std::vector<std::string> copy = args;
            for (auto& a : copy) argv.push_back(a.data());
            argv.push_back(nullptr);
            execvp(exeStr.c_str(), argv.data());
            _exit(127);
        }
        if (pid < 0) return false;
        outPid = static_cast<unsigned long>(pid);
        std::lock_guard<std::mutex> lock(procMutex_);
        TrackedProc tp;
        tp.avdName = avdName;
        tp.pid = outPid;
        tracked_[avdName] = tp;
        return true;
#endif
    }
};

} // namespace nativecore
