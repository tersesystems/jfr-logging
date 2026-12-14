package com.tersesystems.jfr.demo;

import com.tersesystems.jfr.logging.LogEvent;
import com.tersesystems.jfr.text.LogEventFormatter;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Renders a recorded log event as one readable pane line. Unlike the logfmt formatter, a throwable
 * stays multiline so the stack trace looks like a stack trace.
 */
public final class DemoLogFormatter implements LogEventFormatter {

  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

  @Override
  public String format(LogEvent event) {
    StringBuilder line = new StringBuilder();
    line.append(TIME.format(event.timestamp())).append(' ');
    line.append(String.format("%-5s", event.level() == null ? "?" : event.level())).append(' ');
    line.append('[').append(event.threadName() == null ? "?" : event.threadName()).append("] ");
    line.append(simpleLoggerName(event.loggerName())).append(" - ");
    line.append(event.message() == null ? "" : event.message());

    String stackTrace = event.exceptionStackTrace();
    if (stackTrace != null) {
      line.append(System.lineSeparator()).append(stackTrace);
    }
    return line.toString();
  }

  /** Shortens {@code com.tersesystems.jfr.demo.Workload} to {@code Workload}. */
  private static String simpleLoggerName(String loggerName) {
    if (loggerName == null || loggerName.isEmpty()) {
      return "?";
    }
    int lastDot = loggerName.lastIndexOf('.');
    return lastDot < 0 ? loggerName : loggerName.substring(lastDot + 1);
  }
}
