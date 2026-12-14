package com.tersesystems.jfr.logging;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import jdk.jfr.EventType;
import jdk.jfr.FlightRecorder;

/**
 * Immutable log content that can be written to JFR or read back from a recording.
 *
 * <p>The timestamp is required. Fields the source does not provide remain null. Use {@link
 * #builder()} to populate an event and {@link #write()} or {@link #write(int)} to record it.
 */
public record LogEvent(
    Instant timestamp,
    long sequenceNumber,
    String level,
    String loggerName,
    String threadName,
    String traceId,
    String spanId,
    String message,
    String mdc,
    String kvPairs,
    String tags,
    String exceptionStackTrace) {

  /** Default maximum length for variable-length string fields; {@code -1} disables truncation. */
  public static final int DEFAULT_MAX_FIELD_LENGTH = -1;

  static final String TRUNCATED_SUFFIX = "[TRUNCATED]";

  public LogEvent {
    Objects.requireNonNull(timestamp, "timestamp");
  }

  public static Builder builder() {
    return new Builder();
  }

  /**
   * Whether a running recording enables the log event. Adapters should check this before extracting
   * messages, context, or stack traces.
   */
  public static boolean isEnabled() {
    return FlightRecorder.isAvailable() && EventType.getEventType(JfrLogEvent.class).isEnabled();
  }

  /**
   * Writes this event to JFR without truncating variable-length string fields.
   * Does nothing when the log event is disabled.
   */
  public void write() {
    write(DEFAULT_MAX_FIELD_LENGTH);
  }

  /**
   * Writes this event to JFR, truncating variable-length string fields longer than {@code
   * maxFieldLength}. A value of {@code -1} disables truncation. Does nothing when the log event is
   * disabled.
   *
   * @throws IllegalArgumentException if maxFieldLength is zero or less than {@code -1}
   */
  public void write(int maxFieldLength) {
    if (maxFieldLength == 0 || maxFieldLength < -1) {
      throw new IllegalArgumentException(
          "maxFieldLength must be positive or -1 to disable, but was: " + maxFieldLength);
    }
    if (!isEnabled()) return;
    JfrLogEvent jfrEvent = new JfrLogEvent();
    if (!jfrEvent.isEnabled()) return;

    jfrEvent.begin();
    jfrEvent.timestamp = DateTimeFormatter.ISO_INSTANT.format(timestamp);
    jfrEvent.sequenceNumber = sequenceNumber;
    jfrEvent.level = level;
    jfrEvent.loggerName = loggerName;
    jfrEvent.threadName = threadName;
    jfrEvent.traceId = traceId;
    jfrEvent.spanId = spanId;
    jfrEvent.message = maxFieldLength == -1 ? message : truncate(message, maxFieldLength);
    jfrEvent.mdc = maxFieldLength == -1 ? mdc : truncate(mdc, maxFieldLength);
    jfrEvent.kvPairs = maxFieldLength == -1 ? kvPairs : truncate(kvPairs, maxFieldLength);
    jfrEvent.tags = maxFieldLength == -1 ? tags : truncate(tags, maxFieldLength);
    jfrEvent.exceptionStackTrace =
        maxFieldLength == -1 ? exceptionStackTrace : truncate(exceptionStackTrace, maxFieldLength);
    jfrEvent.end();
    if (!jfrEvent.shouldCommit()) return;
    jfrEvent.commit();
  }

  static String truncate(String value, int maxFieldLength) {
    if (value == null || value.length() <= maxFieldLength) {
      return value;
    }
    return value.substring(0, maxFieldLength) + TRUNCATED_SUFFIX;
  }

  /** Collects fields for a log event. Builders are mutable and not thread-safe. */
  public static final class Builder {
    private Instant timestamp;
    private long sequenceNumber;
    private String level;
    private String loggerName;
    private String threadName;
    private String traceId;
    private String spanId;
    private String message;
    private String mdc;
    private String kvPairs;
    private String tags;
    private String exceptionStackTrace;

    private Builder() {}

    /** Time the event was logged. Required. */
    public Builder timestamp(Instant timestamp) {
      this.timestamp = timestamp;
      return this;
    }

    /** Sequence number the framework assigned to the event. */
    public Builder sequenceNumber(long sequenceNumber) {
      this.sequenceNumber = sequenceNumber;
      return this;
    }

    /** Name of the level, for example {@code INFO} or {@code WARN}. */
    public Builder level(String level) {
      this.level = level;
      return this;
    }

    /** Name of the logger that issued the event. */
    public Builder loggerName(String loggerName) {
      this.loggerName = loggerName;
      return this;
    }

    /** Name of the thread that issued the event. */
    public Builder threadName(String threadName) {
      this.threadName = threadName;
      return this;
    }

    /** Trace the event was logged in, as a hex ID, or null when the source does not report one. */
    public Builder traceId(String traceId) {
      this.traceId = traceId;
      return this;
    }

    /** Span the event was logged in, as a hex ID, or null when the source does not report one. */
    public Builder spanId(String spanId) {
      this.spanId = spanId;
      return this;
    }

    /** Message after the framework has substituted its parameters. */
    public Builder message(String message) {
      this.message = message;
      return this;
    }

    /** Mapped diagnostic context. */
    public Builder mdc(String mdc) {
      this.mdc = mdc;
      return this;
    }

    /** Key-value pairs attached to the event. */
    public Builder kvPairs(String kvPairs) {
      this.kvPairs = kvPairs;
      return this;
    }

    /** Tags (Logback markers) attached to the event. */
    public Builder tags(String tags) {
      this.tags = tags;
      return this;
    }

    /** Stack trace of the throwable attached to the event, if any. */
    public Builder exceptionStackTrace(String exceptionStackTrace) {
      this.exceptionStackTrace = exceptionStackTrace;
      return this;
    }

    /** Returns an independent snapshot of the fields; requires a timestamp. */
    public LogEvent build() {
      return new LogEvent(
          timestamp,
          sequenceNumber,
          level,
          loggerName,
          threadName,
          traceId,
          spanId,
          message,
          mdc,
          kvPairs,
          tags,
          exceptionStackTrace);
    }
  }
}
