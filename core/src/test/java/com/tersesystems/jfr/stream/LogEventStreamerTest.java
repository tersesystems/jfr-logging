package com.tersesystems.jfr.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tersesystems.jfr.logging.JfrLogEvent;
import com.tersesystems.jfr.logging.LogEvent;
import java.io.BufferedWriter;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jdk.jfr.consumer.RecordingStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class LogEventStreamerTest {

  @Test
  void writesEventsRecordedWhileStreaming(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("app.log");

    try (var out =
            Files.newBufferedWriter(
                file,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
        LogEventStreamer streamer = LogEventStreamer.record(out)) {
      log(1, "first").build().write(100);
      log(2, "second").build().write(100);
    }

    assertEquals(
        List.of(
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message=first",
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=2 level=INFO logger=com.example.Test"
                + " thread=main message=second"),
        Files.readAllLines(file));
  }

  @Test
  @Timeout(45)
  void followsAnotherJvmAndFlushesBeforeClose(@TempDir Path dir) throws Exception {
    Path repository = Files.createDirectory(dir.resolve("repository"));
    Path ready = dir.resolve("ready");
    Path producerLog = dir.resolve("producer.log");
    Path output = dir.resolve("followed.log");
    String classpath =
        Path.of(RecordingProducer.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            + File.pathSeparator
            + Path.of(LogEvent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    Process producer =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:FlightRecorderOptions:repository=" + repository,
                "-cp",
                classpath,
                RecordingProducer.class.getName(),
                ready.toString())
            .redirectErrorStream(true)
            .redirectOutput(producerLog.toFile())
            .start();

    try {
      awaitProducer(
          producer, producerLog, "the child recording to start", () -> Files.exists(ready));
      // Leave enough room for every line this test can produce without an explicit flush.
      try (var out = new BufferedWriter(Files.newBufferedWriter(output), 64 * 1024);
          var streamer = LogEventStreamer.follow(repository, out)) {
        String expected =
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message=\"hello from child\"";
        awaitProducer(
            producer,
            producerLog,
            "a complete log line to be flushed",
            () -> Files.readString(output).contains(expected + System.lineSeparator()));
        assertTrue(producer.isAlive(), "The child JVM must still be recording");
      }
    } finally {
      try {
        producer.getOutputStream().close();
        if (!producer.waitFor(5, TimeUnit.SECONDS)) {
          producer.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
      } finally {
        if (producer.isAlive()) {
          producer.destroyForcibly();
        }
      }
    }
  }

  private static void awaitProducer(
      Process producer, Path producerLog, String description, Callable<Boolean> condition)
      throws Exception {
    long start = System.nanoTime();
    while (producer.isAlive() && System.nanoTime() - start < Duration.ofSeconds(15).toNanos()) {
      if (condition.call()) {
        return;
      }
      Thread.sleep(50);
    }
    String reason = producer.isAlive() ? "Timed out" : "Child JVM exited";
    throw new AssertionError(
        reason + " while waiting for " + description + "\n" + Files.readString(producerLog));
  }

  public static final class RecordingProducer {
    public static void main(String[] args) throws Exception {
      try (var recording = new RecordingStream();
          var executor = Executors.newSingleThreadScheduledExecutor()) {
        recording.enable(JfrLogEvent.class).withoutThreshold();
        recording.startAsync();
        Files.createFile(Path.of(args[0]));
        var event = log(1, "hello from child").build();
        // Keep publishing while the asynchronous repository follower attaches.
        var writes =
            executor.scheduleWithFixedDelay(() -> event.write(100), 0, 100, TimeUnit.MILLISECONDS);
        try {
          System.in.read();
        } finally {
          if (!writes.cancel(false)) {
            writes.get();
          }
        }
      }
    }
  }

  @Test
  void writesTruncatedMessageWhenFieldExceedsLimit(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("app.log");

    try (var out =
            Files.newBufferedWriter(
                file,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
        LogEventStreamer streamer = LogEventStreamer.record(out)) {
      log(1, "B".repeat(50)).build().write(10);
    }

    assertEquals(
        List.of(
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message="
                + "B".repeat(10)
                + "[TRUNCATED]"),
        Files.readAllLines(file));
  }

  @Test
  void appendsToAnExistingFile(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("app.log");
    Files.writeString(file, "earlier" + System.lineSeparator());

    try (var out =
            Files.newBufferedWriter(
                file,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
        LogEventStreamer streamer = LogEventStreamer.record(out)) {
      log(1, "later").build().write(100);
    }

    assertEquals(
        List.of(
            "earlier",
            "timestamp=1970-01-01T00:00:00Z sequenceNumber=1 level=INFO logger=com.example.Test"
                + " thread=main message=later"),
        Files.readAllLines(file));
  }

  @Test
  void leavesCallerOwnedWriterOpenAndFlushesOnClose() throws Exception {
    var out =
        new java.io.StringWriter() {
          @Override
          public void close() {
            throw new AssertionError("caller owns the writer");
          }
        };
    try (var streamer = LogEventStreamer.record(out)) {
      log(1, "hello").build().write(100);
    }
    out.write("still open");
    org.junit.jupiter.api.Assertions.assertTrue(out.toString().contains(" message=hello"));
    org.junit.jupiter.api.Assertions.assertTrue(out.toString().endsWith("still open"));
  }

  @Test
  void reportsOutputFailureWithoutClosingCallerWriter() throws Exception {
    var failure = new java.io.IOException("destination failed");
    var out =
        new java.io.Writer() {
          @Override
          public void write(char[] chars, int offset, int length) throws java.io.IOException {
            throw failure;
          }

          @Override
          public void flush() throws java.io.IOException {
            throw failure;
          }

          @Override
          public void close() {
            throw new AssertionError("caller owns the writer");
          }
        };
    var streamer = LogEventStreamer.record(out);
    log(1, "hello").build().write(100);
    org.junit.jupiter.api.Assertions.assertSame(
        failure,
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, streamer::close));
  }

  @Test
  @org.junit.jupiter.api.Timeout(30)
  void drainsAllProducerThreadsBeforeReturningFromClose() throws Exception {
    var out = new java.io.StringWriter();
    var expected = new java.util.HashSet<String>();
    for (int thread = 0; thread < 4; thread++) {
      for (int event = 0; event < 100; event++) {
        expected.add("producer-" + thread + "-event-" + event);
      }
    }
    try (var streamer = LogEventStreamer.record(out)) {
      try (var producers = java.util.concurrent.Executors.newFixedThreadPool(4)) {
        var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int thread = 0; thread < 4; thread++) {
          int producer = thread;
          tasks.add(
              producers.submit(
                  () -> {
                    for (int event = 0; event < 100; event++) {
                      log(producer * 100L + event, "producer-" + producer + "-event-" + event)
                          .build()
                          .write(100);
                    }
                  }));
        }
        for (var task : tasks) {
          task.get();
        }
      }
    }
    var messages =
        out.toString()
            .lines()
            .map(line -> line.substring(line.indexOf(" message=") + " message=".length()))
            .toList();
    assertEquals(400, messages.size());
    assertEquals(expected, new java.util.HashSet<>(messages));
  }

  @Test
  void usesSuppliedFormatter() throws Exception {
    var out = new java.io.StringWriter();
    try (var streamer = LogEventStreamer.record(out, event -> "custom:" + event.message())) {
      log(1, "hello").build().write(100);
    }
    assertEquals("custom:hello" + System.lineSeparator(), out.toString());
  }

  private static LogEvent.Builder log(long sequenceNumber, String message) {
    return LogEvent.builder()
        .timestamp(Instant.EPOCH)
        .sequenceNumber(sequenceNumber)
        .level("INFO")
        .loggerName("com.example.Test")
        .threadName("main")
        .message(message);
  }
}
