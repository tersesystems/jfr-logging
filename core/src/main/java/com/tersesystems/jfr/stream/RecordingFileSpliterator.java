package com.tersesystems.jfr.stream;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Spliterator;
import java.util.function.Consumer;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Reads a recording file forwards, one event at a time. The event count is not known before
 * reading, and the file stays open until {@link #close()}.
 */
final class RecordingFileSpliterator implements Spliterator<RecordedEvent>, AutoCloseable {

  private final RecordingFile file;

  public RecordingFileSpliterator(RecordingFile recordingFile) {
    file = recordingFile;
  }

  @Override
  public boolean tryAdvance(Consumer<? super RecordedEvent> action) {
    if (!file.hasMoreEvents()) {
      return false;
    }
    try {
      action.accept(file.readEvent());
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
    return true;
  }

  /** A recording can only be read forwards, so the work cannot be split. */
  @Override
  public Spliterator<RecordedEvent> trySplit() {
    return null;
  }

  @Override
  public long estimateSize() {
    return Long.MAX_VALUE;
  }

  @Override
  public int characteristics() {
    return ORDERED | NONNULL;
  }

  @Override
  public void close() {
    try {
      file.close();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }
}
