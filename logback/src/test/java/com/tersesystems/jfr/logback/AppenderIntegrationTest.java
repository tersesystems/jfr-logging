package com.tersesystems.jfr.logback;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.spi.BasicSequenceNumberGenerator;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppenderIntegrationTest {

  private LoggerContext loggerContext;
  private LogbackJfrAppender appender;
  private Logger logger;

  @BeforeEach
  void setUp() {
    loggerContext = new LoggerContext();
    loggerContext.setMDCAdapter(new LogbackMDCAdapter());
    loggerContext.setSequenceNumberGenerator(new BasicSequenceNumberGenerator());
    appender = new LogbackJfrAppender();
    appender.setContext(loggerContext);
    appender.setName("JFR-TEST");
    appender.start();

    logger = loggerContext.getLogger("com.example.test.TestLogger");
    logger.setLevel(Level.TRACE);
    logger.addAppender(appender);
    logger.setAdditive(false);
  }

  @AfterEach
  void tearDown() {
    if (loggerContext != null) {
      loggerContext.getMDCAdapter().clear();
    }
    appender.stop();
    loggerContext.stop();
  }

  @Test
  void skipsExtractionWhenEventIsDisabled() {
    try (Recording recording = new Recording()) {
      recording.disable("com.tersesystems.jfr.logging.JfrLogEvent");
      recording.start();
      appender.append(
          new LoggingEvent() {
            @Override
            public ch.qos.logback.classic.spi.IThrowableProxy getThrowableProxy() {
              throw new AssertionError("disabled logging must not extract fields");
            }
          });
    }
  }

  // ── AC1: basic field mapping ──────────────────────────────────────────────

  @Test
  void basicInfoEventFields(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("basic.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("Hello, JFR!");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e, "expected LogEvent in recording");
    assertEquals("INFO", e.getString("level"));
    assertEquals("com.example.test.TestLogger", e.getString("loggerName"));
    assertNotNull(e.getString("threadName"));
    assertEquals("Hello, JFR!", e.getString("message"));
    assertTrue(e.getLong("sequenceNumber") >= 0);
    // timestamp is RFC 3339 string; parse it to verify
    String ts = e.getString("timestamp");
    assertNotNull(ts);
    Instant.parse(ts); // throws DateTimeParseException if malformed
  }

  @Test
  void timestampKeepsSubMillisecondPrecision(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("timestamp.jfr");
    LoggingEvent logEvent =
        new LoggingEvent("com.example.test.Caller", logger, Level.INFO, "precise", null, null);
    logEvent.setInstant(Instant.parse("2023-11-14T22:13:20.123456789Z"));

    try (Recording recording = new Recording()) {
      recording.start();
      appender.doAppend(logEvent);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e);
    assertEquals("2023-11-14T22:13:20.123456789Z", e.getString("timestamp"));
  }

  @Test
  void allLevelsAreRecordedByName(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("levels.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.trace("trace");
      logger.debug("debug");
      logger.info("info");
      logger.warn("warn");
      logger.error("error");
      recording.stop();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertEquals(5, events.size());
    assertEquals(
        List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR"),
        events.stream().map(e -> e.getString("level")).toList());
  }

  @Test
  void sequenceNumberIsMonotonicallyIncreasing(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("seq.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("first");
      logger.info("second");
      logger.info("third");
      recording.stop();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertEquals(3, events.size());
    long prev = events.get(0).getLong("sequenceNumber");
    for (int i = 1; i < events.size(); i++) {
      long curr = events.get(i).getLong("sequenceNumber");
      assertTrue(
          curr > prev, "sequenceNumber not monotonically increasing: " + prev + " >= " + curr);
      prev = curr;
    }
  }

  @Test
  void noExceptionWhenNoRecordingActive() {
    // No Recording started — append should silently do nothing
    assertDoesNotThrow(() -> logger.info("no recording"));
  }

  // ── AC2: compound fields ──────────────────────────────────────────────────

  @Test
  void mdcFieldIsJsonObject(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("mdc.jfr");

    loggerContext.getMDCAdapter().put("traceId", "abc-123");
    loggerContext.getMDCAdapter().put("userId", "42");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("with mdc");
      recording.stop();
      recording.dump(jfrFile);
    }

    loggerContext.getMDCAdapter().clear();

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e);
    String mdcJson = e.getString("mdc");
    assertNotNull(mdcJson);
    assertTrue(mdcJson.startsWith("{"), "expected JSON object, got: " + mdcJson);
    assertTrue(mdcJson.contains("\"traceId\""));
    assertTrue(mdcJson.contains("\"abc-123\""));
  }

  @Test
  void emptyMdcFieldIsNull(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("mdc-empty.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("no mdc");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(e.getString("mdc"), "empty MDC should produce null mdc field");
  }

  @Test
  void kvPairsFieldIsJsonArray(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("kv-pairs.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger
          .atInfo()
          .addKeyValue("traceId", "abc-123")
          .addKeyValue("userId", "42")
          .log("with kv pairs");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String kvJson = e.getString("kvPairs");
    assertNotNull(kvJson);
    assertTrue(kvJson.startsWith("["), "expected JSON array, got: " + kvJson);
    assertTrue(kvJson.contains("\"traceId\""));
    assertTrue(kvJson.contains("\"abc-123\""));
  }

  @Test
  void noMarkersProducesNullTagsField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("no-tags.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("no markers");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(e.getString("tags"), "no markers should produce null tags field");
  }

  // ── AC3: stack trace ──────────────────────────────────────────────────────

  @Test
  void throwablePopulatesStackTraceField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("throwable.jfr");
    Exception ex = new IllegalStateException("boom");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.error("with throwable", ex);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String stackTrace = e.getString("exceptionStackTrace");
    assertNotNull(stackTrace);
    assertTrue(stackTrace.contains("IllegalStateException"));
    assertTrue(stackTrace.contains("boom"));
  }

  @Test
  void noThrowableProducesNullStackTraceField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("no-throwable.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("no throwable");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(
        e.getString("exceptionStackTrace"),
        "no throwable should produce null exceptionStackTrace field");
  }

  // ── AC4.1: event.isEnabled() guard ─────────────────────────────────────────

  @Test
  void noEventsWrittenWhenRecordingIsStopped(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("after-stop.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("during recording");
      recording.stop();
      // Log after stop — isEnabled() returns false, no event committed.
      logger.info("after stop");
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertEquals(1, events.size(), "Only the event logged during recording should appear");
    assertEquals("during recording", events.get(0).getString("message"));
  }

  // ── AC9.4: logback.xml config ──────────────────────────────────────────────

  @Test
  void logbackXmlConfiguresAppender(@TempDir Path tempDir) throws Exception {
    String xml =
        "<configuration>"
            + "  <appender name=\"JFR\" class=\"com.tersesystems.jfr.logback.LogbackJfrAppender\">"
            + "    <maxFieldLength>1024</maxFieldLength>"
            + "  </appender>"
            + "  <root level=\"TRACE\">"
            + "    <appender-ref ref=\"JFR\"/>"
            + "  </root>"
            + "</configuration>";

    LoggerContext lc = new LoggerContext();
    lc.setMDCAdapter(new LogbackMDCAdapter());
    lc.setSequenceNumberGenerator(new BasicSequenceNumberGenerator());

    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(lc);
    configurator.doConfigure(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

    LogbackJfrAppender appender =
        (LogbackJfrAppender) lc.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("JFR");
    assertNotNull(appender, "Appender should be configured from logback.xml");
    assertTrue(appender.isStarted(), "Appender should be started after Joran configuration");
    assertEquals(1024, appender.getMaxFieldLength(), "XML maxFieldLength=1024");
  }

  // ── Field length limit ───────────────────────────────────────────────────

  @Test
  void oversizedMessageIsTruncatedAtConfiguredLimit(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("truncate.jfr");
    appender.setMaxFieldLength(10);

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("A".repeat(50));
      logger.info("short");
      recording.stop();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertEquals(2, events.size());
    assertEquals("A".repeat(10) + "[TRUNCATED]", events.get(0).getString("message"));
    assertEquals("short", events.get(1).getString("message"));
  }

  @Test
  void defaultMaxFieldLengthIsDisabled(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("default-limit.jfr");
    assertEquals(-1, appender.getMaxFieldLength());

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("D".repeat(5000));
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e);
    assertEquals("D".repeat(5000), e.getString("message"));
  }

  @Test
  void oversizedMdcDropsLargestEntriesAndStaysValidJson(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("mdc-bounded.jfr");
    appender.setMaxFieldLength(40);
    loggerContext.getMDCAdapter().put("userId", "42");
    loggerContext.getMDCAdapter().put("payload", "X".repeat(100));
    loggerContext.getMDCAdapter().put("reqId", "7");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("bounded mdc");
      recording.stop();
      recording.dump(jfrFile);
    }

    String mdc = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent").getString("mdc");
    assertNotNull(mdc);
    assertTrue(mdc.length() <= 40, "mdc exceeded limit: " + mdc);
    var parsed = com.alibaba.fastjson2.JSON.parseObject(mdc);
    assertEquals("42", parsed.getString("userId"));
    assertEquals("7", parsed.getString("reqId"));
    assertNull(parsed.getString("payload"));
  }

  @Test
  void oversizedKvPairsAndTagsDropLargestEntriesAndStayValidJson(@TempDir Path tempDir)
      throws Exception {
    Path jfrFile = tempDir.resolve("kv-tags-bounded.jfr");
    appender.setMaxFieldLength(60);

    try (Recording recording = new Recording()) {
      recording.start();
      logger
          .atInfo()
          .addKeyValue("a", "1")
          .addKeyValue("big", "X".repeat(100))
          .addKeyValue("b", "2")
          .addMarker(org.slf4j.MarkerFactory.getDetachedMarker("SHORT"))
          .addMarker(org.slf4j.MarkerFactory.getDetachedMarker("HUGE_" + "Y".repeat(100)))
          .addMarker(org.slf4j.MarkerFactory.getDetachedMarker("END"))
          .log("bounded structured");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String kvPairs = e.getString("kvPairs");
    assertEquals("[{\"key\":\"a\",\"value\":\"1\"},{\"key\":\"b\",\"value\":\"2\"}]", kvPairs);
    assertTrue(kvPairs.length() <= 60);

    String tags = e.getString("tags");
    assertEquals("[\"SHORT\",\"END\"]", tags);
    assertTrue(tags.length() <= 60);
  }

  @Test
  void structuredFieldsBecomeNullWhenNoEntryFits(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("structured-none-fit.jfr");
    appender.setMaxFieldLength(5);
    loggerContext.getMDCAdapter().put("userId", "42");

    try (Recording recording = new Recording()) {
      recording.start();
      logger
          .atInfo()
          .addKeyValue("a", "1")
          .addMarker(org.slf4j.MarkerFactory.getDetachedMarker("TAG"))
          .log("tiny");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(e.getString("mdc"));
    assertNull(e.getString("kvPairs"));
    assertNull(e.getString("tags"));
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  static RecordedEvent findFirst(Path jfrFile, String eventTypeName) throws Exception {
    List<RecordedEvent> all = findAll(jfrFile, eventTypeName);
    return all.isEmpty() ? null : all.get(0);
  }

  static List<RecordedEvent> findAll(Path jfrFile, String eventTypeName) throws Exception {
    List<RecordedEvent> result = new ArrayList<>();
    try (RecordingFile rf = new RecordingFile(jfrFile)) {
      while (rf.hasMoreEvents()) {
        RecordedEvent e = rf.readEvent();
        if (eventTypeName.equals(e.getEventType().getName())) {
          result.add(e);
        }
      }
    }
    return result;
  }
}
