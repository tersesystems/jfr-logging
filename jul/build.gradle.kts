plugins {
    `java-library`
    id("com.gradleup.shadow")
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

dependencies {
    api(project(":core"))

    // java.util.logging and jdk.jfr are part of the JDK: no runtime dependencies.

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.shadowJar {
    archiveClassifier.set("all")
    // Bundle the shared core module so the jar is self-contained.
    dependencies {
        include(project(":core"))
    }
}
