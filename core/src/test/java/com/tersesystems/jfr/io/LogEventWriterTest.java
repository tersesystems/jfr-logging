package com.tersesystems.jfr.io;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tersesystems.jfr.logging.LogEvent;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogEventWriterTest {

  @Test
  void writesOneLinePerEventAndCountsThem(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("out.log");
    long count;
    try (var out = Files.newBufferedWriter(file)) {
      count =
          LogEventWriter.write(
              Stream.of(event("one", null, null, null), event("two", null, null, null)), out);
    }

    assertEquals(2, count);
    assertEquals(
        List.of(
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message=one",
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message=two"),
        Files.readAllLines(file));
  }

  @Test
  void writesLogfmtByDefaultAndUsesCustomFormatter(@TempDir Path dir) throws Exception {
    Path recording = dir.resolve("log.jfr");
    try (Recording jfr = new Recording()) {
      jfr.enable("com.tersesystems.jfr.logging.JfrLogEvent").withoutThreshold();
      jfr.start();
      LogEvent.builder()
          .timestamp(Instant.EPOCH)
          .sequenceNumber(1)
          .level("WARN")
          .loggerName("com.example.Test")
          .threadName("main")
          .message("A".repeat(50))
          .build()
          .write(10);
      jfr.stop();
      jfr.dump(recording);
    }
    Path file = dir.resolve("out.log");

    try (var out = Files.newBufferedWriter(file)) {
      assertEquals(1, LogEventWriter.write(recording, out));
    }
    assertEquals(
        List.of(
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=WARN logger=com.example.Test"
                + " thread=main message="
                + "A".repeat(10)
                + "[TRUNCATED]"),
        Files.readAllLines(file));

    var custom = new StringWriter();
    assertEquals(1, LogEventWriter.write(recording, custom, LogEvent::message));
    assertEquals("A".repeat(10) + "[TRUNCATED]" + System.lineSeparator(), custom.toString());
  }

  @Test
  void leavesCallerWriterOpenAndClosesEventStreamOnFailure() {
    var failure = new IOException("destination failed");
    var closed = new java.util.concurrent.atomic.AtomicBoolean();
    var out =
        new java.io.Writer() {
          @Override
          public void write(char[] chars, int offset, int length) throws IOException {
            throw failure;
          }

          @Override
          public void flush() {
            throw new AssertionError("caller controls flushing");
          }

          @Override
          public void close() {
            throw new AssertionError("caller owns the writer");
          }
        };
    var events = Stream.of(event("hello", null, null, null)).onClose(() -> closed.set(true));
    org.junit.jupiter.api.Assertions.assertSame(
        failure,
        org.junit.jupiter.api.Assertions.assertThrows(
            IOException.class, () -> LogEventWriter.write(events, out)));
    org.junit.jupiter.api.Assertions.assertTrue(closed.get());
  }

  @Test
  void usesSuppliedFormatter() throws IOException {
    var out = new java.io.StringWriter();
    assertEquals(
        1,
        LogEventWriter.write(
            Stream.of(event("hello", null, null, null)),
            out,
            event -> "custom:" + event.message()));
    assertEquals("custom:hello" + System.lineSeparator(), out.toString());
  }

  private static LogEvent event(String message, String traceId, String spanId, String stackTrace) {
    return LogEvent.builder()
        .timestamp(Instant.EPOCH)
        .sequenceNumber(1)
        .level("INFO")
        .loggerName("com.example.Test")
        .threadName("main")
        .traceId(traceId)
        .spanId(spanId)
        .message(message)
        .exceptionStackTrace(stackTrace)
        .build();
  }
}
