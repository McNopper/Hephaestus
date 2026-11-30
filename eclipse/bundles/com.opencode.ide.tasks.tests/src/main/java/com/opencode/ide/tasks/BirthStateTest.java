package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * T-269 (the birth-state seam; found in the markdownviewer trial, caught by T-080's review
 * follow-up): the contract promises "born ready (or paused while its basis is open)" (task_create's
 * tool description) and AGENTS.md's states block says "paused = dependency wait: born paused while
 * the basis is open; auto-resumes paused -&gt; ready the moment the basis completes (the pump)" -
 * but {@code basisSatisfied} counted an IN-REVIEW basis satisfied, so T-080 was born {@code ready}
 * on basis T-077 in-review and its claim went straight through.
 *
 * <p>The fix judges birth at the owning layer - {@code create()} only ({@code basisSatisfied:} now
 * {@code terminalStatus(verdictStatus(basis))}): an OPEN basis ({@code ready}, {@code in-progress},
 * {@code in-review}, {@code paused}, or a chain-blocked hop whose remembered verdict is open)
 * births {@code paused}; only a terminal verdict ({@code done} / {@code not-implemented}) births
 * {@code ready}, exactly the completion the pump resumes on. The pre-fix repro run (this class's
 * repro method asserting ready, green) lives in {@code
 * .harness/trash/evidence/T-269-repro-before.txt}; the assertion flipped here after the fix - the
 * T-268 repro-flip pattern.
 */
public class BirthStateTest extends StoreTestHarness {

  /** The child minted WITH its basis at birth - the seam's exact write (TaskStore.create). */
  private Task childOf(String basis) {
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            "downstream work",
            "",
            "task",
            "developer",
            "medium",
            0,
            List.of(),
            List.of(),
            "T",
            null,
            null,
            basis),
        "design");
  }

  private static boolean historyHas(Task t, String action) {
    return t.history != null
        && t.history.stream().anyMatch(h -> h != null && action.equals(h.action()));
  }

  /**
   * AC1's repro, flipped to AC2's enforced birth: the T-080 instance restaged - basis reaches
   * {@code in-review} (engine verdict pending, still OPEN: a review can fail) with its artifact,
   * the child is minted on it. PRE-FIX this asserted ready + a successful claim (the defect,
   * evidenced in T-269-repro-before.txt); POST-FIX the mint parks the child and claim's ready-only
   * door refuses it.
   */
  @Test
  public void anInReviewBasisBirthsPausedNotReady() {
    Task parent = store.create("p", TaskStore.CreateSpec.of("upstream work"));
    store.update("p", parent.id, Map.of("status", "in-review"));
    store.addArtifact("p", parent.id, "doc", "docs/upstream.md", "product", "fixture");

    Task child = childOf(parent.id);

    assertEquals(
        "T-269: in-review is an OPEN basis - born paused, never ready", "paused", child.status);
    assertNull("the dependency wait parks it without an assignee", child.assignee);
    assertNull(
        "claim's ready-only door refuses it too (T-080's claim went through pre-fix)",
        store.claim("p", "developer", null, "worker"));
  }

  /**
   * The open enumeration, one mint per basis verdict (source: AGENTS.md states block "born paused
   * while the basis is open" + task_create's tool description; readiness's WAIT_UPSTREAM reads the
   * same set as "not done yet" - StageReadiness.ofBasis). Every non-terminal verdict pauses the
   * child, whichever door it sits behind.
   */
  @Test
  public void everyOpenBasisVerdictBirthsPaused() {
    for (String status : new String[] {"ready", "in-progress", "in-review", "paused"}) {
      Task parent = store.create("p", TaskStore.CreateSpec.of("open parent " + status));
      if (!"ready".equals(status)) {
        store.update("p", parent.id, Map.of("status", status));
      }
      assertEquals(
          "an open basis (status " + status + ") births paused",
          "paused",
          childOf(parent.id).status);
    }
    // the blocked STATE: entered through the blocked flag, its verdict waits in resume_to
    Task blockedParent = store.create("p", TaskStore.CreateSpec.of("open parent blocked"));
    store.update("p", blockedParent.id, Map.of("blocked", true, "blocker", "why"));
    assertEquals(
        "a chain-open (blocked, verdict ready) basis births paused",
        "paused",
        childOf(blockedParent.id).status);
  }

  /** The other half of both births: a terminal VERDICT completes the basis - ready, both doors. */
  @Test
  public void aTerminalVerdictBasisBirthsReadyThroughBothDoneStates() {
    Task doneParent = store.create("p", TaskStore.CreateSpec.of("done parent"));
    store.update("p", doneParent.id, Map.of("status", "done"));
    assertEquals("done basis births ready", "ready", childOf(doneParent.id).status);

    Task notImplementedParent = store.create("p", TaskStore.CreateSpec.of("dropped parent"));
    store.update("p", notImplementedParent.id, Map.of("status", "not-implemented"));
    assertEquals(
        "not-implemented (a DONE state) basis births ready",
        "ready",
        childOf(notImplementedParent.id).status);
  }

  /**
   * The verdict read, not the raw status (T-225's rule applied to birth): a chain-blocked hop whose
   * verdict ALREADY completed (status {@code blocked}, {@code resume_to: done}) must birth a ready
   * child - a paused birth there would wait for a pump fire that happened before the child existed
   * (the pump runs on the completion write; clearBlocked does not pump). The child stays
   * claim-gated on the blocked basis (readiness WAIT_UPSTREAM), then through U-081's artifact gate
   * after the chain clears - no new claim hole opens.
   */
  @Test
  public void aChainBlockedBasisWhoseVerdictAlreadyCompletedBirthsReady() {
    Task req = store.create("p", TaskStore.CreateSpec.of("upstream work"));
    store.update("p", req.id, Map.of("status", "done"));
    Task mid =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "middle work",
                "",
                "task",
                "architect",
                "medium",
                0,
                List.of(),
                List.of(),
                "T",
                null,
                null,
                req.id),
            "system");
    Task leaf =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "leaf work",
                "",
                "task",
                "tester",
                "medium",
                0,
                List.of(),
                List.of(),
                "T",
                null,
                null,
                mid.id),
            "implementation");
    assertEquals("mid is born ready on its terminal basis", "ready", mid.status);
    store.update("p", leaf.id, Map.of("status", "ready")); // the sanctioned resume out of paused
    store.setBlocked("p", leaf.id, "missing information", "tester");

    // the chain walk re-opened the DONE requirement: status blocked, verdict waits in resume_to
    Task hop = store.get("p", req.id);
    assertEquals("blocked", hop.status);
    assertEquals("done", hop.resumeTo);

    Task child = childOf(req.id);
    assertEquals(
        "the verdict already completed - born ready, never a paused child the pump can no"
            + " longer resume",
        "ready",
        child.status);
    assertEquals(
        "still claim-gated: the blocked basis reads WAIT_UPSTREAM",
        StageReadiness.Kind.WAIT_UPSTREAM,
        kindOf(child.id));

    store.clearBlocked("p", leaf.id, "tester");
    assertEquals(
        "done but un-artifacted: the surviving S1/U-081 split still gates the claim",
        StageReadiness.Kind.WAIT_UPSTREAM,
        kindOf(child.id));
    store.addArtifact("p", req.id, "doc", "docs/upstream.md", "product", "fixture");
    assertEquals(StageReadiness.Kind.READY, kindOf(child.id));
    Task claimed = store.claim("p", "developer", null, "worker");
    assertNotNull("the artifact opens the gate", claimed);
    assertEquals(child.id, claimed.id);
  }

  /**
   * T-268 coordination (the sibling seam): a child born paused through THIS fix leaves only the way
   * T-268's guard allows - claim's ready-only door refuses it, a bare update refuses with the
   * resume-path message, and the pump's paused -&gt; ready (on the basis's completion) releases it
   * - readiness then marks the changed-basis row STALE (H6's sanctioned marking for a basis that
   * changed after the ticket's history started) and the ticker's step-4b targeted claim dispatches
   * it. The birth fix created no exit T-268's guard forbids.
   */
  @Test
  public void theBornPausedChildOnlyLeavesThroughTheResumePathAndThePump() {
    Task parent = store.create("p", TaskStore.CreateSpec.of("upstream work"));
    store.update("p", parent.id, Map.of("status", "in-review"));
    store.addArtifact("p", parent.id, "doc", "docs/upstream.md", "product", "fixture");
    Task child = childOf(parent.id);
    assertEquals("paused", child.status);

    assertNull("claim door 2 (candidate filter): paused never enters", claimOrNull());

    TaskStore.Invalid refused =
        assertThrows(
            TaskStore.Invalid.class,
            () ->
                store.update("p", child.id, Map.of("status", "in-progress", "assignee", "worker")));
    assertTrue(
        "the T-268 guard's refusal names the resume path: " + refused.getMessage(),
        refused.getMessage().contains("only the resume path moves it"));
    assertEquals("the refusal leaves it parked", "paused", store.get("p", child.id).status);

    // the sanctioned mover: the basis completes -> pump resumes paused -> ready
    store.update("p", parent.id, Map.of("status", "done"));
    Task resumed = store.get("p", child.id);
    assertEquals("ready", resumed.status);
    assertTrue(
        "the pump records 'resumed: basis " + parent.id + " completed'",
        historyHas(resumed, "resumed: basis " + parent.id + " completed"));

    // the basis changed since the child's birth, so readiness marks the row (H6: STALE/inputs-
    // changed is readiness's sanctioned marking) and the claim's S1 gate skips STALE - the
    // ticker's step-4b targeted claim (status + assignee in one task_update, contracts.md
    // 'What a claim filters') is the sanctioned mover for it, and T-268's guard does not bar a
    // READY ticket
    assertEquals(StageReadiness.Kind.STALE, kindOf(child.id));
    assertNull("S1 gate: a blind role-claim never scoops a STALE row", claimOrNull());
    Task targeted =
        store.update(
            "p", child.id, Map.of("status", "in-progress", "assignee", "ticker-v:" + child.id));
    assertEquals("the step-4b targeted claim takes it", "in-progress", targeted.status);
    assertEquals("ticker-v:" + child.id, targeted.assignee);
  }

  private Task claimOrNull() {
    return store.claim("p", "developer", null, "worker");
  }

  /** The production readiness row's kind for one ticket (the ticker's step-1 scan). */
  private StageReadiness.Kind kindOf(String id) {
    for (Map<String, Object> row : store.readiness("p")) {
      if (id.equals(row.get("id"))) {
        return StageReadiness.Kind.valueOf((String) row.get("kind"));
      }
    }
    throw new AssertionError("no readiness row for " + id);
  }
}
