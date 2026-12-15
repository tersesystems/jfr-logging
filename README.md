# jfr-logging

This is a proof of concept to make [JDK Flight Recorder](https://en.wikipedia.org/wiki/JDK_Flight_Recorder) (JFR) incorporate logs.

In practical terms, you can use your normal logging framework to log as usual,
your log statement will be converted to `JfrLogEvent`, and those will show up in
a JFR file when you dump it. There are implementations available in Logback,
Log4j 2, JUL, and OTEL logging.

There are no artifacts published to Maven Central: I assume that you have an LLM
that can pick it up from here and incorporate and modify it to your tastes.

NOTE: JFR, by default, includes environment variables and system properties. This
can be problematic when logging in production, because passwords and access
tokens may be exposed in JFR files. There is a filter option added in
[JEP 536](https://openjdk.org/jeps/536) but you should verify by hand that the
default filter covers any sensitive data you have.

## So why build this?

Imagine that a request times out in production once a week. The stack trace shows
which call timed out. What happened in the ten seconds before that? The debug logs
might show that the application retried twice. Put those logs in JFR and you can
check the same timeline for a garbage collection pause during either attempt.

Send `DEBUG` and `TRACE` to a bounded JFR recording and keep your regular logs
at `INFO` and above. When the exception happens, dump the recording while it
still holds the events leading up to the failure. You have something to
investigate right away, even if the bug takes another week to show up. That's
the idea behind
[ring buffer logging](https://tersesystems.com/blog/2019/07/28/triggering-diagnostic-logging-on-exception/).

In addition, you will have all your application logs and JFR events properly
timestamped in one place -- the memory, the thread information, CPU information,
and so on.

## Demo

There's a demo application that will let you play with this directly.

```sh
./gradlew :demo:run
```

No JFR flags are needed. The demo starts its own recording, and the log pane
shows `INFO`, `DEBUG`, and `TRACE` events read back from JFR. The operation
count advances about once a second. Click **Pause** to stop new operations,
then **Trigger Exception** to see an `ERROR` with a stack trace. Click
**Resume** to continue, or close the window to stop the demo.

JFR delivers logs in batches, so allow a short delay. Events from work already
in progress can still arrive after you pause. Click **Dump JFR…** to save
recent recorded logs to a `.jfr` file without stopping the demo. Open the file
in [JDK Mission Control](https://github.com/openjdk/jmc#downloading-builds) or inspect it with `jfr print`.

## Modules

| Module | Adapter | Entry point |
| ------ | ------- | ----------- |
| `core` | Shared event type, reader, writer, and streamer | `com.tersesystems.jfr.logging.JfrLogEvent`, `com.tersesystems.jfr.stream.LogEventReader` |
| `logback` | Logback appender | `com.tersesystems.jfr.logback.LogbackJfrAppender` |
| `log4j2` | Log4j 2 appender | `com.tersesystems.jfr.log4j2.Log4j2JfrAppender` |
| `jul` | `java.util.logging` handler | `com.tersesystems.jfr.jul.JulJfrHandler` |
| `otel` | OpenTelemetry log record processor | `com.tersesystems.jfr.otel.JfrLogRecordProcessor` |

Every adapter writes the same `com.tersesystems.jfr.logging.JfrLogEvent` JFR event,
so a reader does not need to know which of them produced it. The Logback
appender records MDC, key-value pairs, markers and stack traces; the Log4j 2
appender records thread context data, `MapMessage` key-value pairs, markers
with their parents, and stack traces; the OTel processor additionally records
trace and span IDs.

## Getting Started

The adapters write nothing unless a JFR recording is running. Start one with the
application:

```sh
java -XX:StartFlightRecording=filename=recording.jfr -jar app.jar
```

or against a running JVM:

```sh
jcmd <pid> JFR.start filename=recording.jfr
```

Each module is a self-contained fat jar built with
`./gradlew :logback:shadowJar` (and likewise for `:jul`, `:otel`, and
`:log4j2`). The Logback jar bundles `core` and fastjson2 but expects slf4j and
logback-classic to already be on the classpath; the JUL jar bundles only `core`
and has no other runtime dependencies; the OTel jar bundles `core` and
fastjson2 and expects the OpenTelemetry SDK to come from the application; the
log4j2 jar bundles `core` and fastjson2 and expects log4j-core to come from the
application.

## JFR retry proof

A flaky test can pass on retry and leave CI green. The Logback proof saves a JFR
recording of the first failure so you can line up its DEBUG logs with CPU
samples, GC pauses, allocations, thread activity, and slow I/O. It uses the
JDK’s built-in `profile` configuration.

```sh
./gradlew :logback:verifyJfrRetryProof
```

Three fixtures fail once and pass on retry. A successful run prints
`JFR retry proof verified.` Open the failed attempts’ `.jfr` files in JDK
Mission Control or run `jfr summary` on them. Locally, look under
`logback/build/jfrRetryProof*/evidence/recordings/`. In GitHub Actions,
download `jfr-retry-proof-evidence` from the workflow run within three days.

For a local investigation, use [`jfr configure`](https://egahlin.github.io/2022/05/31/improved-ergonomics.html)
to tune the profile. For example, increase allocation sampling when looking
for memory pressure.

```sh
jfr configure --input profile.jfc allocation-profiling=high --output /tmp/jfr-retry.jfc
./gradlew :logback:verifyJfrRetryProof -PjfrRetryProof.settingsFile=/tmp/jfr-retry.jfc
```

For suspected leaks, inspect `jdk.OldObjectSample` events in a longer
reproduction. GC-root tracing can pause the JVM, so use it in a separate
run when investigating timing-sensitive failures.

## Preventing Data Loss

The JVM silently drops a single event if the event's serialized size exceeds 256
MiB or if allocating a large buffer fails. Buffer failure is the usual case:
under sustained volume, filling the global buffer pool (10 MB default
`memorysize`) causes JFR to discard thread-local buffers and emit `jdk.DataLoss`
events.

There are several different ways to manage volume, which are not mutally exclusive:

* Use `disk=true` which will serialize JFR to disk, updating in chunks of 12MB.
* Set a larger memory size with `-XX:FlightRecorderOptions:memorysize=100M`.
* Limit the size of the log event fields, so oversized log statements get truncated.

You can use `jfr configure` or the [improved ergonomics](https://egahlin.github.io/2022/05/31/improved-ergonomics.html)
to tweak JFR to your tastes.

You can also manage volume by being careful about how and when you log:

* Selectively enable logging to JFR by logger name.
* Filter out specific kinds of logs to JFR, i.e. data dumps.
* Consider using [dynamic debug logging](https://tersesystems.com/blog/2022/04/09/dynamic-debug-logging-and-echopraxia-improvements/).
* Limit operational logging or filter out operational logs completely.

## Configuration

A bounded `maxFieldLength` can prevent oversized log payloads. By default it is
disabled for all adapters; set a positive value to truncate fields.

All adapters share one setting, with the same default:

| Setting | Values | Default | Meaning |
| ------- | ------ | ------- | ------- |
| `maxFieldLength` | positive integer | `-1` (disabled) | Maximum length for variable-length string fields (`message`, `mdc`, `kvPairs`, `tags`, `exceptionStackTrace`); `message` and `exceptionStackTrace` are cut at `maxFieldLength` with `[TRUNCATED]` appended, while structured JSON fields (`mdc`, `kvPairs`, `tags`) drop their largest entries first to stay valid JSON |

### Logback

Use this `logback.xml` to send `DEBUG` events to JFR while keeping console
and file logs at `INFO` and above.

```xml
<configuration>
  <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
    <filter class="ch.qos.logback.classic.filter.ThresholdFilter">
      <level>INFO</level>
    </filter>
    <encoder>
      <pattern>%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n</pattern>
    </encoder>
  </appender>

  <appender name="FILE" class="ch.qos.logback.core.FileAppender">
    <file>app.log</file>
    <filter class="ch.qos.logback.classic.filter.ThresholdFilter">
      <level>INFO</level>
    </filter>
    <encoder>
      <pattern>%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n</pattern>
    </encoder>
  </appender>

  <appender name="JFR" class="com.tersesystems.jfr.logback.LogbackJfrAppender"/>

  <root level="DEBUG">
    <appender-ref ref="CONSOLE"/>
    <appender-ref ref="FILE"/>
    <appender-ref ref="JFR"/>
  </root>
</configuration>
```

Logback applies the logger level before any appender sees the event. Change the
root level to `TRACE` to capture both `TRACE` and `DEBUG` in JFR. The
`ThresholdFilter` on each regular appender drops events below `INFO`. The JFR
appender also receives `INFO` and higher levels.

The appender records the formatted message, MDC as JSON, Logback key-value
pairs, marker names as a JSON array, and the stack trace of any throwable.

### Log4j 2

In `log4j2.xml`, set the root logger to `DEBUG` and put the `INFO`
threshold on the console and file appender references. The `Jfr` plugin
receives all events enabled by the logger.

```xml
<Configuration>
  <Appenders>
    <Console name="CONSOLE" target="SYSTEM_OUT">
      <PatternLayout pattern="%d{HH:mm:ss.SSS} [%t] %-5level %logger{36} - %msg%n"/>
    </Console>

    <File name="FILE" fileName="app.log">
      <PatternLayout pattern="%d{HH:mm:ss.SSS} [%t] %-5level %logger{36} - %msg%n"/>
    </File>

    <Jfr name="JFR"/>
  </Appenders>

  <Loggers>
    <Root level="DEBUG">
      <AppenderRef ref="CONSOLE" level="INFO"/>
      <AppenderRef ref="FILE" level="INFO"/>
      <AppenderRef ref="JFR"/>
    </Root>
  </Loggers>
</Configuration>
```

Set the root level to `TRACE` to record `TRACE` in JFR as well.

The appender records the formatted message, thread context data as JSON, the
data of a `MapMessage` or `StructuredDataMessage` as a JSON array of
`{"key":…,"value":…}` pairs, marker names with their parent markers as a JSON
array, and the stack trace of any throwable.

### java.util.logging

In `logging.properties`, set the root logger (`.level`) and the JFR handler
to `FINE`, JUL's debug level. Set the console and file handlers to `INFO`.

```properties
handlers = java.util.logging.ConsoleHandler, java.util.logging.FileHandler, com.tersesystems.jfr.jul.JulJfrHandler
.level = FINE

java.util.logging.ConsoleHandler.level = INFO
java.util.logging.ConsoleHandler.formatter = java.util.logging.SimpleFormatter

java.util.logging.FileHandler.level = INFO
java.util.logging.FileHandler.pattern = app.log
java.util.logging.FileHandler.append = true
java.util.logging.FileHandler.formatter = java.util.logging.SimpleFormatter

com.tersesystems.jfr.jul.JulJfrHandler.level = FINE
```

Set both `.level` and `com.tersesystems.jfr.jul.JulJfrHandler.level` to
`FINEST` to record `FINER` and `FINEST` as well. JFR preserves the original
JUL level names.

Point the JVM at the file and put the handler's jar on the classpath:

```sh
java -Djava.util.logging.config.file=logging.properties -cp app.jar:jul-all.jar Main
```

The handler honours the standard `level`, `filter` and
`formatter` properties; the formatter is only consulted for message templating.
There is no `encoding` property because the handler writes structured events
rather than bytes. An invalid value leaves the setting at its default and is
reported through the handler's `ErrorManager`.

### OpenTelemetry

There is no agent or autoconfiguration: the application registers the processor
on its own.

```java
import com.tersesystems.jfr.otel.JfrLogRecordProcessor;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;

SdkLoggerProvider loggerProvider =
    SdkLoggerProvider.builder()
        .addLogRecordProcessor(JfrLogRecordProcessor.create())
        .build();
OpenTelemetrySdk openTelemetry =
    OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider).build();
```

Or configured through the builder:

```java
import com.tersesystems.jfr.otel.JfrLogRecordProcessor;

JfrLogRecordProcessor processor =
    JfrLogRecordProcessor.builder()
        .build();
```

For logs bridged from Logback, add OpenTelemetry's
`opentelemetry-logback-appender-1.0` dependency. In the [Logback example](#logback),
replace the `JFR` appender declaration with OpenTelemetry's appender.

```xml
<appender name="JFR"
          class="io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender"/>
```

Call `OpenTelemetryAppender.install(openTelemetry)` after building the SDK
to connect the bridge to the JFR processor. The Logback root level controls
which events reach the bridge. The console and file filters still keep those
outputs at `INFO` and above.

If the application emits records directly through the OpenTelemetry Logs API,
emit them with `Severity.DEBUG` or `Severity.TRACE`. The JFR processor records
all severities it receives. If you also export logs from the same SDK, apply the
`INFO` minimum on that export path so the JFR processor can still receive
`DEBUG` and `TRACE`.

## Reading the Events

Reading events can be done using Java Mission Control, or can be done with a
variety of tools.

### Reading Events From Command Line

```sh
jfr print --events com.tersesystems.jfr.logging.JfrLogEvent recording.jfr
```

Use `com.tersesystems.jfr.logging.JfrLogEvent` in custom `.jfc` files and event
filters for new recordings. The adapters write only while the event is enabled.

### Reading events from inside JVM

Pass `LogfmtLogEventFormatter` to `LogEventReader.read` for a compact view. It
writes one line per event with metadata and the message, escaping quotes and
newlines in values.

```java
import com.tersesystems.jfr.stream.LogEventReader;
import com.tersesystems.jfr.text.LogfmtLogEventFormatter;
import java.nio.file.Path;

var recording = Path.of("recording.jfr");
try (var lines = LogEventReader.read(recording, new LogfmtLogEventFormatter())) {
  lines.forEach(System.out::println);
}
```

Use the reader without a formatter to pull structured `LogEvent` records from a
finished recording:

```java
import com.tersesystems.jfr.stream.LogEventReader;
import java.nio.file.Path;

try (var events = LogEventReader.read(Path.of("recording.jfr"))) {
  events.forEach(event -> System.out.println(event.message()));
}
```

### Convert a recording to a log file

Use `LogEventWriter` to export log events from a finished JFR recording as
logfmt. It returns the number of events written. Save this example as
`ExportJfrLogs.java`:

```java
import com.tersesystems.jfr.io.LogEventWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ExportJfrLogs {
  public static void main(String[] args) throws IOException {
    Path recording = Path.of(args[0]);
    Path logFile = Path.of(args[1]);
    long eventsWritten;
    try (var out = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8)) {
      eventsWritten = LogEventWriter.write(recording, out);
    }
    System.out.printf("Wrote %d log events to %s%n", eventsWritten, logFile);
  }
}
```

Build the core JAR, then run the example with Java 21 or later. This creates or
replaces `app.log`. The try-with-resources block flushes and closes the output
writer.

```sh
./gradlew :core:jar
java --class-path core/build/libs/core.jar ExportJfrLogs.java recording.jfr app.log
```
