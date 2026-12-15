package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared fixture state for the retry proof: the unique DEBUG sentinel prefix and the atomic
 * fail-once marker. The marker lives under the proof task's state directory so it survives worker
 * restarts between retry rounds, and its creation is independent of any capture success in the
 * listener.
 */
public final class ProofFixtures {

  /** Every DEBUG sentinel starts with this prefix; the console must never show it. */
  public static final String SENTINEL_PREFIX = "jfr-retry-proof-sentinel";

  /** A line the fixture prints to stdout so the verifier knows the console was surfaced. */
  public static final String STDOUT_CHECK_LINE = "jfr-retry-proof stdout check";

  private static final Logger LOGGER =
      LoggerFactory.getLogger("com.tersesystems.jfr.logback.proof.fixture-state");

  private ProofFixtures() {}

  /**
   * Logs the run-unique DEBUG sentinel to the proof package's JFR-only logger. The sentinel goes to
   * JFR on every attempt; the Logback config routes this package's console output nowhere, so it
   * must never appear on stdout.
   */
  public static void logDebugSentinel(Class<?> loggerClass) {
    Logger logger = LoggerFactory.getLogger(loggerClass);
    logger.debug(SENTINEL_PREFIX + "-" + java.util.UUID.randomUUID());
  }

  /**
   * Fails the current invocation exactly once per marker, then succeeds. The marker is created
   * atomically; the first invocation wins the race and throws, every later invocation sees {@link
   * FileAlreadyExistsException} and returns. Marker creation does not depend on the listener, so
   * the fixture fails once even when evidence capture fails.
   */
  public static void failOnce(String markerName, String failureMessage) throws IOException {
    Path markers = Path.of(System.getProperty("jfr.retry.proof.root")).resolve("state/markers");
    // The marker directory belongs to the fixture: create it independently of the
    // listener so the fail-once marker works even when evidence capture could not
    // initialize.
    Files.createDirectories(markers);
    LOGGER.info("proof fixture: consulting fail-once marker {}", markerName);
    try {
      Files.createFile(markers.resolve(markerName + ".marker"));
    } catch (FileAlreadyExistsException alreadyFailedOnce) {
      return;
    }
    throw new AssertionError(failureMessage);
  }
}
