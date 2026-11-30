package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * T-268 (the paused-transition seam; found by the markdownviewer trial, caught by review of T-064):
 * AGENTS.md's states block says paused is the dependency wait that is "never claimed directly -
 * only the resume path moves it (the pump's paused -> ready auto-resume)". Before the fix, a bare
 * task_update on a paused ticket was ACCEPTED straight into work (AC1's repro - the run that proved
 * it lives in {@code .harness/trash/evidence/T-268-repro-before.txt}); this class pins the enforced
 * refusal, the resume transition that stays open, the pump, and both of task_claim's doors.
 */
public class PausedExitGuardTest extends StoreTestHarness {

  private Task bornPaused(String title) {
    Task basis = store.create("p", TaskStore.CreateSpec.of(title + " basis"));
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            title,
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
            basis.id));
  }

  /**
   * AC1's repro, flipped to AC2's enforced refusal: a ticket born paused while its basis is open
   * (TaskStore.create 305-306: {@code if (spec.basis() != null && !basisSatisfied(...)) t.status =
   * "paused";}), hit with the exact observed bypass {@code update({status: in-progress, assignee:
   * ...})}. PRE-FIX this fell through update()'s bare-status branch (T-225's terminal guard passes
   * - paused is not terminal - straight to {@code t.status = requestedStatus;}) and was ACCEPTED
   * with the assignee set. POST-FIX the paused verdict refuses with a message naming the resume
   * path, and nothing moves.
   */
  @Test
  public void bareUpdateRefusesToTakeAPausedTicketStraightIntoWork() {
    Task child = bornPaused("child");
    assertEquals(
        "born paused while the basis is open (TaskStore.create 305-306)", "paused", child.status);

    TaskStore.Invalid refused =
        assertThrows(
            TaskStore.Invalid.class,
            () ->
                store.update("p", child.id, Map.of("status", "in-progress", "assignee", "worker")));

    assertTrue(
        "names the ticket: " + refused.getMessage(), refused.getMessage().contains(child.id));
    assertTrue(
        "names the blocked status: " + refused.getMessage(),
        refused.getMessage().contains("cannot exit paused status to 'in-progress'"));
    assertTrue(
        "names the resume path: " + refused.getMessage(),
        refused.getMessage().contains("only the resume path moves it"));
    assertTrue(
        "names the resume transition: " + refused.getMessage(),
        refused.getMessage().contains("paused -> ready"));
    Task after = store.get("p", child.id);
    assertEquals("the refusal leaves it parked", "paused", after.status);
    assertNull("and the assignee never sneaks in", after.assignee);
  }

  /** The seam closes for the whole family of work exits, in one motion - not just in-progress. */
  @Test
  public void everyOtherWorkExitFromPausedIsRefused() {
    Task child = bornPaused("child");
    for (String target : new String[] {"in-review", "done", "not-implemented"}) {
      TaskStore.Invalid refused =
          assertThrows(
              TaskStore.Invalid.class, () -> store.update("p", child.id, Map.of("status", target)));
      assertTrue(
          "refuses to '" + target + "': " + refused.getMessage(),
          refused.getMessage().contains("only the resume path moves it"));
      assertEquals(
          "'" + target + "' refusal leaves it parked", "paused", store.get("p", child.id).status);
    }
    // paused -> blocked stays refused by the pre-existing U-038/U-067 direct-entry doors
    assertThrows(
        TaskStore.Invalid.class, () -> store.update("p", child.id, Map.of("status", "blocked")));
    assertThrows(
        TaskStore.Invalid.class, () -> store.update("p", child.id, Map.of("blocked", true)));
    assertEquals("still parked after every refusal", "paused", store.get("p", child.id).status);
  }

  /**
   * The door that stays open: the RESUME transition itself. This is the move /goal resume, the pump
   * and an explicit resume all make - pinned by T-225's terminal test and ChainBlockTest as well,
   * so the fix narrows paused's exits to exactly one without breaking them. A no-op paused ->
   * paused rewrite is not an exit and stays legal too.
   */
  @Test
  public void theResumeTransitionStaysLegal() {
    Task child = bornPaused("child");
    assertEquals("ready", store.update("p", child.id, Map.of("status", "ready")).status);
    assertNull("resuming does not assign", store.get("p", child.id).assignee);

    Task parked = bornPaused("parked");
    assertEquals(
        "paused -> paused is a no-op rewrite",
        "paused",
        store.update("p", parked.id, Map.of("status", "paused")).status);
  }

  /**
   * AC2: the sanctioned pump path still works (pinned, not broken) - completing the basis resumes
   * every waiting child paused -> ready automatically (TaskStore.update 744-753; the pump writes
   * the child's status directly inside the same transaction, never through the guarded
   * requestedStatus path).
   */
  @Test
  public void thePumpAutoResumeStillWorks() {
    Task child = bornPaused("child");
    assertEquals("paused", child.status);

    store.update("p", child.basis, Map.of("status", "done"));

    assertEquals(
        "pump: paused -> ready the moment the basis completes (TaskStore.update 744-753)",
        "ready",
        store.get("p", child.id).status);
  }

  /**
   * AC1 PROBE (unchanged by the fix - task_claim needed no code change): both of claim's doors
   * refuse paused. (1) The status parameter itself (TaskStore.claim 1301-1307: "claim status must
   * be one of [ready] ... only ready tickets are claimable"). (2) The candidate filter (claim
   * 1316-1324: {@code want.equals(t.status)}) - a paused ticket never enters the candidate set, so
   * a role-claim over paused work claims the ready alternative (its basis) or returns null.
   */
  @Test
  public void claimRefusesPausedOnBothDoors() {
    TaskStore.Invalid refused =
        assertThrows(
            TaskStore.Invalid.class, () -> store.claim("p", "developer", "paused", "tester"));
    assertTrue(
        refused.getMessage(), refused.getMessage().contains("only ready tickets are claimable"));

    Task child = bornPaused("child");
    Task claimed = store.claim("p", "developer", "ready", "tester");
    assertEquals(
        "only the READY basis is claimable - the paused child is filtered out",
        child.basis,
        claimed.id);
    assertEquals("the paused ticket is untouched", "paused", store.get("p", child.id).status);
    assertNull("and it never gains an assignee", store.get("p", child.id).assignee);
  }

  /**
   * The guard judges the VERDICT, like T-225's terminal guard: a chain-blocked hop whose verdict
   * waits in resume_to (status reads "blocked", resume_to "paused" - ChainBlockTest's paused-hop
   * pin) cannot exit either - neither by a bare status write nor by a blocked-flag retarget (the
   * retarget would move the verdict to the requested status on clear). Both refusals leave the hop
   * exactly as it was.
   */
  @Test
  public void aChainBlockedHopWithAPausedVerdictCannotExitEither() {
    Task child = bornPaused("child");
    Task leaf =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "leaf",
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
                child.id));
    // a leaf can only be blocked out of a claimable state (U-038: paused is never blocked directly)
    store.update("p", leaf.id, Map.of("status", "ready"));
    store.setBlocked("p", leaf.id, "missing information", "tester");

    Task hop = store.get("p", child.id);
    assertEquals("the chain walk re-opened the born-paused hop", "blocked", hop.status);
    assertEquals("its paused verdict waits in resume_to", "paused", hop.resumeTo);

    TaskStore.Invalid bare =
        assertThrows(
            TaskStore.Invalid.class,
            () -> store.update("p", child.id, Map.of("status", "in-progress")));
    assertTrue(
        "verdict-based, not status-based: " + bare.getMessage(),
        bare.getMessage().contains("only the resume path moves it"));

    TaskStore.Invalid retarget =
        assertThrows(
            TaskStore.Invalid.class,
            () -> store.update("p", child.id, Map.of("blocked", true, "status", "in-progress")));
    assertTrue(
        "the blocked-flag door refuses the same exit: " + retarget.getMessage(),
        retarget.getMessage().contains("only the resume path moves it"));

    Task after = store.get("p", child.id);
    assertEquals("still blocked", "blocked", after.status);
    assertEquals("verdict intact after both refusals", "paused", after.resumeTo);
  }
}
