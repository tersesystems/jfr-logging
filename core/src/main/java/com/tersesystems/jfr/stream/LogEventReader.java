package com.tersesystems.jfr.stream;

import com.tersesystems.jfr.logging.LogEvent;
import com.tersesystems.jfr.text.LogEventFormatter;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Reads log events from a JFR recording as a lazy stream. Only events of the {@code
 * com.tersesystems.jfr.logging.JfrLogEvent} type are returned.
 *
 * <p>The recording is read forwards one event at a time and is never loaded as a whole. The stream
 * keeps the recording file open, so use it in a try-with-resources block:
 *
 * <pre>{@code
 * try (Stream<LogEvent> events = LogEventReader.read(recording)) {
 *   events.filter(event -> "ERROR".equals(event.level())).forEach(sink::write);
 * }
 * }</pre>
 */
public final class LogEventReader {

  /** JFR event type of a log event. */
  public static final String LOG_EVENT_TYPE = "com.tersesystems.jfr.logging.JfrLogEvent";

  private LogEventReader() {}

  /** Opens a recording file and returns its log events. Closing the stream closes the file. */
  public static Stream<LogEvent> read(Path recordingFile) throws IOException {
    return read(new RecordingFile(recordingFile));
  }

  /**
   * Opens the recording file and returns a lazy stream of its log events. Closing the stream closes
   * the file.
   */
  public static Stream<LogEvent> read(RecordingFile recordingFile) {
    Objects.requireNonNull(recordingFile, "recordingFile");
    RecordingFileSpliterator events = new RecordingFileSpliterator(recordingFile);
    return read(StreamSupport.stream(events, false).onClose(events::close));
  }

  /**
   * Reads log events from any stream of recorded events, such as several recordings in a row.
   * Closing the returned stream closes {@code events}.
   */
  public static Stream<LogEvent> read(Stream<RecordedEvent> events) {
    Objects.requireNonNull(events, "events");
    return events.filter(LogEventReader::isLogEvent).map(LogEventReader::toLogEvent);
  }

  /**
   * Opens a recording and formats its log events. Closing the returned stream closes the recording
   * file.
   */
  public static Stream<String> read(Path recordingFile, LogEventFormatter formatter)
      throws IOException {
    Objects.requireNonNull(formatter, "formatter");
    return read(recordingFile).map(formatter::format);
  }

  /** Formats an open recording file. Closing the returned stream closes the file. */
  public static Stream<String> read(RecordingFile recordingFile, LogEventFormatter formatter) {
    Objects.requireNonNull(formatter, "formatter");
    return read(recordingFile).map(formatter::format);
  }

  static boolean isLogEvent(RecordedEvent event) {
    return LOG_EVENT_TYPE.equals(event.getEventType().getName());
  }

  static LogEvent toLogEvent(RecordedEvent recorded) {
    String timestamp = recorded.getString("timestamp");
    return new LogEvent(
        timestamp != null ? Instant.parse(timestamp) : recorded.getStartTime(),
        recorded.getLong("sequenceNumber"),
        recorded.getString("level"),
        recorded.getString("loggerName"),
        recorded.getString("threadName"),
        recorded.getString("traceId"),
        recorded.getString("spanId"),
        recorded.getString("message"),
        recorded.getString("mdc"),
        recorded.getString("kvPairs"),
        recorded.getString("tags"),
        recorded.getString("exceptionStackTrace"));
  }
}
