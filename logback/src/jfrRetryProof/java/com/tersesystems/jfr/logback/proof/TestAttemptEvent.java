package com.tersesystems.jfr.logback.proof;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * One execution attempt of a proof test, written to the same recording as the log events. The event
 * begins in {@code executionStarted} and commits in {@code executionFinished}, so its interval
 * covers the test's setup, body and teardown.
 */
@Name("com.tersesystems.jfr.logback.proof.TestAttemptEvent")
@Label("Test Attempt")
@Category({"jfr-logging", "proof"})
@Description("A single execution attempt of a JFR retry proof test, keyed by its JUnit unique ID")
@StackTrace(false)
public class TestAttemptEvent extends Event {

  @Label("Unique ID")
  @Description("JUnit unique ID of the test invocation")
  public String uniqueId;

  @Label("Attempt")
  @Description("One-based ordinal of this invocation of the test, counted across retries")
  public int attempt;

  @Label("Outcome")
  @Description("JUnit Platform execution result status: SUCCESSFUL, FAILED or ABORTED")
  public String outcome;
}
