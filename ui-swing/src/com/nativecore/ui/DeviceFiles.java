package com.nativecore.ui;

import nativecore.BackendBridge.SdkStatus;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class DeviceFiles {
    private static Map<String,String> values(List<String> lines) {
        Map<String,String> map = new HashMap<>();
        for (String line : lines) {
            int split = line.indexOf('=');
            if (split>0) map.put(line.substring(0,split).strip(),line.substring(split+1).strip());
        }
        return map;
    }

    static Path directory(SdkStatus sdk,String id) throws IOException {
        if (sdk.avdHome().isBlank() || !id.matches("[A-Za-z0-9_.-]+")) throw new IOException("Invalid AVD location");
        Path home = Path.of(sdk.avdHome());
        Path ini = home.resolve(id+".ini");
        Path dir = home.resolve(id+".avd");
        if (Files.isRegularFile(ini)) {
            var meta = values(Files.readAllLines(ini));
            if (meta.containsKey("path")) dir = Path.of(meta.get("path"));
            else if (meta.containsKey("path.rel")) dir = home.resolveSibling(meta.get("path.rel"));
        }
        if (!dir.isAbsolute() || !Files.isRegularFile(dir.resolve("config.ini"),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("AVD configuration unavailable for "+id);
        return dir;
    }

    static String size(SdkStatus sdk,String id) throws IOException {
        var counter = new SimpleFileVisitor<Path>() {
            long bytes;
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) bytes+=attrs.size();
                return FileVisitResult.CONTINUE;
            }
        };
        Files.walkFileTree(directory(sdk,id),counter);
        return counter.bytes>=1073741824 ? String.format("%.1f GB",counter.bytes/1073741824d)
            : Math.round(counter.bytes/1048576d)+" MB";
    }

    static Map<String,String> settings(SdkStatus sdk,String id) {
        try { return values(Files.readAllLines(directory(sdk,id).resolve("config.ini"))); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static void configure(SdkStatus sdk,String id,int ram,String storage) {
        try {
            Path dir = directory(sdk,id);
            if (Files.exists(dir.resolve("hardware-qemu.ini.lock"))) throw new IOException("Stop the emulator before editing");
            Path config = dir.resolve("config.ini");
            var lines = Files.readAllLines(config);
            lines.removeIf(line -> line.matches("\\s*hw\\.ramSize\\s*=.*") ||
                storage!=null && line.matches("\\s*disk\\.dataPartition\\.size\\s*=.*"));
            lines.add("hw.ramSize="+ram);
            if (storage!=null) lines.add("disk.dataPartition.size="+storage);
            Path temp = Files.createTempFile(dir,"config",".tmp");
            try {
                Files.write(temp,lines);
                Files.move(temp,config,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static String[] specs(SdkStatus sdk,String serial) throws IOException {
        Process probe = new ProcessBuilder(sdk.adb(),"-s",serial,"shell",
            "wm size; wm density; getprop ro.product.cpu.abi; getprop ro.build.version.sdk").start();
        try {
            if (!probe.waitFor(5,TimeUnit.SECONDS) || probe.exitValue()!=0) throw new IOException("Device offline");
            var lines = probe.inputReader().lines().toList();
            if (lines.size()<4) throw new IOException("Incomplete device properties");
            String size = "", density = "";
            for (String line : lines) {
                if (line.contains("size: ")) size = line.substring(line.indexOf(':')+1).strip();
                if (line.contains("density: ")) density = line.substring(line.indexOf(':')+1).strip();
            }
            return new String[]{size+" • "+density+"dpi • "+lines.get(lines.size()-2),lines.getLast()};
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally { if (probe.isAlive()) probe.destroyForcibly(); }
    }

    static void pair(SdkStatus sdk,String address,String code,String connect) {
        if (!code.matches("[0-9]{6}")) throw new IllegalArgumentException("Enter the six-digit pairing code");
        for (String endpoint : List.of(address,connect.isEmpty()?address:connect)) {
            if (!endpoint.matches("(?:[0-9.]+|\\[[0-9a-fA-F:]+]):[1-9][0-9]{0,4}") ||
                    Integer.parseInt(endpoint.substring(endpoint.lastIndexOf(':')+1))>65535)
                throw new IllegalArgumentException("Enter the IP and port shown in Wireless debugging");
        }
        adb(sdk,"pair",address,code);
        if (!connect.isEmpty()) adb(sdk,"connect",connect,"");
    }

    private static void adb(SdkStatus sdk,String command,String endpoint,String input) {
        try {
            Process process = new ProcessBuilder(sdk.adb(),command,endpoint).redirectErrorStream(true).start();
            try {
                try (var stdin = process.outputWriter()) { stdin.write(input+"\n"); }
                if (!process.waitFor(25,TimeUnit.SECONDS)) throw new IOException("ADB "+command+" timed out");
                String result = new String(process.getInputStream().readAllBytes()).strip();
                if (process.exitValue()!=0 || !result.contains(command.equals("pair")?"Successfully paired":"connected to"))
                    throw new IOException(result.replace(input.isEmpty()?"\0":input,"******"));
            } finally { if (process.isAlive()) process.destroyForcibly(); }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
}
