package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The single fail-then-pass fixture: logs a unique DEBUG sentinel in setup, fails its first
 * invocation, and succeeds on the retry. This is the only test in {@code :logback:jfrRetryProof},
 * so a green run has exactly one failed invocation, one successful retry, and one dumped recording.
 */
class RetryProofFailOnceTest {

  @BeforeEach
  void logSentinel() {
    ProofFixtures.logDebugSentinel(RetryProofFailOnceTest.class);
  }

  @Test
  void failsOnceThenSucceeds() throws IOException {
    System.out.println(ProofFixtures.STDOUT_CHECK_LINE);
    ProofFixtures.failOnce("fail-once-main", "intentional proof failure on the first attempt");
  }
}
