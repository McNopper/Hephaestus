package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

/**
 * Shared real-store fixture (2026-09-23 CPD findings: AdvanceGateTest and VPipelineTest copy-pasted
 * it; 2026-12-18 CPD findings: the chain-marker trio copy-pasted {@link #ticket}, {@link #create},
 * {@link #historyHas} and the chain-straddle fixture): a {@link TaskStore} on a temp directory and
 * the ticket builders the tests share.
 */
public abstract class StoreTestHarness {

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  protected TaskStore store;

  @Before
  public void setUp() {
    store = new TaskStore(tmp.getRoot().toPath().resolve("tasks"));
  }

  /** A staged ticket with an assignee, in the given status. */
  protected String staged(String stage, String status) {
    Task t = store.create("p", TaskStore.CreateSpec.of("t"), stage);
    store.update("p", t.id, Map.of("status", status, "assignee", "worker"));
    // U-080: a definition stage always carries its product - the advance
    // gate refuses bare exits, so the shared fixture records one
    store.addArtifact(
        "p", t.id, "doc", "docs/" + stage + "-product.md", "stage product", "fixture");
    return t.id;
  }

  /** An unstaged plain ticket (the store's defaults). */
  protected Task ticket(String title) {
    return store.create("p", TaskStore.CreateSpec.of(title));
  }

  /**
   * A staged ticket carrying the basis link, in the historical hardcoded developer role (the
   * V-doctor's role-aware form lives in VWalkDoctorTest as its own {@code roleTicket}).
   */
  protected Task create(String title, String stage, String basis) {
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            title, null, "task", "developer", "medium", null, null, null, null, null, null, basis),
        stage);
  }

  /** Whether the ticket's history carries the given action line. */
  protected static boolean historyHas(Task t, String action) {
    return t.history != null
        && t.history.stream().anyMatch(h -> h != null && action.equals(h.action()));
  }

  /**
   * The chain-straddle fixture shared by the chain-marker tests (the CPD-duplicated run): a leaf
   * under an open requirement, resumed out of birth-paused, then chain-blocked - the walk marks the
   * requirement hop with the leaf's marker. Returns the leaf (the marker's origin).
   */
  protected Task chainBlockedLeafUnder(Task req) {
    Task leaf =
        store.create(
            "p",
            new TaskStore.CreateSpec(
                "leaf",
                null,
                "task",
                "developer",
                "medium",
                null,
                null,
                null,
                null,
                null,
                null,
                req.id));
    store.update("p", leaf.id, Map.of("status", "ready")); // born paused while req is open
    store.setBlocked("p", leaf.id, "missing information", "tester");
    Task hop = store.get("p", req.id);
    assertEquals("the walk still marks its hops", "blocked", hop.status);
    assertTrue(hop.blocker, hop.blocker.startsWith("[chain: " + leaf.id + "] "));
    return leaf;
  }
}
