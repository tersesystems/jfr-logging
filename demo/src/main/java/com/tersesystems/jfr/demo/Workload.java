package com.tersesystems.jfr.demo;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.zip.CRC32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Generates, sorts, and checksums a deterministic batch about once a second. */
final class Workload implements AutoCloseable {

  private static final Logger logger = LoggerFactory.getLogger(Workload.class);
  private static final int BATCH_SIZE = 2048;

  private final ScheduledThreadPoolExecutor executor =
      new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "demo-workload"));
  private final LongConsumer onIteration;
  private final Runnable onExceptionFinished;
  private ScheduledFuture<?> periodic;
  private long iterations; // Worker thread only.

  Workload(LongConsumer onIteration, Runnable onExceptionFinished) {
    this.onIteration = onIteration;
    this.onExceptionFinished = onExceptionFinished;
    executor.setRemoveOnCancelPolicy(true);
  }

  void pause() {
    periodic.cancel(false);
  }

  void resume() {
    periodic = executor.scheduleWithFixedDelay(this::runOnce, 0, 1, TimeUnit.SECONDS);
  }

  // The UI disables the button until this task completes, leaving at most one request pending.
  void triggerFailure() {
    executor.execute(
        () -> {
          try {
            checkAscending(new int[] {2, 1});
          } catch (IllegalStateException ex) {
            logger.error("Caught a deliberate exception while checking an unsorted batch", ex);
          } finally {
            onExceptionFinished.run();
          }
        });
  }

  @Override
  public void close() {
    // Shutdown cancels periodic scheduling but lets a running iteration and queued exception
    // finish.
    executor.close();
  }

  private void runOnce() {
    long iteration = ++iterations;
    try {
      logger.trace("#{} generating a batch of {} values", iteration, BATCH_SIZE);
      int[] batch = new SplittableRandom(iteration).ints(BATCH_SIZE).toArray();
      Arrays.sort(batch);
      logger.trace("#{} smallest value is {}", iteration, batch[0]);
      logger.debug("#{} sorted {} values", iteration, BATCH_SIZE);
      logger.info("#{} checksum {}", iteration, checksum(batch));
    } catch (RuntimeException ex) {
      logger.error("#{} workload operation failed unexpectedly", iteration, ex);
    }
    onIteration.accept(iteration);
  }

  private static long checksum(int[] batch) {
    ByteBuffer bytes = ByteBuffer.allocate(batch.length * Integer.BYTES);
    bytes.asIntBuffer().put(batch);
    CRC32 crc = new CRC32();
    crc.update(bytes);
    return crc.getValue();
  }

  private static void checkAscending(int[] batch) {
    for (int index = 1; index < batch.length; index++) {
      if (batch[index - 1] > batch[index]) {
        throw new IllegalStateException(
            "Deliberate demo failure: batch is not sorted at index " + index);
      }
    }
  }
}
