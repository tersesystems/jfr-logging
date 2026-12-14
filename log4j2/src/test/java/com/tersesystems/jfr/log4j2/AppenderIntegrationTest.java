package com.tersesystems.jfr.log4j2;

import static org.junit.jupiter.api.Assertions.*;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.tersesystems.jfr.logging.LogEvent;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.MarkerManager;
import org.apache.logging.log4j.ThreadContext;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.ConfigurationSource;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.xml.XmlConfiguration;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.core.time.MutableInstant;
import org.apache.logging.log4j.message.SimpleMessage;
import org.apache.logging.log4j.message.StringMapMessage;
import org.apache.logging.log4j.message.StructuredDataMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppenderIntegrationTest {

  private LoggerContext loggerContext;
  private Log4j2JfrAppender appender;
  private Logger logger;

  @BeforeEach
  void setUp() {
    loggerContext = new LoggerContext("jfr-test");
    loggerContext.start();

    appender = new Log4j2JfrAppender("JFR-TEST", null, LogEvent.DEFAULT_MAX_FIELD_LENGTH);
    appender.start();

    LoggerConfig loggerConfig = new LoggerConfig("com.example.test.TestLogger", Level.TRACE, false);
    loggerConfig.addAppender(appender, Level.TRACE, null);
    loggerContext.getConfiguration().addLogger("com.example.test.TestLogger", loggerConfig);
    loggerContext.updateLoggers();

    logger = loggerContext.getLogger("com.example.test.TestLogger");
  }

  @AfterEach
  void tearDown() {
    if (loggerContext != null) {
      loggerContext.stop();
    }
    if (appender != null) {
      appender.stop();
    }
    ThreadContext.clearAll();
  }

  /** A log event that fails the test if the appender extracts anything from it. */
  private static final class ExtractionProbeEvent extends Log4jLogEvent {
    @Override
    public Throwable getThrown() {
      throw new AssertionError("disabled logging must not extract fields");
    }
  }

  @Test
  void skipsExtractionWhenEventIsDisabled() {
    try (Recording recording = new Recording()) {
      recording.disable("com.tersesystems.jfr.logging.JfrLogEvent");
      recording.start();
      appender.append(new ExtractionProbeEvent());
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
    Instant wanted = Instant.parse("2023-11-14T22:13:20.123456789Z");
    MutableInstant instant = new MutableInstant();
    instant.initFromEpochSecond(wanted.getEpochSecond(), wanted.getNano());
    Log4jLogEvent logEvent =
        Log4jLogEvent.newBuilder()
            .setLoggerName("com.example.test.Caller")
            .setLevel(Level.INFO)
            .setMessage(new SimpleMessage("precise"))
            .setInstant(instant)
            .build();

    try (Recording recording = new Recording()) {
      recording.start();
      appender.append(logEvent);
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
  void noExceptionWhenNoRecordingActive() {
    // No Recording started — append should silently do nothing
    assertDoesNotThrow(() -> logger.info("no recording"));
  }

  // ── AC2: compound fields ──────────────────────────────────────────────────

  @Test
  void mdcFieldIsJsonObject(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("mdc.jfr");

    ThreadContext.put("traceId", "abc-123");
    ThreadContext.put("userId", "42");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("with mdc");
      recording.stop();
      recording.dump(jfrFile);
    }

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
  void markerNameIsRecordedAsTagsField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("marker.jfr");
    Marker marker = MarkerManager.getMarker("FLOW");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info(marker, "with marker");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e);
    assertEquals("[\"FLOW\"]", e.getString("tags"));
  }

  @Test
  void parentMarkersAreRecordedAfterTheMarker(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("marker-parents.jfr");
    Marker parent = MarkerManager.getMarker("PARENT");
    Marker child = MarkerManager.getMarker("CHILD").setParents(parent);

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info(child, "with marker chain");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNotNull(e);
    assertEquals("[\"CHILD\",\"PARENT\"]", e.getString("tags"));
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

  @Test
  void mapMessageFieldIsJsonArray(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("kv-pairs.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info(new StringMapMessage().with("traceId", "abc-123").with("userId", "42"));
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
  void structuredDataMessageEntriesAreRecorded(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("sd.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      StructuredDataMessage msg =
          new StructuredDataMessage("transfer-id", "moved funds", "TRANSFER");
      msg.put("amount", "100");
      msg.put("currency", "USD");
      logger.info(msg);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String kvJson = e.getString("kvPairs");
    assertNotNull(kvJson);
    assertTrue(kvJson.contains("\"amount\""));
    assertTrue(kvJson.contains("\"100\""));
    // The SD-ID and type only ride along in the formatted message text.
    assertNotNull(e.getString("message"));
  }

  @Test
  void oversizedMapMessageDropsLargestEntriesAndStaysValidJson(@TempDir Path tempDir)
      throws Exception {
    Path jfrFile = tempDir.resolve("kv-bounded.jfr");
    appender.setMaxFieldLength(60);

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info(
          new StringMapMessage().with("a", "1").with("big", "X".repeat(100)).with("b", "2"));
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String kvJson = e.getString("kvPairs");
    assertNotNull(kvJson);
    assertTrue(kvJson.length() <= 60, "kvPairs exceeded limit: " + kvJson);
    List<JSONObject> pairs = JSON.parseArray(kvJson, JSONObject.class);
    assertEquals(
        List.of("a", "b"),
        pairs.stream().map(pair -> pair.getString("key")).sorted().toList(),
        "the largest entry should be dropped");
  }

  @Test
  void noMapMessageProducesNullKvPairsField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("no-kv.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("no map message");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(e.getString("kvPairs"), "no MapMessage should produce null kvPairs field");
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

  // ── AC9.4: XML config ──────────────────────────────────────────────────────

  @Test
  void xmlConfiguresAppenderThroughPluginRegistry() throws Exception {
    String xml =
        "<Configuration>"
            + "  <Appenders>"
            + "    <Jfr name=\"JFR\" maxFieldLength=\"1024\"/>"
            + "  </Appenders>"
            + "  <Loggers>"
            + "    <Logger name=\"com.example.test.TestLogger\" level=\"TRACE\" additivity=\"false\">"
            + "      <AppenderRef ref=\"JFR\"/>"
            + "    </Logger>"
            + "  </Loggers>"
            + "</Configuration>";

    LoggerContext context = new LoggerContext("xml-test");
    ConfigurationSource source =
        new ConfigurationSource(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    context.start(new XmlConfiguration(context, source));

    Log4j2JfrAppender configured =
        (Log4j2JfrAppender) context.getConfiguration().getAppenders().get("JFR");
    assertNotNull(configured, "Appender should be configured from the XML configuration");
    assertTrue(configured.isStarted(), "Appender should be started after XML configuration");
    assertEquals(1024, configured.getMaxFieldLength(), "XML maxFieldLength=1024");

    context.stop();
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
    ThreadContext.put("userId", "42");
    ThreadContext.put("payload", "X".repeat(100));
    ThreadContext.put("reqId", "7");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("bounded mdc");
      recording.stop();
      recording.dump(jfrFile);
    }

    String mdc = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent").getString("mdc");
    assertNotNull(mdc);
    assertTrue(mdc.length() <= 40, "mdc exceeded limit: " + mdc);
    var parsed = JSON.parseObject(mdc);
    assertEquals("42", parsed.getString("userId"));
    assertEquals("7", parsed.getString("reqId"));
    assertNull(parsed.getString("payload"));
  }

  @Test
  void oversizedTagsDropLargestEntriesAndStayValidJson(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("tags-bounded.jfr");
    appender.setMaxFieldLength(60);
    Marker marker =
        MarkerManager.getMarker("TAGS")
            .addParents(
                MarkerManager.getMarker("SHORT"),
                MarkerManager.getMarker("HUGE_" + "Y".repeat(100)),
                MarkerManager.getMarker("END"));

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info(marker, "bounded tags");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    String tags = e.getString("tags");
    assertEquals("[\"TAGS\",\"SHORT\",\"END\"]", tags);
    assertTrue(tags.length() <= 60);
  }

  @Test
  void structuredFieldsBecomeNullWhenNoEntryFits(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("structured-none-fit.jfr");
    appender.setMaxFieldLength(5);
    ThreadContext.put("userId", "42");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("tiny");
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findFirst(jfrFile, "com.tersesystems.jfr.logging.JfrLogEvent");
    assertNull(e.getString("mdc"));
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
