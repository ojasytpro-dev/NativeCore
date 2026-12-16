plugins {
    java
    id("com.google.protobuf") version "0.9.5"
}

group = "dev.nativecore"
version = providers.gradleProperty("nativecore.version").getOrElse("3.0.8")

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.formdev:flatlaf:3.6.1")
    implementation("com.formdev:flatlaf-extras:3.6.1")
    implementation("com.fifesoft:rsyntaxtextarea:3.6.0")
    implementation("io.grpc:grpc-netty-shaded:1.71.0")
    implementation("io.grpc:grpc-protobuf:1.71.0")
    implementation("io.grpc:grpc-stub:1.71.0")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
}

sourceSets {
    main {
        java.srcDirs("ui-swing/src")
        resources.srcDirs("ui-swing/resources", "ui-qt/resources")
        proto.srcDir("ui-swing/proto")
    }
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:3.25.5" }
    plugins {
        create("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:1.71.0" }
    }
    generateProtoTasks {
        all().configureEach { plugins { create("grpc") } }
    }
}

tasks.processResources {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.register<Sync>("stageWindows") {
    dependsOn(tasks.jar)
    into(layout.buildDirectory.dir("windows-input"))
    from(tasks.jar) { rename { "NativeCore.jar" } }
    from(configurations.runtimeClasspath)
}

tasks.register<Exec>("buildRustEngine") {
    workingDir(projectDir)
    commandLine("cargo", "build", "--release", "--locked", "--manifest-path", "core-server/Cargo.toml")
    inputs.dir("core-server/src")
    inputs.files("core-server/Cargo.toml", "core-server/Cargo.lock")
    outputs.file("core-server/target/release/" + if (System.getProperty("os.name").startsWith("Windows")) "core-server.exe" else "core-server")
    outputs.file("core-server/target/release/" + if (System.getProperty("os.name").startsWith("Windows")) "nativecore-launcher.exe" else "nativecore-launcher")
}

tasks.register("run") {
    dependsOn(":ide-platform:runNativeCore")
}

tasks.named("build") { dependsOn(":ide-platform:buildPlugin") }
