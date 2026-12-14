package com.tersesystems.jfr.log4j2;

// pattern: Imperative Shell

import com.tersesystems.jfr.logging.LogEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import jdk.jfr.FlightRecorder;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginElement;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;

/**
 * An {@link Appender} that writes every logging event to JFR as a {@code
 * com.tersesystems.jfr.logging.JfrLogEvent}, so log4j2 output lands in the same recording as the
 * rest of the application's JFR data.
 *
 * <p>Configure it in the XML configuration through the {@code Jfr} plugin:
 *
 * <pre>
 * &lt;Configuration&gt;
 *   &lt;Appenders&gt;
 *     &lt;Jfr name="JFR"/&gt;
 *   &lt;/Appenders&gt;
 *   &lt;Loggers&gt;
 *     &lt;Root level="INFO"&gt;
 *       &lt;AppenderRef ref="JFR"/&gt;
 *     &lt;/Root&gt;
 *   &lt;/Loggers&gt;
 * &lt;/Configuration&gt;
 * </pre>
 *
 * <p>The appender records the formatted message, thread context data as JSON, the data of a {@code
 * MapMessage} or {@code StructuredDataMessage} as a JSON array of {@code {"key":…,"value":…}}
 * pairs, marker names with their parent markers as a JSON array, and the stack trace of any
 * throwable.
 */
@Plugin(
    name = "Jfr",
    category = Core.CATEGORY_NAME,
    elementType = Appender.ELEMENT_TYPE,
    printObject = true)
public class Log4j2JfrAppender extends AbstractAppender {

  private volatile int maxFieldLength = LogEvent.DEFAULT_MAX_FIELD_LENGTH;

  public Log4j2JfrAppender(String name, Filter filter, int maxFieldLength) {
    super(name, filter, null, true, Property.EMPTY_ARRAY);
    setMaxFieldLength(maxFieldLength);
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
  public void start() {
    super.start();
    if (!FlightRecorder.isAvailable()) {
      LOGGER.warn("JFR is not available on this JVM; Log4j2JfrAppender will have no effect");
    }
  }

  @Override
  public void append(org.apache.logging.log4j.core.LogEvent logEvent) {
    if (!LogEvent.isEnabled()) return;
    int limit = maxFieldLength;

    Throwable thrown = logEvent.getThrown();
    LogEvent.builder()
        // log4j2's time Instant carries the epoch second and nano-of-second separately;
        // recombine them so the JFR event keeps sub-millisecond precision.
        .timestamp(
            Instant.ofEpochSecond(
                logEvent.getInstant().getEpochSecond(), logEvent.getInstant().getNanoOfSecond()))
        .level(logEvent.getLevel().toString())
        .loggerName(logEvent.getLoggerName())
        .threadName(logEvent.getThreadName())
        .message(logEvent.getMessage().getFormattedMessage())
        .mdc(JsonStringBuilder.fromMap(logEvent.getContextData(), limit))
        .kvPairs(JsonStringBuilder.fromMapMessage(logEvent.getMessage(), limit))
        .tags(JsonStringBuilder.fromMarkers(logEvent.getMarker(), limit))
        .exceptionStackTrace(thrown != null ? stackTraceOf(thrown) : null)
        .build()
        .write(limit);
  }

  private static String stackTraceOf(Throwable throwable) {
    StringWriter writer = new StringWriter();
    throwable.printStackTrace(new PrintWriter(writer));
    return writer.toString();
  }

  // ── Configuration ────────────────────────────────────────────────────────

  /**
   * Creates the appender from the {@code name}, {@code Filter} and {@code maxFieldLength}
   * attributes.
   */
  @PluginFactory
  public static Log4j2JfrAppender createAppender(
      @PluginAttribute("name") String name,
      @PluginElement("Filter") Filter filter,
      @PluginAttribute(value = "maxFieldLength", defaultInt = LogEvent.DEFAULT_MAX_FIELD_LENGTH)
          int maxFieldLength) {
    if (name == null) {
      LOGGER.error("No name provided for Log4j2JfrAppender");
      return null;
    }
    return new Log4j2JfrAppender(name, filter, maxFieldLength);
  }
}
