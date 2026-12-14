package com.tersesystems.jfr.stream;

import static org.junit.jupiter.api.Assertions.*;

import com.tersesystems.jfr.logging.JfrLogEvent;
import com.tersesystems.jfr.logging.LogEvent;
import com.tersesystems.jfr.text.LogfmtLogEventFormatter;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Spliterator;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogEventReaderTest {

  private static final int MAX = 10;

  /** An event type that has nothing to do with logging. */
  @Name("com.tersesystems.jfr.stream.Unrelated")
  public static class UnrelatedEvent extends Event {}

  // ── Reading recorded events ──────────────────────────────────────────────

  @Test
  void passesThroughTruncatedRecordedValues(@TempDir Path tempDir) throws Exception {
    Path file =
        record(tempDir, "truncate.jfr", recording -> log(1, "A".repeat(50)).build().write(MAX));

    LogEvent event = only(read(file));
    assertEquals(1, event.sequenceNumber());
    assertEquals("INFO", event.level());
    assertEquals("com.example.Test", event.loggerName());
    assertEquals("main", event.threadName());
    assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", event.traceId());
    assertEquals("00f067aa0ba902b7", event.spanId());
    assertEquals(Instant.EPOCH, event.timestamp());
    assertEquals("A".repeat(MAX) + "[TRUNCATED]", event.message());
  }

  @Test
  void rendersAQuotedLogfmtLineFromTheRecording(@TempDir Path tempDir) throws IOException {
    String message = "ab\n\"=\\\0 \t😀 followed by details";
    Path file =
        record(
            tempDir,
            "formats.jfr",
            recording ->
                log(2, message)
                    .threadName("worker 😀")
                    .mdc("{\"request\":\"a b\"}")
                    .exceptionStackTrace("Exception\n\tat example()")
                    .build()
                    .write(MAX));

    try (Stream<String> events = LogEventReader.read(file, new LogfmtLogEventFormatter())) {
      String line = events.findFirst().orElseThrow();
      assertTrue(line.contains("level=INFO"));
      assertTrue(line.contains("thread=\"worker 😀\""));
      assertTrue(line.contains("message=\"ab\\n\\\"=\\\\\\u0000 \\t\ufffd[TRUNCATED]\""));
      assertFalse(line.contains("followed by details"));
      assertEquals(1, line.lines().count());
    }
  }

  @Test
  void eventsFromMultipleThreadsAllReadBack(@TempDir Path tempDir) throws Exception {
    int threads = 8;
    int perThread = 25;
    Path file = record(tempDir, "interleaved.jfr", recording -> writeFrom(threads, perThread));

    List<LogEvent> events = read(file);

    assertEquals(threads * perThread, events.size());
    for (LogEvent event : events) {
      int thread = (int) (event.sequenceNumber() / 1000);
      int attempt = (int) (event.sequenceNumber() % 1000);
      assertEquals(
          letter(thread).repeat(20 + attempt),
          event.message(),
          "sequence " + event.sequenceNumber());
    }
  }

  @Test
  void recordedContentEqualsTheOriginalWhenWithinLimit(@TempDir Path tempDir) throws Exception {
    LogEvent original =
        log(99, "M".repeat(50))
            .timestamp(Instant.parse("2026-01-01T00:00:00.123456789Z"))
            .mdc("D".repeat(30))
            .kvPairs("K".repeat(20))
            .tags("T".repeat(25))
            .exceptionStackTrace("S".repeat(35))
            .build();
    Path file = record(tempDir, "roundtrip.jfr", recording -> original.write(100));

    assertEquals(original, only(read(file)));
  }

  @Test
  void missingTimestampFallsBackToRecordingStartTime(@TempDir Path tempDir) throws Exception {
    Instant before = Instant.now();
    Path file =
        record(
            tempDir,
            "no-timestamp.jfr",
            recording -> {
              JfrLogEvent primary = new JfrLogEvent();
              primary.message = "no explicit timestamp";
              primary.commit();
            });
    Instant after = Instant.now();
    LogEvent recorded = only(read(file));
    assertFalse(recorded.timestamp().isBefore(before));
    assertFalse(recorded.timestamp().isAfter(after));
  }

  @Test
  void traceFieldsAreNullWhenNotSet(@TempDir Path tempDir) throws Exception {
    Path file =
        record(
            tempDir,
            "no-trace.jfr",
            recording ->
                LogEvent.builder()
                    .timestamp(Instant.EPOCH)
                    .sequenceNumber(13)
                    .level("INFO")
                    .loggerName("com.example.Test")
                    .threadName("main")
                    .message("logged outside a span")
                    .build()
                    .write(100));

    LogEvent event = only(read(file));
    assertNull(event.traceId());
    assertNull(event.spanId());
  }

  // ── Streaming behavior ───────────────────────────────────────────────────

  @Test
  void readsOnlyAsFarAsNeededForTheNextEvent(@TempDir Path tempDir) throws Exception {
    Path file =
        record(
            tempDir,
            "lazy.jfr",
            recording -> {
              log(1, "one").build().write(MAX);
              log(2, "two").build().write(MAX);
              log(3, "three").build().write(MAX);
            });
    CountingSpliterator source =
        new CountingSpliterator(new RecordingFileSpliterator(new RecordingFile(file)));

    try (Stream<LogEvent> stream = LogEventReader.read(StreamSupport.stream(source, false))) {
      Iterator<LogEvent> events = stream.iterator();

      assertEquals("one", events.next().message());
      assertEquals(1, source.reads);
      assertEquals("two", events.next().message());
      assertEquals(2, source.reads);
      assertEquals("three", events.next().message());
      assertEquals(3, source.reads);
      assertFalse(events.hasNext());
    }
  }

  @Test
  void unrelatedEventTypesAreSkipped(@TempDir Path tempDir) throws Exception {
    Path file =
        record(
            tempDir,
            "unrelated.jfr",
            recording -> {
              log(1, "one").build().write(MAX);
              UnrelatedEvent unrelated = new UnrelatedEvent();
              unrelated.begin();
              unrelated.end();
              unrelated.commit();
              log(2, "two").build().write(MAX);
            });

    assertEquals(List.of("one", "two"), messages(read(file)));
  }

  @Test
  void composesWithStreamOperations(@TempDir Path tempDir) throws Exception {
    Path file =
        record(
            tempDir,
            "compose.jfr",
            recording -> {
              log(1, "started").build().write(MAX);
              log(2, "boom one").level("ERROR").build().write(MAX);
              log(3, "boom two").level("ERROR").build().write(MAX);
            });

    try (Stream<LogEvent> events = LogEventReader.read(new RecordingFile(file))) {
      List<String> errors =
          events.filter(event -> "ERROR".equals(event.level())).map(LogEvent::message).toList();
      assertEquals(List.of("boom one", "boom two"), errors);
    }

    try (Stream<LogEvent> events = LogEventReader.read(new RecordingFile(file))) {
      assertEquals(3, events.count());
    }
  }

  @Test
  void closingEarlyIsFineAndAMissingFileFailsUpFront(@TempDir Path tempDir) throws Exception {
    Path file = record(tempDir, "close.jfr", recording -> log(1, "one").build().write(MAX));

    try (Stream<LogEvent> events = LogEventReader.read(new RecordingFile(file))) {
      assertEquals("one", events.findFirst().orElseThrow().message());
    }

    assertThrows(
        IOException.class,
        () -> LogEventReader.read(new RecordingFile(tempDir.resolve("missing.jfr"))));
  }

  // ── Fixtures ─────────────────────────────────────────────────────────────

  /** A log event with every field set. */
  private static LogEvent.Builder log(long sequenceNumber, String message) {
    return LogEvent.builder()
        .timestamp(Instant.EPOCH)
        .sequenceNumber(sequenceNumber)
        .level("INFO")
        .loggerName("com.example.Test")
        .threadName("main")
        .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
        .spanId("00f067aa0ba902b7")
        .message(message);
  }

  /** Writes events from several threads at once. */
  private static void writeFrom(int threads, int perThread) {
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    try {
      List<Callable<Void>> jobs = new ArrayList<>();
      for (int thread = 0; thread < threads; thread++) {
        int id = thread;
        jobs.add(
            () -> {
              for (int attempt = 0; attempt < perThread; attempt++) {
                long sequenceNumber = id * 1000L + attempt;
                log(sequenceNumber, letter(id).repeat(20 + attempt)).build().write(100);
              }
              return null;
            });
      }
      for (Future<Void> done : pool.invokeAll(jobs)) {
        done.get();
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while writing events", ex);
    } catch (ExecutionException ex) {
      throw new IllegalStateException("failed to write events", ex.getCause());
    } finally {
      pool.shutdownNow();
    }
  }

  private static String letter(int thread) {
    return Character.toString((char) ('A' + thread));
  }

  private static Path record(Path dir, String name, Consumer<Recording> body) throws IOException {
    Path file = dir.resolve(name);
    try (Recording recording = new Recording()) {
      recording.start();
      body.accept(recording);
      recording.stop();
      recording.dump(file);
    }
    return file;
  }

  private static List<LogEvent> read(Path recordingFile) throws IOException {
    try (Stream<LogEvent> events = LogEventReader.read(new RecordingFile(recordingFile))) {
      return events.toList();
    }
  }

  private static LogEvent only(List<LogEvent> events) {
    assertEquals(1, events.size());
    return events.getFirst();
  }

  private static List<String> messages(List<LogEvent> events) {
    return events.stream().map(LogEvent::message).toList();
  }

  /** Counts how often the reader asked the source for an event. */
  private static final class CountingSpliterator implements Spliterator<RecordedEvent> {
    private final Spliterator<RecordedEvent> delegate;
    private int reads;

    CountingSpliterator(Spliterator<RecordedEvent> delegate) {
      this.delegate = delegate;
    }

    @Override
    public boolean tryAdvance(Consumer<? super RecordedEvent> action) {
      reads++;
      return delegate.tryAdvance(action);
    }

    @Override
    public Spliterator<RecordedEvent> trySplit() {
      return null;
    }

    @Override
    public long estimateSize() {
      return delegate.estimateSize();
    }

    @Override
    public int characteristics() {
      return delegate.characteristics();
    }
  }
}
