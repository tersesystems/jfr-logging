plugins {
    `java-library`
    id("com.gradleup.shadow")
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

dependencies {
    api(project(":core"))

    compileOnly("org.slf4j:slf4j-api:2.0.17")
    compileOnly("ch.qos.logback:logback-classic:1.5.17")
    implementation("com.alibaba.fastjson2:fastjson2:2.0.62")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.mockito:mockito-junit-jupiter:5.22.0")
    testImplementation("org.slf4j:slf4j-api:2.0.17")
    testImplementation("ch.qos.logback:logback-classic:1.5.17")
}

tasks.shadowJar {
    archiveClassifier.set("all")
    mergeServiceFiles()
    // Bundle fastjson2 and the shared core module; slf4j and logback are already in the base image.
    dependencies {
        include(dependency("com.alibaba.fastjson2:fastjson2"))
        include(project(":core"))
    }
}
