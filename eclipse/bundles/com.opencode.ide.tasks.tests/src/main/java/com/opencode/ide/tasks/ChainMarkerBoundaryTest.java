package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Test;

/**
 * T-309 (the T-308 review's follow-up): the write boundary's remaining half - the one seam the
 * T-308 hardening left open, closed here, plus the corruption DETECTION the file-decode boundary
 * was missing.
 *
 * <p>(1) CLOSURE - {@code Task.enterBlocked} used to take caller text as PUBLIC API: a live-pool
 * mutation could smuggle a forged {@code [chain: } marker into a later persist (the file-decode
 * seam's twin). The caller grep found no production caller outside the store's own package
 * (TaskStore's five call sites are the engine seams - create's born-blocked entry, update's
 * re-write, routeReviewDoubt's escalation and the setBlocked direct entry + chain-walk mint;
 * TaskFileCodec and the pm-import never call it - they decode blocker text straight onto the
 * field), so the seam is package-private and named in the boundary javadoc. The first pin below
 * pins the visibility itself (fail-to-pass: red while the method is public).
 *
 * <p>(2) DETECTION - since T-308 the chain walk is the SOLE minter of the reserved prefix, and it
 * always writes {@code [chain: <origin>] } naming a real in-project origin. A stored blocker
 * claiming the prefix in any other shape is corruption through the disclosed file/pm-import
 * boundary - and {@code task_doctor} now flags it as a named finding (the fail-to-pass control: a
 * hand-forged marker row turns the doctor RED, a genuine walk-minted marker stays GREEN; both runs
 * quoted in the T-309 evidence). The reservation is a PREFIX rule (mirroring
 * requireOrdinaryBlockerText), so a prose reason that merely QUOTES the marker is never a finding -
 * pinned as the false-positive control.
 */
public class ChainMarkerBoundaryTest extends StoreTestHarness {

  private static boolean mentions(List<String> out, String id, String needle) {
    return out.stream().anyMatch(s -> s.startsWith(id + ":") && s.contains(needle));
  }

  private static boolean quietFor(List<String> out, String id) {
    return out.stream().noneMatch(s -> s.startsWith(id + ":"));
  }

  /** The corruption seam: a hand-edited ticket file (store writes go through the verbs). */
  private void forgeBlocker(String id, String oldText, String newText) throws IOException {
    Path file = store.root().resolve("p").resolve(id + ".md");
    String content = Files.readString(file);
    assertTrue(
        "the fixture's blocker line is in the file", content.contains("blocker: " + oldText));
    Files.writeString(file, content.replace("blocker: " + oldText, "blocker: " + newText));
  }

  /**
   * AC1's boundary pin - the seam's visibility IS the contract (fail-to-pass: red while
   * enterBlocked is public API). The reason text is trusted caller text: inside the store every
   * caller feeds guarded or engine-minted text, outside it none exists - the seam must stay out of
   * the exported surface or a live-pool mutation can smuggle a forged marker into a later persist.
   */
  @Test
  public void enterBlockedIsNotPublicApi() throws Exception {
    Method seam = Task.class.getDeclaredMethod("enterBlocked", String.class);
    assertFalse(
        "Task.enterBlocked is a package-private store seam, never public API (T-309)",
        Modifier.isPublic(seam.getModifiers()));
  }

  /**
   * AC2's RED control (fail-to-pass: the pre-T-309 doctor answered ok:true over exactly this
   * store). Two hand-forged rows reach a temp project store through the only seam that can carry
   * them - a hand-edited ticket file (the disclosed write-discipline boundary): one names an origin
   * that resolves nowhere, one does not even close into the marker shape. task_doctor turns RED
   * with a NAMED finding per row; the untouched plain row stays quiet.
   */
  @Test
  public void aHandForgedMarkerRowTurnsDoctorRedWithANamedFinding() throws Exception {
    Task dangling = ticket("dangling origin");
    store.setBlocked("p", dangling.id, "plain reason", "tester");
    forgeBlocker(dangling.id, "plain reason", "[chain: T-999] forged");

    Task malformed = ticket("malformed marker");
    store.setBlocked("p", malformed.id, "plain reason", "tester");
    forgeBlocker(malformed.id, "plain reason", "[chain: forged without close");

    Task control = ticket("untouched row");
    store.setBlocked("p", control.id, "plain reason", "tester");

    List<String> drift = store.inconsistencies("p");
    assertTrue(
        "the unresolvable origin is a named finding: " + drift,
        mentions(drift, dangling.id, "chain marker names origin 'T-999' which does not resolve"));
    assertTrue(
        "the malformed marker is a named finding: " + drift,
        mentions(drift, malformed.id, "no engine-minted marker"));
    assertTrue("the plain row stays quiet: " + drift, quietFor(drift, control.id));
    assertEquals("exactly the two forged rows surface: " + drift, 2, drift.size());
  }

  /**
   * AC2's GREEN control - a genuine walk-minted marker stays green. Produced through the real
   * setBlocked chain walk (the sole minter since T-308): blocking the leaf marks every basis hop
   * with {@code [chain: <leaf>] }, whose origin resolves live - the doctor has no finding.
   */
  @Test
  public void aGenuineWalkMintedMarkerStaysGreen() {
    Task req = ticket("the requirement");
    chainBlockedLeafUnder(req);

    assertEquals(
        "a genuine walk-minted marker is no finding: " + store.inconsistencies("p"),
        List.of(),
        store.inconsistencies("p"));
  }

  /**
   * The false-positive control: the reservation is a PREFIX rule (the doctor mirrors
   * requireOrdinaryBlockerText) - a prose reason that merely QUOTES the marker is legal text and
   * must never surface as a forged-marker finding.
   */
  @Test
  public void aProseReasonQuotingTheMarkerIsNotAFinding() {
    Task origin = ticket("the named origin");
    Task quoted = ticket("quotes the marker in prose");
    store.setBlocked("p", quoted.id, "waiting for [chain: " + origin.id + "] to clear", "tester");

    assertEquals(
        "a quoted marker in prose is not a forged marker: " + store.inconsistencies("p"),
        List.of(),
        store.inconsistencies("p"));
  }
}
