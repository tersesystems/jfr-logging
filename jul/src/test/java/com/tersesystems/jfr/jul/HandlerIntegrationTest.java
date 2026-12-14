package com.tersesystems.jfr.jul;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.ErrorManager;
import java.util.logging.Filter;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HandlerIntegrationTest {

  private static final String LOG_EVENT = "com.tersesystems.jfr.logging.JfrLogEvent";

  private Logger logger;
  private JulJfrHandler handler;

  @BeforeEach
  void setUp() {
    handler = new JulJfrHandler();
    logger = attach(handler);
  }

  @AfterEach
  void tearDown() {
    detach(logger, handler);
  }

  @Test
  void skipsFormattingWhenEventIsDisabled() {
    handler.setFormatter(
        new SimpleFormatter() {
          @Override
          public String formatMessage(LogRecord record) {
            throw new AssertionError("disabled logging must not format messages");
          }
        });
    try (Recording recording = new Recording()) {
      recording.disable(LOG_EVENT);
      recording.start();
      handler.publish(new LogRecord(Level.INFO, "unrecorded"));
    }
  }

  // ── Field mapping ────────────────────────────────────────────────────────

  @Test
  void basicInfoRecordFields(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("basic.jfr");
    Instant before = Instant.now();

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("Hello, JFR!");
      recording.stop();
      recording.dump(jfrFile);
    }
    Instant after = Instant.now();

    RecordedEvent e = findOnly(jfrFile, LOG_EVENT);
    assertEquals("INFO", e.getString("level"));
    assertEquals(logger.getName(), e.getString("loggerName"));
    assertEquals(Thread.currentThread().getName(), e.getString("threadName"));
    assertEquals("Hello, JFR!", e.getString("message"));
    assertNull(e.getString("mdc"));
    assertNull(e.getString("kvPairs"));
    assertNull(e.getString("tags"));
    assertNull(e.getString("exceptionStackTrace"));
    assertTrue(e.getLong("sequenceNumber") >= 0);

    Instant timestamp = Instant.parse(e.getString("timestamp"));
    assertFalse(timestamp.isBefore(before), "timestamp " + timestamp + " precedes the log call");
    assertFalse(timestamp.isAfter(after), "timestamp " + timestamp + " follows the log call");
  }

  @Test
  void allLevelsAreRecordedByName(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("levels.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.severe("SEVERE");
      logger.warning("WARNING");
      logger.info("INFO");
      logger.config("CONFIG");
      logger.fine("FINE");
      logger.finer("FINER");
      logger.finest("FINEST");
      recording.stop();
      recording.dump(jfrFile);
    }

    // Each message is its level's name, so the two columns line up.
    List<RecordedEvent> events = findAll(jfrFile, LOG_EVENT);
    assertEquals(
        List.of("SEVERE", "WARNING", "INFO", "CONFIG", "FINE", "FINER", "FINEST"),
        events.stream().map(e -> e.getString("level")).toList());
    assertEquals(
        List.of("SEVERE", "WARNING", "INFO", "CONFIG", "FINE", "FINER", "FINEST"),
        events.stream().map(e -> e.getString("message")).toList());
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

    List<RecordedEvent> events = findAll(jfrFile, LOG_EVENT);
    assertEquals(3, events.size());
    long previous = events.get(0).getLong("sequenceNumber");
    for (RecordedEvent e : events.subList(1, events.size())) {
      long current = e.getLong("sequenceNumber");
      assertTrue(
          current > previous,
          "sequenceNumber not monotonically increasing: " + previous + " >= " + current);
      previous = current;
    }
  }

  @Test
  void messageParametersAreInterpolated(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("params.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.log(Level.INFO, "user {0} did {1}", new Object[] {"alice", 42});
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals("user alice did 42", findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  @Test
  void configuredFormatterSuppliesTheMessage(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("formatter.jfr");
    handler.setFormatter(
        new Formatter() {
          @Override
          public String format(LogRecord record) {
            return record.getMessage();
          }

          @Override
          public String formatMessage(LogRecord record) {
            return "<" + record.getMessage() + ">";
          }
        });

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("wrapped");
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals("<wrapped>", findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  @Test
  void throwablePopulatesStackTraceField(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("throwable.jfr");
    // Pinned, short stack traces: a real one is deep enough to hit maxFieldLength before
    // the cause is printed.
    Exception cause = new NullPointerException("cause");
    cause.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement("com.example.Thing", "run", "Thing.java", 42)
        });
    Exception boom = new IllegalStateException("boom", cause);
    boom.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement("com.example.Other", "call", "Other.java", 7)
        });
    String nl = System.lineSeparator();
    String expected =
        "java.lang.IllegalStateException: boom"
            + nl
            + "\tat com.example.Other.call(Other.java:7)"
            + nl
            + "Caused by: java.lang.NullPointerException: cause"
            + nl
            + "\tat com.example.Thing.run(Thing.java:42)"
            + nl;

    try (Recording recording = new Recording()) {
      recording.start();
      logger.log(Level.SEVERE, "with throwable", boom);
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals(expected, findOnly(jfrFile, LOG_EVENT).getString("exceptionStackTrace"));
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

    assertNull(
        findOnly(jfrFile, LOG_EVENT).getString("exceptionStackTrace"),
        "no throwable should produce null exceptionStackTrace field");
  }

  @Test
  void threadNameIsTheLoggingThread(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("thread.jfr");
    AtomicReference<Throwable> failure = new AtomicReference<>();

    try (Recording recording = new Recording()) {
      recording.start();
      Thread worker =
          new Thread(
              () -> {
                try {
                  logger.info("from worker");
                } catch (Throwable t) {
                  failure.set(t);
                }
              },
              "jfr-worker");
      worker.start();
      worker.join();
      recording.stop();
      recording.dump(jfrFile);
    }

    assertNull(failure.get());
    assertEquals("jfr-worker", findOnly(jfrFile, LOG_EVENT).getString("threadName"));
  }

  // ── Guards ───────────────────────────────────────────────────────────────

  @Test
  void noExceptionWhenNoRecordingActive() {
    // No Recording started: publish should silently do nothing.
    assertDoesNotThrow(() -> logger.info("no recording"));
  }

  @Test
  void noEventsWrittenWhenRecordingIsStopped(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("after-stop.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("during recording");
      recording.stop();
      // Logged after stop: the event type is no longer enabled, so nothing is committed.
      logger.info("after stop");
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, LOG_EVENT);
    assertEquals(1, events.size(), "Only the event logged during recording should appear");
    assertEquals("during recording", events.get(0).getString("message"));
  }

  // ── Handler contract ─────────────────────────────────────────────────────

  @Test
  void recordsBelowHandlerLevelAreNotWritten(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("level.jfr");
    handler.setLevel(Level.INFO);

    try (Recording recording = new Recording()) {
      recording.start();
      logger.fine("below");
      logger.info("at level");
      recording.stop();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, LOG_EVENT);
    assertEquals(1, events.size());
    assertEquals("at level", events.get(0).getString("message"));
  }

  @Test
  void filterRejectsRecords(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("filter.jfr");
    handler.setFilter(record -> !"drop".equals(record.getMessage()));

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("drop");
      logger.info("keep");
      recording.stop();
      recording.dump(jfrFile);
    }

    List<RecordedEvent> events = findAll(jfrFile, LOG_EVENT);
    assertEquals(1, events.size());
    assertEquals("keep", events.get(0).getString("message"));
  }

  @Test
  void closedHandlerRejectsRecords(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("closed.jfr");
    handler.close();

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("after close");
      recording.stop();
      recording.dump(jfrFile);
    }

    assertTrue(findAll(jfrFile, LOG_EVENT).isEmpty());
  }

  @Test
  void publishFailureIsReportedNotThrown(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("failure.jfr");
    List<Integer> errorCodes = new ArrayList<>();
    handler.setFormatter(
        new Formatter() {
          @Override
          public String format(LogRecord record) {
            return record.getMessage();
          }

          @Override
          public String formatMessage(LogRecord record) {
            throw new IllegalStateException("formatter exploded");
          }
        });
    handler.setErrorManager(
        new ErrorManager() {
          @Override
          public synchronized void error(String msg, Exception ex, int code) {
            assertEquals("formatter exploded", ex.getMessage());
            errorCodes.add(code);
          }
        });

    try (Recording recording = new Recording()) {
      recording.start();
      assertDoesNotThrow(() -> logger.info("boom"));
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals(List.of(ErrorManager.GENERIC_FAILURE), errorCodes);
    assertTrue(findAll(jfrFile, LOG_EVENT).isEmpty());
  }

  // ── Configuration ────────────────────────────────────────────────────────

  @Test
  void constructorDefaults() {
    JulJfrHandler fresh = new JulJfrHandler();

    assertEquals(Level.ALL, fresh.getLevel());
    assertNull(fresh.getFilter());
    assertInstanceOf(SimpleFormatter.class, fresh.getFormatter());
    assertEquals(-1, fresh.getMaxFieldLength());
  }

  @Test
  void settersRejectInvalidValues() {
    assertThrows(IllegalArgumentException.class, () -> handler.setMaxFieldLength(0));
    handler.setMaxFieldLength(-1);
    assertEquals(-1, handler.getMaxFieldLength());
  }

  @Test
  void loggingPropertiesConfigureHandler() throws Exception {
    String prefix = CapturingHandler.class.getName();
    String properties =
        prefix
            + ".level = INFO\n"
            + prefix
            + ".filter = "
            + AcceptAllFilter.class.getName()
            + "\n"
            + prefix
            + ".formatter = "
            + BracketFormatter.class.getName()
            + "\n"
            + prefix
            + ".maxFieldLength = 1024\n";
    CapturingHandler.REPORTED.clear();

    JulJfrHandler configured = withConfiguration(properties, CapturingHandler::new);

    assertEquals(Level.INFO, configured.getLevel());
    assertInstanceOf(AcceptAllFilter.class, configured.getFilter());
    assertInstanceOf(BracketFormatter.class, configured.getFormatter());
    assertEquals(1024, configured.getMaxFieldLength());
    assertFalse(configured.isLoggable(new LogRecord(Level.FINE, "below INFO")));
    assertTrue(configured.isLoggable(new LogRecord(Level.INFO, "at INFO")));
    assertEquals(List.of(), CapturingHandler.REPORTED);
  }

  @Test
  void invalidLoggingPropertiesFallBackToDefaultsAndAreReported() throws Exception {
    String prefix = CapturingHandler.class.getName();
    String properties =
        prefix
            + ".level = NOT_A_LEVEL\n"
            + prefix
            + ".filter = no.such.Filter\n"
            + prefix
            + ".formatter = no.such.Formatter\n"
            + prefix
            + ".maxFieldLength = 0\n";
    CapturingHandler.REPORTED.clear();

    JulJfrHandler configured = withConfiguration(properties, CapturingHandler::new);

    assertEquals(Level.ALL, configured.getLevel());
    assertNull(configured.getFilter());
    assertInstanceOf(SimpleFormatter.class, configured.getFormatter());
    assertEquals(-1, configured.getMaxFieldLength());

    assertEquals(4, CapturingHandler.REPORTED.size());
    for (String reported : CapturingHandler.REPORTED) {
      assertTrue(reported.startsWith(prefix), "report should name the property: " + reported);
    }
  }

  // ── Field length limit ───────────────────────────────────────────────────

  @Test
  void oversizedMessageIsTruncatedAtConfiguredLimit(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("truncate.jfr");
    handler.setMaxFieldLength(10);

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("A".repeat(50));
      logger.info("short");
      logger.info("0123456789");
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals(
        List.of("A".repeat(10) + "[TRUNCATED]", "short", "0123456789"),
        findAll(jfrFile, LOG_EVENT).stream().map(e -> e.getString("message")).toList());
  }

  @Test
  void defaultMaxFieldLengthIsDisabled(@TempDir Path tempDir) throws Exception {
    Path jfrFile = tempDir.resolve("default-limit.jfr");

    try (Recording recording = new Recording()) {
      recording.start();
      logger.info("D".repeat(5000));
      recording.stop();
      recording.dump(jfrFile);
    }

    assertEquals(
        "D".repeat(5000), findOnly(jfrFile, LOG_EVENT).getString("message"));
  }

  // ── Fixtures ─────────────────────────────────────────────────────────────

  /** A handler that records error reports where tests can read them. */
  public static final class CapturingHandler extends JulJfrHandler {
    // Static: instance fields do not exist yet when the super constructor reports an error.
    static final List<String> REPORTED = new CopyOnWriteArrayList<>();

    @Override
    protected void reportError(String msg, Exception ex, int code) {
      REPORTED.add(msg);
    }
  }

  /** Public with a public constructor so that the handler can instantiate it by name. */
  public static final class AcceptAllFilter implements Filter {
    @Override
    public boolean isLoggable(LogRecord record) {
      return true;
    }
  }

  /** Formatter that only exists to show the {@code formatter} property is honored. */
  public static final class BracketFormatter extends Formatter {
    @Override
    public String format(LogRecord record) {
      return "[" + record.getMessage() + "]";
    }
  }

  // ── Helpers ──────────────────────────────────────────────────────────────

  /** Attaches the handler to a logger of its own, cut off from the root logger. */
  static Logger attach(JulJfrHandler handler) {
    Logger logger = Logger.getLogger("com.tersesystems.jfr.jul.test." + UUID.randomUUID());
    logger.setUseParentHandlers(false);
    logger.setLevel(Level.ALL);
    logger.addHandler(handler);
    return logger;
  }

  static void detach(Logger logger, JulJfrHandler handler) {
    logger.removeHandler(handler);
    handler.close();
  }

  /**
   * Installs the given logging configuration while {@code factory} builds a handler, then puts the
   * JVM back on the default configuration for the remaining tests.
   */
  private static <T> T withConfiguration(String properties, Supplier<T> factory) throws Exception {
    LogManager manager = LogManager.getLogManager();
    manager.readConfiguration(
        new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));
    try {
      return factory.get();
    } finally {
      manager.readConfiguration();
    }
  }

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
