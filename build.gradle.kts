plugins {
    id("com.gradleup.shadow") version "8.3.6" apply false
    id("net.ltgt.errorprone") version "5.1.0" apply false
    id("com.diffplug.spotless") version "7.0.3" apply false
    id("org.gradle.test-retry") version "1.6.6" apply false
}

subprojects {
    repositories {
        mavenCentral()
    }

    pluginManager.withPlugin("java") {
        configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(26)
            }
        }
    }

    // ── Error Prone ──────────────────────────────────────────────────────
    // Catches real bugs at compile-time (null derefs, dead code, threading).
    // The net.ltgt.errorprone plugin wires it into every JavaCompile task
    // automatically. Warnings are treated as errors by the pre-commit hook
    // (it greps for "warning:" in the build output) since the errorprone
    // Gradle extension isn't available with Gradle 9.x yet.
    pluginManager.withPlugin("net.ltgt.errorprone") {
        dependencies {
            "errorprone"("com.google.errorprone:error_prone_core:2.50.0")
        }
    }

    // All modules target Java 21, including the JFR streaming lifecycle API.
    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
    }

    // Wire shadowJar into the standard build lifecycle so `./gradlew build` produces fat jars.
    plugins.withId("com.gradleup.shadow") {
        tasks.named("assemble") {
            dependsOn("shadowJar")
        }
    }

    // Standard test configuration shared by all subprojects.
    tasks.withType<Test>().configureEach {
        javaLauncher.set(project.extensions.getByType<JavaToolchainService>().launcherFor {
            languageVersion = JavaLanguageVersion.of(21)
        })
        useJUnitPlatform()
        testLogging {
            events("passed", "skipped", "failed")
        }
    }

    // ── Spotless ──────────────────────────────────────────────────────────
    // Google Java Format < 1.35.0 crashes on JDK 25 (removed internal API:
    // com.sun.tools.javac.util.Log$DeferredDiagnosticHandler.getDiagnostics).
    pluginManager.withPlugin("com.diffplug.spotless") {
        configure<com.diffplug.gradle.spotless.SpotlessExtension> {
            java {
                googleJavaFormat("1.35.0")
                targetExclude("build/**")
            }
        }
    }
}
