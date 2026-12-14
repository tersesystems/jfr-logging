package com.tersesystems.jfr.logback;

// pattern: Imperative Shell

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.tersesystems.jfr.logging.LogEvent;
import java.time.Instant;
import jdk.jfr.FlightRecorder;

public class LogbackJfrAppender extends AppenderBase<ILoggingEvent> {

  private volatile int maxFieldLength = LogEvent.DEFAULT_MAX_FIELD_LENGTH;

  /** Sets the maximum length of a string field before truncation, or {@code -1} to disable it. */
  public void setMaxFieldLength(int maxFieldLength) {
    if (maxFieldLength == 0 || maxFieldLength < -1) {
      throw new IllegalArgumentException(
          "maxFieldLength must be positive or -1 to disable, but was: " + maxFieldLength);
    }
    this.maxFieldLength = maxFieldLength;
  }

  public int getMaxFieldLength() {
    return maxFieldLength;
  }

  @Override
  public void start() {
    super.start();
    if (!FlightRecorder.isAvailable()) {
      addWarn("JFR is not available on this JVM; LogbackJfrAppender will have no effect");
    }
  }

  @Override
  protected void append(ILoggingEvent logEvent) {
    if (!LogEvent.isEnabled()) return;
    int limit = maxFieldLength;

    IThrowableProxy throwable = logEvent.getThrowableProxy();
    LogEvent.builder()
        // getNanoseconds() counts from the start of the second, not of the millisecond.
        .timestamp(Instant.ofEpochSecond(logEvent.getTimeStamp() / 1000, logEvent.getNanoseconds()))
        .sequenceNumber(logEvent.getSequenceNumber())
        .level(logEvent.getLevel().toString())
        .loggerName(logEvent.getLoggerName())
        .threadName(logEvent.getThreadName())
        .message(logEvent.getFormattedMessage())
        .mdc(JsonStringBuilder.fromMap(logEvent.getMDCPropertyMap(), limit))
        .kvPairs(JsonStringBuilder.fromKvPairs(logEvent.getKeyValuePairs(), limit))
        .tags(JsonStringBuilder.fromMarkers(logEvent.getMarkerList(), limit))
        .exceptionStackTrace(throwable != null ? ThrowableProxyUtil.asString(throwable) : null)
        .build()
        .write(limit);
  }
}
