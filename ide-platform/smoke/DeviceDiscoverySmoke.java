package nativecore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Run in a separate JVM with an empty temporary ANDROID_AVD_HOME or ANDROID_USER_HOME. */
public final class DeviceDiscoverySmoke {
    public static void main(String[] args) throws Exception {
        var profiles = AndroidEmulators.hardwareProfiles();
        System.out.println("SDK hardware profiles: " + profiles.size());
        if (args.length == 0) {
            var installed = NativeEngine.listAvds();
            installed.forEach(a -> System.out.println(a.name() + " -> " + a.label()));
            for (var d : NativeEngine.listDevices()) {
                var device = new BackendBridge.Device(d.id(), d.name(), d.kind(), d.avdName());
                System.out.println(device.id() + " -> " + device.label(installed));
                for (var avd : installed) {
                    if (device.id().equals(avd.runningSerial()) && !device.label(installed).equals(avd.label()))
                        throw new AssertionError("Running serial lost its AVD metadata");
                }
            }
            return;
        }
        Path home = Path.of(args[0]).toAbsolutePath();
        if (!Files.isSameFile(home, Path.of(NativeEngine.sdkStatus().avdHome()))) {
            throw new AssertionError("Incorrect AVD home");
        }
        if (!NativeEngine.listAvds().isEmpty()) throw new AssertionError("Unexpected devices in isolated home");
        Path data = Files.createDirectory(home.resolveSibling("Tablet data"));
        Files.writeString(data.resolve("config.ini"), "avd.ini.displayname=QA Tablet\nhw.device.name=tablet\n");
        Files.writeString(home.resolve("qa_tablet.ini"), "path.rel=Tablet data\ntarget=android-34\n");
        Path phone = Files.createDirectory(home.resolve("TestPhone.avd"));
        Files.writeString(phone.resolve("config.ini"), "avd.ini.displayname=Lab Phone\n");
        Files.writeString(home.resolve("TestPhone.ini"), "path=" + phone + "\ntarget=android-35\n");
        List<BackendBridge.AvdInfo> devices = NativeEngine.listAvds();
        System.out.println(devices.stream().map(BackendBridge.AvdInfo::label).toList());
        if (devices.size() != 2) throw new AssertionError(devices);
        var tablet = new BackendBridge.Device("emulator-5588", "generic", "emulator", "qa tablet");
        var phoneDevice = new BackendBridge.Device("emulator-5566", "generic", "emulator", "TestPhone");
        var physical = new BackendBridge.Device("external", "USB device", "physical");
        if (!tablet.label(devices).equals("QA Tablet API 34") ||
            !phoneDevice.label(devices).equals("Lab Phone API 35") ||
            !physical.label(devices).equals("USB device") ||
            !devices.stream().anyMatch(a -> a.label().equals("Lab Phone API 35")))
            throw new AssertionError("AVD identity mismatch");
    }
}
