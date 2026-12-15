package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * T-278 (the pump-corner set; T-274's DONE review follow-up): a paused child whose basis ALREADY
 * carries a terminal verdict waits truthfully (T-274's WAIT_UPSTREAM row) but the pump's
 * auto-resume (owner rule 2026-11-20) fires on exactly ONE transition - the basis's completion
 * write. Three corners create or restore paused-with-terminal-basis OUTSIDE that window:
 *
 * <ul>
 *   <li>(a) a manual park ({@code setPaused}) AFTER the basis completed - no completion write ever
 *       comes again, so no pump fire ever sees the parked child;
 *   <li>(b) a chain-block straddling the basis's completion - the pump scans {@code status=paused}
 *       and misses the chain-blocked hop (verdict paused in {@code resume_to}), and {@code
 *       clearBlocked} later restores the paused verdict with no sweep of its own;
 *   <li>(c) a basis re-point onto an already-terminal basis - {@code update(basis=)} validates the
 *       link and re-derives nothing.
 * </ul>
 *
 * <p>DESIGN CALL (AC2, judged against contracts.md's mental model + AGENTS.md's states block): a
 * split verdict. Corners (b)/(c) are ACCIDENTS of transition ordering - nobody chose the paused
 * state against a satisfied wait - so the pump sweep fires on the transitions that create/restore
 * it, making the SAME {@code paused -> ready} move with the SAME {@code resumed: basis <id>
 * completed} marker as the existing pump (T-268's guard stays the only VERB exit; the sweep is the
 * one auto door). Corner (a) is a HUMAN CHOICE made with the basis state visible - U-038's park
 * contract ("resume is a plain status update back to ready") makes it manual-resume BY DESIGN,
 * documented where the states block lives (AGENTS.md + contracts.md); no engine event may silently
 * undo a manual park.
 */
public class PumpCornerTest extends StoreTestHarness {

  /** A staged child minted WITH its basis at birth (the seam's exact write). */
  private Task childOf(String basis, String stage, String role) {
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            "dependent work",
            "",
            "task",
            role,
            "medium",
            0,
            List.of(),
            List.of(),
            "T",
            null,
            null,
            basis),
        stage);
  }

  /**
   * An OPEN upstream that must never enter the developer role-claim's candidate set (role tester):
   * the corner assertions claim with role developer, so only the resumed child can answer.
   */
  private Task openBasisOf(String title) {
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            title, "", "task", "tester", "medium", 0, List.of(), List.of(), "T", null, null, null));
  }

  /**
   * The straddle fixture shared by the two chain-block tests (T-296's CPD extraction of their
   * duplicated setup): a born-paused implementation hop whose leaf chain-blocks - the chain walk
   * re-opens the hop mid-chain (status reads blocked, its paused verdict waits in resume_to).
   * Returns all three fixtures: the upstream basis, the hop, its blocking leaf.
   */
  private Straddle straddledChainBlockHop() {
    Task basis = store.create("p", TaskStore.CreateSpec.of("upstream work"));
    Task child = childOf(basis.id, "implementation", "developer");
    assertEquals("born paused while the basis is open", "paused", child.status);
    Task leaf =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "leaf", "", "task", "tester", "medium", 0, List.of(), List.of(), "T", null, null,
                child.id));
    store.update(
        "p", leaf.id, Map.of("status", "ready")); // the sanctioned resume out of birth-paused
    store.setBlocked("p", leaf.id, "missing information", "tester");
    assertEquals(
        "the chain walk re-opened the born-paused hop", "blocked", store.get("p", child.id).status);
    return new Straddle(basis, child, leaf);
  }

  /** The straddle triple: the upstream basis, the hop, its blocking leaf. */
  private record Straddle(Task basis, Task hop, Task leaf) {}

  /** The pump's resume marker in the ticket's history, or {@code null} when it never fired. */
  private static String resumedMarker(Task t) {
    if (t.history == null) {
      return null;
    }
    for (Task.HistoryEvent e : t.history) {
      if (e != null && e.action() != null && e.action().startsWith("resumed: basis ")) {
        return e.action();
      }
    }
    return null;
  }

  /** How many resume markers the ticket carries - the single-truthful-lift discriminator. */
  private static int markerCount(Task t) {
    int n = 0;
    if (t.history != null) {
      for (Task.HistoryEvent e : t.history) {
        if (e != null && e.action() != null && e.action().startsWith("resumed: basis ")) {
          n++;
        }
      }
    }
    return n;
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

  /**
   * Corner (a) - the manual park after completion. A terminal basis births ready (T-269), the owner
   * parks the ticket (U-038), and NOTHING auto-resumes it afterwards: the pump only fires on a
   * basis completion write, and this basis is already past it. CURRENT behavior, kept BY DESIGN
   * (AC2's option (iii) for this corner): the park stands, the row reads WAIT_UPSTREAM, claim
   * refuses, and only the owner's explicit resume (exactly the T-268 move) lifts it. Pre- and
   * post-fix identical - this pin is the anti-flicker guard: no engine event may silently undo a
   * manual park.
   */
  @Test
  public void manualParkAfterBasisCompletionIsAManualResumeByDesign() {
    Task basis = store.create("p", TaskStore.CreateSpec.of("upstream work"));
    store.update("p", basis.id, Map.of("status", "done"));
    Task child = childOf(basis.id, "design", "developer");
    assertEquals("a terminal basis births ready (T-269)", "ready", child.status);

    store.setPaused("p", child.id, "maintenance", "owner");

    Task parked = store.get("p", child.id);
    assertEquals(
        "corner (a): the park stands - no pump fire ever re-fires for an old completion",
        "paused",
        parked.status);
    assertNull(
        "no resumed marker: the engine never overrides a manual park", resumedMarker(parked));
    assertEquals(
        "the T-274 row: paused reads WAIT_UPSTREAM whatever the basis state",
        StageReadiness.Kind.WAIT_UPSTREAM,
        kindOf(child.id));
    assertNull("claim's ready-only filter refuses parked work (AC1)", claimOrNull());

    assertEquals(
        "the lift is the OWNER's explicit resume - exactly the T-268 move",
        "ready",
        store.update("p", child.id, Map.of("status", "ready")).status);
  }

  /**
   * Corner (b) - the chain-block straddle. The basis completes WHILE the child sits chain-blocked
   * (verdict paused in {@code resume_to}): the pump's completion sweep scans {@code status=paused}
   * and misses the blocked hop; {@code clearBlocked} then restores the paused verdict with no sweep
   * of its own. PRE-FIX form (AC1): asserts the stall. POST-FIX flip: the sweep fires at the clear
   * - the restored paused child of a terminal basis lifts with the pump's marker. The row then
   * reads STALE, the SANCTIONED shape for a pump-resumed child (the basis's structured inputs
   * landed after the child's birth stamp; D-003/ranBefore - T-269's observation): the S1 gate
   * refuses the blind role-claim and the ticker's step-4b targeted claim is the mover.
   */
  @Test
  public void chainBlockStraddlingTheBasisCompletionResumesAtTheClear() {
    Straddle straddle = straddledChainBlockHop();
    Task basis = straddle.basis();
    Task child = straddle.hop();
    Task leaf = straddle.leaf();
    assertEquals(
        "its paused verdict waits in resume_to", "paused", store.get("p", child.id).resumeTo);

    store.clearBlocked("p", basis.id, "tester"); // the basis hop leaves the chain first
    store.update(
        "p", basis.id, Map.of("status", "done")); // the completion WHILE the child is blocked
    store.addArtifact("p", basis.id, "doc", "docs/upstream.md", "product", "fixture");

    assertEquals(
        "no auto-move while chain-blocked: the pump scans status=paused and misses the"
            + " blocked hop (pre- and post-fix identical - the chain owns the state)",
        "blocked",
        store.get("p", child.id).status);
    assertEquals("paused", store.get("p", child.id).resumeTo);

    store.clearBlocked("p", leaf.id, "tester"); // the clear that restores the paused verdict

    Task after = store.get("p", child.id);
    assertEquals(
        "corner (b): the clear fires the sweep - the restored paused child of a terminal"
            + " basis lifts",
        "ready",
        after.status);
    assertEquals(
        "the pump's one marker, fired at the clear",
        "resumed: basis " + basis.id + " completed",
        resumedMarker(after));
    assertEquals(
        "the basis's structured inputs (done + artifact) landed after the child's birth stamp"
            + " - STALE is the sanctioned row for a pump-resumed child (T-269's observation:"
            + " ranBefore counts history beyond birth; dispatch flows through step-4b)",
        StageReadiness.Kind.STALE,
        kindOf(child.id));
    assertNull("the S1 gate: a blind role-claim never scoops a STALE row", claimOrNull());
    Task targeted =
        store.update(
            "p", child.id, Map.of("status", "in-progress", "assignee", "ticker-v:" + child.id));
    assertEquals(
        "the ticker's step-4b targeted claim (status + assignee in one update) is the mover",
        "in-progress",
        targeted.status);
    assertEquals("ticker-v:" + child.id, targeted.assignee);
  }

  /**
   * Corner (c) - the basis re-point onto an already-terminal basis. {@code update(basis=)}
   * validates the link and re-derives nothing (no birth re-read, no pump sweep): a paused child
   * re-pointed at a done basis waits for a completion that already happened. The sweep keys on the
   * TARGET's verdict: a re-point at an OPEN basis keeps the wait (pre- and post-fix identical - the
   * anti-goal pin); a re-point at a TERMINAL basis satisfies it. PRE-FIX form (AC1): asserts the
   * stall on the terminal target. POST-FIX flip: resumed with the pump's marker, READY row (the
   * re-point write bumps the child's inputs stamp past the basis's - D-003: basis/role/status
   * writes ARE input writes), blind claim takes it. The open upstreams carry role tester so only
   * the resumed developer child can answer the blind role-claim.
   */
  @Test
  public void basisRepointToATerminalBasisResumes() {
    Task openBasis = openBasisOf("still open");
    Task child = childOf(openBasis.id, "design", "developer");
    assertEquals("born paused while the basis is open", "paused", child.status);

    Task otherOpenBasis = openBasisOf("also open");
    Task doneBasis = store.create("p", TaskStore.CreateSpec.of("already done"));
    store.update("p", doneBasis.id, Map.of("status", "done"));
    store.addArtifact("p", doneBasis.id, "doc", "docs/done.md", "product", "fixture");

    // the anti-goal pin: a re-point at an OPEN target is a real wait - nothing may move
    store.update("p", child.id, Map.of("basis", otherOpenBasis.id));
    assertEquals(
        "re-point at an open basis keeps the dependency wait (pre- and post-fix identical)",
        "paused",
        store.get("p", child.id).status);
    assertNull(
        "no marker: the sweep keys on the TARGET's terminal verdict, not the re-point event",
        resumedMarker(store.get("p", child.id)));

    // the corner: re-point at the TERMINAL target
    store.update("p", child.id, Map.of("basis", doneBasis.id));

    Task after = store.get("p", child.id);
    assertEquals(
        "corner (c): the re-point fires the sweep - a paused child of a terminal basis lifts",
        "ready",
        after.status);
    assertEquals(
        "the pump's one marker, fired at the re-point",
        "resumed: basis " + doneBasis.id + " completed",
        resumedMarker(after));
    assertEquals(
        "the re-point write bumped the child's inputs stamp past the basis's - READY, not STALE",
        StageReadiness.Kind.READY,
        kindOf(child.id));
    Task claimed = claimOrNull();
    assertEquals("the blind role-claim takes the resumed child", child.id, claimed.id);
  }

  /**
   * Corners (b)x(c) composed - the chain-ownership rule at the sweep: a CHAIN-BLOCKED
   * paused-verdict hop re-pointed at a terminal basis is never swept mid-block (the chain owns the
   * state; the overlay writes that could confuse the status read are refused at their doors -
   * setPaused and update, see {@link #aPausedStatusOverlaidOnABlockedHopLiftsOnlyAtTheClear}); the
   * lift waits for the clear that restores the verdict, and fires then. The re-point write bumps
   * the hop's inputs stamp past the target's (D-003: basis is an input write), so the post-clear
   * row reads READY and the blind role-claim takes it.
   */
  @Test
  public void repointOfAChainBlockedHopWaitsForItsClear() {
    Task openBasis = openBasisOf("still open");
    Task child = childOf(openBasis.id, "design", "developer");
    assertEquals("born paused while the basis is open", "paused", child.status);
    Task leaf =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "leaf", "", "task", "tester", "medium", 0, List.of(), List.of(), "T", null, null,
                child.id));
    store.update(
        "p", leaf.id, Map.of("status", "ready")); // the sanctioned resume out of birth-paused
    store.setBlocked("p", leaf.id, "missing information", "tester");
    assertEquals("blocked", store.get("p", child.id).status);
    assertEquals("paused", store.get("p", child.id).resumeTo);

    Task doneBasis = openBasisOf("done target");
    store.update("p", doneBasis.id, Map.of("status", "done"));
    store.addArtifact("p", doneBasis.id, "doc", "docs/done.md", "product", "fixture");

    // corner (c)'s door, mid-block: the re-point APPLIES, the sweep refuses (the guard)
    store.update("p", child.id, Map.of("basis", doneBasis.id));
    assertEquals(
        "a chain-blocked paused-verdict hop is never swept mid-block: the chain owns the state",
        "blocked",
        store.get("p", child.id).status);
    assertEquals("paused", store.get("p", child.id).resumeTo);
    assertNull(
        "no marker mid-block: the lift waits for the clear that restores the verdict",
        resumedMarker(store.get("p", child.id)));
    assertEquals(
        "the chain block outranks everything in the row (read first)",
        StageReadiness.Kind.BLOCKED,
        kindOf(child.id));

    // the clear restores the re-pointed hop - and the sweep fires with the target it now has
    store.clearBlocked("p", leaf.id, "tester");
    Task after = store.get("p", child.id);
    assertEquals(
        "the restoring clear sweeps the re-pointed hop against its NEW terminal basis",
        "ready",
        after.status);
    assertEquals(
        "the pump's one marker, fired at the clear",
        "resumed: basis " + doneBasis.id + " completed",
        resumedMarker(after));
    assertEquals(
        "the re-point bumped the hop's inputs stamp past the target's - READY, not STALE",
        StageReadiness.Kind.READY,
        kindOf(child.id));
    assertEquals("the blind role-claim takes the resumed hop", child.id, claimOrNull().id);
  }

  /**
   * The corrupted state, closed at its owning doors (T-278 rework - the reviewer's refutation of
   * the teeth-4 "dead code" removal): a chain-blocked hop's STATUS can be OVERLAID with {@code
   * paused} - {@code setPaused} refuses only a TERMINAL verdict (the hop's verdict reads {@code
   * resume_to}), and T-268's no-op rewrite door ({@code update(status=paused)}) reaches the same
   * state - so a paused status over a pending chain is REACHABLE, and with the sweep's {@code
   * isBlocked()} check removed BOTH new surfaces lifted such a hop MID-BLOCK (the red-first run of
   * this pin proved it live: the overlay ripped the hop out of the blocked state outright - {@code
   * isBlocked()} is status-derived, so the status read alone cannot see chain ownership). THE PIN:
   * on a straddled hop BOTH overlay doors refuse (the pending {@code [chain: <origin>]} marker is
   * the tell; a plain blocked ticket stays parkable - the U-038 shutdown flow, pinned by
   * PauseResumeTest); the hop then stays blocked through the basis's completion and a terminal
   * re-point (no marker, no lift mid-block - the chain owns the state), and the clear produces
   * exactly ONE truthful lift (one marker, resumed to ready). The restored {@code isBlocked()}
   * check is the rule's expression at the sweep; the doors are its enforcement.
   */
  @Test
  public void aPausedStatusOverlaidOnABlockedHopLiftsOnlyAtTheClear() {
    Straddle straddle = straddledChainBlockHop();
    Task basis = straddle.basis();
    Task child = straddle.hop();
    Task leaf = straddle.leaf();
    assertEquals("paused", store.get("p", child.id).resumeTo);

    // the OVERLAY doors (the reviewer's construct), refused at the owning layer since the
    // rework: without the pending-chain guards the park wrote status=paused OVER the blocked
    // hop - ripping it out of the blocked state outright - and both sweeps lifted it mid-block
    TaskStore.Invalid parkRefused =
        assertThrows(
            TaskStore.Invalid.class,
            () -> store.setPaused("p", child.id, "re-park while blocked", "owner"));
    assertTrue(
        "setPaused names the pending chain: " + parkRefused.getMessage(),
        parkRefused.getMessage().contains("never parked over its pending chain"));
    TaskStore.Invalid rewriteRefused =
        assertThrows(
            TaskStore.Invalid.class, () -> store.update("p", child.id, Map.of("status", "paused")));
    assertTrue(
        "the no-op-rewrite door refuses the overlay too: " + rewriteRefused.getMessage(),
        rewriteRefused.getMessage().contains("never parked over its pending chain"));
    Task untouched = store.get("p", child.id);
    assertEquals(
        "both overlay doors refused: the hop keeps the chain's state", "blocked", untouched.status);
    assertEquals("paused", untouched.resumeTo);
    assertNull("no marker: nothing lifted, nothing to clobber later", resumedMarker(untouched));

    // the basis leaves the chain and completes - the completion sweep must NOT lift the
    // blocked hop mid-block (the chain owns the state on every sweep surface)
    store.clearBlocked("p", basis.id, "tester");
    store.update("p", basis.id, Map.of("status", "done"));
    store.addArtifact("p", basis.id, "doc", "docs/upstream.md", "product", "fixture");
    Task midBlock = store.get("p", child.id);
    assertEquals(
        "no mid-block lift on the completion write either: the sweep never moves a blocked hop",
        "blocked",
        midBlock.status);
    assertEquals("paused", midBlock.resumeTo);
    assertNull("no marker mid-block", resumedMarker(midBlock));
    assertEquals("zero markers mid-block", 0, markerCount(midBlock));

    // corner (c)'s door on the blocked hop: the re-point APPLIES, the sweep refuses
    Task doneBasis = openBasisOf("done target");
    store.update("p", doneBasis.id, Map.of("status", "done"));
    store.addArtifact("p", doneBasis.id, "doc", "docs/done.md", "product", "fixture");
    store.update("p", child.id, Map.of("basis", doneBasis.id));
    assertEquals(
        "the re-point sweep refuses the blocked hop - no lift mid-block",
        "blocked",
        store.get("p", child.id).status);
    assertNull(
        "no marker mid-block (the re-point surface either)",
        resumedMarker(store.get("p", child.id)));

    // the clear: leaveBlocked restores resume_to (=paused - nothing was lifted to clobber),
    // and the sweep fires ONCE - the single truthful lift
    store.clearBlocked("p", leaf.id, "tester");
    Task after = store.get("p", child.id);
    assertEquals("the clear does the lift, against the hop's NEW basis", "ready", after.status);
    assertNull("the clear wiped the blocked state", after.resumeTo);
    assertEquals(
        "exactly ONE truthful marker - no false mid-block marker, no double",
        1,
        markerCount(after));
    assertEquals(
        "the pump's one marker, naming the hop's terminal basis",
        "resumed: basis " + doneBasis.id + " completed",
        resumedMarker(after));
    assertEquals(
        "the re-point bumped the hop's inputs stamp past the target's - READY",
        StageReadiness.Kind.READY,
        kindOf(child.id));
    assertEquals("the blind role-claim takes the single resumed hop", child.id, claimOrNull().id);
  }
}
