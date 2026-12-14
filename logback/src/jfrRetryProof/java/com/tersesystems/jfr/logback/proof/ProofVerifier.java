package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Independent verification of the JFR retry proof evidence. Runs as a plain main method outside the
 * proof worker, so it shares nothing with the capture listener.
 *
 * <p>Checks that the main proof task produced exactly one FAILED invocation followed by a
 * SUCCESSFUL retry for one test ID, that the single dumped recording is readable and contains the
 * failed attempt event plus the DEBUG sentinel inside that attempt's interval, that the console
 * capture surfaced stdout without the sentinel, that the Gradle XML report corroborates the
 * recovered failure (when the workspace report is present; it is not part of the uploaded
 * evidence), and that the callback scenarios captured their setup and teardown failures. Every
 * FAILED attempt must reference an existing recording; an injected dump error therefore fails here
 * while the original failure stays visible in the test reports.
 */
public final class ProofVerifier {

  private static final String ATTEMPT_EVENT_TYPE =
      "com.tersesystems.jfr.logback.proof.TestAttemptEvent";
  private static final String LOG_EVENT_TYPE = "com.tersesystems.jfr.logging.JfrLogEvent";
  private static final String PROOF_PACKAGE = "com.tersesystems.jfr.logback.proof.";
  private static final String MAIN_TEST_CLASS =
      "com.tersesystems.jfr.logback.proof.RetryProofFailOnceTest";
  private static final String SETUP_CALLBACK_CLASS =
      "com.tersesystems.jfr.logback.proof.SetupProofCallbackTest";
  private static final String TEARDOWN_CALLBACK_CLASS =
      "com.tersesystems.jfr.logback.proof.TeardownProofCallbackTest";

  private record Attempt(
      String uniqueId, int ordinal, String outcome, Path recordingFile, Path metadataFile) {}

  private record VerifiedAttempt(String uniqueId, String recordingRelative) {}

  /** Signals a rejected proof: evidence is missing, unreadable, or does not correlate. */
  private static final class VerificationFailed extends RuntimeException {
    VerificationFailed(String message) {
      super(message);
    }
  }

  public static void main(String[] args) {
    if (args.length != 2 && args.length != 3) {
      System.err.println("usage: ProofVerifier <mainProofRoot> <callbacksProofRoot> [--artifact]");
      System.exit(2);
      return;
    }
    boolean artifactMode = args.length == 3;
    if (artifactMode && !"--artifact".equals(args[2])) {
      System.err.println(
          "unknown argument: " + args[2] + " (only --artifact is supported as a third argument)");
      System.exit(2);
      return;
    }
    try {
      Path mainRoot = Path.of(args[0]);
      Path callbacksRoot = Path.of(args[1]);

      VerifiedAttempt main = verifyMainScenario(mainRoot, artifactMode);
      verifyCallbackScenarios(callbacksRoot);
      verifyConsoleFiltering(mainRoot, main.uniqueId());

      System.out.println("JFR retry proof verified.");
      System.out.println(
          "Failed attempt identity: "
              + main.uniqueId()
              + " invocation 1, recovered on invocation 2");
      System.out.println("Recording: " + main.recordingRelative());
      System.out.println("Console capture: worker stdout surfaced, DEBUG sentinel absent.");
    } catch (RuntimeException e) {
      System.err.println("JFR retry proof verification FAILED: " + e.getMessage());
      System.exit(1);
    }
  }

  // ── main fail-once scenario ─────────────────────────────────────────────

  private static VerifiedAttempt verifyMainScenario(Path root, boolean artifactMode) {
    List<Attempt> attempts = readAttempts(root);
    expect(
        attempts.size() == 2,
        "main proof expected exactly 2 attempt metadata files (one failure, one retry), found "
            + attempts.size()
            + ": "
            + describe(attempts));

    List<String> ids = attempts.stream().map(Attempt::uniqueId).distinct().toList();
    expect(ids.size() == 1, "main proof expected a single test unique ID, found: " + ids);

    Attempt first = attemptWithOrdinal(attempts, 1);
    Attempt second = attemptWithOrdinal(attempts, 2);
    expect(
        "FAILED".equals(first.outcome()),
        "invocation 1 of " + ids.get(0) + " should be FAILED but was " + first.outcome());
    expect(
        "SUCCESSFUL".equals(second.outcome()),
        "invocation 2 of " + ids.get(0) + " should be SUCCESSFUL but was " + second.outcome());
    expect(
        second.recordingFile() == null,
        "invocation 2 of " + ids.get(0) + " succeeded and must not reference a recording");

    List<Path> recordings = listRecordings(root);
    expect(
        recordings.size() == 1,
        "main proof expected exactly 1 dumped recording, found "
            + recordings.size()
            + ": "
            + recordings);
    Path recording = recordings.get(0);
    expect(
        first.recordingFile() != null && recording.equals(first.recordingFile()),
        "the FAILED attempt metadata must reference the dumped recording, but referenced: "
            + first.recordingFile());

    verifyRecordingShowsFailedAttempt(recording, ids.get(0), true);
    verifyXmlCorroboration(root, MAIN_TEST_CLASS, artifactMode);
    return new VerifiedAttempt(ids.get(0), root.relativize(recording).toString());
  }

  // ── setup / teardown callback scenarios ─────────────────────────────────

  private static void verifyCallbackScenarios(Path root) {
    List<Attempt> attempts = readAttempts(root);
    expect(
        attempts.size() == 4,
        "callback proof expected exactly 4 attempt metadata files (two tests, failure + retry each), found "
            + attempts.size()
            + ": "
            + describe(attempts));

    Map<String, List<Attempt>> byId = new LinkedHashMap<>();
    for (Attempt attempt : attempts) {
      byId.computeIfAbsent(attempt.uniqueId(), ignored -> new ArrayList<>()).add(attempt);
    }
    expect(
        byId.keySet().stream().anyMatch(id -> id.contains(SETUP_CALLBACK_CLASS)),
        "no attempt metadata covers the setup callback test; found IDs: " + byId.keySet());
    expect(
        byId.keySet().stream().anyMatch(id -> id.contains(TEARDOWN_CALLBACK_CLASS)),
        "no attempt metadata covers the teardown callback test; found IDs: " + byId.keySet());
    expect(
        byId.size() == 2,
        "callback proof expected exactly 2 test unique IDs, found: " + byId.keySet());

    List<Path> expectedRecordings = new ArrayList<>();
    for (Map.Entry<String, List<Attempt>> entry : byId.entrySet()) {
      String id = entry.getKey();
      Attempt first = attemptWithOrdinal(entry.getValue(), 1);
      Attempt second = attemptWithOrdinal(entry.getValue(), 2);
      expect(
          "FAILED".equals(first.outcome()),
          "callback test " + id + " invocation 1 should be FAILED but was " + first.outcome());
      expect(
          "SUCCESSFUL".equals(second.outcome()),
          "callback test " + id + " invocation 2 should be SUCCESSFUL but was " + second.outcome());
      expect(
          second.recordingFile() == null,
          "callback test " + id + " invocation 2 succeeded and must not reference a recording");
      expect(
          first.recordingFile() != null && Files.isRegularFile(first.recordingFile()),
          "FAILED callback invocation of "
              + id
              + " has no recording at "
              + first.recordingFile()
              + " — capture failed or was never written");
      expectedRecordings.add(first.recordingFile());
    }

    // Each FAILED invocation must map to its own dump, one-to-one: dumps are plan-scoped
    // snapshots, so event content alone cannot distinguish them.
    Set<Path> referenced = Set.copyOf(expectedRecordings);
    expect(
        referenced.size() == expectedRecordings.size(),
        "two FAILED callback invocations reference the same recording: " + expectedRecordings);
    List<Path> recordings = listRecordings(root);
    expect(
        recordings.size() == 2 && referenced.equals(Set.copyOf(recordings)),
        "callback proof on-disk recordings must be exactly the 2 distinct referenced files; "
            + "referenced "
            + referenced
            + ", found "
            + recordings);
    for (Attempt failed :
        attempts.stream().filter(attempt -> "FAILED".equals(attempt.outcome())).toList()) {
      verifyRecordingShowsFailedAttempt(failed.recordingFile(), failed.uniqueId(), false);
    }
  }

  // ── recording contents ──────────────────────────────────────────────────

  /**
   * Checks one dumped recording: readable, contains the attempt-1 FAILED event for the test,
   * contains no successful attempt, and — when required — exactly one DEBUG sentinel inside the
   * failed attempt's interval.
   */
  private static void verifyRecordingShowsFailedAttempt(
      Path recordingFile, String uniqueId, boolean requireSentinel) {
    List<RecordedEvent> events = readAllEvents(recordingFile);

    expect(
        events.stream()
            .anyMatch(event -> "jdk.CPUInformation".equals(event.getEventType().getName())),
        "recording " + recordingFile.getFileName() + " is missing JFR CPU information");

    RecordedEvent attemptEvent =
        events.stream()
            .filter(event -> ATTEMPT_EVENT_TYPE.equals(event.getEventType().getName()))
            .filter(event -> uniqueId.equals(event.getString("uniqueId")))
            .filter(event -> event.getLong("attempt") == 1L)
            .findFirst()
            .orElseThrow(
                () ->
                    new VerificationFailed(
                        "recording "
                            + recordingFile.getFileName()
                            + " has no attempt-1 event for "
                            + uniqueId));
    expect(
        "FAILED".equals(attemptEvent.getString("outcome")),
        "recording "
            + recordingFile.getFileName()
            + " attempt event outcome should be FAILED but was "
            + attemptEvent.getString("outcome"));

    boolean anySuccessful =
        events.stream()
            .filter(event -> ATTEMPT_EVENT_TYPE.equals(event.getEventType().getName()))
            .anyMatch(event -> "SUCCESSFUL".equals(event.getString("outcome")));
    expect(
        !anySuccessful,
        "recording "
            + recordingFile.getFileName()
            + " contains a SUCCESSFUL attempt event; the "
            + "dump of a failed attempt must only cover the failed round");

    if (!requireSentinel) {
      return;
    }
    Instant windowStart = attemptEvent.getStartTime();
    Instant windowEnd = attemptEvent.getEndTime();
    List<RecordedEvent> sentinels =
        events.stream()
            .filter(event -> LOG_EVENT_TYPE.equals(event.getEventType().getName()))
            .filter(event -> "DEBUG".equals(event.getString("level")))
            .filter(
                event ->
                    event.getString("loggerName") != null
                        && event.getString("loggerName").startsWith(PROOF_PACKAGE))
            .filter(
                event ->
                    event.getString("message") != null
                        && event.getString("message").startsWith(ProofFixtures.SENTINEL_PREFIX))
            .toList();
    expect(
        sentinels.size() == 1,
        "recording "
            + recordingFile.getFileName()
            + " should contain exactly 1 DEBUG sentinel, found "
            + sentinels.size());
    Instant sentinelTime = sentinels.get(0).getStartTime();
    expect(
        !sentinelTime.isBefore(windowStart) && !sentinelTime.isAfter(windowEnd),
        "DEBUG sentinel at "
            + sentinelTime
            + " is outside the failed attempt's interval "
            + windowStart
            + " .. "
            + windowEnd);
  }

  private static List<RecordedEvent> readAllEvents(Path recordingFile) {
    try (RecordingFile recording = new RecordingFile(recordingFile)) {
      List<RecordedEvent> events = new ArrayList<>();
      while (recording.hasMoreEvents()) {
        events.add(recording.readEvent());
      }
      return events;
    } catch (IOException e) {
      throw new VerificationFailed(
          "recording " + recordingFile + " is not readable as a JFR file: " + e.getMessage());
    }
  }

  // ── console filtering ───────────────────────────────────────────────────

  private static void verifyConsoleFiltering(Path mainRoot, String uniqueId) {
    Path consoleCapture = mainRoot.resolve("evidence/console/worker-console.txt");
    expect(
        Files.isRegularFile(consoleCapture),
        "console capture file is missing: "
            + consoleCapture
            + " — the proof task did not "
            + "surface the worker's standard output");
    String content;
    try {
      content = Files.readString(consoleCapture);
    } catch (IOException e) {
      throw new VerificationFailed(
          "cannot read console capture " + consoleCapture + ": " + e.getMessage());
    }
    expect(
        !content.isBlank(),
        "console capture is empty — the proof task surfaced no worker stdout, so the "
            + "console-filtering check inspected nothing");
    expect(
        content.contains(ProofFixtures.STDOUT_CHECK_LINE),
        "console capture does not contain the stdout check line; Gradle did not surface "
            + "the worker's standard output");
    expect(
        !content.contains(ProofFixtures.SENTINEL_PREFIX),
        "the DEBUG sentinel of "
            + uniqueId
            + " leaked to the console; console output must "
            + "stay at INFO while the sentinel goes only to JFR");
  }

  // ── Gradle XML corroboration ────────────────────────────────────────────

  private static void verifyXmlCorroboration(Path root, String className, boolean artifactMode) {
    Path resultsDir = root.resolve("reports/test-results");
    if (!Files.isDirectory(resultsDir)) {
      expect(
          artifactMode,
          "the Gradle XML results are missing at "
              + resultsDir
              + " — the proof task's report wiring regressed, so the recovered failure cannot be "
              + "corroborated. Re-run the verifier without --artifact after running the proof tasks.");
      // The XML report is a workspace artifact, not part of the uploaded evidence;
      // explicit --artifact mode (downloaded proof artifact) has nothing to corroborate.
      System.out.println(
          "XML corroboration skipped in --artifact mode: no results at " + resultsDir);
      return;
    }
    List<Path> xmlFiles;
    try (Stream<Path> stream = Files.walk(resultsDir)) {
      xmlFiles =
          stream
              .filter(path -> path.getFileName().toString().startsWith("TEST-"))
              .filter(path -> path.getFileName().toString().endsWith(".xml"))
              .toList();
    } catch (IOException e) {
      throw new VerificationFailed("cannot walk " + resultsDir + ": " + e.getMessage());
    }
    expect(
        xmlFiles.size() == 1,
        "expected exactly 1 JUnit XML result file under "
            + resultsDir
            + ", found "
            + xmlFiles.size());

    Document document;
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      document = factory.newDocumentBuilder().parse(xmlFiles.get(0).toFile());
    } catch (Exception e) {
      throw new VerificationFailed("cannot parse " + xmlFiles.get(0) + ": " + e.getMessage());
    }

    NodeList suites = document.getElementsByTagName("testsuite");
    expect(suites.getLength() >= 1, "XML report " + xmlFiles.get(0) + " has no testsuite element");

    NodeList testcases = document.getElementsByTagName("testcase");
    Element ours = null;
    for (int i = 0; i < testcases.getLength(); i++) {
      Element testcase = (Element) testcases.item(i);
      if (className.equals(testcase.getAttribute("classname"))) {
        ours = testcase;
        break;
      }
    }
    expect(ours != null, "XML report has no testcase for " + className);

    // Gradle's merged rerun reporting keeps one <testcase> per test and records the
    // recovered attempt as <flakyFailure>; a plain <failure> child would mean the
    // retry did not recover. Note the suite's failures attribute still counts the
    // flaky failure, so it must not be used as a green check here.
    boolean hasFlakyFailure = false;
    boolean hasFinalFailure = false;
    NodeList children = ours.getChildNodes();
    for (int i = 0; i < children.getLength(); i++) {
      String name = children.item(i).getNodeName();
      if ("flakyFailure".equals(name)) {
        hasFlakyFailure = true;
      }
      if ("failure".equals(name) || "error".equals(name)) {
        hasFinalFailure = true;
      }
    }
    expect(
        !hasFinalFailure,
        "XML testcase for " + className + " reports a final failure; the retry did not recover");
    expect(
        hasFlakyFailure,
        "XML report does not corroborate the recovered failure: no <flakyFailure> element for "
            + className
            + " — is merged rerun reporting enabled?");
  }

  // ── metadata and directory helpers ──────────────────────────────────────

  private static List<Attempt> readAttempts(Path root) {
    Path attemptsDir = root.resolve("evidence/attempts");
    if (!Files.isDirectory(attemptsDir)) {
      throw new VerificationFailed("missing attempts directory: " + attemptsDir);
    }
    try (Stream<Path> files = Files.list(attemptsDir)) {
      return files
          .filter(path -> path.getFileName().toString().endsWith(".properties"))
          .sorted()
          .map(path -> readAttempt(path, root))
          .toList();
    } catch (IOException e) {
      throw new VerificationFailed("cannot list " + attemptsDir + ": " + e.getMessage());
    }
  }

  private static Attempt readAttempt(Path file, Path root) {
    Properties props = new Properties();
    try (var in = Files.newInputStream(file)) {
      props.load(in);
    } catch (IOException e) {
      throw new VerificationFailed("cannot read attempt metadata " + file + ": " + e.getMessage());
    }
    String uniqueId = requiredProperty(props, file, "uniqueId");
    String outcome = requiredProperty(props, file, "outcome");
    int ordinal;
    try {
      ordinal = Integer.parseInt(requiredProperty(props, file, "attempt"));
      long startedAtMillis = Long.parseLong(requiredProperty(props, file, "startedAtMillis"));
      long endedAtMillis = Long.parseLong(requiredProperty(props, file, "endedAtMillis"));
      if (startedAtMillis <= 0 || endedAtMillis < startedAtMillis) {
        throw new VerificationFailed("attempt metadata " + file + " has implausible timestamps");
      }
    } catch (NumberFormatException e) {
      throw new VerificationFailed(
          "attempt metadata " + file + " has malformed numbers: " + e.getMessage());
    }
    String recording = props.getProperty("recording", "");
    Path recordingFile = recording.isEmpty() ? null : root.resolve(recording);
    if (recordingFile != null && !Files.isRegularFile(recordingFile)) {
      throw new VerificationFailed(
          "attempt metadata " + file + " references a recording that does not exist: " + recording);
    }
    return new Attempt(uniqueId, ordinal, outcome, recordingFile, file);
  }

  private static Attempt attemptWithOrdinal(List<Attempt> attempts, int ordinal) {
    return attempts.stream()
        .filter(attempt -> attempt.ordinal() == ordinal)
        .findFirst()
        .orElseThrow(
            () ->
                new VerificationFailed(
                    "no attempt metadata with ordinal " + ordinal + " in " + describe(attempts)));
  }

  private static List<Path> listRecordings(Path root) {
    Path recordingsDir = root.resolve("evidence/recordings");
    if (!Files.isDirectory(recordingsDir)) {
      throw new VerificationFailed("missing recordings directory: " + recordingsDir);
    }
    try (Stream<Path> files = Files.list(recordingsDir)) {
      return files.filter(path -> path.getFileName().toString().endsWith(".jfr")).sorted().toList();
    } catch (IOException e) {
      throw new VerificationFailed("cannot list " + recordingsDir + ": " + e.getMessage());
    }
  }

  private static String requiredProperty(Properties props, Path file, String key) {
    String value = props.getProperty(key);
    if (value == null || value.isEmpty()) {
      throw new VerificationFailed("attempt metadata " + file + " is missing " + key);
    }
    return value;
  }

  private static String describe(List<Attempt> attempts) {
    return attempts.stream()
        .map(
            attempt ->
                attempt.metadataFile().getFileName()
                    + "="
                    + attempt.outcome()
                    + "#"
                    + attempt.ordinal())
        .toList()
        .toString();
  }

  private static void expect(boolean condition, String message) {
    if (!condition) {
      throw new VerificationFailed(message);
    }
  }
}
