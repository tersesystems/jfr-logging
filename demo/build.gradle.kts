plugins {
    application
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

dependencies {
    implementation(project(":logback"))
    implementation("org.slf4j:slf4j-api:2.0.17")
    runtimeOnly("ch.qos.logback:logback-classic:1.5.17")
}

application {
    mainClass = "com.tersesystems.jfr.demo.DemoApplication"
}
