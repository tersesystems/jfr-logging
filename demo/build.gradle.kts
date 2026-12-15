plugins {
    application
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

dependencies {
    implementation(project(":logback"))
    implementation("org.slf4j:slf4j-api:2.0.18")
    runtimeOnly("ch.qos.logback:logback-classic:1.6.8")
}

application {
    mainClass = "com.tersesystems.jfr.demo.DemoApplication"
}
