plugins {
    `java-library`
    id("com.gradleup.shadow")
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

dependencies {
    api(project(":core"))

    compileOnly("org.apache.logging.log4j:log4j-core:2.25.6")
    // Runs log4j's plugin annotation processor so the Jfr appender is registered for XML configuration.
    annotationProcessor("org.apache.logging.log4j:log4j-core:2.25.6")
    implementation("com.alibaba.fastjson2:fastjson2:2.0.62")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.apache.logging.log4j:log4j-core:2.25.6")
}

// The plugin annotation processor writes GraalVM metadata under the configured coordinates.
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Alog4j.graalvm.groupId=com.tersesystems")
    options.compilerArgs.add("-Alog4j.graalvm.artifactId=log4j2")
}

tasks.shadowJar {
    archiveClassifier.set("all")
    mergeServiceFiles()
    // Bundle fastjson2 and the shared core module; log4j-core is already in the base image.
    dependencies {
        include(dependency("com.alibaba.fastjson2:fastjson2"))
        include(project(":core"))
    }
}
