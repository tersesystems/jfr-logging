package com.tersesystems.jfr.otel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** Reads jfr-logging events back from recording files. */
final class Recordings {

  private Recordings() {}

  /** Runs {@code body} under a recording and dumps that recording into {@code dir/name}. */
  static Path record(Path dir, String name, Consumer<Recording> body) throws IOException {
    Path file = dir.resolve(name);
    try (Recording recording = new Recording()) {
      recording.start();
      body.accept(recording);
      recording.stop();
      recording.dump(file);
    }
    return file;
  }

  static RecordedEvent findOnly(Path jfrFile, String eventTypeName) throws IOException {
    List<RecordedEvent> events = findAll(jfrFile, eventTypeName);
    assertEquals(1, events.size(), "expected exactly one " + eventTypeName);
    return events.get(0);
  }

  static List<RecordedEvent> findAll(Path jfrFile, String eventTypeName) throws IOException {
    List<RecordedEvent> result = new ArrayList<>();
    try (RecordingFile rf = new RecordingFile(jfrFile)) {
      while (rf.hasMoreEvents()) {
        RecordedEvent e = rf.readEvent();
        if (eventTypeName.equals(e.getEventType().getName())) {
          result.add(e);
        }
      }
    }
    return result;
  }
}
