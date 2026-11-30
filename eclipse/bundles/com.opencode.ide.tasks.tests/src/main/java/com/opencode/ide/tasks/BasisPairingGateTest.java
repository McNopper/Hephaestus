package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * T-266 - the I2 pairing rule at the WRITE side (unreachable-by-construction for new tickets):
 * every write that forms a stage/basis pair - the mint and {@code task_update}'s {@code stage} /
 * {@code basis} fields - refuses a right-leg ticket whose basis is another right-leg ticket, with
 * doctor's I2 message class naming the horizontal-partner rule (contracts.md's two-direction rule).
 * The mirror is EXACT: live+archive resolution, the {@link VStages#isValid} target guard, and a
 * self-scoped rule (a right-leg basis on a left-leg ticket is not an I2 row). Shipped legacy is
 * never retro-validated - a hand-edited old file stays readable, stays doctor-reportable
 * (VWalkDoctorTest) and heals through the basis verb.
 */
public class BasisPairingGateTest extends StoreTestHarness {

  /** A staged ticket in the stage's owning role (the pipeline's shape, like VWalkDoctorTest). */
  private Task mint(String title, String stage, String basis) {
    return store.create(
        "p",
        new TaskStore.CreateSpec(
            title,
            "d",
            "task",
            VStages.roleOf(stage),
            "medium",
            0,
            List.of(),
            List.of(),
            "T",
            null,
            null,
            basis,
            null),
        stage);
  }

  @Test
  public void mintRefusesARightLegTicketWhoseBasisIsAnotherRightLegTicket() {
    Task req = mint("requirement", "requirements", null);
    Task right = mint("first right-leg join", "test-system", req.id);
    try {
      mint("violating join", "test-design", right.id);
      fail("the mint must refuse a right-leg -> right-leg basis (T-266): " + right.id);
    } catch (TaskStore.Invalid e) {
      String msg = e.getMessage();
      assertTrue(
          "names the violating pair: " + msg,
          msg.contains("joins back to right-leg ticket " + right.id));
      assertTrue(
          "keeps doctor's I2 message class: " + msg,
          msg.contains("the right leg joins LEFT-leg tickets only"));
      assertTrue(
          "names the partner rule (the two-direction rule): " + msg,
          msg.contains("HORIZONTAL definition partner"));
    }
    assertEquals("the refusal minted nothing", 2, store.list("p", null, null, null).size());
  }

  @Test
  public void mintAcceptsTheDocumentedPairingForms() {
    // right leg -> its HORIZONTAL definition partner (the two-direction rule)
    Task design = mint("definition", "design", null);
    Task join = mint("right-leg join-back", "test-design", design.id);
    assertEquals(design.id, join.basis);
    // left-leg chain: down the definition leg, basis = the completing ticket
    Task req = mint("requirement", "requirements", null);
    Task sys = mint("system child", "system", req.id);
    assertEquals(req.id, sys.basis);
    // an UNSTAGED target is not an I2 row (doctor's VStages.isValid guard, mirrored)
    Task legacy = store.create("p", TaskStore.CreateSpec.of("unstaged legacy parent"));
    Task toLegacy = mint("join to legacy", "test-implementation", legacy.id);
    assertEquals(legacy.id, toLegacy.basis);
    // a right-leg ticket born WITHOUT a partner stays legal: the absent claim attaches
    // through the basis verb later, and doctor's 'has no basis' row stays its walk-time
    // check (VWalkDoctorTest) - the mint refuses the FALSE claim, not the absent one
    Task bare = mint("bare right-leg join", "test-requirements", null);
    assertNull(bare.basis);
  }

  @Test
  public void theGateResolvesTheArchivePoolExactlyLikeDoctorDoes() {
    Task archivedRight = mint("archivable right leg", "test-system", null);
    store.archive("p", archivedRight.id, "wave close");
    Task archivedLeft = mint("archivable definition", "design", null);
    store.archive("p", archivedLeft.id, "wave close");
    // reattaching to a kept LEFT-leg archive node stays open (linkExists: live or archive)
    Task rejoin = mint("reattached join", "test-design", archivedLeft.id);
    assertEquals(archivedLeft.id, rejoin.basis);
    // an archived RIGHT-leg target refuses - doctor weighs live+archive, so the mirror does too
    try {
      mint("join to the archived right leg", "test-implementation", archivedRight.id);
      fail("the archived right-leg target must refuse like the live one: " + archivedRight.id);
    } catch (TaskStore.Invalid e) {
      assertTrue(
          "keeps I2's message class: " + e.getMessage(),
          e.getMessage().contains("the right leg joins LEFT-leg tickets only"));
    }
  }

  @Test
  public void updateReAppliesTheGateOnAPairingWriteAndKeepsTheCorrectionDirectionOpen() {
    Task req = mint("requirement", "requirements", null);
    Task rightA = mint("right-leg node A", "test-system", req.id);
    Task rightB = mint("right-leg node B", "test-design", req.id);
    try {
      store.update("p", rightB.id, Map.of("basis", rightA.id));
      fail("a basis re-write must refuse the right-leg pairing (same gate as the mint)");
    } catch (TaskStore.Invalid e) {
      assertTrue(
          "keeps I2's message class: " + e.getMessage(),
          e.getMessage().contains("the right leg joins LEFT-leg tickets only"));
    }
    assertEquals("the refusal rolled the field back", req.id, store.get("p", rightB.id).basis);
    // the CORRECTION direction stays open - re-point at a kept left-leg node (T-014's
    // hand-healed basis, now through the verb)
    Task design = mint("definition", "design", null);
    Task corrected = store.update("p", rightB.id, Map.of("basis", design.id));
    assertEquals(design.id, corrected.basis);
  }

  @Test
  public void aStageWriteCannotBirthThePairingThroughTheOtherField() {
    Task right = mint("right-leg node", "test-system", null);
    // legal while the mover is a DEFINITION ticket: doctor's I2 is scoped to right-leg tickets
    Task mover = mint("mover", "design", right.id);
    try {
      store.update("p", mover.id, Map.of("stage", "test-architecture"));
      fail("moving onto the right leg while carrying a right-leg basis must refuse");
    } catch (TaskStore.Invalid e) {
      assertTrue(
          "keeps I2's message class: " + e.getMessage(),
          e.getMessage().contains("the right leg joins LEFT-leg tickets only"));
    }
    assertEquals("the refusal rolled the stage back", "design", store.get("p", mover.id).stage);
  }

  @Test
  public void shippedLegacyFilesStayReadableReportedAndCorrectable() throws Exception {
    Task req = mint("requirement", "requirements", null);
    Task right = mint("legacy join", "test-requirements", req.id);
    Task other = mint("another right-leg join", "test-system", req.id);
    // the shape the mint now refuses, born the way shipped stores carry it: a hand edit
    Path file = store.root().resolve("p").resolve(right.id + ".md");
    Files.writeString(
        file, Files.readString(file).replace("basis: " + req.id, "basis: " + other.id));
    // reads never throw - the legacy record is data, not an error
    assertEquals(other.id, store.get("p", right.id).basis);
    // T-268: the fixture ticket is born paused on its open basis, so the maintenance walk
    // goes through the resume path first (paused -> ready) - the gate still fires on
    // pairing writes only
    store.update("p", right.id, Map.of("status", "ready"));
    // unrelated maintenance still works on a wrongly-paired legacy ticket (this status
    // write also walks it into doctor's scan scope)
    store.update("p", right.id, Map.of("status", "in-review"));
    List<String> drift = store.inconsistencies("p");
    assertTrue(
        "doctor still reports the shipped violation (I2 unchanged): " + drift,
        drift.stream()
            .anyMatch(
                s ->
                    s.startsWith(right.id + ":")
                        && s.contains("joins back to right-leg ticket " + other.id)));
    // the correction is an API verb: re-point at the left-leg partner (no hand edit needed)
    store.update("p", right.id, Map.of("basis", req.id));
    assertEquals(req.id, store.get("p", right.id).basis);
    List<String> after = store.inconsistencies("p");
    assertTrue(
        "the healed pair is quiet again: " + after,
        after.stream().noneMatch(s -> s.startsWith(right.id + ":") && s.contains("joins back")));
  }
}
