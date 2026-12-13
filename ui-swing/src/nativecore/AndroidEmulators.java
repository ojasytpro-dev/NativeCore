package nativecore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Thin compatibility facade delegating Android Emulator & AVD lifecycle operations
 * directly to the C++20 DeviceManager via JNI ({@link NativeEngine}).
 */
public final class AndroidEmulators implements AutoCloseable {
    public record Endpoint(int port, String token) {}

    private final Consumer<String> logger;

    public AndroidEmulators(Consumer<String> logger) {
        this.logger = logger != null ? logger : s -> {};
    }

    public static List<String> hardwareProfiles() {
        return Json.array(Json.parse(NativeEngine.nListProfilesJson())).stream()
            .map(Json::string).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public List<String> avds() throws IOException {
        List<String> names = new ArrayList<>();
        for (BackendBridge.AvdInfo info : NativeEngine.listAvds()) {
            names.add(info.name());
        }
        return names;
    }

    public static Optional<Endpoint> endpoint(String serial) {
        return NativeEngine.emulatorEndpoint(serial);
    }

    public String launch(String avdName) throws IOException {
        return launch(avdName, false, true);
    }

    public String launch(String avdName, boolean coldBoot, boolean docked) throws IOException {
        logger.accept("C++ DeviceManager launching AVD: " + avdName);
        NativeEngine.AvdLaunchResult res = NativeEngine.launchAvd(avdName, coldBoot, docked);
        if (!res.ok() || res.serial().isEmpty()) {
            throw new IOException(res.error().isEmpty() ? "Failed to boot AVD " + avdName : res.error());
        }
        return res.serial();
    }

    @Override
    public void close() {
        NativeEngine.shutdownEmulators();
    }
}
