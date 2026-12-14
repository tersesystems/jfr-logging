package com.tersesystems.jfr.logging;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * The JFR event recorded for a log event. Adapters do not write it directly: they populate a {@link
 * LogEvent} and call {@link LogEvent#write(int)}.
 */
@Name("com.tersesystems.jfr.logging.JfrLogEvent")
@Label("Log Event")
@Category({"Logging", "JfrLogging"})
@Description(
    "A log event, written as a JFR custom event by the Logback appender, the java.util.logging"
        + " handler or the OpenTelemetry log record processor")
@StackTrace(true)
public class JfrLogEvent extends Event {

  @Label("Timestamp")
  @Description("Time the event was logged, as an ISO-8601 instant")
  public String timestamp;

  @Label("Sequence Number")
  @Description(
      "Number that identifies the event within the JVM: assigned by the logging framework, or"
          + " counted by the OpenTelemetry log record processor")
  public long sequenceNumber;

  @Label("Level")
  @Description("Name the logging framework gives its level, such as WARN or WARNING")
  public String level;

  @Label("Logger Name")
  public String loggerName;

  @Label("Thread Name")
  public String threadName;

  @Label("Trace ID")
  @Description(
      "Trace the event was logged in, as a 32-character hex ID; null when it was logged outside a"
          + " span or the source does not report one")
  public String traceId;

  @Label("Span ID")
  @Description(
      "Span the event was logged in, as a 16-character hex ID; null when it was logged outside a"
          + " span or the source does not report one")
  public String spanId;

  @Label("Message")
  public String message;

  @Label("MDC")
  @Description("Mapped diagnostic context as a JSON object (Logback only)")
  public String mdc;

  @Label("Key-Value Pairs")
  @Description(
      "Key-value pairs as a JSON array of {key, value} objects: Logback key-value pairs, or the"
          + " attributes of an OpenTelemetry log record")
  public String kvPairs;

  @Label("Tags")
  @Description("Marker names as a JSON array (Logback only)")
  public String tags;

  @Label("Exception Stack Trace")
  public String exceptionStackTrace;
}
