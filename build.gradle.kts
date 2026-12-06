plugins {
    java
    application
    id("com.google.protobuf") version "0.9.5"
}

group = "dev.nativecore"
version = "0.3.0"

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

application {
    mainClass.set("nativecore.NativeCoreApp")
    applicationDefaultJvmArgs = listOf(
        "--enable-native-access=ALL-UNNAMED",
        "-Dnativecore.home=${projectDir.absolutePath}/ui-swing",
        "-Dnativecore.engine=${projectDir.absolutePath}/core-server/target/release/core-server.exe",
        "-Dnativecore.library=${projectDir.absolutePath}/nativecore-engine/build/libnativecore_engine.dll"
    )
}

tasks.register<Sync>("stageWindows") {
    dependsOn(tasks.jar)
    into(layout.buildDirectory.dir("windows-input"))
    from(tasks.jar) { rename { "NativeCore.jar" } }
    from(configurations.runtimeClasspath)
}
