package com.tersesystems.jfr.otel;

// pattern: Imperative Shell

import com.tersesystems.jfr.logging.LogEvent;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * An OpenTelemetry {@link LogRecordProcessor} that writes every log record the SDK emits to JFR as
 * a {@code com.tersesystems.jfr.logging.JfrLogEvent}: the event the Logback appender and the
 * java.util.logging handler write, so a reader does not need to know which of them produced it.
 *
 * <p>No agent is involved. The application registers the processor on its own SDK and needs a
 * running JFR recording, as for the other adapters:
 *
 * <pre>{@code
 * SdkLoggerProvider loggerProvider =
 *     SdkLoggerProvider.builder()
 *         .addLogRecordProcessor(JfrLogRecordProcessor.create())
 *         .build();
 * OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider).build();
 * }</pre>
 *
 * <p>The records can come from anywhere the OpenTelemetry Logs API reaches: a bridge such as
 * OpenTelemetry's own Logback appender, or calls the application makes itself. {@link #onEmit} runs
 * on the thread that emits the record, so each event is committed on its logging thread and carries
 * that thread's name and stack trace.
 *
 * <h2>Mapping</h2>
 *
 * <p>OpenTelemetry log records become the event's fields like this:
 *
 * <ul>
 *   <li>{@code timestamp}: the time the record describes, or the time the SDK observed it when the
 *       source gave none.
 *   <li>{@code sequenceNumber}: counted by this class, since OpenTelemetry does not number records.
 *       The count is shared by every processor in the JVM.
 *   <li>{@code level}: the severity text as the source wrote it. A record that carries only a
 *       severity number gets that severity's name, such as {@code WARN3}.
 *   <li>{@code loggerName}: the name of the instrumentation scope that emitted the record.
 *   <li>{@code threadName}: the thread that emitted the record.
 *   <li>{@code traceId}, {@code spanId}: the span the record was emitted in, when there is one.
 *   <li>{@code message}: the body. A string body is recorded as it is; any other body, such as a
 *       key-value list, is recorded as JSON.
 *   <li>{@code kvPairs}: the attributes, in the same shape as the Logback appender's key-value
 *       pairs, with every value as text. A bridge that captures MDC passes it as attributes.
 *   <li>{@code exceptionStackTrace}: the {@code exception.stacktrace} attribute, which is how
 *       OpenTelemetry reports a thrown exception. It is moved out of {@code kvPairs}.
 * </ul>
 *
 * <p>Not recorded: the severity number, the SDK's resource, the scope's version, the event name,
 * and how many attributes the SDK dropped.
 *
 * <p>String fields are not truncated by default. A positive {@code maxFieldLength} can be set on
 * the builder to truncate them.
 *
 * <p>A failure never reaches the application's logging call: the record is dropped, and the first
 * failure is reported to the {@code com.tersesystems.jfr.otel.JfrLogRecordProcessor} logger through
 * java.util.logging.
 */
public final class JfrLogRecordProcessor implements LogRecordProcessor {

  /**
   * Attribute OpenTelemetry's semantic conventions use for the stack trace of the exception a log
   * record reports. It becomes the event's {@code exceptionStackTrace}, as the throwable of a
   * Logback or java.util.logging event does.
   */
  static final String EXCEPTION_STACKTRACE = "exception.stacktrace";

  /** Numbers records across every processor in the JVM, so a number is never shared. */
  private static final AtomicLong SEQUENCE = new AtomicLong();

  private static final Logger FAILURE_LOGGER =
      Logger.getLogger(JfrLogRecordProcessor.class.getName());

  private final int maxFieldLength;

  /** Whether a failure has been reported, so that failing on every record cannot flood the log. */
  private final AtomicBoolean failureReported = new AtomicBoolean();

  private JfrLogRecordProcessor(int maxFieldLength) {
    this.maxFieldLength = maxFieldLength;
  }

  /** A processor with the default settings. */
  public static JfrLogRecordProcessor create() {
    return builder().build();
  }

  public static Builder builder() {
    return new Builder();
  }

  public int getMaxFieldLength() {
    return maxFieldLength;
  }

  @Override
  public void onEmit(Context context, ReadWriteLogRecord record) {
    try {
      // Checked before anything is read from the record: with no recording there is nothing to do.
      if (!LogEvent.isEnabled()) return;
      write(record.toLogRecordData());
    } catch (RuntimeException ex) {
      // A processor must never propagate a failure into the application's logging call.
      reportFirstFailure(ex);
    }
  }

  private void write(LogRecordData record) {
    SpanContext spanContext = record.getSpanContext();

    LogEvent.builder()
        .timestamp(timestampOf(record))
        .sequenceNumber(SEQUENCE.incrementAndGet())
        .level(levelOf(record))
        .loggerName(record.getInstrumentationScopeInfo().getName())
        .threadName(Thread.currentThread().getName())
        .traceId(spanContext.isValid() ? spanContext.getTraceId() : null)
        .spanId(spanContext.isValid() ? spanContext.getSpanId() : null)
        .message(LogRecordText.body(record.getBodyValue()))
        .kvPairs(
            LogRecordText.keyValues(record.getAttributes(), EXCEPTION_STACKTRACE, maxFieldLength))
        .exceptionStackTrace(stackTraceOf(record))
        .build()
        .write(maxFieldLength);
  }

  /** The time the record describes, or the time the SDK observed it when the source gave none. */
  private static Instant timestampOf(LogRecordData record) {
    long nanos = record.getTimestampEpochNanos();
    if (nanos == 0) {
      nanos = record.getObservedTimestampEpochNanos();
    }
    if (nanos == 0) {
      return Instant.now();
    }
    return Instant.ofEpochSecond(
        Math.floorDiv(nanos, 1_000_000_000L), Math.floorMod(nanos, 1_000_000_000L));
  }

  /**
   * The severity text as the source wrote it. A record that carries only a severity number gets
   * that severity's name, and one with neither has no level.
   */
  private static String levelOf(LogRecordData record) {
    String text = record.getSeverityText();
    if (text != null && !text.isEmpty()) {
      return text;
    }
    Severity severity = record.getSeverity();
    return severity == Severity.UNDEFINED_SEVERITY_NUMBER ? null : severity.name();
  }

  private static String stackTraceOf(LogRecordData record) {
    return record.getAttributes().get(AttributeKey.stringKey(EXCEPTION_STACKTRACE));
  }

  private void reportFirstFailure(RuntimeException failure) {
    if (failureReported.compareAndSet(false, true)) {
      FAILURE_LOGGER.log(
          Level.WARNING,
          "JfrLogRecordProcessor could not write a log record to JFR; later failures are not"
              + " reported",
          failure);
    }
  }

  /** Configures a processor. */
  public static final class Builder {

    private int maxFieldLength = LogEvent.DEFAULT_MAX_FIELD_LENGTH;

    private Builder() {}

    /**
     * Maximum length of a string field before truncation. Use {@code -1} to disable truncation.
     */
    public Builder maxFieldLength(int maxFieldLength) {
      if (maxFieldLength == 0 || maxFieldLength < -1) {
        throw new IllegalArgumentException(
            "maxFieldLength must be positive or -1 to disable, but was: " + maxFieldLength);
      }
      this.maxFieldLength = maxFieldLength;
      return this;
    }

    public JfrLogRecordProcessor build() {
      return new JfrLogRecordProcessor(maxFieldLength);
    }
  }
}
