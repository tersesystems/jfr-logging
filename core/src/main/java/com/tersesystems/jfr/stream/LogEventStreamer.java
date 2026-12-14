package com.tersesystems.jfr.stream;

import com.tersesystems.jfr.logging.LogEvent;
import com.tersesystems.jfr.text.LogEventFormatter;
import com.tersesystems.jfr.text.LogfmtLogEventFormatter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.consumer.EventStream;
import jdk.jfr.consumer.RecordingStream;

/**
 * Writes formatted log events to a caller-owned writer while they are recorded. Unlike the reader,
 * which works through a finished recording, this follows a live one.
 *
 * <p>The output is flushed after every batch of events JFR delivers, and the caller retains
 * ownership of the writer. Requires Java 21 or later.
 *
 * <pre>{@code
 * try (Writer out = Files.newBufferedWriter(Path.of("app.log"));
 *      LogEventStreamer streamer = LogEventStreamer.record(out)) {
 *   runApplication();
 * }
 * }</pre>
 */
// pattern: Imperative Shell
public final class LogEventStreamer implements AutoCloseable {

  private final EventStream stream;
  private final AtomicBoolean closed = new AtomicBoolean();
  private final Writer out;
  private final LogEventFormatter formatter;
  private final AtomicReference<Throwable> failure = new AtomicReference<>();

  private LogEventStreamer(EventStream stream, Writer out, LogEventFormatter formatter) {
    this.stream = stream;
    this.out = out;
    this.formatter = formatter;
    stream.onEvent(
        event -> {
          if (LogEventReader.isLogEvent(event)) {
            write(LogEventReader.toLogEvent(event));
          }
        });
    stream.onFlush(this::flush);
    stream.onError(
        error ->
            failure.compareAndSet(
                null, error instanceof UncheckedIOException ex ? ex.getCause() : error));
  }

  /**
   * Records this JVM's log events and writes them to the caller-owned writer until closed. Only the
   * log event type is enabled, so this adds nothing else to JFR.
   */
  public static LogEventStreamer record(Writer out) {
    return record(out, new LogfmtLogEventFormatter());
  }

  /** Records this JVM's log events using the supplied formatter. */
  public static LogEventStreamer record(Writer out, LogEventFormatter formatter) {
    Objects.requireNonNull(formatter, "formatter");
    Objects.requireNonNull(out, "out");
    RecordingStream recording = new RecordingStream();
    recording.enable(LogEventReader.LOG_EVENT_TYPE).withoutThreshold();
    LogEventStreamer streamer = new LogEventStreamer(recording, out, formatter);
    recording.startAsync();
    return streamer;
  }

  /**
   * Follows the JFR repository of a running JVM, such as the one set with {@code
   * -XX:FlightRecorderOptions:repository}, and writes its log events to the caller-owned writer
   * until closed. The other JVM must already be recording the log event type.
   */
  public static LogEventStreamer follow(Path repository, Writer out) throws IOException {
    return follow(repository, out, new LogfmtLogEventFormatter());
  }

  /** Follows another JVM's repository using the supplied formatter. */
  public static LogEventStreamer follow(Path repository, Writer out, LogEventFormatter formatter)
      throws IOException {
    Objects.requireNonNull(formatter, "formatter");
    Objects.requireNonNull(out, "out");
    EventStream repositoryStream = EventStream.openRepository(repository);
    LogEventStreamer streamer = new LogEventStreamer(repositoryStream, out, formatter);
    repositoryStream.startAsync();
    return streamer;
  }

  /**
   * Stops following and flushes the output without closing the writer. For an owned recording,
   * waits until all recorded events have been consumed. Producers should finish logging before
   * calling close. Following another JVM stops consumption without draining that JVM's recording.
   * Must not be called from a JFR callback or from the supplied writer.
   *
   * @throws IOException if writing failed at any point while streaming
   */
  @Override
  public void close() throws IOException {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    try {
      if (stream instanceof RecordingStream recording) {
        recording.stop();
      }
    } finally {
      stream.close();
    }
    try {
      out.flush();
    } catch (IOException ex) {
      failure.compareAndSet(null, ex);
    } catch (UncheckedIOException ex) {
      failure.compareAndSet(null, ex.getCause());
    }
    Throwable thrown = failure.get();
    if (thrown instanceof IOException ex) {
      throw ex;
    }
    if (thrown != null) {
      throw new IOException("streaming log events failed", thrown);
    }
  }

  private void write(LogEvent event) {
    try {
      out.write(formatter.format(event));
      out.write(System.lineSeparator());
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  private void flush() {
    try {
      out.flush();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }
}
