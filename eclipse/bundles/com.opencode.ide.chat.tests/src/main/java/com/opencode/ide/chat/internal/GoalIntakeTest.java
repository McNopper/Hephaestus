package com.opencode.ide.chat.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.opencode.ide.tasks.Task;
import com.opencode.ide.tasks.TaskStore;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * U-105 - the governed /goal seam's store logic (AC1/AC3 + the engine-only completion rule of AC2):
 * the objective lands VERBATIM as a requirements-stage ticket; pause parks the goal ticket (never
 * blocked) with the open-descendant count; resume puts it back to the pump ({@code ready}); clear
 * closes-or-splits WITHOUT stranding the pipeline - the split closes the original with the
 * continuation FILE as its artifact so every child's basis chain stays satisfied (done + artifact,
 * never an archived live base).
 */
public class GoalIntakeTest {

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  private TaskStore store;

  @Before
  public void setUp() {
    store = new TaskStore(tmp.getRoot().toPath().resolve("tasks"));
  }

  /** A division child as the pipeline creates them: basis-linked, own stage. */
  private Task child(String basis, String stage, String title) {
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
            basis),
        stage);
  }

  @Test
  public void captureRecordsTheObjectiveVerbatimAsARequirementsTicket() {
    String objective = "Ship the whole thing\nincluding the docs";
    GoalIntake.Result result = GoalIntake.capture(store, "p", objective);

    assertTrue(result.notice(), result.notice().contains("goal captured as T-001"));
    assertTrue(
        "the notice states the engine-only completion rule",
        result.notice().contains("done ONLY by the engine's review pass"));
    assertEquals("T-001", result.goalId());

    Task goal = store.get("p", "T-001");
    assertEquals("requirements", goal.stage);
    assertEquals("objective verbatim as the definition artifact", objective, goal.description);
    assertEquals(
        "the first line is the title, tagged with the stage by the store (T-175)",
        "[requirements] Ship the whole thing",
        goal.title);
    assertTrue("discovery label", goal.labels.contains(GoalIntake.GOAL_LABEL));
    assertEquals("born into the pump, not dispatched from here", "ready", goal.status);
  }

  @Test
  public void aBlankObjectivePrintsTheUsage() {
    GoalIntake.Result result = GoalIntake.capture(store, "p", "   ");
    assertTrue(result.notice(), result.notice().contains("usage: /goal <objective>"));
    assertEquals(null, result.goalId());
  }

  @Test
  public void pauseParksTheGoalAndCountsOpenDescendants_resumePutsItBackToThePump() {
    GoalIntake.Result captured = GoalIntake.capture(store, "p", "Reach the milestone");
    String goalId = captured.goalId();
    Task child1 = child(goalId, "system", "step one");
    child(child1.id, "design", "step two");
    Task doneChild = child(goalId, "test-implementation", "verification step");
    // T-268: division children are born paused on the open goal - the resume path first ...
    store.update("p", doneChild.id, Map.of("status", "ready"));
    store.update("p", doneChild.id, Map.of("status", "done")); // verification: exempt from the gate

    GoalIntake.Result paused = GoalIntake.verb(store, "p", goalId, "pause");
    assertEquals("paused", store.get("p", goalId).status);
    assertTrue(
        "open descendants counted (child1 + grandchild, done excluded)",
        paused.notice().contains("2 open child ticket(s) keep running"));
    assertTrue(paused.notice().contains("disarm the ticker"));

    GoalIntake.Result resumed = GoalIntake.verb(store, "p", goalId, "resume");
    assertEquals("back to the pump", "ready", store.get("p", goalId).status);
    assertTrue(resumed.notice().contains("back to the pump"));

    // idempotence guards
    assertEquals(
        "already paused", true, GoalIntake.verb(store, "p", goalId, "resume").goalId() != null);
    store.setPaused("p", goalId, "again", "chat");
    assertTrue(GoalIntake.verb(store, "p", goalId, "pause").notice().contains("already paused"));
  }

  @Test
  public void verbsWithoutARememberedGoalExplainWhatToDo() {
    GoalIntake.Result result = GoalIntake.verb(store, "p", null, "pause");
    assertTrue(result.notice(), result.notice().contains("/goal <objective> first"));
    assertEquals(null, result.goalId());
  }

  @Test
  public void clearWithoutOpenChildrenArchivesTheGoal() {
    GoalIntake.capture(store, "p", "Finished objective");
    GoalIntake.Result cleared = GoalIntake.verb(store, "p", "T-001", "clear");

    assertEquals(null, cleared.goalId()); // nothing to remember
    assertTrue(cleared.notice().contains("archived"));
    assertThrows(
        "the goal leaves the live store", RuntimeException.class, () -> store.get("p", "T-001"));
  }

  /**
   * T-273 pin 1 (T-268's review follow-up a): the SURFACED refusal on {@code /goal clear} - new
   * since T-268's paused-exit guard, previously unpinned. A PAUSED goal with open children takes
   * the split close, whose last step is {@code store.update(project, goal.id, Map.of("status",
   * "done"))} (GoalIntake.java:209); the guard refuses {@code paused -> done} with the resume-path
   * message, so clear-on-paused now fails and the owner must {@code /goal resume} first (the
   * controller renders the thrown message: ChatSessionController.java:1326-1328, "goal command
   * failed: ..."). The no-children ARCHIVE leg is deliberately NOT this pin: {@code archive()}
   * (TaskStore.java:1570-1596) moves no status, so no verdict door guards it - the refusal lives on
   * the split close, which is exactly the leg T-268 observed (its evidence file, line :209).
   */
  @Test
  public void clearOnAPausedGoalRefusesWithTheResumePathMessage() {
    String goalId = GoalIntake.capture(store, "p", "Paused objective").goalId();
    child(goalId, "system", "remaining step"); // open child -> clear takes the SPLIT path
    GoalIntake.verb(store, "p", goalId, "pause");
    assertEquals("the goal is parked", "paused", store.get("p", goalId).status);

    RuntimeException refused =
        assertThrows(
            "clear on a paused goal must refuse (T-268's guard)",
            RuntimeException.class,
            () -> GoalIntake.verb(store, "p", goalId, "clear"));

    assertTrue(
        "names the exit it refused: " + refused.getMessage(),
        refused.getMessage().contains("cannot exit paused status to 'done'"));
    assertTrue(
        "names the resume path: " + refused.getMessage(),
        refused.getMessage().contains("only the resume path moves it"));
    assertTrue(
        "names the sanctioned transition: " + refused.getMessage(),
        refused.getMessage().contains("paused -> ready"));
    assertEquals("the refusal leaves the goal parked", "paused", store.get("p", goalId).status);
  }

  /**
   * T-273 pin 1's second leg: the door the refusal names actually works - {@code /goal resume}
   * makes the {@code paused -> ready} move (GoalIntake.java:135), and the very same clear that
   * refused above then splits the goal as before (split close at :209 now runs from {@code ready}).
   */
  @Test
  public void clearAfterResumeSplitsTheGoalThroughTheDoorTheRefusalNames() {
    String objective = "Paused then resumed objective";
    String goalId = GoalIntake.capture(store, "p", objective).goalId();
    child(goalId, "system", "remaining step");
    GoalIntake.verb(store, "p", goalId, "pause");
    assertEquals("precondition: parked", "paused", store.get("p", goalId).status);

    GoalIntake.Result resumed = GoalIntake.verb(store, "p", goalId, "resume");
    assertTrue(resumed.notice(), resumed.notice().contains("resumed"));
    assertEquals("the resume path's move", "ready", store.get("p", goalId).status);

    GoalIntake.Result cleared = GoalIntake.verb(store, "p", goalId, "clear");
    String continuation = cleared.goalId();
    assertTrue(cleared.notice().contains("cleared by SPLIT -> " + continuation));
    assertEquals(
        "the split closes the original through the open door",
        "done",
        store.get("p", goalId).status);
    assertTrue(
        "the continuation carries the objective verbatim",
        store.get("p", continuation).description.contains(objective));
  }

  @Test
  public void clearWithOpenChildrenSplitsAndKeepsEveryBasisChainSatisfied() {
    String objective = "Half-done objective";
    GoalIntake.capture(store, "p", objective);
    Task child1 = child("T-001", "system", "remaining step");
    Task grandchild = child(child1.id, "design", "nested remaining step");

    GoalIntake.Result cleared = GoalIntake.verb(store, "p", "T-001", "clear");
    String continuation = cleared.goalId();

    // the continuation carries the objective verbatim and the discovery label
    Task cont = store.get("p", continuation);
    assertTrue(cont.title.contains("(continued)"));
    assertTrue(
        "objective carried verbatim into the continuation", cont.description.contains(objective));
    assertTrue(cont.labels.contains(GoalIntake.GOAL_LABEL));

    // the goal's direct child re-homes its basis to the continuation; the deeper
    // derivation edge (grandchild -> child1) stays untouched - chains stay valid
    assertEquals(continuation, store.get("p", child1.id).basis);
    assertEquals(child1.id, store.get("p", grandchild.id).basis);

    // the original CLOSES (done + the continuation file as its artifact) - never an archived
    // live basis, so the children's readiness stays decidable
    Task original = store.get("p", "T-001");
    assertEquals("done", original.status);
    assertTrue(
        "the artifact points at the continuation's store file",
        original.artifacts.stream().anyMatch(a -> a.ref().endsWith(continuation + ".md")));
    assertTrue(cleared.notice().contains("2 open ticket(s) re-homed"));
  }
}
