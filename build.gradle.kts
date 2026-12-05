plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    application
    id("com.github.node-gradle.node") version "7.1.0"
}

group = "io.github.edwiny"
version = "0.1.0"

repositories {
    mavenCentral()
}

val ktorVersion = "3.6.1"
val twelveMonkeysVersion = "3.15.3"

dependencies {
    implementation(platform("io.ktor:ktor-bom:$ktorVersion"))
    implementation("io.ktor:ktor-server-core")
    implementation("io.ktor:ktor-server-netty")
    implementation("io.ktor:ktor-server-content-negotiation")
    implementation("io.ktor:ktor-serialization-kotlinx-json")
    implementation("io.ktor:ktor-server-partial-content")
    implementation("io.ktor:ktor-server-auto-head-response")
    implementation("io.ktor:ktor-server-status-pages")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("org.tomlj:tomlj:2.2.0")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("ch.qos.logback:logback-classic:1.6.7")
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation("io.modelcontextprotocol:kotlin-sdk-server:0.16.0")

    // Extra ImageIO readers for formats browsers can't display (PSD, TGA, TIFF, ...).
    for (plugin in listOf("psd", "tga", "tiff", "bmp", "webp", "pcx", "iff", "pict", "sgi", "icns")) {
        implementation("com.twelvemonkeys.imageio:imageio-$plugin:$twelveMonkeysVersion")
    }

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host")
    testImplementation("io.ktor:ktor-client-content-negotiation")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass = "io.github.edwiny.assetbrowser.MainKt"
    applicationDefaultJvmArgs = listOf("-Xmx1g")
}

tasks.test {
    useJUnitPlatform()
}

// ---- Web UI (Svelte + Vite in ui/) ----------------------------------------------------------
// Uses the system Node install. Pass -PskipUi to skip the UI build for fast backend iterations.

node {
    download = false
    nodeProjectDir = file("ui")
}

val buildUi by tasks.registering(com.github.gradle.node.npm.task.NpmTask::class) {
    dependsOn("npmInstall")
    args = listOf("run", "build")
    inputs.dir("ui/src")
    inputs.files("ui/index.html", "ui/package.json", "ui/vite.config.js")
    outputs.dir("ui/dist")
}

tasks.processResources {
    if (!project.hasProperty("skipUi")) {
        dependsOn(buildUi)
        from("ui/dist") { into("static") }
    }
}

tasks.named<JavaExec>("run") {
    workingDir = rootDir
    standardInput = System.`in`
}

// The generated .bat lists every jar and overflows cmd.exe's line limit; a wildcard classpath avoids that.
tasks.named<CreateStartScripts>("startScripts") {
    doLast {
        windowsScript.writeText(windowsScript.readText().replace(Regex("(?m)^set CLASSPATH=.*$"), "set CLASSPATH=%APP_HOME%\\\\lib\\\\*"))
    }
}
