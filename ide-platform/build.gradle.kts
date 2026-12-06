import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = rootProject.group
version = rootProject.version

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(JavaVersion.current().majorVersion.toInt()))
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach { options.release.set(21) }

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    implementation(project(":"))
    intellijPlatform {
        intellijIdeaCommunity("2025.2.5")
        bundledPlugin("org.jetbrains.plugins.textmate")
        bundledPlugin("Git4Idea")
        plugin("com.redhat.devtools.lsp4ij", "0.30.2")
    }
}

intellijPlatform {
    instrumentCode = false
    pluginConfiguration {
        id = "dev.nativecore.ide"
        name = "NativeCore"
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "252"
            untilBuild = "252.*"
        }
        vendor { name = "NativeCore" }
    }
}

tasks.named<RunIdeTask>("runIde") {
    jvmArgs(
        "--enable-native-access=ALL-UNNAMED",
        "-Dnativecore.home=${rootProject.projectDir.absolutePath}",
        "-Dnativecore.engine=${rootProject.projectDir.absolutePath}/core-server/target/release/core-server.exe",
        "-Dnativecore.library=${rootProject.projectDir.absolutePath}/nativecore-engine/build/libnativecore_engine.dll",
        "-Didea.is.internal=false"
    )
}

tasks.register("printPlatformPath") {
    doLast { println(tasks.named<RunIdeTask>("runIde").get().platformPath) }
}

tasks.register<Exec>("stageNativeCore") {
    dependsOn("prepareSandbox", ":buildRustEngine")
    doFirst {
        val sandbox = tasks.named<PrepareSandboxTask>("prepareSandbox").get()
        val arguments = mutableListOf("powershell.exe", "-NoProfile", "-File",
            rootProject.file("scripts/stage-platform.ps1").absolutePath,
            "-PlatformPath", tasks.named<RunIdeTask>("runIde").get().platformPath.toString(),
            "-PluginDirectory", sandbox.pluginDirectory.get().asFile.absolutePath,
            "-Version", project.version.toString())
        providers.gradleProperty("nativecore.nativeDirectory").orNull?.let {
            arguments.addAll(listOf("-NativeDirectory", it))
        }
        commandLine(arguments)
    }
}

tasks.register<Exec>("runNativeCore") {
    dependsOn("stageNativeCore")
    commandLine("powershell.exe", "-NoProfile", "-File",
        rootProject.file("scripts/run-platform.ps1").absolutePath)
}
