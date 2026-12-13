import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask

plugins {
    java
    kotlin("jvm") version "2.2.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = rootProject.group
version = rootProject.version

java {

    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
}

tasks.withType<JavaCompile>().configureEach { options.release.set(21) }

// The platform loads the splash before plugins, from the application descriptor JAR.
tasks.processResources { exclude("splash.svg", "splash.png", "splash@2x.png", "icon.svg", "icon_*.png") }

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    implementation(project(":"))
    intellijPlatform {
        intellijIdeaCommunity("2025.2.5")
        bundledPlugin("com.intellij.modules.json")
        bundledModule("intellij.libraries.skiko")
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

val typescriptDirectory = rootProject.layout.projectDirectory.dir("core-server")
val typescriptPackages = typescriptDirectory.dir("node_modules")
val npmCommand = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
val installTypeScriptServer by tasks.registering(Exec::class) {
    workingDir(typescriptDirectory.asFile)
    commandLine(npmCommand, "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    inputs.files(typescriptDirectory.file("package.json"), typescriptDirectory.file("package-lock.json"))
    outputs.dir(typescriptPackages)
}

val tailwindDirectory = layout.projectDirectory.dir("tailwind")
val tailwindServer = tailwindDirectory.dir("node_modules/@tailwindcss/language-server")
val installTailwindServer by tasks.registering(Exec::class) {
    workingDir(tailwindDirectory.asFile)
    commandLine(
        npmCommand,
        "ci", "--ignore-scripts", "--no-audit", "--no-fund"
    )
    inputs.files(tailwindDirectory.file("package.json"), tailwindDirectory.file("package-lock.json"))
    outputs.dir(tailwindServer)
    doLast {
        // The v4 scanner inherits stdio. Keep its lifecycle logs off the JSON-RPC stream.
        val helper = tailwindServer.file("bin/oxide-helper.js").asFile
        helper.writeText(helper.readText()
            .replace("console.log(\"Listening for messages...\")", "console.error(\"Listening for messages...\")")
            .replace("console.log(\"Shutting down...\")", "console.error(\"Shutting down...\")"))
    }
}

tasks.named<RunIdeTask>("runIde") {
    dependsOn(installTailwindServer, installTypeScriptServer, ":buildRustEngine")
    jvmArgs(
        "-Dnativecore.typescript.home=${typescriptDirectory.asFile.absolutePath}",
        "-Dnativecore.tailwind.server=${tailwindServer.file("bin/tailwindcss-language-server").asFile.absolutePath}",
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
    dependsOn("prepareSandbox", ":buildRustEngine", installTailwindServer, installTypeScriptServer)
    val sandbox = tasks.named<PrepareSandboxTask>("prepareSandbox")
    val distributionPointer = rootProject.layout.buildDirectory.file("nativecore-platform.path")
    val nativeDirectory = providers.gradleProperty("nativecore.nativeDirectory")
        .map { rootProject.file(it) }
        .orElse(rootProject.file("nativecore-engine/build"))

    inputs.dir(tailwindServer)
    inputs.dir(typescriptPackages)
    inputs.dir(sandbox.flatMap { it.pluginDirectory }.map { it.asFile.parentFile })
    inputs.file(providers.provider {
        tasks.named<RunIdeTask>("runIde").get().platformPath.resolve("product-info.json")
    })
    inputs.files(rootProject.fileTree(nativeDirectory) { include("*.dll"); exclude("*before-*", "*previous*") })
    inputs.files(rootProject.fileTree(nativeDirectory) { include("nativecore-predictor.exe", "LICENSE", "ThirdPartyNotices.txt") })
    inputs.dir(rootProject.file("nativecore-engine/models"))
    inputs.files(rootProject.files(
        "scripts/stage-platform.ps1", "scripts/set-launcher-icon.ps1", "scripts/github-repository.ps1",
        "core-server/target/release/nativecore-launcher.exe",
        "core-server/target/release/core-server.exe", "LICENSE", "THIRD-PARTY-NOTICES.md",
        "ide-platform/src/main/resources/icon.svg", "ui-swing/resources/branding/nativecore.ico",
        "ui-swing/resources/branding/nativecore.png"
    ))
    inputs.files(fileTree("src/main/resources") { include("icon_*.png") })
    inputs.dir(rootProject.file("nativecore-engine/licenses"))
    inputs.file(layout.projectDirectory.file("src/main/resources/idea/ApplicationInfo.xml"))
    inputs.files("src/main/resources/splash.png", "src/main/resources/splash@2x.png")
    inputs.property("nativecore.version", project.version.toString())
    inputs.property("nativecore.nativeDirectory", nativeDirectory.map { it.absolutePath })
    outputs.file(distributionPointer)
    outputs.upToDateWhen {
        val pointer = distributionPointer.get().asFile
        pointer.isFile && pointer.readText().trim().takeIf { it.isNotEmpty() }?.let { path ->
            val image = rootProject.file(path)
            listOf("bin/nativecore64.exe", "bin/nativecore.properties", "product-info.json", "jbr/lib/modules",
                "bin/nativecore-launcher.exe", "bin/repository.txt", "plugins/ide-platform/native/core-server.exe",
                "plugins/ide-platform/native/nativecore-engine.exe",
                "plugins/ide-platform/native/node/node.exe",
                "plugins/ide-platform/native/node_modules/typescript/lib/tsserver.js",
                "plugins/ide-platform/native/node_modules/@vtsls/language-server/bin/vtsls.js",
                "plugins/ide-platform/native/tailwind/bin/tailwindcss-language-server").all { image.resolve(it).isFile }
        } == true
    }

    doFirst {
        val arguments = mutableListOf("powershell.exe", "-NoProfile", "-File",
            rootProject.file("scripts/stage-platform.ps1").absolutePath,
            "-PlatformPath", tasks.named<RunIdeTask>("runIde").get().platformPath.toString(),
            "-PluginDirectory", sandbox.get().pluginDirectory.get().asFile.absolutePath,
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
