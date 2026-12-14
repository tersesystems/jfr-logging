package com.tersesystems.jfr.jul;

// pattern: Imperative Shell

import com.tersesystems.jfr.logging.LogEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.logging.ErrorManager;
import java.util.logging.Filter;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;

/**
 * A {@link Handler} that writes every published {@link LogRecord} to JFR as a {@code
 * com.tersesystems.jfr.logging.JfrLogEvent}, so java.util.logging output lands in the same
 * recording as the rest of the application's JFR data.
 *
 * <p>Configuration comes from {@code logging.properties}, keyed by the handler's fully qualified
 * class name as the JDK's own handlers do:
 *
 * <pre>
 * handlers = java.util.logging.ConsoleHandler, com.tersesystems.jfr.jul.JulJfrHandler
 * com.tersesystems.jfr.jul.JulJfrHandler.level = INFO
 * com.tersesystems.jfr.jul.JulJfrHandler.maxFieldLength = 1024
 * </pre>
 *
 * <p>{@code level}, {@code filter} and {@code formatter} have the meaning given by {@link Handler};
 * the formatter is only consulted for {@link Formatter#formatMessage}. There is no {@code encoding}
 * property because the handler writes structured events rather than bytes. An invalid value leaves
 * the corresponding setting at its default and is reported through the {@link ErrorManager}.
 *
 * <p>{@code threadName} is read from the thread that calls {@link #publish}. That is the logging
 * thread for a handler attached directly to a logger; a {@link java.util.logging.MemoryHandler}
 * that pushes buffered records from another thread will record that thread's name instead.
 */
public class JulJfrHandler extends Handler {

  private volatile int maxFieldLength = LogEvent.DEFAULT_MAX_FIELD_LENGTH;

  public JulJfrHandler() {
    configure();
  }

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
  public void publish(LogRecord record) {
    try {
      publishEvent(record);
    } catch (Exception ex) {
      // A handler must never propagate a failure into the application's logging call.
      reportError(
          "JulJfrHandler could not write a log record to JFR", ex, ErrorManager.GENERIC_FAILURE);
    }
  }

  @Override
  public void flush() {
    // Nothing to flush: JFR owns the buffers.
  }

  @Override
  public void close() {
    // Nothing to release. Stop accepting records, as the StreamHandler family does.
    setLevel(Level.OFF);
  }

  private void publishEvent(LogRecord record) {
    if (!isLoggable(record)) return;
    if (!LogEvent.isEnabled()) return;

    Throwable thrown = record.getThrown();
    LogEvent.builder()
        .timestamp(record.getInstant())
        .sequenceNumber(record.getSequenceNumber())
        .level(record.getLevel().getName())
        .loggerName(record.getLoggerName())
        .threadName(Thread.currentThread().getName())
        .message(formatMessage(record))
        .exceptionStackTrace(thrown != null ? stackTraceOf(thrown) : null)
        .build()
        .write(maxFieldLength);
  }

  /** The message with resource bundle lookup and {@code {0}} parameter substitution applied. */
  private String formatMessage(LogRecord record) {
    Formatter formatter = getFormatter();
    return (formatter != null ? formatter : new SimpleFormatter()).formatMessage(record);
  }

  private static String stackTraceOf(Throwable throwable) {
    StringWriter writer = new StringWriter();
    throwable.printStackTrace(new PrintWriter(writer));
    return writer.toString();
  }

  // ── Configuration ────────────────────────────────────────────────────────

  private void configure() {
    setLevel(levelProperty("level", Level.ALL));
    setFilter(instanceProperty("filter", Filter.class));
    setFormatter(formatterProperty("formatter", new SimpleFormatter()));

    String maxLength = property("maxFieldLength");
    if (maxLength != null) {
      try {
        setMaxFieldLength(Integer.parseInt(maxLength.trim()));
      } catch (IllegalArgumentException ex) {
        reportError(
            invalid("maxFieldLength", maxLength) + "; keeping " + getMaxFieldLength(),
            ex,
            ErrorManager.GENERIC_FAILURE);
      }
    }
  }

  private Level levelProperty(String name, Level defaultValue) {
    String value = property(name);
    if (value == null) return defaultValue;
    try {
      return Level.parse(value.trim());
    } catch (IllegalArgumentException ex) {
      reportError(
          invalid(name, value) + "; using " + defaultValue, ex, ErrorManager.GENERIC_FAILURE);
      return defaultValue;
    }
  }

  private Formatter formatterProperty(String name, Formatter defaultValue) {
    Formatter configured = instanceProperty(name, Formatter.class);
    return configured != null ? configured : defaultValue;
  }

  /** Instantiates the class named by the property, or returns null if that is not possible. */
  private <T> T instanceProperty(String name, Class<T> type) {
    String className = property(name);
    if (className == null) return null;
    try {
      return type.cast(Class.forName(className.trim()).getDeclaredConstructor().newInstance());
    } catch (ReflectiveOperationException | ClassCastException ex) {
      reportError(invalid(name, className) + "; using none", ex, ErrorManager.GENERIC_FAILURE);
      return null;
    }
  }

  private String invalid(String name, String value) {
    return key(name) + "=\"" + value + "\" is not valid";
  }

  private String property(String name) {
    return LogManager.getLogManager().getProperty(key(name));
  }

  private String key(String name) {
    return getClass().getName() + "." + name;
  }
}
