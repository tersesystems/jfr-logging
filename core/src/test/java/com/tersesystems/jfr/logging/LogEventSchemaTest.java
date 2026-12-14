package com.tersesystems.jfr.logging;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import jdk.jfr.Recording;
import jdk.jfr.ValueDescriptor;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogEventSchemaTest {

  private static final String LOG_EVENT = "com.tersesystems.jfr.logging.JfrLogEvent";

  private static final int MAX = 10;

  /** Fields JFR records for every event, apart from the ones the event declares. */
  private static final Set<String> IMPLICIT_FIELDS =
      Set.of("startTime", "duration", "eventThread", "stackTrace");

  // ── Schema ───────────────────────────────────────────────────────────────

  @Test
  void eventTypeHasOnlyTheDocumentedFields(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("fields.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      LogEvent.builder()
          .timestamp(Instant.EPOCH)
          .sequenceNumber(1L)
          .message("M".repeat(50))
          .exceptionStackTrace("S".repeat(50))
          .build()
          .write(MAX);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findOnly(jfrFile, LOG_EVENT);
    Set<String> actual = new HashSet<>();
    for (ValueDescriptor field : e.getEventType().getFields()) {
      actual.add(field.getName());
    }
    actual.removeAll(IMPLICIT_FIELDS);
    assertEquals(
        Set.of(
            "timestamp",
            "sequenceNumber",
            "level",
            "loggerName",
            "threadName",
            "traceId",
            "spanId",
            "message",
            "mdc",
            "kvPairs",
            "tags",
            "exceptionStackTrace"),
        actual);
  }

  // ── Primary event ────────────────────────────────────────────────────────

  @Test
  void logEventRoundTrip(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("primary.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      LogEvent.builder()
          .timestamp(Instant.parse("2026-01-01T00:00:00.123456789Z"))
          .sequenceNumber(42L)
          .level("INFO")
          .loggerName("com.example.Test")
          .threadName("main")
          .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
          .spanId("00f067aa0ba902b7")
          .message("hello")
          .mdc("{\"k\":\"v\"}")
          .kvPairs("[{\"key\":\"k\",\"value\":\"v\"}]")
          .tags("[\"TAG\"]")
          .exceptionStackTrace("java.lang.Exception\n\tat com.example.Test.test(Test.java:1)")
          .build()
          .write(4096);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findOnly(jfrFile, LOG_EVENT);
    assertEquals("2026-01-01T00:00:00.123456789Z", e.getString("timestamp"));
    assertEquals(42L, e.getLong("sequenceNumber"));
    assertEquals("INFO", e.getString("level"));
    assertEquals("com.example.Test", e.getString("loggerName"));
    assertEquals("main", e.getString("threadName"));
    assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", e.getString("traceId"));
    assertEquals("00f067aa0ba902b7", e.getString("spanId"));
    assertEquals("hello", e.getString("message"));
    assertEquals("{\"k\":\"v\"}", e.getString("mdc"));
    assertEquals("[{\"key\":\"k\",\"value\":\"v\"}]", e.getString("kvPairs"));
    assertEquals("[\"TAG\"]", e.getString("tags"));
    assertEquals(
        "java.lang.Exception\n\tat com.example.Test.test(Test.java:1)",
        e.getString("exceptionStackTrace"));
  }

  @Test
  void fieldsNotSetAreRecordedAsNull(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("sparse.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      LogEvent.builder()
          .timestamp(Instant.EPOCH)
          .sequenceNumber(7L)
          .level("INFO")
          .loggerName("com.example.Test")
          .threadName("worker")
          .message("no mdc here")
          .build()
          .write();
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent e = findOnly(jfrFile, LOG_EVENT);
    assertEquals("1970-01-01T00:00:00Z", e.getString("timestamp"));
    assertEquals(7L, e.getLong("sequenceNumber"));
    assertEquals("no mdc here", e.getString("message"));
    assertNull(e.getString("traceId"), "logged outside a span, so there is no trace context");
    assertNull(e.getString("spanId"));
    assertNull(e.getString("mdc"));
    assertNull(e.getString("kvPairs"));
    assertNull(e.getString("tags"));
    assertNull(e.getString("exceptionStackTrace"));
  }

  // ── Truncation ───────────────────────────────────────────────────────────

  @Test
  void oversizedFieldsAreTruncatedWithMarker(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("truncate.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      LogEvent.builder()
          .timestamp(Instant.EPOCH)
          .message("M".repeat(50))
          .mdc("D".repeat(10)) // exact limit: unchanged
          .kvPairs("K".repeat(11)) // one over limit: truncated
          .tags("short")
          .exceptionStackTrace("S".repeat(25))
          .build()
          .write(MAX);
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent recorded = findOnly(jfrFile, LOG_EVENT);
    assertEquals("M".repeat(MAX) + "[TRUNCATED]", recorded.getString("message"));
    assertEquals("D".repeat(MAX), recorded.getString("mdc"));
    assertEquals("K".repeat(MAX) + "[TRUNCATED]", recorded.getString("kvPairs"));
    assertEquals("short", recorded.getString("tags"));
    assertEquals("S".repeat(MAX) + "[TRUNCATED]", recorded.getString("exceptionStackTrace"));
  }

  @Test
  void defaultMaxFieldLengthIsDisabled(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("default-limit.jfr");
    assertEquals(-1, LogEvent.DEFAULT_MAX_FIELD_LENGTH);

    try (Recording recording = new Recording()) {
      recording.start();
      LogEvent.builder().timestamp(Instant.EPOCH).message("X".repeat(5000)).build().write();
      recording.stop();
      recording.dump(jfrFile);
    }

    RecordedEvent recorded = findOnly(jfrFile, LOG_EVENT);
    assertEquals("X".repeat(5000), recorded.getString("message"));
  }

  // ── Guards ───────────────────────────────────────────────────────────────

  @Test
  void writeDoesNothingWhenNoRecordingIsActive() {
    LogEvent event = LogEvent.builder().timestamp(Instant.EPOCH).message("unrecorded").build();

    assertFalse(LogEvent.isEnabled());
    assertDoesNotThrow(() -> event.write(MAX));
  }

  @Test
  void isEnabledTracksRecordingState() {
    assertFalse(LogEvent.isEnabled());
    try (Recording recording = new Recording()) {
      recording.enable(LOG_EVENT);
      recording.start();
      assertTrue(LogEvent.isEnabled());
      recording.disable(LOG_EVENT);
      assertFalse(LogEvent.isEnabled());
      recording.enable(LOG_EVENT);
      assertTrue(LogEvent.isEnabled());
      recording.stop();
      assertFalse(LogEvent.isEnabled());
    }
  }

  @Test
  void writeRejectsZeroAndValuesBelowDisabledSentinel() {
    LogEvent event = LogEvent.builder().timestamp(Instant.EPOCH).message("hello").build();

    assertThrows(
        IllegalArgumentException.class,
        () -> event.write(0),
        "maxFieldLength must be positive or -1 to disable");
    assertThrows(
        IllegalArgumentException.class,
        () -> event.write(-2),
        "maxFieldLength must be positive or -1 to disable");
  }

  @Test
  void buildRejectsMissingTimestamp() {
    assertThrows(
        NullPointerException.class,
        () -> LogEvent.builder().message("no time").build(),
        "timestamp is required");
  }

  // ── Helpers ──────────────────────────────────────────────────────────────

  static RecordedEvent findOnly(Path jfrFile, String eventTypeName) throws Exception {
    List<RecordedEvent> events = findAll(jfrFile, eventTypeName);
    assertEquals(1, events.size(), "expected exactly one " + eventTypeName);
    return events.get(0);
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
