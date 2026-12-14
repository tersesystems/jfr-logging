package com.tersesystems.jfr.text;

import com.tersesystems.jfr.logging.LogEvent;

/** Formats a log event's metadata and message as one logfmt line. */
public final class LogfmtLogEventFormatter implements LogEventFormatter {
  private static final String HEX = "0123456789abcdef";

  @Override
  public String format(LogEvent event) {
    StringBuilder output = new StringBuilder("timestamp=").append(event.timestamp());
    output.append(" sequenceNumber=").append(event.sequenceNumber());
    append(output, "level", event.level());
    append(output, "logger", event.loggerName());
    append(output, "thread", event.threadName());
    append(output, "trace_id", event.traceId());
    append(output, "span_id", event.spanId());
    append(output, "message", event.message());
    return output.toString();
  }

  private static void append(StringBuilder output, String name, String value) {
    if (value == null) {
      return;
    }
    output.append(' ').append(name).append('=');
    if (value.isEmpty() || value.codePoints().anyMatch(LogfmtLogEventFormatter::requiresQuotes)) {
      appendQuoted(output, value);
    } else {
      output.append(value);
    }
  }

  private static boolean requiresQuotes(int character) {
    return character == '='
        || character == '"'
        || character == '\\'
        || Character.isWhitespace(character)
        || Character.isSpaceChar(character)
        || needsEscape(character);
  }

  private static void appendQuoted(StringBuilder output, String value) {
    output.append('"');
    for (int index = 0; index < value.length(); ) {
      int character = value.codePointAt(index);
      index += Character.charCount(character);
      switch (character) {
        case '"' -> output.append("\\\"");
        case '\\' -> output.append("\\\\");
        case '\n' -> output.append("\\n");
        case '\r' -> output.append("\\r");
        case '\t' -> output.append("\\t");
        default -> {
          if (isSurrogate(character)) {
            // Truncation can cut a UTF-16 surrogate pair in half.
            output.append('\ufffd');
          } else if (needsEscape(character)) {
            output.append("\\u");
            for (int shift = 12; shift >= 0; shift -= 4) {
              output.append(HEX.charAt((character >>> shift) & 0xf));
            }
          } else {
            output.appendCodePoint(character);
          }
        }
      }
    }
    output.append('"');
  }

  private static boolean needsEscape(int character) {
    return Character.isISOControl(character)
        || isSurrogate(character)
        || character == '\u2028'
        || character == '\u2029';
  }

  private static boolean isSurrogate(int character) {
    return character >= Character.MIN_SURROGATE && character <= Character.MAX_SURROGATE;
  }
}
