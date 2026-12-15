import java.io.IOException

import org.gradle.testretry.TestRetryTaskExtension

plugins {
    `java-library`
    idea
    id("com.gradleup.shadow")
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
    id("org.gradle.test-retry")
}

// ── JFR retry proof ──────────────────────────────────────────────────────────
// An opt-in proof that GitHub Actions can go green after a real Gradle retry and
// still publish a readable JFR recording of the failed invocation. Everything
// lives in the `jfrRetryProof` source set so the fixture, its listener SPI
// resource and its Logback config never touch the ordinary `test` classpath.

val jfrRetryProofSourceSet = sourceSets.create("jfrRetryProof")

// The source set's name does not match IntelliJ's test-name heuristic, so mark its
// directories as test sources in the IDEA module model. Build behaviour is unchanged:
// this only affects IDE and `ideaModule` generation.
idea {
    module {
        testSources.from(jfrRetryProofSourceSet.java.sourceDirectories)
        testResources.from(jfrRetryProofSourceSet.resources.sourceDirectories)
    }
}

val jfrRetryProofDir = layout.buildDirectory.dir("jfrRetryProof")
val jfrRetryProofCallbacksDir = layout.buildDirectory.dir("jfrRetryProofCallbacks")

dependencies {
    api(project(":core"))

    compileOnly("org.slf4j:slf4j-api:2.0.18")
    compileOnly("ch.qos.logback:logback-classic:1.6.8")
    implementation("com.alibaba.fastjson2:fastjson2:2.0.62")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.mockito:mockito-junit-jupiter:5.22.0")
    testImplementation("org.slf4j:slf4j-api:2.0.18")
    testImplementation("ch.qos.logback:logback-classic:1.6.8")

    "jfrRetryProofImplementation"(sourceSets["main"].output)
    "jfrRetryProofImplementation"(project(":core"))
    "jfrRetryProofImplementation"(platform("org.junit:junit-bom:5.11.4"))
    "jfrRetryProofImplementation"("org.junit.jupiter:junit-jupiter")
    "jfrRetryProofImplementation"("org.junit.platform:junit-platform-launcher")
    "jfrRetryProofImplementation"("ch.qos.logback:logback-classic:1.6.8")
    "jfrRetryProofImplementation"("org.slf4j:slf4j-api:2.0.18")
}

/**
 * Shared configuration for the two proof test tasks. Each gets its own directory
 * under `logback/build`: reports, worker state and publishable evidence live in
 * separate subdirectories, and only the evidence is uploaded by CI.
 */
fun Test.configureJfrRetryProof(proofDir: Provider<Directory>, testClassPattern: String) {
    testClassesDirs = jfrRetryProofSourceSet.output.classesDirs
    classpath = jfrRetryProofSourceSet.runtimeClasspath

    val rootDir = proofDir.get().asFile
    // The console capture lives under evidence/ so CI publishes it with the rest.
    val consoleCapture = proofDir.get().file("evidence/console/worker-console.txt").asFile

    // One clear per task execution, before the first round. Retry rounds within
    // this execution append to the same evidence; a previous run's state and
    // recordings must not leak into this one.
    doFirst("clearProofDirectory") {
        rootDir.deleteRecursively()
        if (rootDir.exists()) {
            throw GradleException(
                "cannot clear the previous proof directory ${rootDir.absolutePath}; stale " +
                    "markers or recordings would corrupt this run's evidence"
            )
        }
        // The console capture is appended by a listener as soon as the first worker
        // output arrives; make sure its directory exists before that.
        val consoleDir = rootDir.resolve("evidence/console")
        consoleDir.mkdirs()
        if (!consoleDir.isDirectory) {
            throw GradleException("cannot create the console capture directory ${consoleDir.absolutePath}")
        }
    }

    // Capture the worker's surfaced standard output so the verifier can prove the
    // DEBUG sentinel never reached the console. An append failure is a capture
    // problem, not an infrastructure failure: report it and let the verifier reject
    // the incomplete capture.
    addTestOutputListener { _, event ->
        try {
            consoleCapture.appendText(event.message)
        } catch (e: IOException) {
            System.err.println("jfr-retry-proof: could not append worker console output: $e")
        }
    }

    // JFR can record initial environment variables. The fixture needs none from Gradle.
    setEnvironment(emptyMap<String, String>())
    systemProperty("jfr.retry.proof.root", rootDir.absolutePath)
    providers.gradleProperty("jfrRetryProof.settingsFile").orNull?.let { path ->
        val settingsFile = rootProject.file(path)
        inputs.file(settingsFile)
        systemProperty("jfr.retry.proof.settingsFile", settingsFile.absolutePath)
    }
    // Off by default; set -PjfrRetryProof.injectDumpError=true to exercise the
    // capture-failure path (original failure stays visible, verifier rejects the
    // missing recording).
    systemProperty(
        "jfr.retry.proof.injectDumpError",
        providers.gradleProperty("jfrRetryProof.injectDumpError").orElse("false").get(),
    )

    // One worker and no Jupiter parallelism: attempt ordinals and JFR events stay
    // serial, which is all this fixture claims to support.
    maxParallelForks = 1
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")

    // The fixture must actually fail and retry on every run: never reuse results.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }

    reports.html.required.set(true)
    reports.html.outputLocation.set(proofDir.get().dir("reports/html"))
    reports.junitXml.required.set(true)
    reports.junitXml.outputLocation.set(proofDir.get().dir("reports/test-results"))
    // Merge the failed attempt into one <testcase> as <flakyFailure> so the XML
    // report independently corroborates the worker metadata.
    reports.junitXml.mergeReruns = true

    filter {
        includeTestsMatching(testClassPattern)
        isFailOnNoMatchingTests = true
    }

    extensions.configure<TestRetryTaskExtension>(TestRetryTaskExtension.NAME) {
        maxRetries.set(1)
        failOnPassedAfterRetry.set(false)
    }
}

val jfrRetryProofTask =
    tasks.register<Test>("jfrRetryProof") {
        group = "verification"
        description =
            "Runs the fail-once JFR retry proof fixture: one failed invocation, one successful retry, one JFR dump."
        configureJfrRetryProof(jfrRetryProofDir, "com.tersesystems.jfr.logback.proof.RetryProofFailOnceTest")
    }

val jfrRetryProofCallbacksTask =
    tasks.register<Test>("jfrRetryProofCallbacks") {
        group = "verification"
        description =
            "Runs the setup- and teardown-failure proof fixtures; both fail once and pass after one retry."
        configureJfrRetryProof(jfrRetryProofCallbacksDir, "com.tersesystems.jfr.logback.proof.*ProofCallbackTest")
    }

tasks.register<JavaExec>("verifyJfrRetryProof") {
    group = "verification"
    description =
        "Verifies the JFR retry proof evidence outside the proof worker: failed attempt, successful retry, readable recording, correlated DEBUG sentinel."
    dependsOn(jfrRetryProofTask, jfrRetryProofCallbacksTask)

    javaLauncher.set(
        project.extensions.getByType<JavaToolchainService>().launcherFor {
            languageVersion = JavaLanguageVersion.of(21)
        }
    )
    mainClass.set("com.tersesystems.jfr.logback.proof.ProofVerifier")
    classpath = jfrRetryProofSourceSet.runtimeClasspath
    args(
        jfrRetryProofDir.get().asFile.absolutePath,
        jfrRetryProofCallbacksDir.get().asFile.absolutePath,
    )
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
