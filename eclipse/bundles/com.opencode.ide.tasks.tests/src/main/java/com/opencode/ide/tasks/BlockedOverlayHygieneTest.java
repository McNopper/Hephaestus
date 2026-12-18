package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

/**
 * T-311 (T-310 seam (b)): the blocked-state OVERLAY exits - the U-038 shutdown park ({@code
 * setPaused} over a plain blocked ticket) and the bare status write ({@code update(status=...)},
 * TaskStore's overlay) - dissolved the blocked state WITHOUT the one door out ({@code
 * Task.leaveBlocked}, which forgets the reason), so the plain {@code blocker} text survived on a
 * LIVE (non-blocked) ticket: readers saw {@code blocker:<reason>} next to {@code blocked:false}
 * (mis-triage; contract untruthfulness - "blocked is a status ... nothing to keep in sync"). Both
 * exits now take the door out BEFORE applying the new verdict, so a live ticket never carries
 * blocked-state residue; the status outcomes and the recorded reasons are unchanged.
 *
 * <p>FIX BOUNDARY (T-310 rework, LOAD-BEARING - the non-interference pins below are its teeth):
 * PLAIN, non-chain-blocked tickets ONLY. The bare status write is SHARED with the sanctioned T-268
 * rip on a chain-MARKED hop (T-310 deferred (a)/(c) territory): a marked hop's {@code
 * blocker}/{@code resume_to} are left EXACTLY as today - the marker string byte-exact on the
 * ticket, the remembered verdict consumed only by the pre-existing {@code normalizeBlockedState}
 * commit invariant (:3211), never by the fix's cleanup. An un-scoped fix nulls the marker (and
 * consumes {@code resume_to} at the verb) - the red-first run recorded both directions, so these
 * pins are the discriminator between the scoped fix and the deferred ruling getting enacted early.
 *
 * <p>Controls pin the rest of the verb surface: the clean exits ({@code update(blocked:false)},
 * {@code clearBlocked}) already forget both fields (they route through the door), and a
 * still-blocked rewrite (bare {@code status=blocked} over a blocked ticket) dissolves nothing and
 * keeps the state's fields. done is deliberately NOT cleaned at the exit: {@code
 * normalizeBlockedState}'s done-cleanup is the W-006 door (it records {@code unblocked (done)}),
 * pinned by TaskStoreSemanticsTest - done-over-blocked was already residue-free and stays
 * byte-identical.
 */
public class BlockedOverlayHygieneTest extends StoreTestHarness {

  /** The persisted row - the residue contract is about the STORED ticket, not only the pool. */
  private Task reloaded(String id) {
    return new TaskStore(store.root()).get("p", id);
  }

  /**
   * AC1 fail-to-pass, exit 1 (the pinned U-038 shutdown flow): setPaused over a plain blocked
   * ticket parks it WITHOUT leaving the plain reason behind. Baseline today: {@code blocker} kept
   * "stalled" on the live paused ticket. Status outcome unchanged and both reasons stay in history.
   */
  @Test
  public void theShutdownOverlayForgetsThePlainBlockedState() {
    Task t = ticket("work in flight");
    store.setBlocked("p", t.id, "stalled", "agent");

    Task paused = store.setPaused("p", t.id, "JDK upgrade on the host", "shutdown");

    assertEquals("paused", paused.status);
    assertFalse("paused is never blocked", paused.isBlocked());
    assertNull("no residue: the plain reason is forgotten", paused.blocker);
    assertNull("no residue: the remembered verdict is forgotten", paused.resumeTo);
    assertTrue("the reasons stay in history", historyHas(paused, "blocked:stalled"));
    assertTrue(historyHas(paused, "paused: JDK upgrade on the host"));
    Task persisted = reloaded(t.id);
    assertNull("the clean is persisted", persisted.blocker);
    assertNull(persisted.resumeTo);
  }

  /**
   * AC1 fail-to-pass, exit 2 (the bare status write through the shared overlay): a plain blocked
   * ticket overlaid to a live outcome carries no blocked-state residue afterwards. Baseline today:
   * the reason survived on both shapes.
   */
  @Test
  public void aBareStatusWriteOverAPlainBlockedTicketForgetsTheReason() {
    Task resumed = ticket("overlay to ready");
    store.setBlocked("p", resumed.id, "stalled", "agent");

    Task ready = store.update("p", resumed.id, Map.of("status", "ready"));

    assertEquals("the requested status wins", "ready", ready.status);
    assertNull("the bare write leaves no stale reason", ready.blocker);
    assertNull(ready.resumeTo);
    assertTrue("the reason stays in history", historyHas(ready, "blocked:stalled"));
    assertNull("the clean is persisted", reloaded(resumed.id).blocker);

    Task parked = ticket("overlay to paused");
    store.setBlocked("p", parked.id, "stalled", "agent");

    Task paused = store.update("p", parked.id, Map.of("status", "paused"));

    assertEquals("the bare write reaches the same overlay", "paused", paused.status);
    assertNull(paused.blocker);
    assertNull(paused.resumeTo);
    assertNull(reloaded(parked.id).blocker);
  }

  /**
   * AC1 fail-to-pass, the terminal gap: {@code normalizeBlockedState} cleans {@code blocker} ONLY
   * for done, so the not-implemented overlay kept the reason forever. Baseline today: red.
   */
  @Test
  public void aBareStatusWriteToNotImplementedForgetsTheReasonToo() {
    Task t = ticket("retired while blocked");
    store.setBlocked("p", t.id, "stalled", "agent");

    Task notImplemented = store.update("p", t.id, Map.of("status", "not-implemented"));

    assertEquals("not-implemented", notImplemented.status);
    assertNull(
        "the commit invariant's clean is done-only - the exit cleans this outcome",
        notImplemented.blocker);
    assertNull(notImplemented.resumeTo);
    assertNull("the clean is persisted", reloaded(t.id).blocker);
  }

  /**
   * AC2 controls: the clean exits already route through {@code Task.leaveBlocked} and forget both
   * fields - they must stay clean.
   */
  @Test
  public void theCleanExitsStillForgetBothFields() {
    Task viaFlagDoor = ticket("cleared by the flag door");
    store.setBlocked("p", viaFlagDoor.id, "stalled", "agent");

    Task cleared = store.update("p", viaFlagDoor.id, Map.of("blocked", false));

    assertFalse(cleared.isBlocked());
    assertNull(cleared.blocker);
    assertNull(cleared.resumeTo);

    Task viaVerb = ticket("cleared by the verb");
    store.setBlocked("p", viaVerb.id, "stalled", "agent");

    Task unblocked = store.clearBlocked("p", viaVerb.id, "agent");

    assertFalse(unblocked.isBlocked());
    assertNull(unblocked.blocker);
    assertNull(unblocked.resumeTo);
  }

  /**
   * The dissolution key: a bare {@code status=blocked} rewrite over an already-blocked ticket
   * dissolves NOTHING - the state keeps its reason and the verdict it remembers. The cleanup only
   * accompanies an exit FROM the state.
   */
  @Test
  public void aStillBlockedRewriteKeepsTheStateFields() {
    Task t = ticket("blocked rewrite");
    store.setBlocked("p", t.id, "stalled", "agent");

    Task rewritten = store.update("p", t.id, Map.of("status", "blocked"));

    assertEquals("a blocked rewrite dissolves nothing", "blocked", rewritten.status);
    assertTrue(rewritten.isBlocked());
    assertEquals("the state keeps its reason", "stalled", rewritten.blocker);
    assertEquals("and the verdict it remembers", "ready", rewritten.resumeTo);
  }

  /**
   * AC4 fail-to-pass NON-INTERFERENCE pin (the fix boundary's teeth), shape 1: the sanctioned T-268
   * rip on a chain-marked hop (paused verdict -> ready) goes through the SAME bare status write -
   * and leaves the hop's chain identity exactly as today. The marker string is byte-exact (NOT
   * nulled) and {@code resume_to} keeps exactly today's post-commit value ({@code null}, consumed
   * by the pre-existing {@code normalizeBlockedState} :3211 invariant - the white-box constraint:
   * never by the fix's cleanup). Discriminator: an un-scoped fix nulls the marker at the verb -
   * this pin must go RED against it (recorded) and stay GREEN against the scoped fix.
   */
  @Test
  public void aChainMarkedHopKeepsItsMarkerByteExactThroughTheSanctionedResume() {
    Task req = create("the requirement", "requirements", null);
    Task sys = create("the system", "system", req.id);
    Task impl = create("the implementation", "implementation", sys.id);
    store.update("p", impl.id, Map.of("status", "ready"));
    store.setBlocked("p", impl.id, "missing information", "tester");
    String marker = "[chain: " + impl.id + "] missing information";
    Task hop = store.get("p", sys.id);
    assertEquals("the walk marked the hop", marker, hop.blocker);
    assertEquals("the hop's verdict is parked", "paused", hop.resumeTo);

    Task ripped = store.update("p", sys.id, Map.of("status", "ready"));

    assertEquals("the sanctioned exit lands", "ready", ripped.status);
    assertEquals(
        "the chain identity stays byte-exact (deferred T-310 (a)/(c) own it)",
        marker,
        ripped.blocker);
    assertNull(
        "today's post-commit value: resume_to is consumed by normalizeBlockedState only",
        ripped.resumeTo);
    Task persisted = reloaded(sys.id);
    assertEquals("the marker round-trips byte-exact", marker, persisted.blocker);
    assertNull(persisted.resumeTo);
  }

  /**
   * AC4 fail-to-pass NON-INTERFERENCE pin, shape 2: an ordinary verdict exit on a chain-marked hop
   * (ready verdict -> in-review) through the same shared write - the marker stays byte-exact here
   * too. Same discriminator as shape 1.
   */
  @Test
  public void aChainMarkedHopKeepsItsMarkerByteExactThroughAnOrdinaryVerdictExit() {
    Task req = create("the requirement", "requirements", null);
    Task sys = create("the system", "system", req.id);
    Task impl = create("the implementation", "implementation", sys.id);
    store.update("p", impl.id, Map.of("status", "ready"));
    store.setBlocked("p", impl.id, "missing information", "tester");
    String marker = "[chain: " + impl.id + "] missing information";
    Task hop = store.get("p", req.id);
    assertEquals("the walk marked the requirement too", marker, hop.blocker);
    assertEquals("its verdict is live", "ready", hop.resumeTo);

    Task ripped = store.update("p", req.id, Map.of("status", "in-review"));

    assertEquals("the verdict exit lands", "in-review", ripped.status);
    assertEquals("the marker is left exactly as today", marker, ripped.blocker);
    assertNull("today's post-commit value", ripped.resumeTo);
    assertEquals("the marker round-trips byte-exact", marker, reloaded(req.id).blocker);
  }
}
