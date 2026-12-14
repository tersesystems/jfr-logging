package com.tersesystems.jfr.demo;

import com.tersesystems.jfr.stream.LogEventReader;
import com.tersesystems.jfr.stream.LogEventStreamer;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import javax.swing.SwingUtilities;
import jdk.jfr.Recording;

/** Runs a Swing demo whose log pane displays events from its own live JFR recording. */
public final class DemoApplication {

  private DemoApplication() {}

  public static void main(String[] args) {
    try {
      runDesktop();
    } catch (Exception ex) {
      System.err.println("JFR log demo failed:");
      ex.printStackTrace(System.err);
      System.exit(1);
    }
  }

  private static void runDesktop() throws Exception {
    LogFrame[] window = new LogFrame[1];
    SwingUtilities.invokeAndWait(() -> window[0] = new LogFrame());
    LogFrame frame = window[0];
    CountDownLatch closing = new CountDownLatch(1);
    try {
      // Keep a bounded history separately from the live stream, which can discard consumed chunks.
      // Close in reverse order: finish exports and workload before closing either recording.
      try (var history = new Recording();
          var streamer =
              LogEventStreamer.record(
                  new SwingLogWriter(frame::appendLog), new DemoLogFormatter());
          var workload =
              new Workload(
                  count -> SwingUtilities.invokeLater(() -> frame.setIterations(count)),
                  () -> SwingUtilities.invokeLater(frame::exceptionFinished));
          var exports = Executors.newSingleThreadExecutor()) {
        history.enable(LogEventReader.LOG_EVENT_TYPE).withoutThreshold();
        history.setMaxAge(Duration.ofMinutes(10));
        history.setMaxSize(16 * 1024 * 1024L);
        history.start();
        workload.resume();
        SwingUtilities.invokeAndWait(
            () -> {
              frame.bind(
                  closing::countDown,
                  workload::pause,
                  workload::resume,
                  workload::triggerFailure,
                  destination ->
                      exports.execute(
                          () -> {
                            try {
                              history.dump(destination);
                              SwingUtilities.invokeLater(
                                  () -> frame.dumpFinished(destination, null));
                            } catch (IOException | RuntimeException ex) {
                              ex.printStackTrace(System.err);
                              SwingUtilities.invokeLater(() -> frame.dumpFinished(destination, ex));
                            }
                          }));
              frame.show();
            });
        closing.await();
      }
    } finally {
      SwingUtilities.invokeAndWait(frame::dispose);
    }
  }
}
