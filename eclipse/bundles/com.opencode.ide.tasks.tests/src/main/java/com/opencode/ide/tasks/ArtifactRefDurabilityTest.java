package com.opencode.ide.tasks;

import static org.junit.Assert.assertEquals;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * T-271 - the durable artifact-ref contract: a file/path ref is recorded relative to a named base
 * (repo-relative, or {@code ../<root>/...} through the local root registry) so a checkout move or a
 * clone cannot break a few hundred refs at once (T-264 finding F3). The suite pins both durable
 * forms resolving, the refusal wording for a ref that cannot resolve, that history/comment lines
 * are never read, and that the migration verb rewrites refs only - idempotently, losslessly, and
 * without moving the stamps readiness weighs.
 *
 * <p>The fixture is the workspace shape that matters: {@code <workspace>/repo} (the store's
 * repository) and {@code <workspace>/Viewer} (a tracked checkout outside it) as SIBLINGS, plus a
 * {@code <workspace>/loose} directory that is under no known root at all.
 */
public class ArtifactRefDurabilityTest {

  private static final Gson GSON = new Gson();

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  /** The repository the store lives in ({@code <repo>/.harness/tasks}). */
  private Path repo;

  /** A tracked checkout OUTSIDE that repository (the MarkdownViewer situation). */
  private Path checkout;

  private Path storeRoot;
  private Path registryFile;
  private Path outside;

  @Before
  public void setUp() throws IOException {
    repo = tmp.newFolder("repo").toPath().toAbsolutePath().normalize();
    checkout = tmp.newFolder("Viewer").toPath().toAbsolutePath().normalize();
    outside = tmp.newFolder("loose").toPath().toAbsolutePath().normalize();
    Files.createDirectories(repo.resolve("docs"));
    Files.writeString(repo.resolve("docs").resolve("real.md"), "# real\n");
    Files.createDirectories(checkout.resolve("docs"));
    Files.writeString(checkout.resolve("docs").resolve("viewer.md"), "# viewer\n");
    Files.writeString(outside.resolve("log.txt"), "machine-local\n");
    storeRoot = repo.resolve(".harness").resolve("tasks");
    registryFile = tmp.getRoot().toPath().resolve("task-roots.json").toAbsolutePath().normalize();
    writeRegistry("{\"Viewer\": " + json(checkout.toString()) + "}");
  }

  // -- the write path (new refs are recorded durably) ---------------------

  @Test
  public void addArtifactRecordsARepoRelativeRefForATargetInsideTheRepo() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact(
        "p", t.id, "file", repo.resolve("docs").resolve("real.md").toString(), "note", "dev");

    Task recorded = store.get("p", t.id);
    assertEquals(
        "repo-relative, no registry involved", "docs/real.md", recorded.artifacts.get(0).ref());
    assertEquals(
        "the history entry records what was stored, append-only from there",
        "artifact:file:docs/real.md",
        recorded.history.get(recorded.history.size() - 1).action());
    assertEquals("the durable form resolves", List.of(), store.inconsistencies("p"));
  }

  @Test
  public void addArtifactRecordsANamedRootRefForARegisteredRoot() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact(
        "p", t.id, "file", checkout.resolve("docs").resolve("viewer.md").toString(), "note", "dev");

    assertEquals(
        "named-root form: ../<root-name>/<path under the root>",
        "../Viewer/docs/viewer.md",
        store.get("p", t.id).artifacts.get(0).ref());
    assertEquals("and it resolves through the registry", List.of(), store.inconsistencies("p"));
  }

  @Test
  public void addArtifactKeepsAnAbsoluteRefUnderNoKnownRoot() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    Path target = outside.resolve("log.txt");
    store.addArtifact("p", t.id, "file", target.toString(), "note", "dev");

    assertEquals(
        "no known root - the absolute path is still the truth, stored unchanged",
        target.toString(),
        store.get("p", t.id).artifacts.get(0).ref());
    assertEquals("and it resolves as stored", List.of(), store.inconsistencies("p"));
  }

  @Test
  public void nonPathKindsAreNeverRewritten() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "git", repo.resolve("docs").toString(), "a commit-ish", "dev");
    store.addArtifact("p", t.id, "url", "https://example.com/x", "", "dev");
    store.addArtifact("p", t.id, "doc", checkout.resolve("docs").toString(), "an id", "dev");

    List<String> refs = new ArrayList<>();
    for (Task.Artifact a : store.get("p", t.id).artifacts) {
      refs.add(a.ref());
    }
    assertEquals(
        "AGENTS.md's kinds: only file/path are filesystem paths",
        List.of(
            repo.resolve("docs").toString(),
            "https://example.com/x",
            checkout.resolve("docs").toString()),
        refs);
  }

  // -- the doctor (both forms resolve, a refusal when they cannot) --------

  @Test
  public void doctorResolvesANamedRootRefByTheLayoutConventionWhenNoRegistryExists()
      throws IOException {
    writeRegistry(""); // fresh machine: the mapping has not been bootstrapped yet
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "file", "../Viewer/docs/viewer.md", "", "dev");

    assertEquals(
        "a sibling checkout of that name resolves without configuration",
        List.of(),
        store.inconsistencies("p"));
  }

  @Test
  public void doctorRefusesARegisteredRootRefWhoseTargetIsGone() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "file", "../Viewer/docs/gone.md", "", "dev");

    assertEquals(
        "the refusal names the registered root it looked under",
        List.of(
            t.id
                + ": artifact file ref does not resolve under "
                + checkout
                + ": ../Viewer/docs/gone.md"),
        store.inconsistencies("p"));
  }

  @Test
  public void doctorRefusesANamedRootRefNoOneRegistered() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "file", "../Ghost/docs/x.md", "", "dev");

    assertEquals(
        "the refusal names the missing registry entry and the registry file itself",
        List.of(
            t.id
                + ": artifact file ref does not resolve (root 'Ghost' not in "
                + registryFile
                + "; not under "
                + repo
                + "): ../Ghost/docs/x.md"),
        store.inconsistencies("p"));
  }

  @Test
  public void doctorStillReportsAMissingPlainRelativeRefWithItsPreT271Message() {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "file", "docs/missing.md", "", "dev");

    assertEquals(
        "the legacy wording is a contract (TaskStoreSemanticsTest pins it too)",
        List.of(t.id + ": artifact file ref does not resolve under " + repo + ": docs/missing.md"),
        store.inconsistencies("p"));
  }

  @Test
  public void doctorNeverReadsHistoryOrCommentLines() throws IOException {
    TaskStore store = store();
    Task t = store.create("p", TaskStore.CreateSpec.of("a"));
    store.addArtifact("p", t.id, "file", "docs/real.md", "", "dev");
    store.addComment("p", t.id, "the log used to be at " + outside.resolve("gone.md"), "dev");

    // history entries are append-only records of what happened - they keep the absolute path of
    // the day forever, and the 84d472c repoint deliberately never touched them. The doctor must
    // not read them (nor comments): a dead absolute path in history is history, not drift.
    Path file = storeRoot.resolve("p").resolve(t.id + ".md");
    JsonObject event = new JsonObject();
    event.addProperty("ts", "2026-11-30T10:00:00.000Z");
    event.addProperty("action", "artifact:file:C:\\gone\\x.md");
    event.addProperty("by", "old:server");
    Files.writeString(file, Files.readString(file) + GSON.toJson(event) + "\n");

    assertEquals("history and comments are never checked", List.of(), store.inconsistencies("p"));
  }

  // -- the migration (idempotent, lossless, history-silent) ---------------

  @Test
  public void migrationRewritesOnlyPathRefsAndNeverTouchesHistoryOrComments() throws IOException {
    Path file = seedOldFormTicket();
    TaskStore store = store();

    assertEquals(
        "the absolute refs resolve BEFORE the migration", List.of(), store.inconsistencies("p"));
    String before = Files.readString(file);
    Task beforeTask = store.get("p", "T-001");

    // dry run: the report is complete and not one byte moves
    Map<String, Object> dry = store.migrateArtifactRefs("p", true);
    assertEquals(Integer.valueOf(3), dry.get("artifacts_scanned"));
    assertEquals(Integer.valueOf(2), dry.get("artifacts_rewritten"));
    assertEquals("dry run writes nothing", before, Files.readString(file));

    Map<String, Object> run = store.migrateArtifactRefs("p", false);
    assertEquals(Integer.valueOf(2), run.get("artifacts_rewritten"));
    assertEquals(List.of("T-001"), run.get("tickets_touched"));

    String after = Files.readString(file);
    Task afterTask = store.get("p", "T-001");

    // the two path-shaped refs became durable, the machine-local one stayed absolute
    assertEquals("docs/real.md", afterTask.artifacts.get(0).ref());
    assertEquals("../Viewer/docs/viewer.md", afterTask.artifacts.get(1).ref());
    assertEquals(
        "no known root: kept as recorded",
        outside.resolve("log.txt").toString(),
        afterTask.artifacts.get(2).ref());

    // git/url/doc are out of scope - including a doc ref shaped like a path
    assertEquals("abc1234", afterTask.artifacts.get(3).ref());
    assertEquals("https://example.com/x", afterTask.artifacts.get(4).ref());
    assertEquals(
        "doc kind is an id kind, not a path kind",
        repo.resolve("docs").resolve("real.md").toString(),
        afterTask.artifacts.get(5).ref());

    // no information loss: note/by/ts and the artifact count survive the rewrite
    assertEquals(beforeTask.artifacts.size(), afterTask.artifacts.size());
    assertEquals("keep this note", afterTask.artifacts.get(0).note());
    assertEquals("old:server", afterTask.artifacts.get(0).by());
    assertEquals(beforeTask.artifacts.get(0).ts(), afterTask.artifacts.get(0).ts());
    assertEquals(beforeTask.artifacts.get(1).ts(), afterTask.artifacts.get(1).ts());

    // history and comments are byte-identical sections - only the Artifacts ref strings moved
    assertEquals(
        "history section unchanged", section(before, "History"), section(after, "History"));
    assertEquals(
        "comment section unchanged", section(before, "Comments"), section(after, "Comments"));
    assertEquals("frontmatter unchanged", frontmatter(before), frontmatter(after));

    // and inside the artifacts the change is EXACTLY the two ref strings: reconstruct the
    // after-state from the before-state by substituting those two refs and demand byte equality
    // (any reformat, drop or collateral rewrite of the git/url/doc lines would fail here)
    String reconstructed =
        String.join("\n", section(before, "Artifacts"))
            .replace(
                "\"kind\":\"file\",\"ref\":"
                    + json(repo.resolve("docs").resolve("real.md").toString()),
                "\"kind\":\"file\",\"ref\":" + json("docs/real.md"))
            .replace(
                "\"kind\":\"file\",\"ref\":"
                    + json(checkout.resolve("docs").resolve("viewer.md").toString()),
                "\"kind\":\"file\",\"ref\":" + json("../Viewer/docs/viewer.md"));
    assertEquals(
        "the migration moved exactly two ref strings and nothing else",
        reconstructed,
        String.join("\n", section(after, "Artifacts")));

    // the stamps readiness weighs do not move (bookkeeping, D-003)
    assertEquals(beforeTask.updatedAt, afterTask.updatedAt);
    assertEquals(beforeTask.inputsChangedAt, afterTask.inputsChangedAt);

    // the doctor is green AFTER, with the migrated forms in place
    assertEquals(List.of(), store.inconsistencies("p"));
  }

  @Test
  public void migrationIsIdempotentASecondRunChangesNoBytes() throws IOException {
    Path file = seedOldFormTicket();
    TaskStore store = store();
    store.migrateArtifactRefs("p", false);
    String migrated = Files.readString(file);

    Map<String, Object> again = store.migrateArtifactRefs("p", false);
    assertEquals("nothing left to rewrite", Integer.valueOf(0), again.get("artifacts_rewritten"));
    assertEquals(List.of(), again.get("tickets_touched"));
    assertEquals(
        "a second run is byte-identical - the verb is re-runnable against a live store",
        migrated,
        Files.readString(file));
  }

  // -- fixtures -------------------------------------------------------------

  /** The store over the fixture repo, with the fixture root registry injected. */
  private TaskStore store() {
    return new TaskStore(storeRoot, registryFile);
  }

  private void writeRegistry(String json) throws IOException {
    Files.writeString(registryFile, json, StandardCharsets.UTF_8);
  }

  /**
   * A ticket exactly as a pre-T-271 engine (the still-running old server) writes it: absolute refs
   * in the artifacts, the absolute path of the day in history and in a comment. Hand-written on
   * purpose - the write path no longer produces this shape, which is the point.
   */
  private Path seedOldFormTicket() throws IOException {
    Files.createDirectories(storeRoot.resolve("p"));
    Path file = storeRoot.resolve("p").resolve("T-001.md");
    StringBuilder b = new StringBuilder();
    b.append("---\n");
    b.append("id: T-001\n");
    b.append("title: [implementation] seeded in the pre-T-271 absolute form\n");
    b.append("type: bug\n");
    b.append("status: in-progress\n");
    b.append("priority: medium\n");
    b.append("role: developer\n");
    b.append("stage: implementation\n");
    b.append("model: null\n");
    b.append("story_points: 3\n");
    b.append("basis: null\n");
    b.append("assignee: null\n");
    b.append("resume_to: null\n");
    b.append("blocker: null\n");
    b.append("labels: []\n");
    b.append("acceptance_criteria: []\n");
    b.append("created_at: 2026-11-30T10:00:00.000Z\n");
    b.append("updated_at: 2026-11-30T12:34:56.000Z\n");
    b.append("inputs_changed_at: 2026-11-30T12:34:56.000Z\n");
    b.append("---\n\n");
    b.append("Seeded by hand in the absolute form the old server still writes.\n\n");
    b.append("## Artifacts\n");
    b.append(
        artifactLine(
            "file",
            repo.resolve("docs").resolve("real.md").toString(),
            "keep this note",
            "old:server",
            "2026-11-30T10:01:00.000Z"));
    b.append("\n");
    b.append(
        artifactLine(
            "file",
            checkout.resolve("docs").resolve("viewer.md").toString(),
            "viewer file",
            "old:server",
            "2026-11-30T10:02:00.000Z"));
    b.append("\n");
    b.append(
        artifactLine(
            "file",
            outside.resolve("log.txt").toString(),
            "machine-local",
            "old:server",
            "2026-11-30T10:03:00.000Z"));
    b.append("\n");
    b.append(artifactLine("git", "abc1234", "a commit", "old:server", "2026-11-30T10:04:00.000Z"));
    b.append("\n");
    b.append(
        artifactLine("url", "https://example.com/x", "", "old:server", "2026-11-30T10:05:00.000Z"));
    b.append("\n");
    b.append(
        artifactLine(
            "doc",
            repo.resolve("docs").resolve("real.md").toString(),
            "doc kind keeps its path",
            "old:server",
            "2026-11-30T10:06:00.000Z"));
    b.append("\n\n");
    b.append("## Comments\n");
    JsonObject comment = new JsonObject();
    comment.addProperty("ts", "2026-11-30T10:07:00.000Z");
    comment.addProperty("by", "old:server");
    comment.addProperty(
        "text", "the evidence lived at " + outside.resolve("log.txt") + " back then");
    b.append(GSON.toJson(comment)).append("\n\n");
    b.append("## History\n");
    // note: the codec writes `by` only when set (a null `by` serializes as no key - the shape a
    // real `created` line has, e.g. T-271's), so the seed uses exactly the engine's own spelling
    b.append("{\"ts\":\"2026-11-30T10:00:00.000Z\",\"action\":\"created\"}\n");
    JsonObject seeded = new JsonObject();
    seeded.addProperty("ts", "2026-11-30T10:01:00.000Z");
    seeded.addProperty("action", "artifact:file:" + repo.resolve("docs").resolve("real.md"));
    seeded.addProperty("by", "old:server");
    b.append(GSON.toJson(seeded)).append("\n");
    Files.writeString(file, b.toString(), StandardCharsets.UTF_8);
    return file;
  }

  private static String artifactLine(String kind, String ref, String note, String by, String ts) {
    JsonObject o = new JsonObject();
    o.addProperty("kind", kind);
    o.addProperty("ref", ref);
    o.addProperty("note", note);
    o.addProperty("by", by);
    o.addProperty("ts", ts);
    return GSON.toJson(o);
  }

  /** A JSON string literal, for embedding a path inside a JSON record line. */
  private static String json(String value) {
    return GSON.toJson(value);
  }

  /** The exact lines of one managed section (heading and surrounding blanks excluded). */
  private static List<String> section(String file, String name) {
    List<String> out = new ArrayList<>();
    boolean inside = false;
    for (String line : file.split("\n", -1)) {
      if (line.startsWith("## ")) {
        inside = line.substring(3).trim().equals(name);
        continue;
      }
      if (inside && !line.isBlank()) {
        out.add(line);
      }
    }
    return out;
  }

  /** The frontmatter lines of a ticket file (everything between the two fences). */
  private static List<String> frontmatter(String file) {
    List<String> out = new ArrayList<>();
    boolean pastFirst = false;
    for (String line : file.split("\n", -1)) {
      if (line.equals("---")) {
        if (pastFirst) {
          break;
        }
        pastFirst = true;
        continue;
      }
      if (pastFirst) {
        out.add(line);
      }
    }
    return out;
  }
}
