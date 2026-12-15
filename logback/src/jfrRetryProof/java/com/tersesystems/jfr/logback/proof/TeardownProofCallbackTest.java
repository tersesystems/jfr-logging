package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Exercises the teardown callback path: the test body passes, then {@code @AfterEach} fails the
 * first invocation, and the retried invocation passes. Teardown failures must be captured as failed
 * invocations like any other failure.
 */
class TeardownProofCallbackTest {

  @Test
  void passesWhenTeardownSucceeds() {}

  @AfterEach
  void failOnceInTeardown() throws IOException {
    ProofFixtures.failOnce(
        "teardown-callback", "intentional teardown failure on the first attempt");
  }
}
