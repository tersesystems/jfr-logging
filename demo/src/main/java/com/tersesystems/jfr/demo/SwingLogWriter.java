package com.tersesystems.jfr.demo;

import java.io.Writer;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Collects the text fragments the streamer writes and hands the whole batch to a sink when JFR
 * flushes its delivery, which happens about once a second. The sink runs on the Swing event
 * dispatch thread, so the log pane is only ever touched there.
 */
final class SwingLogWriter extends Writer {

  private final Consumer<String> batchSink;
  private final StringBuilder pending = new StringBuilder();

  SwingLogWriter(Consumer<String> batchSink) {
    this.batchSink = batchSink;
  }

  @Override
  public void write(String text) {
    synchronized (lock) {
      pending.append(text);
    }
  }

  @Override
  public void write(char[] buffer, int offset, int length) {
    synchronized (lock) {
      pending.append(buffer, offset, length);
    }
  }

  /** Publishes the fragments accumulated since the last JFR delivery as one EDT update. */
  @Override
  public void flush() {
    String batch;
    synchronized (lock) {
      if (pending.length() == 0) {
        return;
      }
      batch = pending.toString();
      pending.setLength(0);
    }
    SwingUtilities.invokeLater(() -> batchSink.accept(batch));
  }

  @Override
  public void close() {
    flush();
  }
}
