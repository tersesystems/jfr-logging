package com.tersesystems.jfr.otel;

import static org.junit.jupiter.api.Assertions.*;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.KeyValue;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcessorIntegrationTest {

  private static final String LOG_EVENT = "com.tersesystems.jfr.logging.JfrLogEvent";

  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final String SPAN_ID = "00f067aa0ba902b7";

  private OpenTelemetrySdk sdk;
  private Logger logger;

  @BeforeEach
  void setUp() {
    sdk = sdk(JfrLogRecordProcessor.create());
    logger = sdk.getLogsBridge().get("com.example.Test");
  }

  @AfterEach
  void tearDown() {
    sdk.close();
  }

  @Test
  void skipsRecordConversionWhenEventIsDisabled() {
    var converted = new java.util.concurrent.atomic.AtomicBoolean();
    ReadWriteLogRecord record =
        (ReadWriteLogRecord)
            java.lang.reflect.Proxy.newProxyInstance(
                ReadWriteLogRecord.class.getClassLoader(),
                new Class<?>[] {ReadWriteLogRecord.class},
                (proxy, method, arguments) -> {
                  converted.set(true);
                  throw new AssertionError("disabled logging must not read the source record");
                });
    try (Recording recording = new Recording()) {
      recording.disable(LOG_EVENT);
      recording.start();
      JfrLogRecordProcessor.create().onEmit(Context.root(), record);
    }
    assertFalse(converted.get());
  }

  // ── Field mapping ────────────────────────────────────────────────────────

  @Test
  void recordFields(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("basic.jfr");
    Instant before = Instant.now();

    try (Recording recording = new Recording()) {
      recording.start();
      logger.logRecordBuilder().setSeverityText("WARN").setBody("Hello, JFR!").emit();
      recording.stop();
      recording.dump(jfrFile);
    }
    Instant after = Instant.now();

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals("WARN", e.getString("level"));
    assertEquals("com.example.Test", e.getString("loggerName"));
    assertEquals(Thread.currentThread().getName(), e.getString("threadName"));
    assertEquals("Hello, JFR!", e.getString("message"));
    assertNull(e.getString("mdc"));
    assertNull(e.getString("kvPairs"));
    assertNull(e.getString("tags"));
    assertNull(e.getString("exceptionStackTrace"));
    assertNull(e.getString("traceId"), "emitted outside a span, so there is no trace context");
    assertNull(e.getString("spanId"));
    assertTrue(e.getLong("sequenceNumber") >= 1);

    // The source set no time, so the event carries the time the SDK observed the record.
    Instant timestamp = Instant.parse(e.getString("timestamp"));
    assertFalse(timestamp.isBefore(before), "timestamp " + timestamp + " precedes the log call");
    assertFalse(timestamp.isAfter(after), "timestamp " + timestamp + " follows the log call");
  }

  @Test
  void timestampIsTheOneTheSourceSet(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "timestamp.jfr",
            recording ->
                logger
                    .logRecordBuilder()
                    .setTimestamp(Instant.parse("2026-01-01T00:00:00.123456789Z"))
                    .setBody("backdated")
                    .emit());

    assertEquals(
        "2026-01-01T00:00:00.123456789Z",
        Recordings.findOnly(jfrFile, LOG_EVENT).getString("timestamp"));
  }

  @Test
  void severityNumberAloneBecomesTheLevel(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "severity.jfr",
            recording -> logger.logRecordBuilder().setSeverity(Severity.WARN3).setBody("x").emit());

    assertEquals("WARN3", Recordings.findOnly(jfrFile, LOG_EVENT).getString("level"));
  }

  @Test
  void severityTextIsKeptAsTheSourceWroteIt(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "severity-text.jfr",
            recording ->
                logger
                    .logRecordBuilder()
                    .setSeverity(Severity.ERROR)
                    .setSeverityText("ALERT")
                    .setBody("x")
                    .emit());

    assertEquals("ALERT", Recordings.findOnly(jfrFile, LOG_EVENT).getString("level"));
  }

  @Test
  void recordWithoutSeverityHasNoLevel(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir, "no-severity.jfr", recording -> logger.logRecordBuilder().setBody("x").emit());

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertNull(e.getString("level"));
    assertEquals("x", e.getString("message"));
  }

  @Test
  void attributesAreRecordedAsKeyValuePairs(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "attributes.jfr",
            recording ->
                logger
                    .logRecordBuilder()
                    .setBody("with attributes")
                    .setAttribute("order.id", "a-1")
                    .setAttribute("attempt", 2L)
                    .setAttribute("ratio", 0.5d)
                    .setAttribute("retry", true)
                    .setAttribute("tags", Value.of(Value.of("a"), Value.of("b")))
                    .setAttribute("cart", Value.of(KeyValue.of("count", Value.of(2L))))
                    .setAttribute("payload", Value.of(new byte[] {1, 2, 3}))
                    .emit());

    String kvPairs = Recordings.findOnly(jfrFile, LOG_EVENT).getString("kvPairs");
    assertEquals(
        Map.of(
            "order.id", "a-1",
            "attempt", "2",
            "ratio", "0.5",
            "retry", "true",
            "tags", "[\"a\",\"b\"]",
            "cart", "{\"count\":2}",
            "payload", "AQID"),
        pairs(kvPairs),
        kvPairs);
  }

  @Test
  void keyValuePairShapeIsTheOneTheLogbackAppenderWrites(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "one-attribute.jfr",
            recording ->
                logger.logRecordBuilder().setBody("x").setAttribute("order.id", "a-1").emit());

    assertEquals(
        "[{\"key\":\"order.id\",\"value\":\"a-1\"}]",
        Recordings.findOnly(jfrFile, LOG_EVENT).getString("kvPairs"));
  }

  @Test
  void structuredBodyIsRecordedAsJson(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "structured-body.jfr",
            recording ->
                logger
                    .logRecordBuilder()
                    .setBody(
                        Value.of(
                            KeyValue.of("order.id", Value.of("a-1")),
                            KeyValue.of("paid", Value.of(true))))
                    .emit());

    assertEquals(
        "{\"order.id\":\"a-1\",\"paid\":true}",
        Recordings.findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  @Test
  void exceptionStackTraceIsMovedOutOfTheAttributes(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("exception.jfr");
    CapturingProcessor captured = new CapturingProcessor();

    // The stack trace of a call made from the test runner is longer than the default field limit,
    // so the limit is raised to compare the whole stack trace.
    JfrLogRecordProcessor wholeStackTrace =
        JfrLogRecordProcessor.builder().maxFieldLength(1_000_000).build();

    try (OpenTelemetrySdk sdkWithCapture = sdk(wholeStackTrace, captured);
        Recording recording = new Recording()) {
      recording.start();
      sdkWithCapture
          .getLogsBridge()
          .get("com.example.Test")
          .logRecordBuilder()
          .setBody("with exception")
          .setException(new IllegalStateException("boom", new NullPointerException("cause")))
          .emit();
      recording.stop();
      recording.dump(jfrFile);
    }

    String stackTrace =
        captured.records.get(0).getAttributes().get(AttributeKey.stringKey("exception.stacktrace"));
    assertNotNull(stackTrace, "the SDK reports the exception as exception.stacktrace");
    assertTrue(stackTrace.contains("java.lang.IllegalStateException: boom"), stackTrace);

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals(stackTrace, e.getString("exceptionStackTrace"));
    assertEquals(
        Map.of(
            "exception.type", "java.lang.IllegalStateException",
            "exception.message", "boom"),
        pairs(e.getString("kvPairs")),
        "the stack trace is in its own field, not repeated among the key-value pairs");
  }

  @Test
  void traceAndSpanIdsAreRecordedInsideASpan(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "span.jfr",
            recording -> {
              // The span that is current when the record is emitted, as a tracer would make it.
              Span span = Span.wrap(spanContext());
              try (Scope ignored = span.makeCurrent()) {
                logger.logRecordBuilder().setBody("inside the span").emit();
              }
            });

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals(TRACE_ID, e.getString("traceId"));
    assertEquals(SPAN_ID, e.getString("spanId"));
  }

  @Test
  void threadNameIsTheEmittingThread(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("thread.jfr");
    AtomicReference<Throwable> failure = new AtomicReference<>();

    try (Recording recording = new Recording()) {
      recording.start();
      Thread worker =
          new Thread(
              () -> {
                try {
                  logger.logRecordBuilder().setBody("from worker").emit();
                } catch (Throwable t) {
                  failure.set(t);
                }
              },
              "otel-worker");
      worker.start();
      worker.join();
      recording.stop();
      recording.dump(jfrFile);
    }

    assertNull(failure.get());
    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals("otel-worker", e.getString("threadName"));
    assertEquals(
        "otel-worker",
        e.getThread().getJavaName(),
        "the event is committed on the emitting thread");
  }

  @Test
  void sequenceNumbersIncreaseAcrossProcessors(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("sequence.jfr");

    try (OpenTelemetrySdk first = sdk(JfrLogRecordProcessor.create());
        OpenTelemetrySdk second = sdk(JfrLogRecordProcessor.create());
        Recording recording = new Recording()) {
      recording.start();
      first.getLogsBridge().get("com.example.First").logRecordBuilder().setBody("one").emit();
      second.getLogsBridge().get("com.example.Second").logRecordBuilder().setBody("two").emit();
      first.getLogsBridge().get("com.example.First").logRecordBuilder().setBody("three").emit();
      recording.stop();
      recording.dump(jfrFile);
    }

    List<String> messages = new ArrayList<>();
    List<Long> sequenceNumbers = new ArrayList<>();
    for (RecordedEvent e : Recordings.findAll(jfrFile, LOG_EVENT)) {
      messages.add(e.getString("message"));
      sequenceNumbers.add(e.getLong("sequenceNumber"));
    }
    assertEquals(List.of("one", "two", "three"), messages);
    for (int i = 1; i < sequenceNumbers.size(); i++) {
      assertTrue(
          sequenceNumbers.get(i) > sequenceNumbers.get(i - 1),
          "sequence numbers are not increasing: " + sequenceNumbers);
    }
  }

  // ── Guards ───────────────────────────────────────────────────────────────

  @Test
  void noExceptionWhenNoRecordingActive() {
    // No Recording started: onEmit has nothing to write and must not fail the emit call.
    assertDoesNotThrow(() -> logger.logRecordBuilder().setBody("no recording").emit());
  }

  @Test
  void noEventsWrittenWhenRecordingIsStopped(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("after-stop.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.logRecordBuilder().setBody("during recording").emit();
      recording.stop();
      // Emitted after stop: the event type is no longer enabled, so nothing is committed.
      logger.logRecordBuilder().setBody("after stop").emit();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = Recordings.findAll(jfrFile, LOG_EVENT);
    assertEquals(1, events.size(), "only the record emitted during the recording should appear");
    assertEquals("during recording", events.get(0).getString("message"));
  }

  @Test
  void failureIsReportedOnceAndNotThrown(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("failure.jfr");
    List<java.util.logging.LogRecord> reports = new ArrayList<>();
    java.util.logging.Handler reportCapture =
        new java.util.logging.Handler() {
          @Override
          public void publish(java.util.logging.LogRecord record) {
            reports.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    java.util.logging.Logger failureLogger =
        java.util.logging.Logger.getLogger(JfrLogRecordProcessor.class.getName());
    failureLogger.addHandler(reportCapture);
    failureLogger.setLevel(java.util.logging.Level.ALL);

    try (Recording recording = new Recording()) {
      recording.start();
      JfrLogRecordProcessor failing = JfrLogRecordProcessor.create();
      ReadWriteLogRecord broken =
          new ReadWriteLogRecord() {
            @Override
            public <T> ReadWriteLogRecord setAttribute(AttributeKey<T> key, T value) {
              return this;
            }

            @Override
            public LogRecordData toLogRecordData() {
              throw new IllegalStateException("record exploded");
            }
          };
      assertDoesNotThrow(() -> failing.onEmit(Context.root(), broken));
      assertDoesNotThrow(() -> failing.onEmit(Context.root(), broken));
      recording.stop();
      recording.dump(jfrFile);
    } finally {
      failureLogger.removeHandler(reportCapture);
    }

    assertTrue(Recordings.findAll(jfrFile, LOG_EVENT).isEmpty());
    assertEquals(1, reports.size(), "only the first failure is reported");
    assertEquals(java.util.logging.Level.WARNING, reports.get(0).getLevel());
    assertEquals("record exploded", reports.get(0).getThrown().getMessage());
  }

  @Test
  void otherProcessorsStillReceiveTheRecord(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("coexist.jfr");
    CapturingProcessor captured = new CapturingProcessor();

    try (OpenTelemetrySdk sdkWithCapture = sdk(JfrLogRecordProcessor.create(), captured);
        Recording recording = new Recording()) {
      recording.start();
      sdkWithCapture
          .getLogsBridge()
          .get("com.example.Test")
          .logRecordBuilder()
          .setBody("seen twice")
          .emit();
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals(1, captured.records.size());
    assertEquals("seen twice", Recordings.findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  // ── Settings ─────────────────────────────────────────────────────────────

  @Test
  void defaultMaxFieldLengthIsDisabled() {
    JfrLogRecordProcessor processor = JfrLogRecordProcessor.create();

    assertEquals(-1, processor.getMaxFieldLength());
  }

  @Test
  void builderAppliesSettingsAndRejectsInvalidValues() {
    JfrLogRecordProcessor processor = JfrLogRecordProcessor.builder().maxFieldLength(1024).build();

    assertEquals(1024, processor.getMaxFieldLength());
    assertThrows(
        IllegalArgumentException.class, () -> JfrLogRecordProcessor.builder().maxFieldLength(0));
    assertEquals(
        -1, JfrLogRecordProcessor.builder().maxFieldLength(-1).build().getMaxFieldLength());
  }

  @Test
  void oversizedBodyIsTruncatedAtConfiguredLimit(@TempDir Path tempDir) throws Exception {
    JfrLogRecordProcessor processor = JfrLogRecordProcessor.builder().maxFieldLength(10).build();
    Path jfrFile;
    try (OpenTelemetrySdk customSdk = sdk(processor)) {
      jfrFile =
          Recordings.record(
              tempDir,
              "truncate.jfr",
              recording -> {
                Logger customLogger = customSdk.getLogsBridge().get("com.example.Test");
                customLogger.logRecordBuilder().setBody("A".repeat(50)).emit();
                customLogger.logRecordBuilder().setBody("short").emit();
                customLogger.logRecordBuilder().setBody("0123456789").emit();
              });
    }

    assertEquals(
        List.of("A".repeat(10) + "[TRUNCATED]", "short", "0123456789"),
        Recordings.findAll(jfrFile, LOG_EVENT).stream().map(e -> e.getString("message")).toList());
  }

  @Test
  void oversizedBodyIsNotTruncatedByDefault(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "default-limit.jfr",
            recording -> logger.logRecordBuilder().setBody("D".repeat(5000)).emit());

    assertEquals(
        "D".repeat(5000),
        Recordings.findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  @Test
  void oversizedAttributesDropLargestEntriesAndStayValidJson(@TempDir Path tempDir)
      throws Exception {
    JfrLogRecordProcessor processor = JfrLogRecordProcessor.builder().maxFieldLength(60).build();
    Path jfrFile;
    try (OpenTelemetrySdk customSdk = sdk(processor)) {
      jfrFile =
          Recordings.record(
              tempDir,
              "attributes-bounded.jfr",
              recording ->
                  customSdk
                      .getLogsBridge()
                      .get("com.example.Test")
                      .logRecordBuilder()
                      .setBody("bounded attributes")
                      .setAttribute("a", "1")
                      .setAttribute("payload", "X".repeat(100))
                      .setAttribute("b", "2")
                      .emit());
    }

    String kvPairs = Recordings.findOnly(jfrFile, LOG_EVENT).getString("kvPairs");
    assertNotNull(kvPairs);
    assertTrue(kvPairs.length() <= 60, "kvPairs exceeded limit: " + kvPairs);
    assertEquals(Map.of("a", "1", "b", "2"), pairs(kvPairs));
  }

  @Test
  void attributesBecomeNullWhenNoEntryFits(@TempDir Path tempDir) throws Exception {
    JfrLogRecordProcessor processor = JfrLogRecordProcessor.builder().maxFieldLength(5).build();
    Path jfrFile;
    try (OpenTelemetrySdk customSdk = sdk(processor)) {
      jfrFile =
          Recordings.record(
              tempDir,
              "attributes-none-fit.jfr",
              recording ->
                  customSdk
                      .getLogsBridge()
                      .get("com.example.Test")
                      .logRecordBuilder()
                      .setBody("tiny")
                      .setAttribute("a", "1")
                      .emit());
    }

    assertNull(Recordings.findOnly(jfrFile, LOG_EVENT).getString("kvPairs"));
  }

  // ── Fixtures ─────────────────────────────────────────────────────────────

  /** An SDK with no agent involved: only what an application wires up itself. */
  static OpenTelemetrySdk sdk(LogRecordProcessor... processors) {
    SdkLoggerProviderBuilder loggerProvider = SdkLoggerProvider.builder();
    for (LogRecordProcessor processor : processors) {
      loggerProvider.addLogRecordProcessor(processor);
    }
    return OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider.build()).build();
  }

  /** A valid span context with known IDs, as a tracer hands out for a sampled span. */
  static SpanContext spanContext() {
    return SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault());
  }

  /** A processor that keeps every record the SDK hands it. */
  static final class CapturingProcessor implements LogRecordProcessor {
    final List<LogRecordData> records = new CopyOnWriteArrayList<>();

    @Override
    public void onEmit(Context context, ReadWriteLogRecord record) {
      records.add(record.toLogRecordData());
    }
  }

  /** The key-value pairs of a {@code kvPairs} JSON array, keyed by name. */
  private static Map<String, String> pairs(String kvPairs) {
    Map<String, String> pairs = new LinkedHashMap<>();
    for (Object pair : com.alibaba.fastjson2.JSON.parseArray(kvPairs)) {
      com.alibaba.fastjson2.JSONObject object = (com.alibaba.fastjson2.JSONObject) pair;
      pairs.put(object.getString("key"), object.getString("value"));
    }
    return pairs;
  }
}
