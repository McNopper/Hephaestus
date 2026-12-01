package com.opencode.ide.board.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.opencode.ide.tasks.Task;
import com.opencode.ide.tasks.TaskStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * T-273 pin 2 (T-268's review follow-up b): the flat kanban's status drop now SURFACES T-268's
 * paused-exit refusal instead of silently bypassing it (it used to move the ticket straight
 * through).
 *
 * <p>The drag chain, headless end to end: {@code BoardView.hookStatusDrop} (BoardView.java:714-723)
 * calls {@link BoardModel#setStatus} (BoardModel.java:299-306), which catches the store's {@code
 * RuntimeException} and formats it via {@code failure()} (BoardModel.java:414-417, "Cannot move
 * <id>: ..."); {@code BoardView.moveDroppedTicket} (:762-776) then renders {@code "Move <id>
 * failed: <error>"} in the status line. That returned error STRING is this pin's oracle - the
 * thinnest honest one: {@code BoardView} itself is SWT and has no headless harness, while the
 * SWT-free model IS the tested layer (board.tests' whole harness) and carries the exact message the
 * view renders; a store-level pin alone would only re-pin {@code PausedExitGuardTest}, not the
 * Board's surfacing.
 */
public class BoardDragRefusalTest {

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  private TaskStore store;
  private Path root;

  @Before
  public void setUp() {
    root = tmp.getRoot().toPath().resolve("tasks");
    store = new TaskStore(root);
  }

  /**
   * A paused card the flat kanban can drag: born paused while its basis is open (T-268's fixture).
   */
  private String pausedCard(String title) {
    Task basis = store.create("p", TaskStore.CreateSpec.of(title + " basis"));
    Task card =
        store.create(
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
    assertEquals("the card starts parked", "paused", card.status);
    return card.id;
  }

  /**
   * Dropping a paused card on the {@code in-progress} column returns the guard's refusal (the
   * message the status line shows) and moves nothing - the previously silent bypass, surfaced.
   */
  @Test
  public void statusDropOnAPausedCardSurfacesTheGuardRefusalInsteadOfMovingTheTicket() {
    String id = pausedCard("paused card");

    BoardModel model = new BoardModel(root, "p");
    String error = model.setStatus(id, "in-progress");

    assertNotNull("the drag's error path must surface a failure message", error);
    assertTrue("formats the failed move: " + error, error.contains("Cannot move " + id));
    assertTrue(
        "carries the guard's refusal: " + error,
        error.contains("cannot exit paused status to 'in-progress'"));
    assertTrue("names the resume path: " + error, error.contains("only the resume path moves it"));
    Task after = store.get("p", id);
    assertEquals("the drop moved nothing", "paused", after.status);
    assertNull("and never claimed it", after.assignee);
  }

  /**
   * The door the refusal names stays open on the same path: dropping paused -&gt; {@code ready}
   * still resumes (T-268's behavior note - "dragging paused -&gt; ready still resumes").
   */
  @Test
  public void statusDropFromPausedToReadyStillResumesThroughTheOpenDoor() {
    String id = pausedCard("resumable card");

    BoardModel model = new BoardModel(root, "p");
    assertNull("paused -> ready is the resume move, never a failure", model.setStatus(id, "ready"));
    assertEquals("ready", store.get("p", id).status);
  }
}
