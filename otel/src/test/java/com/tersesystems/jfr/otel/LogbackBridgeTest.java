package com.tersesystems.jfr.otel;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import java.nio.file.Path;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;

/**
 * The path an application takes without an agent: OpenTelemetry's own Logback appender turns
 * Logback events into log records, and the processor writes those to JFR. jfr-logging's Logback
 * appender is not involved.
 */
class LogbackBridgeTest {

  private static final String LOG_EVENT = "com.tersesystems.jfr.logging.JfrLogEvent";

  private LoggerContext logback;
  private OpenTelemetryAppender bridge;
  private ch.qos.logback.classic.Logger logger;
  private OpenTelemetrySdk sdk;

  @BeforeEach
  void setUp() {
    sdk = ProcessorIntegrationTest.sdk(JfrLogRecordProcessor.create());

    logback = new LoggerContext();
    // An application gets this from Logback's own configuration; a bare context has none, and
    // OpenTelemetry's appender reads the MDC of every event. It must be the adapter SLF4J's MDC
    // writes to, as it is in an application.
    logback.setMDCAdapter(MDC.getMDCAdapter());
    bridge = new OpenTelemetryAppender();
    // The appender passes MDC on only when the application asks for it, and reads the setting
    // when it starts.
    bridge.setMdcAttributesIncluded("*");
    bridge.setOpenTelemetry(sdk);
    bridge.setContext(logback);
    bridge.start();

    logger = logback.getLogger("com.example.Bridged");
    logger.addAppender(bridge);
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);
  }

  @AfterEach
  void tearDown() {
    logback.stop();
    sdk.close();
  }

  @Test
  void logbackEventKeepsItsOwnLevelAndLogger(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(tempDir, "bridge.jfr", recording -> logger.warn("Hello from Logback"));

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals("WARN", e.getString("level"));
    assertEquals("com.example.Bridged", e.getString("loggerName"));
    assertEquals("Hello from Logback", e.getString("message"));
    assertEquals(Thread.currentThread().getName(), e.getString("threadName"));
  }

  @Test
  void throwableBecomesTheExceptionStackTrace(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "bridge-exception.jfr",
            recording -> logger.error("failed", new IllegalStateException("boom")));

    String stackTrace = Recordings.findOnly(jfrFile, LOG_EVENT).getString("exceptionStackTrace");
    assertNotNull(stackTrace, "the bridge reports the throwable as exception.stacktrace");
    assertTrue(stackTrace.contains("java.lang.IllegalStateException: boom"), stackTrace);
  }

  @Test
  void mdcIsRecordedAmongTheKeyValuePairs(@TempDir Path tempDir) throws Exception {
    MDC.put("request.id", "r-1");
    try {
      Path jfrFile =
          Recordings.record(tempDir, "bridge-mdc.jfr", recording -> logger.warn("with context"));

      assertEquals(
          "[{\"key\":\"request.id\",\"value\":\"r-1\"}]",
          Recordings.findOnly(jfrFile, LOG_EVENT).getString("kvPairs"));
    } finally {
      MDC.clear();
    }
  }

  @Test
  void traceContextIsRecordedFromTheCurrentSpan(@TempDir Path tempDir) throws Exception {
    Path jfrFile =
        Recordings.record(
            tempDir,
            "bridge-span.jfr",
            recording -> {
              // The span that is current when Logback logs, as a tracer would make it.
              Span span = Span.wrap(ProcessorIntegrationTest.spanContext());
              try (Scope ignored = span.makeCurrent()) {
                logger.warn("inside the span");
              }
            });

    RecordedEvent e = Recordings.findOnly(jfrFile, LOG_EVENT);
    assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", e.getString("traceId"));
    assertEquals("00f067aa0ba902b7", e.getString("spanId"));
  }
}
