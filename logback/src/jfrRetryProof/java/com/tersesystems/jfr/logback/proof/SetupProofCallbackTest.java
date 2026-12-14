package com.tersesystems.jfr.logback.proof;

import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Exercises the setup callback path: the {@code @BeforeEach} hook fails the first invocation, and
 * the retried invocation passes. The listener must record both invocations as attempt events and
 * dump the failed one.
 */
class SetupProofCallbackTest {

  @BeforeEach
  void failOnceInSetup() throws IOException {
    ProofFixtures.failOnce("setup-callback", "intentional setup failure on the first attempt");
  }

  @Test
  void passesWhenSetupSucceeds() {}
}
