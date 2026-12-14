package com.tersesystems.jfr.text;

import com.tersesystems.jfr.logging.LogEvent;

/** Formats log content without writing output or requiring recording metadata. */
@FunctionalInterface
public interface LogEventFormatter {
  /** Returns event text without a trailing line separator; output writers add the separator. */
  String format(LogEvent event);
}
