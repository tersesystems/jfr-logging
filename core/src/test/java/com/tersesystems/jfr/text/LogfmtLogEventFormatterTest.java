package com.tersesystems.jfr.text;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tersesystems.jfr.logging.LogEvent;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LogfmtLogEventFormatterTest {
  private static final String PREFIX = "timestamp=1970-01-01T00:00:00Z sequenceNumber=42";

  private final LogfmtLogEventFormatter formatter = new LogfmtLogEventFormatter();

  @Test
  void writesCompactFieldsAndTraceContext() {
    LogEvent event =
        event()
            .level("WARN")
            .loggerName("com.example.Test")
            .threadName("main")
            .traceId("abc")
            .spanId("def")
            .message("preview")
            .mdc("{\"request\":\"abc\"}")
            .kvPairs("[{\"key\":\"attempt\",\"value\":2}]")
            .tags("[\"AUDIT\"]")
            .exceptionStackTrace("java.lang.Oops\n\tat A.b")
            .build();

    assertEquals(
        PREFIX
            + " level=WARN logger=com.example.Test thread=main trace_id=abc span_id=def"
            + " message=preview",
        formatter.format(event));
  }

  @Test
  void omitsNullFieldsAndQuotesEmptyValues() {
    assertEquals(PREFIX, formatter.format(event().build()));
    assertEquals(
        PREFIX + " thread=\"\" message=\"\"",
        formatter.format(event().threadName("").message("").build()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"contains space", "name=value", "non\u00a0breaking"})
  void quotesValuesWithWhitespaceOrEquals(String message) {
    assertEquals(
        PREFIX + " message=\"" + message + "\"",
        formatter.format(event().message(message).build()));
  }

  @Test
  void escapesQuotesBackslashesAndLineBreaks() {
    LogEvent event = event().message("\"\r\n\t\\\0\b\f\u0085\u2028\u2029").build();

    assertEquals(PREFIX + " message=\"a\\\"b\"", formatter.format(event().message("a\"b").build()));
    assertEquals(
        PREFIX + " message=\"C:\\\\tmp\"", formatter.format(event().message("C:\\tmp").build()));
    assertEquals(
        PREFIX + " message=\"\\\"\\r\\n\\t\\\\\\u0000\\u0008\\u000c\\u0085\\u2028\\u2029\"",
        formatter.format(event));
  }

  @Test
  void preservesSupplementaryCharactersAndReplacesUnpairedSurrogates() {
    LogEvent event = event().message("😀 \ud83d \ude00").build();

    assertEquals(PREFIX + " message=\"😀 \ufffd \ufffd\"", formatter.format(event));
  }

  private static LogEvent.Builder event() {
    return LogEvent.builder().timestamp(Instant.EPOCH).sequenceNumber(42);
  }
}
