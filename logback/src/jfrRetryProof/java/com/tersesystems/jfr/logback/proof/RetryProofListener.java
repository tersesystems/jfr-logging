package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import jdk.jfr.EventType;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Captures JFR evidence for the retry proof: one disk-backed {@code default} recording per test
 * plan execution, an attempt event per test invocation, and a synchronous dump per FAILED attempt.
 * Attempt ordinals come from persistent state under the proof directory so they survive worker
 * restarts between retry rounds.
 *
 * <p>Capture problems are logged separately to {@code evidence/capture-errors.log} and never alter
 * the test outcome; the independent verifier fails when evidence is missing. This listener is built
 * for the serial proof fixture only: it does not support parallel test execution.
 *
 * <p>Registered through {@code META-INF/services}; inert when the {@code jfr.retry.proof.root}
 * property is absent, so an accidental classpath leak cannot touch ordinary tests. The recording
 * allowlists only the two proof event types: broader profiles would record runner system properties
 * and environment variables that must never reach the uploaded, synthetic-only evidence.
 */
public final class RetryProofListener implements TestExecutionListener {

  private static final String ROOT_PROPERTY = "jfr.retry.proof.root";
  private static final String INJECT_DUMP_ERROR_PROPERTY = "jfr.retry.proof.injectDumpError";
  private static final String LOG_EVENT_TYPE = "com.tersesystems.jfr.logging.JfrLogEvent";
  private static final String ATTEMPT_EVENT_TYPE =
      "com.tersesystems.jfr.logback.proof.TestAttemptEvent";
  private static final Duration MAX_RECORDING_AGE = Duration.ofMinutes(2);
  private static final long MAX_RECORDING_BYTES = 32L * 1024 * 1024;

  private final boolean active;
  private final boolean injectDumpError;
  private final Path root;
  private final Path attemptsDir;
  private final Path recordingsDir;
  private final Path markersDir;
  private final Path countersFile;
  private final Path captureErrorsFile;

  private Recording recording;
  private TestAttemptEvent attemptEvent;
  private String attemptUniqueId;
  private int attemptOrdinal;
  private long attemptStartedMillis;

  public RetryProofListener() {
    String rootValue = System.getProperty(ROOT_PROPERTY);
    if (rootValue == null) {
      this.active = false;
      this.injectDumpError = false;
      this.root = null;
      this.attemptsDir = null;
      this.recordingsDir = null;
      this.markersDir = null;
      this.countersFile = null;
      this.captureErrorsFile = null;
      return;
    }
    this.active = true;
    this.root = Path.of(rootValue);
    this.injectDumpError =
        Boolean.parseBoolean(System.getProperty(INJECT_DUMP_ERROR_PROPERTY, "false"));
    Path evidence = this.root.resolve("evidence");
    this.attemptsDir = evidence.resolve("attempts");
    this.recordingsDir = evidence.resolve("recordings");
    this.captureErrorsFile = evidence.resolve("capture-errors.log");
    this.markersDir = this.root.resolve("state").resolve("markers");
    this.countersFile = this.root.resolve("state").resolve("attempt-counters.properties");
  }

  @Override
  public void testPlanExecutionStarted(TestPlan testPlan) {
    if (!active) return;
    try {
      Files.createDirectories(attemptsDir);
      Files.createDirectories(recordingsDir);
      Files.createDirectories(markersDir);
    } catch (IOException e) {
      logCaptureError("creating the proof directories", e);
      return;
    }
    try {
      // A fresh recording starts from the registered event types, and broad profiles
      // (such as the default configuration) record system properties, environment
      // variables and process details that must not reach the uploaded artifact.
      // Disable everything, then allowlist the two proof events only, so all
      // published evidence stays synthetic.
      recording = new Recording();
      recording.setName("jfr-retry-proof");
      recording.setToDisk(true);
      recording.setMaxAge(MAX_RECORDING_AGE);
      recording.setMaxSize(MAX_RECORDING_BYTES);
      for (EventType type : FlightRecorder.getFlightRecorder().getEventTypes()) {
        recording.disable(type.getName());
      }
      // The appender skips extraction while the log event is disabled: enable both
      // proof event types explicitly.
      recording.enable(LOG_EVENT_TYPE);
      recording.enable(ATTEMPT_EVENT_TYPE);
      recording.start();
    } catch (RuntimeException e) {
      recording = null;
      logCaptureError("starting the JFR recording", e);
    }
  }

  @Override
  public void testPlanExecutionFinished(TestPlan testPlan) {
    if (!active || recording == null) return;
    try {
      // close() stops a running recording and flushes it.
      recording.close();
    } catch (RuntimeException e) {
      logCaptureError("closing the JFR recording", e);
    } finally {
      recording = null;
    }
  }

  @Override
  public void executionStarted(TestIdentifier id) {
    if (!active || !id.isTest()) return;
    int ordinal;
    try {
      ordinal = allocateAttempt(id.getUniqueId());
    } catch (IOException e) {
      logCaptureError("allocating an attempt ordinal for " + id.getUniqueId(), e);
      return;
    }
    attemptUniqueId = id.getUniqueId();
    attemptOrdinal = ordinal;
    attemptStartedMillis = System.currentTimeMillis();
    attemptEvent = new TestAttemptEvent();
    attemptEvent.begin();
  }

  @Override
  public void executionFinished(TestIdentifier id, TestExecutionResult result) {
    if (!active || attemptEvent == null || !id.isTest()) return;
    String outcome = result.getStatus().toString();
    attemptEvent.uniqueId = attemptUniqueId;
    attemptEvent.attempt = attemptOrdinal;
    attemptEvent.outcome = outcome;
    attemptEvent.end();
    attemptEvent.commit();
    long endedMillis = System.currentTimeMillis();

    Path dumpFile = null;
    if (TestExecutionResult.Status.FAILED.equals(result.getStatus())) {
      // Dump synchronously, before returning: the JVM may be torn down right after.
      dumpFile = dumpRecording(attemptUniqueId, attemptOrdinal);
    }
    writeAttemptMetadata(
        attemptUniqueId, attemptOrdinal, outcome, dumpFile, attemptStartedMillis, endedMillis);
    attemptEvent = null;
    attemptUniqueId = null;
  }

  /**
   * Dumps the current recording to a unique file for one FAILED attempt. Returns the dumped file,
   * or null when the dump failed; callers must not reference a failed dump's path in metadata.
   */
  private Path dumpRecording(String uniqueId, int ordinal) {
    if (recording == null) {
      return null;
    }
    String fileName =
        "attempt-" + ordinal + "-" + sanitize(uniqueId) + "-" + System.nanoTime() + ".jfr";
    Path target;
    if (injectDumpError) {
      // Dump beneath a regular file so the write always fails; exercises the
      // capture-failure path without touching real evidence.
      target = root.resolve("state").resolve("dump-error-parent").resolve(fileName);
    } else {
      target = recordingsDir.resolve(fileName);
    }
    try {
      recording.dump(target);
      return target;
    } catch (IOException | UnsupportedOperationException e) {
      logCaptureError("dumping the JFR recording for " + uniqueId + " attempt " + ordinal, e);
      return null;
    }
  }

  private void writeAttemptMetadata(
      String uniqueId,
      int ordinal,
      String outcome,
      Path dumpFile,
      long startedMillis,
      long endedMillis) {
    String relativeRecording = "";
    if (dumpFile != null) {
      relativeRecording = root.relativize(dumpFile).toString();
    }
    Properties metadata = new Properties();
    metadata.setProperty("uniqueId", uniqueId);
    metadata.setProperty("attempt", Integer.toString(ordinal));
    metadata.setProperty("outcome", outcome);
    metadata.setProperty("recording", relativeRecording);
    metadata.setProperty("startedAtMillis", Long.toString(startedMillis));
    metadata.setProperty("endedAtMillis", Long.toString(endedMillis));
    Path file =
        attemptsDir.resolve("attempt-" + ordinal + "-" + sanitize(uniqueId) + ".properties");
    try {
      try (OutputStream out = Files.newOutputStream(file)) {
        metadata.store(out, null);
      }
    } catch (IOException e) {
      logCaptureError("writing attempt metadata to " + file, e);
    }
  }

  /** Reads and atomically replaces the persistent attempt counters; one writer at a time. */
  private int allocateAttempt(String uniqueId) throws IOException {
    Properties counters = new Properties();
    if (Files.exists(countersFile)) {
      try (var in = Files.newInputStream(countersFile)) {
        counters.load(in);
      }
    }
    int next = Integer.parseInt(counters.getProperty(uniqueId, "0")) + 1;
    counters.setProperty(uniqueId, Integer.toString(next));
    Path temp = Files.createTempFile(countersFile.getParent(), "counters-", ".tmp");
    try (OutputStream out = Files.newOutputStream(temp)) {
      counters.store(out, null);
    }
    try {
      Files.move(
          temp, countersFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temp, countersFile, StandardCopyOption.REPLACE_EXISTING);
    }
    return next;
  }

  private void logCaptureError(String what, Exception e) {
    String line = Instant.now() + " failed " + what + ": " + e + System.lineSeparator();
    try {
      Files.writeString(
          captureErrorsFile,
          line,
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    } catch (IOException loggingFailed) {
      System.err.println("jfr-retry-proof: could not record capture error " + what + ": " + e);
    }
  }

  static String sanitize(String uniqueId) {
    String cleaned = uniqueId.replaceAll("[^A-Za-z0-9._-]", "-");
    if (cleaned.length() > 80) {
      cleaned = cleaned.substring(0, 80);
    }
    return cleaned + "-" + Integer.toHexString(uniqueId.hashCode());
  }
}
