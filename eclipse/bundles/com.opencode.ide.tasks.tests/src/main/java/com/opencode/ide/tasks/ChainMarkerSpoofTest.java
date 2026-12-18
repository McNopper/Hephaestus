package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

/**
 * T-308 (T-278 review's hardening follow-up): the chain marker {@code [chain: <origin>] } is
 * engine-minted TEXT - the chain walk writes it on every hop - and chain ownership is keyed on its
 * prefix at three consumers: setPaused's and update's overlay doors (a pending hop is never parked
 * over its chain) and clearBlocked's chain loop (the origin's clear sweeps exactly its hops). The
 * defect class: those consumers keyed on TEXT that any ordinary blocker write could CLAIM - a
 * hand-crafted blocker starting with {@code [chain: } forged chain ownership over a plain blocked
 * ticket (unparkable at both doors; the named origin's clear swept it as a hop).
 *
 * <p>DESIGN RULING (AC1 - the choice is ours, documented here): option (a), validate at MINT, with
 * the write surface complete. The {@code [chain: } prefix is RESERVED engine text: every ordinary
 * blocker-text write point (setBlocked's reason, update's {@code blocker} field, create's
 * born-blocked blocker) refuses it loudly, so every carrier of the prefix is engine-minted - the
 * marker format (prefix + the origin id + {@code ] }) is the walk's own record and the consumers'
 * prefix keys become truthful BY CONSTRUCTION. Option (b), keying the doors on structural state
 * (marker parsed + resolvable origin id + {@code resume_to} set by the walk), was REJECTED: every
 * one of those signals is producible by the very same ordinary writes - {@code enterBlocked} stamps
 * {@code resume_to} on any block and the forger names a real ticket id - so it raises the bar for a
 * careless forge only and keeps the defect class alive at its center. The pinned rule is untouched:
 * a GENUINE chain hop still carries the engine's marker and is still never parked or swept
 * mid-block (PumpCornerTest pin 5 stays green; the known-good control in this class pins it too).
 *
 * <p>AC3's fail-to-pass baseline (recorded from the red-first run, all three pins red): with the
 * marker landed by the ordinary writes the plain ticket was UNPARKABLE - both doors threw "a
 * chain-blocked hop is never parked over its pending chain" - and the named origin's clear swept it
 * as a hop. The AC3 pins below are mechanism-agnostic by design (AC1 accepts mint validation OR
 * structural keying): the hand-set may be refused outright (T-308's mint guard) or land without
 * effect - what is pinned is the BEHAVIOR, the ticket never acquires chain ownership.
 */
public class ChainMarkerSpoofTest extends StoreTestHarness {

  /**
   * AC3's hand-set of the spoofed marker through the ordinary blocker writes - lands on the pre-fix
   * store, refused by the T-308 mint guard afterwards. Tolerant BY DESIGN: the pin below is the
   * behavior, not the mechanism.
   */
  private void handSetSpoofedMarker(String id, String originId) {
    String forged = "[chain: " + originId + "] forged";
    try {
      store.setBlocked("p", id, forged, "tester");
    } catch (TaskStore.Invalid mintGuard) {
      // T-308: the reserved prefix may not be claimed through the ordinary path
    }
    try {
      store.update("p", id, Map.of("blocker", forged));
    } catch (TaskStore.Invalid mintGuard) {
      // T-308: the same refusal at update's blocker field
    }
  }

  /**
   * AC3 - PARKABLE and CLEARABLE normally. A plain blocked ticket keeps behaving as a plain blocked
   * ticket after a hand-crafted {@code [chain: <origin>]} marker is set on it through the ordinary
   * setBlocked path and update's blocker field. Fail-to-pass baseline: with the marker landed, BOTH
   * overlay doors threw "a chain-blocked hop is never parked over its pending chain" (unparkable).
   */
  @Test
  public void aSpoofedChainMarkerBehavesAsAPlainBlockedTicket() {
    Task origin = ticket("the named origin");
    Task x = ticket("the plain ticket");
    store.setBlocked("p", x.id, "plain reason", "tester");

    // CLEARABLE normally: the ticket's own clear returns it to its pre-block status (the
    // unblocked history is the plain one - no chain ownership ever attached)
    handSetSpoofedMarker(x.id, origin.id);
    Task cleared = store.clearBlocked("p", x.id, "tester");
    assertEquals(
        "the clear returns a plain blocked ticket to its pre-block status",
        "ready",
        cleared.status);
    assertNull(cleared.resumeTo);
    assertNull(cleared.blocker);

    // PARKABLE normally at door 1 (setPaused - the U-038 shutdown flow over a blocked ticket)
    store.setBlocked("p", x.id, "plain reason", "tester");
    handSetSpoofedMarker(x.id, origin.id);
    assertEquals(
        "door 1 parks a plain blocked ticket",
        "paused",
        store.setPaused("p", x.id, "maintenance", "owner").status);

    // PARKABLE normally at door 2 (update's bare-status no-op-rewrite path)
    store.update("p", x.id, Map.of("status", "ready"));
    store.setBlocked("p", x.id, "plain reason", "tester");
    handSetSpoofedMarker(x.id, origin.id);
    assertEquals(
        "door 2 parks a plain blocked ticket",
        "paused",
        store.update("p", x.id, Map.of("status", "paused")).status);
  }

  /**
   * AC3's clear-loop half - the named origin's clear must not treat the plain ticket as one of its
   * hops. Fail-to-pass baseline: the forged marker made clearBlocked's chain loop sweep the plain
   * ticket along with the origin's real chain (ownership semantics attached to hand-set text).
   */
  @Test
  public void theNamedOriginsClearNeverSweepsASpoofedTicketAsItsHop() {
    Task origin = ticket("the named origin");
    Task x = ticket("the plain ticket");
    store.setBlocked("p", x.id, "plain reason", "tester");
    handSetSpoofedMarker(x.id, origin.id);

    // clearing the NAMED origin sweeps its own chain - a spoofed marker is no chain of mine
    store.clearBlocked("p", origin.id, "tester");
    assertEquals(
        "a spoofed marker is no hop: the named origin's clear never sweeps x",
        "blocked",
        store.get("p", x.id).status);

    // and the ticket stays clearable by its own clear - a plain blocked ticket to the end
    assertEquals("ready", store.clearBlocked("p", x.id, "tester").status);
  }

  /**
   * AC1's mechanism pin - the marker prefix is RESERVED to the chain walk: every ordinary
   * blocker-text write point refuses a text claiming it, so only engine-minted markers carry the
   * prefix. Controls pin both directions: a prose reason that merely QUOTES the marker stays legal
   * (the guard is a prefix reservation, not a text ban), and the engine's own mint is untouched - a
   * genuine chain hop still carries the marker and is still never parked over its pending chain
   * (the pinned rule of T-278, held here as the known-good control).
   */
  @Test
  public void ordinaryBlockerWritesCannotClaimTheReservedChainMarker() {
    Task origin = ticket("the named origin");
    String forged = "[chain: " + origin.id + "] forged";

    // the three ordinary blocker-text write points refuse the reserved prefix LOUDLY
    Task x = ticket("the target");
    TaskStore.Invalid setBlockedRefusal =
        assertThrows(TaskStore.Invalid.class, () -> store.setBlocked("p", x.id, forged, "tester"));
    assertTrue(
        "the refusal names the reserved marker: " + setBlockedRefusal.getMessage(),
        setBlockedRefusal.getMessage().contains("reserved chain marker"));
    assertThrows(TaskStore.Invalid.class, () -> store.update("p", x.id, Map.of("blocker", forged)));
    assertThrows(
        TaskStore.Invalid.class,
        () ->
            store.create(
                "p",
                new TaskStore.CreateSpec(
                    "born forged",
                    null,
                    "task",
                    "developer",
                    "medium",
                    null,
                    null,
                    null,
                    null,
                    Boolean.TRUE,
                    forged,
                    null)));
    assertEquals(
        "a refused write leaves the ticket untouched", "ready", store.get("p", x.id).status);

    // known-good control 1: a prose reason that merely QUOTES the marker stays legal
    Task quoted = ticket("quotes the marker in prose");
    String prose = "waiting for [chain: " + origin.id + "] to clear";
    store.setBlocked("p", quoted.id, prose, "tester");
    assertEquals(prose, store.get("p", quoted.id).blocker);
    assertEquals(
        "a quoted marker in prose confers no ownership - still parkable",
        "paused",
        store.setPaused("p", quoted.id, "maintenance", "owner").status);

    // known-good control 2 (the pinned rule): the engine's own mint is untouched - a genuine
    // chain hop carries the marker and is never parked over its pending chain
    Task req = ticket("the requirement");
    chainBlockedLeafUnder(req);
    TaskStore.Invalid hopRefused =
        assertThrows(TaskStore.Invalid.class, () -> store.setPaused("p", req.id, "park", "owner"));
    assertTrue(
        "a genuine hop is still unparkable: " + hopRefused.getMessage(),
        hopRefused.getMessage().contains("never parked over its pending chain"));
  }
}
