plugins {
    `java-library`
    id("com.gradleup.shadow")
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

// The application brings its own OpenTelemetry SDK and registers the processor on it, so the
// processor is compiled against this version and the SDK stays out of the jar.
val otelVersion = "1.68.0"

// OpenTelemetry's own Logback appender, used only to test the path an application takes without
// an agent. It is built against the SDK version above.
val otelLogbackAppenderVersion = "2.34.0-alpha"

dependencies {
    api(project(":core"))

    compileOnly("io.opentelemetry:opentelemetry-sdk:$otelVersion")
    implementation("com.alibaba.fastjson2:fastjson2:2.0.62")

    testImplementation("io.opentelemetry:opentelemetry-sdk:$otelVersion")
    testImplementation(
        "io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0:$otelLogbackAppenderVersion"
    )
    testImplementation("ch.qos.logback:logback-classic:1.5.17")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.shadowJar {
    archiveClassifier.set("all")
    mergeServiceFiles()
    // Bundle fastjson2 and the shared core module; the OpenTelemetry SDK comes from the application.
    dependencies {
        include(dependency("com.alibaba.fastjson2:fastjson2"))
        include(project(":core"))
    }
}
