package com.tersesystems.jfr.io;

import com.tersesystems.jfr.logging.LogEvent;
import com.tersesystems.jfr.stream.LogEventReader;
import com.tersesystems.jfr.text.LogEventFormatter;
import com.tersesystems.jfr.text.LogfmtLogEventFormatter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.Objects;
import java.util.stream.Stream;
import jdk.jfr.consumer.RecordingFile;

/**
 * Writes formatted log events to a caller-owned writer. The default logfmt formatter writes one
 * line per event.
 */
// pattern: Imperative Shell
public final class LogEventWriter {

  private LogEventWriter() {}

  /**
   * Writes events to the caller-owned writer and closes the event stream. Does not flush or close
   * the writer.
   *
   * @return how many events were written
   */
  public static long write(Stream<LogEvent> events, Writer out) throws IOException {
    return write(events, out, new LogfmtLogEventFormatter());
  }

  /** Formats the supplied event stream as provided and retains caller ownership of the writer. */
  public static long write(Stream<LogEvent> events, Writer out, LogEventFormatter formatter)
      throws IOException {
    Objects.requireNonNull(events, "events");
    Objects.requireNonNull(out, "out");
    Objects.requireNonNull(formatter, "formatter");
    return writeLines(events.map(formatter::format), out);
  }

  /** Reads the recording and writes its log events as logfmt lines. */
  public static long write(Path recordingFile, Writer out) throws IOException {
    return write(recordingFile, out, new LogfmtLogEventFormatter());
  }

  /** Opens a recording and writes its events using the supplied formatter. */
  public static long write(Path recordingFile, Writer out, LogEventFormatter formatter)
      throws IOException {
    Objects.requireNonNull(out, "out");
    return writeLines(LogEventReader.read(recordingFile, formatter), out);
  }

  /** Reads a recording and writes events using the supplied formatter. */
  public static long write(RecordingFile recordingFile, Writer out, LogEventFormatter formatter)
      throws IOException {
    Objects.requireNonNull(out, "out");
    return writeLines(LogEventReader.read(recordingFile, formatter), out);
  }

  private static long writeLines(Stream<String> lines, Writer out) throws IOException {
    try (lines) {
      long count = 0;
      for (var it = lines.iterator(); it.hasNext(); ) {
        out.write(it.next());
        out.write(System.lineSeparator());
        count++;
      }
      return count;
    }
  }
}
