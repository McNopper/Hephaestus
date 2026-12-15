package com.opencode.ide.chat.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.opencode.ide.chat.ChatPermissionDecision;
import com.opencode.ide.chat.ChatPermissionDialogGate;
import com.opencode.ide.client.ChatAttachment;
import com.opencode.ide.client.ChatRequest;
import com.opencode.ide.client.McpServerConfig;
import com.opencode.ide.client.OpencodeClient;
import com.opencode.ide.client.OpencodeConnectionException;
import com.opencode.ide.client.OpencodeEventListener;
import com.opencode.ide.client.OpencodeException;
import com.opencode.ide.client.activity.PermissionRequest;
import com.opencode.ide.client.model.Agent;
import com.opencode.ide.client.model.ChatEntry;
import com.opencode.ide.client.model.ChatMessageInfo;
import com.opencode.ide.client.model.ChatPart;
import com.opencode.ide.client.model.CommandInfo;
import com.opencode.ide.client.model.ConfigInfo;
import com.opencode.ide.client.model.FileDiff;
import com.opencode.ide.client.model.HealthStatus;
import com.opencode.ide.client.model.Model;
import com.opencode.ide.client.model.OpencodeEvent;
import com.opencode.ide.client.model.Provider;
import com.opencode.ide.client.model.ProviderList;
import com.opencode.ide.client.model.Session;
import com.opencode.ide.client.model.SessionContextUsage;
import com.opencode.ide.client.model.SessionGoal;
import com.opencode.ide.client.model.SessionStatus;
import com.opencode.ide.client.model.ShellResult;
import com.opencode.ide.client.model.VcsInfo;
import com.opencode.ide.tasks.Task;
import com.opencode.ide.tasks.TaskStore;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;

/**
 * Unit tests for the session logic extracted from the (formerly ~700-line) ChatView: sending
 * (session creation, model fallback, final render, failure notices), slash-command execution, the
 * TUI-style pending queue (typing ahead while a reply streams, auto-dispatch, edit/remove), abort,
 * undo/redo through the server's revert/unrevert endpoints (including the non-git-repo warning and
 * enablement), resume, live deltas, and disposal - against fake connection/renderer/host
 * collaborators, with inline executors (no SWT anywhere).
 */
public class ChatSessionControllerTest {

  private FakeConnection connection;
  private RecordingRenderer renderer;
  private FakeHost host;
  private ChatSessionController controller;

  @Before
  public void setUp() {
    connection = new FakeConnection();
    renderer = new RecordingRenderer();
    host = new FakeHost();
    controller = new ChatSessionController(connection, renderer, host);
  }

  // ---------- sending ----------

  /**
   * Runs every queued background task until the queue is empty - tasks may schedule further tasks
   * (the send-settle inbox refresh does), which a plain forEach cannot tolerate
   * (ConcurrentModificationException).
   */
  private void drainBackground() {
    while (!host.queuedBackground.isEmpty()) {
      host.queuedBackground.remove(0).run();
    }
  }

  @Test
  public void sendCreatesSessionEchoesPromptAndRendersFinalReply() {
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", "high", "sys", "hello"));

    assertEquals(List.of("hello"), renderer.users);
    assertEquals(1, connection.client.requests.size());
    assertEquals(
        new ChatRequest("ses_1", "build", "prov", "m1", "high", "sys", "hello"),
        connection.client.requests.get(0));
    assertTrue(
        "final render expected, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_1:done||prov/mod|"));
    assertEquals(List.of("Session ses_1"), host.statuses);
    assertFalse(controller.isSending());
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
    // explicit model pick: no default-model lookups against the server
    assertEquals(0, connection.client.configCalls);
    assertEquals(0, connection.client.providersCalls);
    // the original log markers
    assertTrue(host.infos.contains("send: begin (5 chars)"));
    assertTrue(host.infos.contains("send job: running"));
  }

  /**
   * REGRESSION (live 2026-09-20): a chat session created WITHOUT the connection's working directory
   * lands in the shared service's home scope - wrong agents, wrong config, wrong permissions. The
   * session must be created against the connection's working directory.
   */
  @Test
  public void sessionIsCreatedScopedToTheConnectionsWorkingDirectory() {
    connection.workingDirectory = "C:/work/repo";
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", "high", "sys", "hello"));

    assertEquals(List.of(Path.of("C:/work/repo")), connection.client.createdSessionDirs);
  }

  /** No working directory (e.g. a dedicated remote) stays unscoped. */
  @Test
  public void sessionCreationWithoutWorkingDirectoryStaysUnscoped() {
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", "high", "sys", "hello"));

    assertEquals(1, connection.client.createdSessionDirs.size());
    assertNull(connection.client.createdSessionDirs.get(0));
  }

  @Test
  public void sendFinalRenderCarriesToolParts() {
    connection.client.reply =
        new ChatEntry(
            new ChatMessageInfo(
                "msg_t",
                "ses_1",
                "assistant",
                null,
                null,
                null,
                null,
                null,
                null,
                "prov",
                "mod",
                null,
                null,
                1_700_000_000_000L),
            List.of(
                new ChatPart("text", "done", null, null),
                new ChatPart("tool", null, "read", new ChatPart.ToolState("completed")),
                new ChatPart("tool", null, "cmake_build", new ChatPart.ToolState("error")),
                new ChatPart("step-start", null, null, null)));
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "tool lines expected in the final render, got: " + renderer.assistants,
        renderer.assistants.contains(
            "final:msg_t:done||prov/mod|read/completed,cmake_build/error"));
  }

  @Test
  public void sendWithoutExplicitModelUsesRememberedDefault() {
    controller.setDefaultModel("prov", "m1");
    controller.send(new ChatSessionController.OutgoingMessage(null, null, null, null, null, "hi"));

    assertEquals(1, connection.client.requests.size());
    assertEquals("prov", connection.client.requests.get(0).providerId());
    assertEquals("m1", connection.client.requests.get(0).modelId());
    assertEquals(0, connection.client.configCalls);
    assertEquals(0, connection.client.providersCalls);
  }

  @Test
  public void sendWithoutAnyModelShowsNoticeAndSendsNothing() {
    // no remembered default; client reports no providers -> nothing resolvable
    controller.send(new ChatSessionController.OutgoingMessage(null, null, null, null, null, "hi"));

    assertEquals(List.of("⚠ No model available on the server."), renderer.notices);
    assertTrue(connection.client.requests.isEmpty());
    assertFalse(controller.isSending());
    assertEquals(Boolean.TRUE, host.sendingStates.get(0));
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
  }

  @Test
  public void sendFailureShowsNoticeAndStopsSending() {
    connection.client.sendFailure = new OpencodeException("boom");
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertEquals(List.of("⚠ Send failed: boom"), renderer.notices);
    assertTrue(renderer.assistants.isEmpty());
    assertFalse(controller.isSending());
  }

  /**
   * T-071 / FR-CP-01 AC2 (transcript oracle): a prompt sent WITH attachments echoes into the
   * transcript carrying its attachment views - one {@code name|kind} per file, so the renderer
   * draws the compact rows above the prompt text inside the user bubble.
   *
   * <p>T-204 (cross-platform): the attachment path AND the expected view name are built from the
   * platform's own temp dir with {@code Path.resolve}/{@code Path.getFileName} - the same platform
   * logic {@code ChatAttachment.of} uses - so the expectation evaluates to the concrete,
   * separator-free "pic.png|image,notes.txt|file" on Windows AND Linux. The pre-T-204 input was the
   * Windows literal {@code C:\tmp\pic.png}, which parses as ONE file name on Linux (where {@code \}
   * is not a separator) and broke the ubuntu leg.
   */
  @Test
  public void promptWithAttachmentsEchoesIntoTheTranscriptWithAttachmentViews() {
    // T-204: platform-derived input - tmpdir + resolve keeps separator parsing with the platform,
    // so getFileName() is "pic.png" on Windows AND Linux.
    Path picPath = Path.of(System.getProperty("java.io.tmpdir")).resolve("pic.png");

    controller.send(
        new ChatSessionController.OutgoingMessage(
            null,
            null,
            null,
            null,
            null,
            "look at these",
            List.of(
                ChatAttachment.of(picPath),
                new ChatAttachment("file:///tmp/notes.txt", "notes.txt"))));

    assertEquals("look at these", renderer.users.get(renderer.users.size() - 1));
    // T-204: expectation from the same platform logic production uses (Path.getFileName) - it
    // evaluates to the CONCRETE "pic.png|image,notes.txt|file" on every platform
    assertEquals(
        picPath.getFileName() + "|image,notes.txt|file",
        renderer.attachments.get(renderer.attachments.size() - 1));
  }

  /** T-071 AC3 (no-regression oracle): a plain prompt still echoes text-only. */
  @Test
  public void promptWithoutAttachmentsEchoesTextOnly() {
    controller.send(
        new ChatSessionController.OutgoingMessage(null, null, null, null, null, "plain"));

    assertEquals("plain", renderer.users.get(renderer.users.size() - 1));
    assertTrue("no attachment views for a plain prompt", renderer.attachments.isEmpty());
  }

  /**
   * CP-04 AC1 (FR-CP-04): after the turn settles, the chat gets the files THAT turn changed - read
   * from the reply's own message-scoped {@code session.diff}, keyed by the reply's id.
   */
  @Test
  public void afterEachTurnTheChatSurfacesTheChangedFilesFromSessionDiff() {
    controller.subscribe();
    connection.client.reply = entry("msg_turn1", "assistant", "done");
    connection.client.sessionDiffs =
        List.of(
            new FileDiff("a.txt", "1", "2", "--- a\n+++ b"), new FileDiff("b.js", "1", "2", "+x"));

    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "go"));

    assertEquals(1, connection.client.diffCalls.size());
    assertTrue(
        "the diff is scoped to the reply message, not the whole session",
        connection.client.diffCalls.get(0).endsWith(":msg_turn1"));
    assertEquals(1, renderer.changedFiles.size());
    assertTrue(renderer.changedFiles.get(0), renderer.changedFiles.get(0).endsWith("|a.txt,b.js"));
  }

  /** CP-04: a turn that changed nothing gets no row - the honest empty, never a placeholder. */
  @Test
  public void noChangedFilesRowWhenTheTurnChangedNothing() {
    controller.subscribe();
    connection.client.reply = entry("msg_turn2", "assistant", "done");
    connection.client.sessionDiffs = List.of();

    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "quiet"));

    assertEquals(1, connection.client.diffCalls.size());
    assertTrue("no changed files -> no row", renderer.changedFiles.isEmpty());
  }

  /**
   * CP-04 AC1 on the COMMAND settle path (sendCommand -> runCommandJob): a slash-command turn
   * settles like a prompt turn, so FR-CP-04 ("WHEN a turn completes edits", no path carve-out)
   * surfaces the same per-turn changed-files row here - the row lives at the shared settle point,
   * not in the prompt-only job.
   */
  @Test
  public void commandTurnAlsoSurfacesTheChangedFilesFromSessionDiff() {
    controller.subscribe();
    connection.client.reply = entry("msg_cmd1", "assistant", "done");
    connection.client.sessionDiffs =
        List.of(
            new FileDiff("a.txt", "1", "2", "--- a\n+++ b"), new FileDiff("b.js", "1", "2", "+x"));

    controller.sendCommand(commandSelection("/build now", "build", List.of("now")));

    assertEquals(1, connection.client.diffCalls.size());
    assertTrue(
        "the diff is scoped to the command's reply message",
        connection.client.diffCalls.get(0).endsWith(":msg_cmd1"));
    assertEquals(1, renderer.changedFiles.size());
    assertTrue(renderer.changedFiles.get(0), renderer.changedFiles.get(0).endsWith("|a.txt,b.js"));
    assertFalse(controller.isSending());
  }

  /**
   * CP-04 AC1 on the TIMEOUT-RECOVERED settle path (finalizeLateReply): a reply that outlived the
   * POST budget and settles from history surfaces the row too - the same shared settle point.
   */
  @Test
  public void timeoutRecoveredReplyAlsoSurfacesTheChangedFiles() {
    connection.client.sendFailure = promptTimeout();
    connection.client.history =
        List.of(entry("u1", "user", "hi"), entry("msg_late", "assistant", "late done"));
    connection.client.sessionDiffs = List.of(new FileDiff("late.txt", "1", "2", "+late"));

    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertEquals(1, connection.client.diffCalls.size());
    assertTrue(
        "the diff is scoped to the recovered reply's message",
        connection.client.diffCalls.get(0).endsWith(":msg_late"));
    assertEquals(1, renderer.changedFiles.size());
    assertTrue(renderer.changedFiles.get(0), renderer.changedFiles.get(0).endsWith("|late.txt"));
  }

  /**
   * CP-04 AC2: the in-chat diff surface opens from the row with data from {@code session.diff}
   * (message-scoped) - the controller reads the client verb only, so no git-CLI side read enters
   * the path (AC3).
   */
  @Test
  public void showDiffReadsSessionDiffAndHandsThePatchToTheRenderer() {
    connection.client.sessionDiffs =
        List.of(new FileDiff("a.txt", "1", "2", "--- a\n+++ b\n+changed"));

    controller.showDiff("msg_turn3", "a.txt");

    assertEquals(1, connection.client.diffCalls.size());
    assertTrue(connection.client.diffCalls.get(0).endsWith(":msg_turn3"));
    assertEquals(1, renderer.diffs.size());
    assertEquals("a.txt|--- a\n+++ b\n+changed", renderer.diffs.get(0));
  }

  /** CP-06 AC2: the per-turn usage line renders ONLY when the turn reports figures. */
  @Test
  public void perTurnUsageLabelRendersOnlyWhenTheTurnReportsUsage() {
    assertEquals("", ChatSessionController.turnUsageLabel(null, null));
    assertEquals("", ChatSessionController.turnUsageLabel(0.0, new Session.Tokens(0, 0, 0, null)));
    assertEquals("", ChatSessionController.turnUsageLabel(0.004, null));
    assertEquals(
        "1.2K tok",
        ChatSessionController.turnUsageLabel(null, new Session.Tokens(1150, 40, 0, null)));
    assertEquals(
        "1.2K tok \u00b7 $1.25",
        ChatSessionController.turnUsageLabel(1.25, new Session.Tokens(1150, 40, 0, null)));
  }

  /** CP-06 AC2: the suffix keeps the model label and vanishes with the figures (no regression). */
  @Test
  public void metaWithUsageKeepsTheModelLabelAndIsInvisibleWithoutUsage() {
    assertEquals("prov/model", ChatSessionController.metaWithUsage("prov/model", null, null));
    assertEquals(
        "prov/model",
        ChatSessionController.metaWithUsage("prov/model", 0.0, new Session.Tokens(0, 0, 0, null)));
    assertEquals(
        "prov/model \u00b7 $1.25", ChatSessionController.metaWithUsage("prov/model", 1.25, null));
    assertEquals("$1.25", ChatSessionController.metaWithUsage("", 1.25, null));
  }

  /**
   * CP-06 AC2 - C3's HISTORY site, a DRIVE-LEVEL oracle: a resumed history whose assistant row
   * carries cost AND tokens renders a meta line with the usage suffix appended to the model label.
   * The two tests above pin turnUsageLabel/metaWithUsage as pure helpers on literals; this one pins
   * the history row BUILD composing them, so an implementation calling the helpers at only the live
   * site fails this row assertion.
   */
  @Test
  public void historyRenderComposesTheTurnUsageIntoTheAssistantRowsMeta() {
    connection.client.history =
        List.of(
            entry("u1", "user", "hi"),
            assistantUsageEntry("a1", 1.25, tokens(60000, 1000, 500, 100, 10)));

    controller.resume("ses_42");

    assertEquals(1, renderer.histories.size());
    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals("user rows stay usage-less", "prov/mod", rows.get(0).get("meta"));
    assertEquals(
        "the rendered assistant row carries the composed usage suffix",
        "prov/mod \u00b7 61.6K tok \u00b7 $1.25",
        rows.get(1).get("meta"));
  }

  /**
   * CP-06 AC2 - C3's LIVE/FINAL site, a DRIVE-LEVEL oracle: a settled reply carrying cost AND
   * tokens renders the final meta through the settle path (metaFor) with the usage suffix. The two
   * drive-level oracles together decide C3's "applied at BOTH meta sites" - a partial wiring
   * (helpers correct, called at only one site) fails exactly one of them.
   */
  @Test
  public void finalRenderComposesTheTurnUsageIntoTheSettledReplysMeta() {
    connection.client.reply =
        new ChatEntry(
            new ChatMessageInfo(
                "msg_u",
                "ses_1",
                "assistant",
                null,
                null,
                null,
                null,
                1.25,
                tokens(1150, 40, 0, 0, 0),
                "prov",
                "mod",
                null,
                null,
                1_700_000_000_000L),
            List.of(new ChatPart("text", "done", null, null)));

    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "the settled final render must carry the composed usage suffix, got: "
            + renderer.assistants,
        renderer.assistants.contains("final:msg_u:done||prov/mod \u00b7 1.2K tok \u00b7 $1.25|"));
  }

  // ---------- in-chat session switcher (chat parity CP-05) ----------

  /**
   * CP-05 AC1: the switcher's data - recent sessions newest-first by the server's update stamp and
   * capped (the dialog shows what the FR calls the location's RECENT sessions, not the whole log).
   */
  @Test
  public void recentSessionsAreSortedNewestFirstAndCapped() throws OpencodeException {
    List<Session> sessions = new ArrayList<>();
    for (int i = 0; i < 25; i++) {
      sessions.add(
          new Session(
              "ses_" + i,
              null,
              "t" + i,
              null,
              null,
              null,
              new Session.Time(0, i, 0),
              null,
              null,
              null,
              null));
    }
    connection.client.sessions = sessions;

    List<Session> recent = controller.recentSessions();

    assertEquals(ChatSessionController.SWITCHER_LIMIT, recent.size());
    assertEquals("newest first", "ses_24", recent.get(0).id());
  }

  /** CP-05 AC1: the load runs off the UI thread and is delivered back on it (no paint blocking). */
  @Test
  public void loadRecentSessionsDeliversOnTheUiThread() {
    connection.client.sessions =
        List.of(new Session("ses_9", null, "n", null, null, null, null, null, null, null, null));
    List<List<Session>> delivered = new ArrayList<>();

    controller.loadRecentSessions(
        delivered::add,
        error -> {
          throw new AssertionError(error);
        });

    assertEquals(1, delivered.size());
    assertEquals("ses_9", delivered.get(0).get(0).id());
  }

  /**
   * CP-05 AC2: delete goes through the client verb, and deleting the BOUND session unbinds the chat
   * in place (startNewSession) - never a transcript left bound to a dead session; deleting another
   * one keeps the binding.
   */
  @Test
  public void deleteSessionCallsTheVerbAndOnlyUnbindsTheBoundSession() {
    controller.resume("ses_other"); // binds ses_other

    controller.deleteSession("ses_third"); // a different session
    assertEquals(List.of("ses_third"), connection.client.deleteCalls);
    assertEquals("deleting another session keeps the binding", "ses_other", controller.sessionId());

    controller.deleteSession("ses_other"); // the bound one
    assertEquals(java.util.Arrays.asList("ses_third", "ses_other"), connection.client.deleteCalls);
    assertNull("the bound session is unbound on delete", controller.sessionId());
  }

  // ---------- inline shell mode (chat parity CP-02) ----------

  /**
   * T-072 AC3 (denial oracle, NFR-SEC-001): a permission DENIAL reaches the chat as a non-executed
   * status from the SERVER - the strip shows the status with no output, and the chat added no
   * bypass around the ask row (the ask row's own delivery of {@code permission: shell} is asserted
   * in ChatPermissionsTest).
   */
  @Test
  public void inlineShellDeniedByTheServerRendersADeniedStripWithNoOutput() {
    connection.client.shellResult = new ShellResult(null, null, "rm -rf build", "denied", null);

    controller.runInlineShell("rm -rf build");

    assertEquals(1, renderer.shells.size());
    assertEquals("rm -rf build|null|denied", renderer.shells.get(0));
  }

  @Test
  public void inlineShellCommandParsesTheComposerLine() {
    assertEquals("git status", ChatSessionController.inlineShellCommand("!git status"));
    assertEquals("git status", ChatSessionController.inlineShellCommand("! git status"));
    assertNull(ChatSessionController.inlineShellCommand("explain this"));
    assertNull(ChatSessionController.inlineShellCommand("look! a bang")); // not at the start
    assertNull(ChatSessionController.inlineShellCommand("!")); // nothing runnable
    assertNull(ChatSessionController.inlineShellCommand(" ! space first"));
    assertNull(ChatSessionController.inlineShellCommand(null));
  }

  @Test
  public void runInlineShellEchoesRunsAndRendersTheOutputStrip() {
    controller.runInlineShell("git status");

    assertEquals(List.of("!git status"), renderer.users);
    // the session is created on first use, then the adopted runShell verb runs
    assertEquals(List.of("ses_1:git status"), connection.client.shellCalls);
    assertEquals(List.of("git status|ok|exited"), renderer.shells);
    assertFalse(controller.isSending()); // a shell run is never a sending state
  }

  @Test
  public void runInlineShellFailureRendersAFailedStrip() {
    connection.client.shellFailure = new OpencodeException("no shell message appeared");
    controller.runInlineShell("sleep 500");

    assertEquals(List.of("sleep 500|null|failed: no shell message appeared"), renderer.shells);
    assertTrue(connection.client.shellCalls.contains("ses_1:sleep 500"));
  }

  @Test
  public void runInlineShellBlankCommandShowsNotice() {
    controller.runInlineShell("   ");

    assertEquals(List.of("⚠ Empty shell command - nothing to run."), renderer.notices);
    assertTrue(renderer.users.isEmpty());
    assertTrue(connection.client.shellCalls.isEmpty());
  }

  @Test
  public void runInlineShellWorksWhileAReplyIsInFlight() {
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    assertTrue(controller.isSending());

    controller.runInlineShell("git status");
    drainBackground();

    assertEquals(List.of("ses_1:git status"), connection.client.shellCalls);
    assertEquals(List.of("git status|ok|exited"), renderer.shells);
  }

  // ---------- inline web search (T-284) ----------

  @Test
  public void inlineWebsearchQueryParsesTheComposerLine() {
    assertEquals(
        "rust async runtime", ChatSessionController.inlineWebsearchQuery("?rust async runtime"));
    assertEquals(
        "rust async runtime", ChatSessionController.inlineWebsearchQuery("? rust async runtime"));
    assertNull(ChatSessionController.inlineWebsearchQuery("explain this"));
    assertNull(ChatSessionController.inlineWebsearchQuery("what?")); // not at the start
    assertNull(ChatSessionController.inlineWebsearchQuery("?")); // nothing searchable
    assertNull(ChatSessionController.inlineWebsearchQuery(" ? space first"));
    assertNull(ChatSessionController.inlineWebsearchQuery(null));
  }

  /**
   * The judge's flow: the provider list first (the pure read), then the search with NO providerID
   * (the server picks its default - live probe 2026-12-15) - and the strip rides the EXISTING
   * appendShell channel. A search is session-less: no session is created.
   */
  @Test
  public void runWebsearchReadsProvidersThenSearchesAndRendersTheResultStrip() {
    connection.client.websearchProviders = List.of(Map.of("id", "tinyfish", "name", "TinyFish"));
    connection.client.websearchResult =
        Map.of("providerID", "tinyfish", "results", List.of(Map.of("url", "https://example.com")));

    controller.runWebsearch("opencode v2");
    drainBackground();

    assertEquals(List.of("?opencode v2"), renderer.users);
    assertEquals(1, connection.client.websearchProviderCalls);
    assertEquals(List.of("opencode v2|null"), connection.client.websearchCalls);
    assertEquals(
        List.of(
            "websearch opencode v2|"
                + WebsearchBlocks.resultText(connection.client.websearchResult)
                + "|completed"),
        renderer.shells);
    assertFalse(controller.isSending()); // a search is never a sending state
    assertTrue("a search is session-less", connection.client.createdSessions.isEmpty());
    assertTrue(
        "the strip's command names the action, not a shell invocation",
        renderer.shells.get(0).startsWith("websearch opencode v2|"));
  }

  /** An empty provider list means nothing to search with - the search call never happens. */
  @Test
  public void runWebsearchWithoutProvidersSkipsTheSearch() {
    controller.runWebsearch("opencode v2");
    drainBackground();

    assertEquals(1, connection.client.websearchProviderCalls);
    assertTrue(connection.client.websearchCalls.isEmpty());
    assertEquals(
        List.of("websearch opencode v2|null|no web search providers are configured on the server"),
        renderer.shells);
  }

  /** A failed provider read renders the failed strip - the search never happens. */
  @Test
  public void runWebsearchProviderReadFailureRendersAFailedStripWithoutSearching() {
    connection.client.websearchProvidersFailure = new OpencodeException("providers unavailable");

    controller.runWebsearch("opencode v2");
    drainBackground();

    assertEquals(
        List.of("websearch opencode v2|null|failed: providers unavailable"), renderer.shells);
    assertTrue(connection.client.websearchCalls.isEmpty());
  }

  @Test
  public void runWebsearchFailureRendersAFailedStrip() {
    connection.client.websearchProviders = List.of(Map.of("id", "exa", "name", "Exa"));
    connection.client.websearchFailure = new OpencodeException("the search timed out");

    controller.runWebsearch("opencode v2");
    drainBackground();

    assertEquals(1, connection.client.websearchProviderCalls);
    assertEquals(
        List.of("websearch opencode v2|null|failed: the search timed out"), renderer.shells);
  }

  @Test
  public void runWebsearchBlankQueryShowsNotice() {
    controller.runWebsearch("   ");

    assertEquals(List.of("⚠ Empty web search - nothing to search for."), renderer.notices);
    assertTrue(renderer.users.isEmpty());
    assertEquals(0, connection.client.websearchProviderCalls);
    assertTrue(connection.client.websearchCalls.isEmpty());
  }

  @Test
  public void runWebsearchWorksWhileAReplyIsInFlight() {
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    assertTrue(controller.isSending());

    connection.client.websearchProviders = List.of(Map.of("id", "exa", "name", "Exa"));
    connection.client.websearchResult = Map.of("providerID", "exa", "results", List.of());
    controller.runWebsearch("opencode v2");
    drainBackground();

    assertEquals(1, connection.client.websearchProviderCalls);
    assertEquals(List.of("opencode v2|null"), connection.client.websearchCalls);
    assertEquals(
        List.of(
            "websearch opencode v2|"
                + WebsearchBlocks.resultText(connection.client.websearchResult)
                + "|completed"),
        renderer.shells);
  }

  @Test
  public void resumeReplaysShellRunsAsTranscriptRows() {
    connection.client.history =
        List.of(
            entry("u1", "user", "list them"),
            shellEntry("msg_sh", "git status", "On branch main", "exited"));
    controller.resume("ses_42");

    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals(2, rows.size());
    assertEquals("shell", rows.get(1).get("role"));
    assertEquals("msg_sh", rows.get(1).get("id"));
    assertEquals("git status", rows.get(1).get("command"));
    assertEquals("On branch main", rows.get(1).get("output"));
    assertEquals("exited", rows.get(1).get("status"));
  }

  /**
   * T-147: a compaction replays as its own {@code role=compaction} divider row carrying the TUI
   * payload (status/label/content/cancelled/usage) - the defect history here was an empty assistant
   * bubble standing in for the compact, which read as "compact does not work" (live joint test
   * 2026-11-16).
   */
  @Test
  public void resumeReplaysCompactionAsTuiDividerRow() {
    connection.client.history =
        List.of(
            entry("u1", "user", "list them"),
            compactionEntry(
                "msg_c1",
                new ChatEntry.Compaction(
                    "completed",
                    "## Objective\n- the earlier context, summarized",
                    null,
                    null,
                    false)));
    controller.resume("ses_43");
    drainBackground();

    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals(2, rows.size());
    assertEquals("compaction", rows.get(1).get("role"));
    assertEquals("msg_c1", rows.get(1).get("id"));
    assertEquals("completed", rows.get(1).get("status"));
    assertEquals("Compaction", rows.get(1).get("label"));
    assertEquals("## Objective\n- the earlier context, summarized", rows.get(1).get("text"));
    assertEquals(false, rows.get(1).get("cancelled"));
    assertEquals("", rows.get(1).get("usage"));
  }

  /**
   * T-147: the TUI suffix rules reach the history row - a provider compaction gets the "Provider
   * compaction" label, a cancellation the cancelled flag, billed tokens the usage suffix in the
   * TUI's compact number format.
   */
  @Test
  public void compactionRowCarriesLabelCancelledAndUsage() {
    connection.client.history =
        List.of(
            compactionEntry(
                "msg_c2", new ChatEntry.Compaction("completed", "kept", null, null, true)),
            compactionEntry(
                "msg_c3", new ChatEntry.Compaction("failed", null, "aborted", "aborted", false)),
            new ChatEntry(
                new ChatMessageInfo(
                    "msg_c4",
                    "ses_1",
                    "compaction",
                    null,
                    null,
                    null,
                    null,
                    null,
                    new Session.Tokens(1234, 300, 0, new Session.Cache(567, 0)),
                    null,
                    null,
                    null,
                    null,
                    0L),
                List.of(),
                null,
                null,
                new ChatEntry.Compaction("completed", "billed", null, null, false)));
    controller.resume("ses_44");
    drainBackground();

    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals(3, rows.size());
    assertEquals("Provider compaction", rows.get(0).get("label"));
    assertEquals(true, rows.get(1).get("cancelled"));
    assertEquals("", rows.get(1).get("text")); // a cancellation shows no body (TUI text())
    assertEquals("1.8K in · 300 out", rows.get(2).get("usage")); // 1234+567 -> 1.8K (TUI number)
  }

  // ---------- late replies (POST budget exceeded) ----------

  @Test
  public void sendTimeoutWithIdleSessionSettlesFromHistory() {
    connection.client.sendFailure = promptTimeout();
    connection.client.history =
        List.of(entry("u1", "user", "hi"), entry("msg_9", "assistant", "late done"));
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "late final render expected, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_9:late done||prov/mod|"));
    assertTrue(
        "no failure notice expected, got: " + renderer.notices,
        renderer.notices.stream().noneMatch(n -> n.startsWith("⚠")));
    assertFalse(controller.isSending());
  }

  @Test
  public void sendTimeoutWithBusySessionWatchesThenSettlesFromHistory() {
    ChatSessionController tight =
        new ChatSessionController(
            connection, renderer, host, Duration.ofMillis(1), Duration.ofMinutes(30));
    connection.client.sendFailure = promptTimeout();
    connection.client.busyPolls = 1; // recovery probe sees busy, watcher poll sees idle
    connection.client.history =
        List.of(entry("u1", "user", "hi"), entry("msg_9", "assistant", "late done"));
    tight.send(new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    // No still-running banner anymore (user feedback 2026-09-18): a
    // long generation is normal - the watcher runs silently and the
    // only notice is the completion one
    assertFalse(
        "no banner notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.startsWith("\u23f3")));
    assertTrue(
        "late final render expected, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_9:late done||prov/mod|"));
    assertFalse(tight.isSending());
    assertTrue(connection.client.abortCalls.isEmpty());
  }

  @Test
  public void replyWaitTimeoutHandsOffToTheLateReplyWatcher() {
    // B-024: the reply-wait budget/no-progress expiry
    // (OpencodeException.ReplyTimeout) takes the same recovery path as
    // the POST HTTP timeout - no "Send failed" notice, the late-reply
    // watcher settles the reply from history once the session goes idle.
    ChatSessionController tight =
        new ChatSessionController(
            connection, renderer, host, Duration.ofMillis(1), Duration.ofMinutes(30));
    connection.client.sendFailure =
        new OpencodeException.ReplyTimeout(
            "opencode ses_1: no reply progress for 600s - the turn may still be working");
    connection.client.busyPolls = 1; // recovery probe sees busy, watcher poll sees idle
    connection.client.history =
        List.of(entry("u1", "user", "hi"), entry("msg_9", "assistant", "late done"));
    tight.send(new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "no failure notice expected, got: " + renderer.notices,
        renderer.notices.stream().noneMatch(n -> n.contains("Send failed")));
    assertTrue(
        "late final render expected, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_9:late done||prov/mod|"));
    assertFalse(tight.isSending());
  }

  @Test
  public void sendTimeoutStuckBusyIsAbortedAtTheCap() {
    ChatSessionController tight =
        new ChatSessionController(
            connection, renderer, host, Duration.ofMillis(1), Duration.ofMillis(20));
    connection.client.sendFailure = promptTimeout();
    connection.client.busyPolls = Integer.MAX_VALUE;
    tight.send(new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertEquals(List.of("ses_1"), connection.client.abortCalls);
    assertTrue(
        "aborted notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.contains("aborted")));
    assertFalse(tight.isSending());
  }

  @Test
  public void sendTimeoutWithoutAssistantReplyReportsIncomplete() {
    connection.client.sendFailure = promptTimeout();
    connection.client.history = List.of(entry("u1", "user", "hi"));
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "incomplete notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.contains("did not complete")));
    assertTrue(renderer.assistants.isEmpty());
    assertFalse(controller.isSending());
  }

  /**
   * REGRESSION (same stale-history class as the empty-bubble bug): a failed turn can leave a
   * PREVIOUS turn's assistant at the history tail (the projection can drop the queued user message
   * - observed live on the AgentNotFoundError turns). The late settle must never render stale
   * history as this turn's reply.
   */
  @Test
  public void sendTimeoutNeverSettlesAProvablyStaleAssistant() {
    connection.client.sendFailure = promptTimeout();
    long old = System.currentTimeMillis() - 3_600_000;
    ChatMessageInfo staleInfo =
        new ChatMessageInfo(
            "msg_old",
            "ses_1",
            "assistant",
            new Session.Time(old, old, 0),
            null,
            null,
            null,
            null,
            null,
            "prov",
            "mod",
            null,
            null,
            old);
    connection.client.history =
        List.of(new ChatEntry(staleInfo, List.of(new ChatPart("text", "stale reply", null, null))));
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "incomplete notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.contains("did not complete")));
    assertTrue(
        "stale history must not settle: " + renderer.assistants, renderer.assistants.isEmpty());
    assertFalse(controller.isSending());
  }

  /** The projection may legitimately drop the user echo - a FRESH tail assistant still settles. */
  @Test
  public void sendTimeoutSettlesAFreshAssistantEvenWithoutTheUserEcho() {
    connection.client.sendFailure = promptTimeout();
    long now = System.currentTimeMillis();
    ChatMessageInfo freshInfo =
        new ChatMessageInfo(
            "msg_new",
            "ses_1",
            "assistant",
            new Session.Time(now, now, 0),
            null,
            null,
            null,
            null,
            null,
            "prov",
            "mod",
            null,
            null,
            now);
    connection.client.history =
        List.of(new ChatEntry(freshInfo, List.of(new ChatPart("text", "fresh reply", null, null))));
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    assertTrue(
        "fresh reply must settle, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_new:fresh reply||prov/mod|"));
    assertFalse(controller.isSending());
  }

  private static OpencodeException promptTimeout() {
    return new OpencodeConnectionException(
        "opencode POST /session/ses_1/prompt timed out after 300s",
        new HttpTimeoutException("request timed out"));
  }

  @Test
  public void secondSendIsIgnoredWhileOneIsInFlight() {
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "first"));
    assertTrue(controller.isSending());

    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "second"));
    assertEquals(List.of("first"), renderer.users);

    host.holdBackground = false;
    drainBackground();
    assertFalse(controller.isSending());
    assertEquals(1, connection.client.requests.size());
    assertEquals("first", connection.client.requests.get(0).text());
  }

  // ---------- slash commands ----------

  @Test
  public void sendCommandCreatesSessionEchoesAndRunsTheCommand() {
    controller.sendCommand(commandSelection("/build debug it", "build", List.of("debug it")));

    assertEquals(List.of("/build debug it"), renderer.users);
    assertEquals(
        List.of(new FakeClient.CommandCall("ses_1", "build", List.of("debug it"))),
        connection.client.commandCalls);
    assertTrue(
        "final render expected, got: " + renderer.assistants,
        renderer.assistants.contains("final:msg_1:done||prov/mod|"));
    assertEquals(List.of("Session ses_1"), host.statuses);
    assertTrue(host.jobs.contains("Running opencode command build"));
    assertFalse(controller.isSending());
  }

  @Test
  public void sendCommandWithoutEchoTextEchoesReconstructedSlashText() {
    controller.sendCommand(commandSelection(" ", "build", List.of("now")));

    assertEquals(List.of("/build now"), renderer.users);
  }

  @Test
  public void secondCommandIsIgnoredWhileOneIsInFlight() {
    host.holdBackground = true;
    controller.sendCommand(commandSelection("/build one", "build", List.of("one")));
    assertTrue(controller.isSending());

    controller.sendCommand(commandSelection("/build two", "build", List.of("two")));
    assertEquals(List.of("/build one"), renderer.users);

    host.holdBackground = false;
    drainBackground();
    assertEquals(1, connection.client.commandCalls.size());
    assertFalse(controller.isSending());
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
  }

  @Test
  public void sendCommandFailureShowsNoticeAndStopsSending() {
    connection.client.commandFailure = new OpencodeException("boom");
    controller.sendCommand(commandSelection("/build", "build", List.of()));

    assertTrue(renderer.notices.contains("⚠ Command failed: boom"));
    assertFalse(controller.isSending());
  }

  @Test
  public void sendCommandIgnoresNullAndNonCommandSelections() {
    controller.sendCommand(null);
    controller.sendCommand(
        new CommandComposer.CommandSelection(CommandComposer.Kind.MESSAGE, null, List.of(), "hi"));

    assertTrue(renderer.users.isEmpty());
    assertTrue(connection.client.commandCalls.isEmpty());
    assertFalse(controller.isSending());
  }

  @Test
  public void commandReplySettlesTheStreamedBubble() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            null, "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.sendCommand(commandSelection("/build now", "build", List.of("now")));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"par\"}"));
    drainBackground();

    assertTrue(
        "final render must target the streamed mid, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.startsWith("final:msg_stream:")));
    assertTrue(renderer.assistants.contains("stop:msg_stream"));
  }

  private static CommandComposer.CommandSelection commandSelection(
      String text, String name, List<String> arguments) {
    return new CommandComposer.CommandSelection(
        CommandComposer.Kind.COMMAND, new CommandInfo(name, null), arguments, text);
  }

  // ---------- abort ----------

  @Test
  public void abortWhileSendingPostsAbortForTheSessionAndNotifies() {
    controller.resume("ses_9");
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    assertTrue(controller.isSending());

    controller.abort();
    assertTrue(
        "interrupted notice expected, got: " + renderer.notices,
        renderer.notices.contains("⏹ Aborted by user."));
    assertTrue(host.jobs.contains("Aborting opencode chat ses_9"));
    // the abort POST runs on the background job, never the calling thread
    assertTrue(connection.client.abortCalls.isEmpty());

    host.holdBackground = false;
    drainBackground();
    assertEquals(List.of("ses_9"), connection.client.abortCalls);
    // the aborted send job still completes (the server unblocks its reply
    // call) and re-enables the send button
    assertFalse(controller.isSending());
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
  }

  @Test
  public void abortWithoutSendOrSessionIsANoOp() {
    controller.abort();
    assertTrue(renderer.notices.isEmpty());
    assertTrue(connection.client.abortCalls.isEmpty());

    // sending, but the session is not created yet (first send job queued)
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    controller.abort();
    assertTrue("nothing to abort yet, got: " + renderer.notices, renderer.notices.isEmpty());

    drainBackground();
    assertTrue(connection.client.abortCalls.isEmpty());
    assertFalse(controller.isSending());
  }

  @Test
  public void abortReleasesAStuckReplyCallAndSubmitsTheQueue() {
    // user report 2026-09-16: after an abort whose reply POST never
    // unblocked, every later send silently queued forever. The settle
    // watch must release the view AND dispatch the queued submissions.
    ChatSessionController quick =
        new ChatSessionController(
            connection,
            renderer,
            host,
            Duration.ofMillis(5),
            Duration.ofMinutes(30),
            Duration.ofMillis(120));
    quick.resume("ses_9");
    host.holdBackground = true;
    quick.send(new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "first"));
    assertTrue(quick.isSending());
    quick.submit(
        null, new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "second"));
    assertEquals(List.of("second"), quick.queuedPrompts());

    quick.abort();
    // run ONLY the abort job; the send job stays held, so the reply POST
    // never settles and the settle watch must force the release
    host.queuedBackground.get(host.queuedBackground.size() - 1).run();

    assertTrue(
        "release notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.contains("view was released")));
    assertTrue(
        "the queued submission is dispatched (echo rendered)", renderer.users.contains("second"));
    assertTrue("the drained submission owns the in-flight flag", quick.isSending());

    host.holdBackground = false;
    drainBackground();
    assertEquals(
        "both messages went out, oldest first",
        List.of("first", "second"),
        connection.client.requests.stream().map(ChatRequest::text).toList());
    assertFalse(quick.isSending());
  }

  @Test
  public void abortFailureIsLoggedAndShownAsNotice() {
    connection.client.abortFailure = new OpencodeException("nope");
    controller.resume("ses_9");
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    controller.abort();
    host.holdBackground = false;
    drainBackground();

    assertEquals(1, connection.client.abortCalls.size());
    assertTrue(renderer.notices.contains("⚠ Abort failed: nope"));
    assertTrue(host.infos.contains("ERROR abort failed for session ses_9"));
  }

  /**
   * T-300 (AC1): the abort operation reclaims the aborted session's in-flight shells - the reclaim
   * step runs in the same abort flow, scoped to the session and the connection's working directory.
   * A failed abort skips the reclaim (nothing was aborted).
   */
  @Test
  public void abortReclaimsTheSessionShellsInTheSameAbortOperation() {
    connection.workingDirectory = "C:/work/repo";
    controller.resume("ses_9");
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    controller.abort();
    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("ses_9"), connection.client.abortCalls);
    assertEquals(List.of("ses_9:C:/work/repo"), connection.client.reclaimCalls);

    // the failed-abort path never reaches the reclaim
    connection.client.abortFailure = new OpencodeException("nope");
    connection.client.reclaimCalls.clear();
    controller.resume("ses_9");
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    controller.abort();
    host.holdBackground = false;
    drainBackground();
    assertTrue("no reclaim after a failed abort", connection.client.reclaimCalls.isEmpty());
  }

  /** T-300: the reclaim is best-effort - its failure never becomes an abort failure. */
  @Test
  public void abortSucceedsEvenWhenReclamationFails() {
    connection.client.reclaimFailure = new OpencodeException("shell list exploded");
    controller.resume("ses_9");
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    controller.abort();
    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("ses_9"), connection.client.abortCalls);
    assertTrue(
        "the reclamation failure is logged where it happened",
        host.infos.contains("ERROR abort reclamation failed for session ses_9"));
    assertFalse(
        "the user is not told the abort failed",
        renderer.notices.stream().anyMatch(n -> n.contains("Abort failed")));
    assertFalse(controller.isSending());
  }

  // ---------- pending queue (TUI-style typing ahead) ----------

  private static ChatSessionController.OutgoingMessage msg(String text) {
    return new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, text);
  }

  @Test
  public void submitWhileIdleSendsImmediately() {
    boolean queued = controller.submit(null, msg("hi"));

    assertFalse(queued);
    assertEquals(List.of("hi"), renderer.users);
    assertEquals(1, connection.client.requests.size());
    assertTrue(controller.queuedPrompts().isEmpty());
    assertFalse(controller.isSending());
  }

  @Test
  public void submitWhileSendingQueuesAndAutoSendsOnCompletion() {
    host.holdBackground = true;
    controller.send(msg("first"));
    assertTrue(controller.isSending());

    boolean queued = controller.submit(null, msg("second"));
    assertTrue(queued);
    assertEquals(List.of("first"), renderer.users); // the echo waits
    assertEquals(List.of("second"), controller.queuedPrompts());
    assertEquals(0, connection.client.requests.size()); // the send job is held
    assertTrue(host.infos.contains("queue: submission waiting (1 queued)"));

    host.holdBackground = false;
    drainBackground();

    // the first reply settled, the queued submission auto-dispatched
    assertEquals(List.of("first", "second"), renderer.users);
    assertEquals(2, connection.client.requests.size());
    assertEquals("second", connection.client.requests.get(1).text());
    assertTrue(controller.queuedPrompts().isEmpty());
    assertFalse(controller.isSending());
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
  }

  @Test
  public void queuedSubmissionsDispatchInOrder() {
    host.holdBackground = true;
    controller.send(msg("a"));
    controller.submit(null, msg("b"));
    controller.submit(null, msg("c"));
    controller.submit(null, msg("d"));
    assertEquals(List.of("b", "c", "d"), controller.queuedPrompts());

    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("a", "b", "c", "d"), renderer.users);
    assertEquals(4, connection.client.requests.size());
    for (int i = 0; i < 4; i++) {
      assertEquals(String.valueOf((char) ('a' + i)), connection.client.requests.get(i).text());
    }
    assertTrue(controller.queuedPrompts().isEmpty());
    assertFalse(controller.isSending());
  }

  @Test
  public void queuedCommandRunsAfterTheInFlightMessage() {
    host.holdBackground = true;
    controller.send(msg("first"));
    assertTrue(controller.submit(commandSelection("/build now", "build", List.of("now")), null));
    assertEquals(List.of("/build now"), controller.queuedPrompts());

    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("first", "/build now"), renderer.users);
    assertEquals(
        List.of(new FakeClient.CommandCall("ses_1", "build", List.of("now"))),
        connection.client.commandCalls);
    assertTrue(controller.queuedPrompts().isEmpty());
    assertFalse(controller.isSending());
  }

  @Test
  public void queuedPromptCanBeRemovedAndOutOfRangeRemovalIsSafe() {
    host.holdBackground = true;
    controller.send(msg("a"));
    controller.submit(null, msg("b"));
    controller.submit(null, msg("c"));

    assertEquals("b", controller.removeQueuedPrompt(0));
    assertNull(controller.removeQueuedPrompt(9));
    assertEquals(List.of("c"), controller.queuedPrompts());

    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("a", "c"), renderer.users); // "b" never sent
    assertEquals(2, connection.client.requests.size());
  }

  @Test
  public void invalidSubmissionsAreNeverQueued() {
    host.holdBackground = true;
    controller.send(msg("first"));

    assertFalse(controller.submit(null, null));
    assertFalse(
        controller.submit(
            new CommandComposer.CommandSelection(
                CommandComposer.Kind.MESSAGE, new CommandInfo("build", null), List.of(), "hi"),
            null));
    assertFalse(
        controller.submit(
            new CommandComposer.CommandSelection(
                CommandComposer.Kind.COMMAND, null, List.of(), null),
            null));
    assertTrue(controller.queuedPrompts().isEmpty());

    host.holdBackground = false;
    drainBackground();
    assertEquals(1, connection.client.requests.size());
  }

  @Test
  public void newSessionRefusalKeepsThePendingQueue() {
    host.holdBackground = true;
    controller.send(msg("first"));
    controller.submit(null, msg("queued"));

    controller.startNewSession();

    assertTrue(
        renderer.notices.contains(
            "⚠ A reply is still streaming - abort it before starting a new session."));
    assertEquals(List.of("queued"), controller.queuedPrompts());
  }

  @Test
  public void abortWithQueuedSubmissionSendsItAfterTheAbortedReplySettles() {
    controller.subscribe();
    controller.send(msg("hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(msg("again"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"par\"}"));
    controller.submit(null, msg("next"));
    assertTrue(controller.isSending());

    controller.abort();
    assertTrue(
        "abort must stop the cursor, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_stream")));
    assertTrue(renderer.notices.contains("⏹ Aborted by user."));

    // the aborted send job unblocks, then the queued submission auto-sends
    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of("ses_1"), connection.client.abortCalls);
    assertEquals(3, connection.client.requests.size()); // hello, again, next
    assertEquals("next", connection.client.requests.get(2).text());
    assertTrue(controller.queuedPrompts().isEmpty());
    assertFalse(controller.isSending());
    assertEquals(Boolean.FALSE, host.sendingStates.get(host.sendingStates.size() - 1));
  }

  // ---------- forking (TUI parity: at a message / from a queued request) ----------

  @Test
  public void forkAtMessageCallsForkSessionAndSwitchesToTheFork() {
    controller.resume("ses_42");

    controller.forkAt("msg_7");

    assertEquals(List.of(new FakeClient.ForkCall("ses_42", "msg_7")), connection.client.forkCalls);
    assertEquals(1, host.forks.size());
    assertEquals("ses_fork1", host.forks.get(0)[0]);
    assertEquals("ses_42", host.forks.get(0)[1]);
    assertNull("a plain fork-at-message moves no draft", host.forks.get(0)[2]);
    assertTrue(
        "switch notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.contains("Forked to session ses_fork1")));
    assertTrue(host.jobs.contains("Forking session ses_42"));
  }

  @Test
  public void forkAtBlankMessageIdForksAtTheLatestMessage() {
    controller.resume("ses_42");

    controller.forkAt(null);
    controller.forkAt("   ");

    assertEquals(
        List.of(new FakeClient.ForkCall("ses_42", null), new FakeClient.ForkCall("ses_42", null)),
        connection.client.forkCalls);
    assertEquals(2, host.forks.size());
  }

  @Test
  public void forkWithoutASessionIsRefused() {
    controller.forkAt("msg_1");

    assertTrue(connection.client.forkCalls.isEmpty());
    assertTrue(host.forks.isEmpty());
    assertTrue(renderer.notices.contains("⚠ Nothing to fork yet - send a message first."));
  }

  @Test
  public void forkFailureShowsANoticeAndDoesNotSwitch() {
    connection.client.forkFailure = new OpencodeException("boom");
    controller.resume("ses_42");

    controller.forkAt("msg_7");

    assertEquals(1, connection.client.forkCalls.size());
    assertTrue(renderer.notices.contains("⚠ Fork failed: boom"));
    assertTrue(host.forks.isEmpty());
  }

  @Test
  public void forkOfASessionWithoutIdIsReportedNotSwitched() {
    connection.client.forkResult =
        new Session(null, null, null, null, null, null, null, null, null, null, null);
    controller.resume("ses_42");

    controller.forkAt("msg_7");

    assertTrue("no id - no switch, got: " + host.forks, host.forks.isEmpty());
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("Fork failed")));
  }

  @Test
  public void forkWhileAReplyStreamsIsAllowedAndTheOriginalKeepsRunning() {
    controller.send(msg("seed")); // completes: ses_1 exists
    host.holdBackground = true;
    controller.send(msg("streaming")); // reply in flight

    controller.forkAt("msg_0");

    host.holdBackground = false;
    drainBackground();

    assertEquals(List.of(new FakeClient.ForkCall("ses_1", "msg_0")), connection.client.forkCalls);
    assertEquals(1, host.forks.size());
    assertEquals("ses_1", host.forks.get(0)[1]);
    assertEquals(
        "the original messages still went out",
        List.of("seed", "streaming"),
        connection.client.requests.stream().map(ChatRequest::text).toList());
    assertFalse(controller.isSending());
  }

  @Test
  public void queuedSubmissionCanBeForkedIntoANewSessionBeforeDispatch() {
    controller.send(msg("seed")); // completes: ses_1 exists
    host.holdBackground = true;
    controller.send(msg("first")); // reply in flight
    controller.submit(null, msg("second"));
    assertEquals(List.of("second"), controller.queuedPrompts());

    controller.forkQueued(0);

    assertTrue("the submission left the queue immediately", controller.queuedPrompts().isEmpty());
    assertTrue("the pending list is told about the removal", host.queueChanges >= 1);

    host.holdBackground = false;
    drainBackground(); // held send job + fork job

    assertEquals(
        "fork at the current head (latest message)",
        List.of(new FakeClient.ForkCall("ses_1", null)),
        connection.client.forkCalls);
    assertEquals(1, host.forks.size());
    assertEquals("ses_fork1", host.forks.get(0)[0]);
    assertEquals("ses_1", host.forks.get(0)[1]);
    assertEquals("the queued text moved into the fork's input", "second", host.forks.get(0)[2]);
    assertTrue(
        "the queued prompt is never dispatched to the original session",
        connection.client.requests.stream().noneMatch(r -> "second".equals(r.text())));
    assertEquals(
        List.of("seed", "first"),
        connection.client.requests.stream().map(ChatRequest::text).toList());
    assertTrue(host.infos.contains("queue: submission forked into ses_fork1 (before dispatch)"));
  }

  @Test
  public void queuedForkOfABadIndexIsANoOp() {
    controller.send(msg("seed")); // completes: ses_1 exists
    host.holdBackground = true;
    controller.send(msg("first"));
    controller.submit(null, msg("second"));

    controller.forkQueued(5);

    assertEquals(List.of("second"), controller.queuedPrompts());
    host.holdBackground = false;
    drainBackground();
    assertTrue(connection.client.forkCalls.isEmpty());
    assertTrue(host.forks.isEmpty());
  }

  @Test
  public void queuedForkFailurePutsThePromptBackIntoTheQueue() {
    controller.send(msg("seed")); // completes: ses_1 exists
    host.holdBackground = true;
    controller.send(msg("first"));
    controller.submit(null, msg("second"));
    connection.client.forkFailure = new OpencodeException("boom");

    controller.forkQueued(0);
    host.holdBackground = false;
    drainBackground();

    assertTrue(host.forks.isEmpty());
    assertEquals(
        "user input is never lost - the prompt is re-queued",
        List.of("second"),
        controller.queuedPrompts());
    assertTrue("the pending list is told about the re-queue", host.queueChanges >= 2);
    assertTrue(
        "re-queue notice expected, got: " + renderer.notices,
        renderer.notices.stream()
            .anyMatch(n -> n.contains("Fork failed (prompt re-queued): boom")));
    assertTrue(
        "never dispatched on the failed fork path",
        connection.client.requests.stream().noneMatch(r -> "second".equals(r.text())));
  }

  // ---------- session inbox (T-005 management surface) ----------

  @Test
  public void refreshInboxRendersTheServersQueuedPrompts() {
    connection.client.inbox =
        List.of(
            flatInboxItem("msg_q1", "run the tests next"),
            messageShapedInboxItem("msg_q2", "then ", "commit"),
            flatInboxItem(null, "no id - unmanageable"));
    controller.resume("ses_42");
    renderer.inboxes.clear();

    controller.refreshInbox();

    List<ChatSessionController.InboxEntry> items =
        renderer.inboxes.get(renderer.inboxes.size() - 1);
    assertEquals("items without an id are skipped (they cannot be managed)", 2, items.size());
    assertEquals("msg_q1", items.get(0).id());
    assertEquals("run the tests next", items.get(0).text());
    assertEquals("msg_q2", items.get(1).id());
    assertEquals(
        "message-shaped items concatenate their text parts", "then commit", items.get(1).text());
    assertTrue(host.jobs.contains("Refreshing session inbox ses_42"));
  }

  @Test
  public void refreshInboxWithoutASessionIsANoOp() {
    controller.refreshInbox();

    assertTrue(renderer.inboxes.isEmpty());
    assertTrue(
        "nothing can be parked before the first message",
        host.jobs.stream().noneMatch(job -> job.startsWith("Refreshing session inbox")));
  }

  @Test
  public void refreshInboxDegradesWhenTheServerCannotListIt() {
    controller.resume("ses_42");
    renderer.inboxes.clear();
    connection.client.inboxListFailure = new OpencodeException("no inbox endpoint");

    controller.refreshInbox();

    assertTrue("the row stays as it was", renderer.inboxes.isEmpty());
    assertTrue(host.infos.contains("ERROR inbox refresh failed for session ses_42"));
  }

  @Test
  public void steerInboxDeliversThePromptNowAndRefreshesTheRow() {
    controller.resume("ses_42");
    renderer.inboxes.clear();

    controller.steerInbox("msg_q");

    assertEquals(
        List.of(new FakeClient.InboxUpdate("ses_42", "msg_q", "steer")),
        connection.client.inboxUpdates);
    assertTrue(host.infos.contains("inbox: msg_q delivery=steer"));
    assertTrue("the row re-reads after the action", renderer.inboxes.size() == 1);
    assertTrue(host.jobs.contains("Updating queued prompt msg_q"));
  }

  @Test
  public void deliverInboxNextKeepsThePromptForAfterTheActiveRun() {
    controller.resume("ses_42");

    controller.deliverInboxNext("msg_q");

    assertEquals(
        List.of(new FakeClient.InboxUpdate("ses_42", "msg_q", "queue")),
        connection.client.inboxUpdates);
  }

  @Test
  public void cancelInboxRemovesThePromptServerSide() {
    controller.resume("ses_42");
    renderer.inboxes.clear();

    controller.cancelInbox("msg_q");

    assertEquals(List.of("ses_42:msg_q"), connection.client.inboxCancels);
    assertTrue(host.infos.contains("inbox: msg_q cancelled"));
    assertTrue("the row re-reads after the action", renderer.inboxes.size() == 1);
  }

  @Test
  public void failedSteerNotifiesAndKeepsTheItem() {
    connection.client.inbox = List.of(flatInboxItem("msg_q", "parked"));
    controller.resume("ses_42");
    renderer.inboxes.clear();
    connection.client.inboxUpdateFailure = new OpencodeException("boom");

    controller.steerInbox("msg_q");

    assertTrue(renderer.notices.contains("\u26A0 Could not steer the queued prompt: boom"));
    assertEquals(
        "the server still lists the item - so does the row",
        List.of(new ChatSessionController.InboxEntry("msg_q", "parked")),
        renderer.inboxes.get(renderer.inboxes.size() - 1));
  }

  @Test
  public void failedCancelNotifiesAndKeepsTheItem() {
    connection.client.inbox = List.of(flatInboxItem("msg_q", "parked"));
    controller.resume("ses_42");
    renderer.inboxes.clear();
    connection.client.inboxCancelFailure = new OpencodeException("boom");

    controller.cancelInbox("msg_q");

    assertTrue(renderer.notices.contains("\u26A0 Could not cancel the queued prompt: boom"));
    assertEquals(
        List.of(new ChatSessionController.InboxEntry("msg_q", "parked")),
        renderer.inboxes.get(renderer.inboxes.size() - 1));
  }

  @Test
  public void inboxActionsWithoutASessionOrUsableIdAreANoOp() {
    controller.steerInbox("msg_q");
    controller.deliverInboxNext("msg_q");
    controller.cancelInbox("msg_q");
    controller.resume("ses_42");
    controller.steerInbox(null);
    controller.steerInbox("   ");
    controller.cancelInbox("");

    assertTrue(connection.client.inboxUpdates.isEmpty());
    assertTrue(connection.client.inboxCancels.isEmpty());
  }

  @Test
  public void resumeRefreshesTheInboxRow() {
    connection.client.inbox = List.of(flatInboxItem("msg_q", "parked"));

    controller.resume("ses_42");

    assertEquals(
        List.of(new ChatSessionController.InboxEntry("msg_q", "parked")),
        renderer.inboxes.get(renderer.inboxes.size() - 1));
  }

  @Test
  public void sendSettlingRefreshesTheInboxRow() {
    connection.client.inbox = List.of(flatInboxItem("msg_q", "parked"));

    controller.send(msg("hello")); // creates ses_1, completes

    assertEquals(
        "a settled send re-reads the inbox (parked prompts surface," + " delivered ones leave)",
        List.of(new ChatSessionController.InboxEntry("msg_q", "parked")),
        renderer.inboxes.get(renderer.inboxes.size() - 1));
  }

  @Test
  public void newSessionClearsTheInboxRow() {
    connection.client.inbox = List.of(flatInboxItem("msg_q", "parked"));
    controller.resume("ses_42");

    controller.startNewSession();

    assertEquals(
        "the parked prompts belonged to the old session",
        List.of(),
        renderer.inboxes.get(renderer.inboxes.size() - 1));
  }

  /** A flat inbox item: {@code {id, text}}. */
  private static JsonObject flatInboxItem(String id, String text) {
    JsonObject item = new JsonObject();
    if (id != null) {
      item.addProperty("id", id);
    }
    item.addProperty("text", text);
    return item;
  }

  /** A message-shaped inbox item: {@code {info: {id}, parts: [{type: "text", text}]}}. */
  private static JsonObject messageShapedInboxItem(String id, String... textChunks) {
    JsonObject item = new JsonObject();
    JsonObject info = new JsonObject();
    info.addProperty("id", id);
    item.add("info", info);
    JsonArray parts = new JsonArray();
    for (String chunk : textChunks) {
      JsonObject part = new JsonObject();
      part.addProperty("type", "text");
      part.addProperty("text", chunk);
      parts.add(part);
    }
    item.add("parts", parts);
    return item;
  }

  // ---------- undo / redo (revert through the server) ----------

  @Test
  public void undoRevertsLastUserExchangeReloadsHistoryAndEnablesRedo() {
    connection.client.history =
        List.of(
            entry("u1", "user", "one"),
            entry("a1", "assistant", "answer one"),
            entry("u2", "user", "two"),
            entry("a2", "assistant", "answer two"));
    controller.resume("ses_42");
    // the server drops reverted messages from GET /session/:id/message
    connection.client.onRevert =
        () ->
            connection.client.history =
                List.of(entry("u1", "user", "one"), entry("a1", "assistant", "answer one"));

    controller.undoLastTurn();

    assertEquals(
        "revert at the newest user message (its replies go with it)",
        List.of(new FakeClient.RevertCall("ses_42", "u2")),
        connection.client.revertCalls);
    assertTrue(host.jobs.contains("Reverting last exchange ses_42"));
    assertEquals(
        "history re-rendered without the reverted tail",
        2,
        renderer.histories.get(renderer.histories.size() - 1).size());
    assertTrue(
        "undo marker notice expected, got: " + renderer.notices,
        renderer.notices.stream()
            .anyMatch(n -> n.startsWith("\u21A9") && n.contains("git snapshot")));
    boolean[] state = host.undoRedoStates.get(host.undoRedoStates.size() - 1);
    assertTrue("one exchange left - undo again possible", state[0]);
    assertTrue("the server holds the reverted messages - redo enabled", state[1]);
    assertTrue(controller.canUndo());
    assertTrue(controller.canRedo());
  }

  @Test
  public void repeatedUndoRevertsEarlierExchanges() {
    connection.client.history =
        List.of(
            entry("u1", "user", "one"), entry("a1", "assistant", "answer one"),
            entry("u2", "user", "two"), entry("a2", "assistant", "answer two"));
    controller.resume("ses_42");
    connection.client.onRevert =
        () ->
            connection.client.history =
                List.of(entry("u1", "user", "one"), entry("a1", "assistant", "answer one"));

    controller.undoLastTurn();
    controller.undoLastTurn();

    assertEquals(
        "each undo reverts the then-newest user message",
        List.of(
            new FakeClient.RevertCall("ses_42", "u2"), new FakeClient.RevertCall("ses_42", "u1")),
        connection.client.revertCalls);
  }

  @Test
  public void undoWithoutASessionIsRefused() {
    controller.undoLastTurn();

    assertTrue(connection.client.revertCalls.isEmpty());
    assertTrue(renderer.notices.contains("\u26A0 Nothing to undo yet - send a message first."));
  }

  @Test
  public void undoWhileAReplyStreamsIsRefused() {
    controller.resume("ses_42");
    host.holdBackground = true;
    controller.send(msg("hi"));
    assertTrue(controller.isSending());

    controller.undoLastTurn();

    assertTrue(
        "a revert during generation would race the streaming transcript",
        connection.client.revertCalls.isEmpty());
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("abort it before undoing")));

    host.holdBackground = false;
    drainBackground(); // settle the held send
  }

  @Test
  public void undoWithoutAnyUserMessageNotifiesAndDisablesUndo() {
    connection.client.history = List.of(entry("a1", "assistant", "only an answer"));
    controller.resume("ses_42");

    controller.undoLastTurn();

    assertTrue(connection.client.revertCalls.isEmpty());
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("Nothing to undo")));
    boolean[] state = host.undoRedoStates.get(host.undoRedoStates.size() - 1);
    assertFalse(state[0]);
    assertFalse(state[1]);
  }

  @Test
  public void undoWhenTheServerHasNothingToRevertIsReportedAndDisablesUndo() {
    connection.client.history = List.of(entry("u1", "user", "one"));
    connection.client.revertResult = false;
    controller.resume("ses_42");

    controller.undoLastTurn();

    assertEquals(1, connection.client.revertCalls.size());
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("nothing left to revert")));
    assertFalse(
        "the server's answer is the truth, not the local history view",
        host.undoRedoStates.get(host.undoRedoStates.size() - 1)[0]);
  }

  @Test
  public void undoTellsPlainlyWhenTheProjectIsNotAGitRepo() {
    connection.client.vcs = new VcsInfo(null, null);
    connection.client.history =
        List.of(entry("u1", "user", "one"), entry("a1", "assistant", "answer"));
    controller.resume("ses_42");

    controller.undoLastTurn();

    assertTrue(
        "plain non-git warning expected, got: " + renderer.notices,
        renderer.notices.stream()
            .anyMatch(
                n ->
                    n.startsWith("\u21A9")
                        && n.contains("not a git repo")
                        && n.contains("NOT restored")));
    assertEquals(1, connection.client.revertCalls.size());
  }

  @Test
  public void undoFailureShowsANotice() {
    connection.client.revertFailure = new OpencodeException("boom");
    connection.client.history = List.of(entry("u1", "user", "one"));
    controller.resume("ses_42");

    controller.undoLastTurn();

    assertTrue(renderer.notices.contains("\u26A0 Undo failed: boom"));
    assertTrue(host.infos.contains("ERROR undo failed for session ses_42"));
  }

  @Test
  public void redoRestoresTheRevertedExchangeAndDisablesRedo() {
    List<ChatEntry> full =
        List.of(
            entry("u1", "user", "one"), entry("a1", "assistant", "answer one"),
            entry("u2", "user", "two"), entry("a2", "assistant", "answer two"));
    connection.client.history = full;
    controller.resume("ses_42");
    connection.client.onRevert =
        () ->
            connection.client.history =
                List.of(entry("u1", "user", "one"), entry("a1", "assistant", "answer one"));
    controller.undoLastTurn();
    connection.client.onRevert = null;
    connection.client.onUnrevert = () -> connection.client.history = full;

    controller.redoReverted();

    assertEquals(List.of("ses_42"), connection.client.unrevertCalls);
    assertTrue(host.jobs.contains("Restoring reverted exchange ses_42"));
    assertTrue(
        "redo marker notice expected, got: " + renderer.notices,
        renderer.notices.stream().anyMatch(n -> n.startsWith("\u21B7")));
    assertEquals(
        "history re-rendered with the restored exchange",
        4,
        renderer.histories.get(renderer.histories.size() - 1).size());
    boolean[] state = host.undoRedoStates.get(host.undoRedoStates.size() - 1);
    assertTrue(state[0]);
    assertFalse("everything is back - nothing left to redo", state[1]);
    assertFalse(controller.canRedo());
  }

  @Test
  public void redoWhenTheServerHoldsNothingIsReportedAndDisablesRedo() {
    connection.client.unrevertResult = false;
    controller.resume("ses_42");

    controller.redoReverted();

    assertEquals(List.of("ses_42"), connection.client.unrevertCalls);
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("Nothing to redo")));
    assertFalse(host.undoRedoStates.get(host.undoRedoStates.size() - 1)[1]);
  }

  @Test
  public void redoWithoutASessionIsRefused() {
    controller.redoReverted();

    assertTrue(connection.client.unrevertCalls.isEmpty());
    assertTrue(renderer.notices.contains("\u26A0 Nothing to redo yet - send a message first."));
  }

  @Test
  public void redoFailureShowsANotice() {
    connection.client.unrevertFailure = new OpencodeException("boom");
    controller.resume("ses_42");

    controller.redoReverted();

    assertTrue(renderer.notices.contains("\u26A0 Redo failed: boom"));
    assertTrue(host.infos.contains("ERROR redo failed for session ses_42"));
  }

  @Test
  public void builtInSlashCommandsAreRecognizedExactly() {
    assertEquals("undo", ChatSessionController.builtInSlashCommand("/undo"));
    assertEquals("undo", ChatSessionController.builtInSlashCommand(" /UNDO "));
    assertEquals("redo", ChatSessionController.builtInSlashCommand("/Redo"));
    assertEquals("init", ChatSessionController.builtInSlashCommand("/Init"));
    assertEquals("help", ChatSessionController.builtInSlashCommand(" /help "));
    assertEquals("thinking", ChatSessionController.builtInSlashCommand("/THINKING"));
    assertEquals("compact", ChatSessionController.builtInSlashCommand("/compact"));
    assertEquals("share", ChatSessionController.builtInSlashCommand("/share"));
    assertEquals("unshare", ChatSessionController.builtInSlashCommand("/unshare"));
    assertNull(ChatSessionController.builtInSlashCommand(null));
    assertNull(ChatSessionController.builtInSlashCommand(""));
    assertNull(ChatSessionController.builtInSlashCommand("undo"));
    assertNull(ChatSessionController.builtInSlashCommand("/undo now"));
    assertNull(ChatSessionController.builtInSlashCommand("/undone"));
    assertNull(ChatSessionController.builtInSlashCommand("/initialize"));
    assertNull(ChatSessionController.builtInSlashCommand("/help me"));
    assertNull(ChatSessionController.builtInSlashCommand("redo /redo"));
    assertNull(ChatSessionController.builtInSlashCommand("share/@x"));
  }

  /**
   * T-143: /compact runs v2 POST .../compact on the session; T-147: the POST response SEEDS the
   * running compaction row (the session.compaction.* events drive the rest) - never a transient
   * notice, never a second row when an event already opened one.
   */
  @Test
  public void compactBuiltInCompactsTheSessionAndSeedsTheRunningRow() {
    controller.compactSessionCommand();
    drainBackground();
    assertEquals(List.of("ses_1"), connection.client.compactCalls);
    assertEquals("the running row is seeded exactly once", 1, renderer.compactionStarts.size());
    assertTrue(
        "the seed must not be a transient notice (T-147)",
        renderer.notices.stream().noneMatch(n -> n.contains("Context compacted")));
  }

  /**
   * T-147 idempotence: when session.compaction.started already opened the row, the POST seed is
   * skipped - the two paths together open exactly ONE row (the page is idempotent too, but the
   * controller must not even ask twice).
   */
  @Test
  public void compactSeedIsSkippedWhenTheStartedEventOpenedTheRow() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    connection.fire(typedEvent("session.compaction.started", "{\"sessionID\":\"ses_1\"}"));
    assertEquals(1, renderer.compactionStarts.size());

    controller.compactSessionCommand();
    drainBackground();
    assertEquals(List.of("ses_1"), connection.client.compactCalls);
    assertEquals("the seed must not open a second row", 1, renderer.compactionStarts.size());
  }

  /** T-147: the four events drive the live row (started -> delta -> ended with usage). */
  @Test
  public void compactionEventsDriveTheLiveRow() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    connection.fire(typedEvent("session.compaction.started", "{\"sessionID\":\"ses_1\"}"));
    assertEquals(1, renderer.compactionStarts.size());

    connection.fire(
        typedEvent("session.compaction.delta", "{\"sessionID\":\"ses_1\",\"text\":\"## Obj\"}"));
    connection.fire(
        typedEvent("session.compaction.delta", "{\"sessionID\":\"ses_1\",\"text\":\"ective\"}"));
    assertEquals(List.of("## Obj", "ective"), renderer.compactionDeltas);

    connection.fire(
        typedEvent(
            "session.compaction.ended",
            "{\"sessionID\":\"ses_1\",\"text\":\"## Objective\",\"native\":{\"messages\":[]},"
                + "\"tokens\":{\"input\":1200,\"output\":0,\"reasoning\":0,"
                + "\"cache\":{\"read\":0,\"write\":0}}}"));
    assertEquals(1, renderer.compactionFinishes.size());
    String finish = renderer.compactionFinishes.get(0);
    assertTrue("completed status: " + finish, finish.startsWith("completed|"));
    assertTrue("provider label: " + finish, finish.contains("|Provider compaction|"));
    assertTrue("full text: " + finish, finish.contains("|## Objective|"));
    assertTrue("usage in the TUI format: " + finish, finish.endsWith("|1.2K in · 0 out"));
  }

  /** T-147: a failed event finalizes with the error (and cancelled for aborts). */
  @Test
  public void failedCompactionEventFinalizesWithErrorOrCancelled() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));
    connection.fire(typedEvent("session.compaction.started", "{\"sessionID\":\"ses_1\"}"));

    connection.fire(
        typedEvent(
            "session.compaction.failed",
            "{\"sessionID\":\"ses_1\",\"error\":{\"type\":\"provider.auth\","
                + "\"message\":\"Invalid API Key\"}}"));
    assertEquals("failed|Compaction|Invalid API Key|false|", renderer.compactionFinishes.get(0));

    // an aborted compaction renders as cancelled with NO body (TUI text())
    connection.fire(typedEvent("session.compaction.started", "{\"sessionID\":\"ses_1\"}"));
    connection.fire(
        typedEvent(
            "session.compaction.failed",
            "{\"sessionID\":\"ses_1\",\"error\":{\"type\":\"aborted\",\"message\":\"aborted\"}}"));
    assertEquals("failed|Compaction||true|", renderer.compactionFinishes.get(1));
  }

  /** T-147: delta/final events for ANOTHER session never touch this transcript. */
  @Test
  public void compactionEventsOfOtherSessionsAreIgnored() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi"));

    connection.fire(typedEvent("session.compaction.started", "{\"sessionID\":\"ses_OTHER\"}"));
    connection.fire(
        typedEvent("session.compaction.delta", "{\"sessionID\":\"ses_OTHER\",\"text\":\"x\"}"));
    connection.fire(
        typedEvent("session.compaction.ended", "{\"sessionID\":\"ses_OTHER\",\"text\":\"done\"}"));

    assertEquals(0, renderer.compactionStarts.size());
    assertEquals(0, renderer.compactionDeltas.size());
    assertEquals(0, renderer.compactionFinishes.size());
  }

  /** T-147: resuming a history that ends on a RUNNING compaction closes the seed gate. */
  @Test
  public void resumedRunningCompactionClosesTheSeedGate() {
    connection.client.history =
        List.of(
            compactionEntry(
                "msg_c5", new ChatEntry.Compaction("running", "partial sum", null, null, false)));
    controller.resume("ses_45");
    drainBackground();

    controller.compactSessionCommand();
    drainBackground();
    assertEquals(
        "the running history row already owns the screen - no seed row",
        0,
        renderer.compactionStarts.size());
    assertEquals("the POST itself still ran", List.of("ses_45"), connection.client.compactCalls);
  }

  // ---------- status strip (T-149): the TUI prompt footer's visible status ----------

  /**
   * T-292: the context-usage numbers are SERVER truth - {@link
   * ChatSessionController#contextUsageLabel(SessionContextUsage)} maps the probed route payload
   * ({@code window.measured} over {@code window.limit}) into the TUI's footer wording, and every
   * way the segment hides (unusable payload, zero measured, server-side no-limit -> value without
   * percent).
   */
  @Test
  public void contextUsageLabelRendersTheServerNumbersInTuiWording() {
    assertEquals(
        "measured over the resolved window limit",
        "779.2K (78%)",
        ChatSessionController.contextUsageLabel(
            new SessionContextUsage(
                "ses_1", 783_626, new SessionContextUsage.Window(779_175, 1_000_000))));

    assertEquals(
        "no resolved limit: value without percent",
        "119.1K",
        ChatSessionController.contextUsageLabel(
            new SessionContextUsage("ses_1", 120_935, new SessionContextUsage.Window(119_134, 0))));

    assertNull("no payload hides the segment", ChatSessionController.contextUsageLabel(null));

    assertNull(
        "zero measured (nothing counted yet) hides the segment",
        ChatSessionController.contextUsageLabel(
            new SessionContextUsage("ses_1", 0, new SessionContextUsage.Window(0, 1_000_000))));
  }

  /** The TUI footer's cost segment: USD format, hidden when nothing was spent. */
  @Test
  public void costLabelHidesZeroAndFormatsUsd() {
    assertNull(ChatSessionController.costLabel(null));
    assertNull(ChatSessionController.costLabel(0.0));
    assertNull(ChatSessionController.costLabel(-1.0));
    assertEquals("$9.96", ChatSessionController.costLabel(9.96));
    assertEquals("$1,234.50", ChatSessionController.costLabel(1234.5));
  }

  /**
   * Resume computes the strip from server truth: the context-usage route + session cost + goal RPC.
   */
  @Test
  public void resumePushesTheStatusStripWithContextCostAndGoal() {
    connection.client.sessionContextUsage =
        new SessionContextUsage(
            "ses_42", 61_600, new SessionContextUsage.Window(61_600, 1_000_000));
    connection.client.sessionResult = sessionWithCost("ses_42", 9.96);
    connection.client.goalResult =
        new SessionGoal("g-1", "Ship it", "active", null, 1, 10, null, null);

    controller.resume("ses_42");
    drainBackground();

    assertFalse(renderer.statusStrips.isEmpty());
    assertEquals(
        "context | cost | goal label | goal status",
        "61.6K (6%)|$9.96|goal|active",
        renderer.statusStrips.get(renderer.statusStrips.size() - 1));
  }

  /** New Session hides the strip (no session = no status), never a stale previous session. */
  @Test
  public void newSessionClearsTheStatusStrip() {
    connection.client.sessionContextUsage =
        new SessionContextUsage(
            "ses_42", 60_000, new SessionContextUsage.Window(60_000, 1_000_000));
    connection.client.sessionResult = sessionWithCost("ses_42", 9.96);
    controller.resume("ses_42");
    drainBackground();
    assertFalse(renderer.statusStrips.isEmpty());

    controller.startNewSession();

    assertEquals(
        "the cleared strip renders as all-empty segments",
        "null|null|null|null",
        renderer.statusStrips.get(renderer.statusStrips.size() - 1));
  }

  /**
   * {@code rpc.opencode.goal.changed} (session-scoped) drives the chip from the event payload and
   * appends the server's synthetic notice row EXACTLY ONCE per goal id - pause/resume re-fires the
   * same id and must not duplicate the row. A foreign session's event is ignored entirely.
   */
  @Test
  public void goalChangedEventUpdatesChipAndAppendsNoticeOnce() {
    connection.client.history = List.of(entry("u1", "user", "hi"));
    controller.subscribe();
    controller.resume("ses_42");
    drainBackground();
    int stripsAfterResume = renderer.statusStrips.size();

    // the server writes the synthetic row with the goal state (probed: +18 ms after it)
    connection.client.history =
        List.of(entry("u1", "user", "hi"), noticeEntry("msg_g1", "goal", "g-1", "Goal: Ship it"));

    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_42\",\"goal\":{\"id\":\"g-1\",\"objective\":\"Ship it\","
                + "\"status\":\"active\"}}"));

    assertEquals("chip push for this event", stripsAfterResume + 1, renderer.statusStrips.size());
    assertTrue(
        "goal segment from the event payload, got: "
            + renderer.statusStrips.get(renderer.statusStrips.size() - 1),
        renderer.statusStrips.get(renderer.statusStrips.size() - 1).endsWith("|goal|active"));
    assertEquals(List.of("goal|Goal: Ship it|g-1"), renderer.synthetics);

    // pause re-fires the SAME goal id: chip moves, row must not duplicate
    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_42\",\"goal\":{\"id\":\"g-1\",\"objective\":\"Ship it\","
                + "\"status\":\"paused\",\"reason\":\"Paused by the user\"}}"));
    assertEquals(
        "still exactly one notice row", List.of("goal|Goal: Ship it|g-1"), renderer.synthetics);
    assertTrue(
        renderer
            .statusStrips
            .get(renderer.statusStrips.size() - 1)
            .endsWith("|goal paused|paused"));

    // complete -> the TUI's third chip state: "goal met"
    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_42\",\"goal\":{\"id\":\"g-1\",\"objective\":\"Ship it\","
                + "\"status\":\"complete\",\"reason\":\"reviewer accepted\"}}"));
    assertEquals(
        "still exactly one notice row across all three states",
        List.of("goal|Goal: Ship it|g-1"),
        renderer.synthetics);
    assertTrue(
        "the completed chip reads 'goal met', got: "
            + renderer.statusStrips.get(renderer.statusStrips.size() - 1),
        renderer.statusStrips.get(renderer.statusStrips.size() - 1).endsWith("|goal met|complete"));

    // another session's goal never touches this strip
    int before = renderer.statusStrips.size();
    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_OTHER\",\"goal\":{\"id\":\"g-9\",\"objective\":\"x\","
                + "\"status\":\"active\"}}"));
    assertEquals(before, renderer.statusStrips.size());
    assertEquals(List.of("goal|Goal: Ship it|g-1"), renderer.synthetics);
  }

  /**
   * The synthetic row lands just AFTER the goal state publishes its event (probed: +18 ms), so the
   * first refetch can race the insert: one delayed retry (fake: recorded poll tick) picks it up,
   * and a miss after the retry degrades to the next history render - never a lost row.
   */
  @Test
  public void goalNoticeRetriesOnceWhenTheRowLosesTheRace() {
    connection.client.history = List.of(entry("u1", "user", "hi"));
    controller.subscribe();
    controller.resume("ses_42");
    drainBackground();
    host.pollTicks.clear();

    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_42\",\"goal\":{\"id\":\"g-2\",\"objective\":\"Do it\","
                + "\"status\":\"active\"}}"));

    assertTrue("row not served yet", renderer.synthetics.isEmpty());
    assertEquals("exactly ONE retry armed", 1, host.pollTicks.size());

    connection.client.history =
        List.of(entry("u1", "user", "hi"), noticeEntry("msg_g2", "goal", "g-2", "Goal: Do it"));
    host.pollTicks.remove(0).run();

    assertEquals(List.of("goal|Goal: Do it|g-2"), renderer.synthetics);
  }

  /** A goal whose notice history already rendered (resume recorded the id) appends nothing. */
  @Test
  public void goalEventForAnAlreadyRenderedNoticeAppendsNothing() {
    connection.client.history =
        List.of(entry("u1", "user", "hi"), noticeEntry("msg_g1", "goal", "g-1", "Goal: Ship it"));
    controller.subscribe();
    controller.resume("ses_42");
    drainBackground();
    int stripsAfterResume = renderer.statusStrips.size();

    connection.fire(
        typedEvent(
            "rpc.opencode.goal.changed",
            "{\"sessionID\":\"ses_42\",\"goal\":{\"id\":\"g-1\",\"objective\":\"Ship it\","
                + "\"status\":\"active\"}}"));

    assertEquals("chip still updates", stripsAfterResume + 1, renderer.statusStrips.size());
    assertTrue("the resume-rendered row is NOT appended again", renderer.synthetics.isEmpty());
    assertTrue("and no retry is armed for it", host.pollTicks.isEmpty());
  }

  /** The goal dialog posts ONLY the whitelisted actions; anything else never reaches the wire. */
  @Test
  public void goalActionPostsOnlyTheWhitelistedActions() {
    connection.client.history = List.of(entry("u1", "user", "hi"));
    controller.resume("ses_42");
    drainBackground();

    controller.goalAction("pause");
    controller.goalAction("resume");
    controller.goalAction("clear");
    controller.goalAction("run rm -rf /"); // rejected
    controller.goalAction(""); // rejected
    drainBackground();

    assertEquals(
        List.of("goal:pause", "goal:resume", "goal:clear"), connection.client.postSessionCommands);
    assertTrue(
        "rejections are logged, got: " + host.infos,
        host.infos.stream().anyMatch(i -> i.contains("goal action rejected")));
  }

  /** A failed goal command surfaces as a notice instead of silently doing nothing. */
  @Test
  public void goalActionFailureSurfacesAsNotice() {
    connection.client.history = List.of(entry("u1", "user", "hi"));
    controller.resume("ses_42");
    drainBackground();
    connection.client.postSessionCommandFailure = new OpencodeException("server said no");

    controller.goalAction("pause");
    drainBackground();

    assertTrue(
        renderer.notices.stream().anyMatch(n -> n.contains("Goal pause failed: server said no")));
  }

  /**
   * History replay renders a synthetic notice as the TUI's inline row (icon + description), never
   * an assistant bubble, and a blank description is dropped exactly like the TUI drops it ({@code
   * rows.ts:392}).
   */
  @Test
  public void resumeRendersSyntheticNoticesAsInlineRows() {
    connection.client.history =
        List.of(
            entry("u1", "user", "hi"),
            noticeEntry("msg_n1", "goal", "g-1", "Goal: Ship it"),
            noticeEntry("msg_n2", null, null, "  ")); // blank description: dropped

    controller.resume("ses_42");
    drainBackground();

    List<Map<String, Object>> rows = renderer.histories.get(renderer.histories.size() - 1);
    List<Map<String, Object>> syntheticRows = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      if ("synthetic".equals(row.get("role"))) {
        syntheticRows.add(row);
      }
    }
    assertEquals("the blank-description notice is dropped", 1, syntheticRows.size());
    Map<String, Object> row = syntheticRows.get(0);
    assertEquals("Goal: Ship it", row.get("text"));
    assertEquals("goal", row.get("source"));
    assertEquals("g-1", row.get("goalId"));
    assertEquals("msg_n1", row.get("id"));
    // the injected objective prompt must NEVER surface as a bubble
    assertTrue(
        rows.stream()
            .noneMatch(
                r -> "assistant".equals(r.get("role")) && "Goal: Ship it".equals(r.get("text"))));
  }

  /**
   * While a revert is pending the server still serves the to-be-reverted tail (probed 2026-11-16),
   * so the strip hides the context segment instead of showing a number whose boundary lives in
   * {@code session.revert} (which this code does not parse).
   */
  @Test
  public void pendingRevertHidesTheContextSegment() {
    connection.client.history = List.of(entry("u1", "user", "hi"));
    connection.client.sessionContextUsage =
        new SessionContextUsage(
            "ses_42", 61_600, new SessionContextUsage.Window(61_600, 1_000_000));
    controller.resume("ses_42");
    drainBackground();
    String shown = renderer.statusStrips.get(renderer.statusStrips.size() - 1);
    assertTrue("context visible before undo: " + shown, shown.startsWith("61.6K (6%)"));

    connection.client.onRevert = () -> {}; // messages stay served during the pending revert
    controller.undoLastTurn();
    drainBackground();

    String hidden = renderer.statusStrips.get(renderer.statusStrips.size() - 1);
    assertTrue("context hidden while reverted: " + hidden, hidden.startsWith("null|"));

    // redo clears the boundary: the segment comes back from the usage route
    controller.redoReverted();
    drainBackground();
    String restored = renderer.statusStrips.get(renderer.statusStrips.size() - 1);
    assertTrue("context restored after redo: " + restored, restored.startsWith("61.6K (6%)"));
  }

  // ---------- built-in commands: /init, /help, /thinking, /share (U-047) ----------

  @Test
  public void helpListsEveryBuiltInCommandFromTheRegistry() {
    controller.showHelp();

    // derived from the same registry builtInSlashCommand recognizes, so
    // the documented list can never drift from the handled one
    assertEquals(1, renderer.notices.size());
    String help = renderer.notices.get(0);
    for (ChatSessionController.BuiltInCommand command : ChatSessionController.BUILT_IN_COMMANDS) {
      assertTrue(
          "help must list /" + command.name() + " with its one-liner: " + help,
          help.contains("/" + command.name() + " - " + command.description()));
    }
    // every recognized command is documented, and nothing else claims to be built-in
    // (CP-14: the capability map rides AFTER the first blank line - it is not part of
    // the registry block, so the registry invariant is checked on that block alone)
    String registryBlock = help.split("\n\n", 2)[0];
    assertEquals(
        ChatSessionController.BUILT_IN_COMMANDS.size(),
        registryBlock.split("\n").length - 2); // minus header and custom-commands footer

    // CP-14 (FR-CP-14): /help now also carries the TUI capability map, and every inventory
    // command in it says where its capability lives
    assertTrue(
        "the capability map must ride along",
        help.contains("Where TUI commands live in this harness:"));
    for (String command : CapabilityMap.coveredCommands()) {
      assertTrue(
          "capability map misses " + command + ": " + help, help.contains("\n" + command + " - "));
    }
  }

  @Test
  public void initSendsTheGuidedPromptAndTitlesTheSession() {
    controller.setDefaultModel("prov", "m1"); // the canned prompt carries no model pick
    controller.runInitCommand();

    assertEquals(
        "a fresh session is titled 'Initialize AGENTS.md'",
        List.of("Initialize AGENTS.md"),
        connection.client.createdSessions);
    assertEquals(1, connection.client.requests.size());
    String prompt = connection.client.requests.get(0).text();
    assertTrue(
        "the canned setup prompt must target AGENTS.md: " + prompt, prompt.contains("AGENTS.md"));
    assertTrue("the prompt is echoed as the user message", renderer.users.contains(prompt));
    assertTrue(
        "an intro notice precedes the run",
        renderer.notices.stream().anyMatch(n -> n.contains("/init")));
    assertFalse(controller.isSending());
  }

  @Test
  public void initReusesTheCurrentSessionAndTheTitleNeverLeaks() {
    controller.setDefaultModel("prov", "m1");
    controller.send(msg("seed")); // creates ses_1 ("Eclipse Chat")

    controller.runInitCommand(); // runs in ses_1 - the pending title is moot

    assertEquals(
        "the existing session is reused (no second one created)",
        List.of("Eclipse Chat"),
        connection.client.createdSessions);
    assertEquals(2, connection.client.requests.size());
    assertEquals(ChatSessionController.INIT_PROMPT, connection.client.requests.get(1).text());

    controller.startNewSession();
    controller.send(msg("next"));

    assertEquals(
        "the one-shot title never leaks into a later session",
        List.of("Eclipse Chat", "Eclipse Chat"),
        connection.client.createdSessions);
  }

  @Test
  public void initIsRefusedWhileAReplyStreams() {
    controller.setDefaultModel("prov", "m1");
    host.holdBackground = true;
    controller.send(msg("first"));
    assertTrue(controller.isSending());

    controller.runInitCommand();

    assertTrue(
        renderer.notices.stream().anyMatch(n -> n.contains("abort it before running /init")));

    host.holdBackground = false;
    drainBackground();
    assertEquals(
        "only the held first message went out",
        List.of("first"),
        connection.client.requests.stream().map(ChatRequest::text).toList());
  }

  @Test
  public void thinkingTogglesPropagateToTheRendererAndTheHost() {
    assertTrue(controller.isReasoningVisible());
    controller.toggleThinking();

    assertFalse(controller.isReasoningVisible());
    assertEquals(
        "the flip is pushed to the page", List.of(Boolean.FALSE), renderer.reasoningVisibilities);
    assertEquals(
        "the host persists the preference and syncs its toggle",
        List.of(Boolean.FALSE),
        host.reasoningChanges);
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("Thinking hidden")));

    controller.toggleThinking();

    assertTrue(controller.isReasoningVisible());
    assertEquals(List.of(Boolean.FALSE, Boolean.TRUE), renderer.reasoningVisibilities);
    assertEquals(List.of(Boolean.FALSE, Boolean.TRUE), host.reasoningChanges);
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("Thinking visible")));
  }

  @Test
  public void thinkingPreferenceSurvivesHistoryAndFinalRenders() {
    controller.setReasoningVisible(false);
    renderer.reasoningVisibilities.clear();

    connection.client.history = List.of(entry("a1", "assistant", "answer"));
    controller.resume("ses_42");

    assertTrue(
        "resume re-applies the preference after setMessages",
        renderer.reasoningVisibilities.contains(Boolean.FALSE));
    renderer.reasoningVisibilities.clear();

    controller.send(msg("hello"));

    assertTrue(
        "the final render re-applies the preference too",
        renderer.reasoningVisibilities.contains(Boolean.FALSE));
  }

  @Test
  public void shareCommandsExplainTheMissingV2Support() {
    controller.shareNotAvailable(false);
    controller.shareNotAvailable(true);

    assertEquals(2, renderer.notices.size());
    assertTrue(renderer.notices.get(0).contains("Sharing is not implemented for V2 sessions"));
    assertTrue(
        "the share notice names the missing server API",
        renderer.notices.get(0).contains("no share endpoint"));
    assertTrue(renderer.notices.get(1).contains("Unsharing is not implemented for V2 sessions"));
    assertTrue(
        "the unshare notice references the matching command",
        renderer.notices.get(1).contains("/unshare"));
  }

  // ---------- @-file autocomplete (U-012) ----------

  @Test
  public void findFilesFiltersCaseInsensitivelyPrefixFirstAndCapsAtEight() {
    List<String> served =
        List.of(
            "include/zmain.h", // name contains the needle, but no prefix
            "src/Main.cpp", // name prefix
            "docs/README.md", // no match
            "test/main.cpp", // name prefix
            "web/domain.css", // name contains (do-MAIN)
            // prefix filler: pushes past the cap of 8
            "a/main1.cpp",
            "b/main2.cpp",
            "c/main3.cpp",
            "d/main4.cpp",
            "e/main5.cpp",
            "f/main6.cpp");
    assertEquals(
        "name-prefix matches first (in server order), the cap of 8 cuts the rest",
        List.of(
            "src/Main.cpp",
            "test/main.cpp",
            "a/main1.cpp",
            "b/main2.cpp",
            "c/main3.cpp",
            "d/main4.cpp",
            "e/main5.cpp",
            "f/main6.cpp"),
        ChatSessionController.filterFileMatches(served, "main"));
    assertEquals(
        "name-substring matches are kept below the cap",
        List.of("include/zmain.h", "web/domain.css"),
        ChatSessionController.filterFileMatches(
            List.of("include/zmain.h", "web/domain.css", "docs/README.md"), "main"));
    assertEquals(
        "the match is case-insensitive on the file NAME",
        List.of("src/Main.cpp"),
        ChatSessionController.filterFileMatches(List.of("src/Main.cpp", "src/other.txt"), "MAI"));
    assertEquals(
        List.of(), ChatSessionController.filterFileMatches(List.of("src/other.txt"), "main"));
    assertEquals(
        "a null answer degrades to empty",
        List.of(),
        ChatSessionController.filterFileMatches(null, "main"));
  }

  @Test
  public void findFilesQueriesTheScopedServerSurfaceAndAnswersOnTheUiThread() {
    connection.workingDirectory = "C:/work/repo";
    connection.client.findFilesResult = List.of("src/ChatPage.java");
    final List<List<String>> answers = new ArrayList<>();

    controller.findFiles("chat", answers::add);

    assertEquals(
        "the search is scoped to the connection's working directory",
        List.of("chat@C:/work/repo"),
        connection.client.findFileCalls);
    assertEquals(List.of(List.of("src/ChatPage.java")), answers);
    assertTrue(host.jobs.contains("Searching files chat"));
  }

  @Test
  public void findFilesBlankQueryShortCircuitsWithoutAServerCall() {
    final List<List<String>> answers = new ArrayList<>();

    controller.findFiles("", answers::add);
    controller.findFiles(null, answers::add);

    assertEquals(List.of(List.of(), List.of()), answers);
    assertTrue("no server call for an empty query", connection.client.findFileCalls.isEmpty());
  }

  @Test
  public void findFilesDegradesToAnEmptyAnswerOnAServerError() {
    connection.client.findFilesFailure = new OpencodeException("down");
    final List<List<String>> answers = new ArrayList<>();

    controller.findFiles("chat", answers::add);

    assertEquals(List.of(List.of()), answers);
    assertTrue(host.infos.contains("ERROR file search failed for @chat"));
  }

  @Test
  public void fileReferenceTokenDetection() {
    assertEquals("@char", FileReferenceToken.tokenAt("look at @char", 13));
    assertEquals(
        "the caret mid-token queries the typed prefix",
        "@cha",
        FileReferenceToken.tokenAt("look @cha|r", 9));
    assertEquals("a bare @ is the empty query", "@", FileReferenceToken.tokenAt("see @", 5));
    assertNull(
        "a completed token (caret past its space) is no query",
        FileReferenceToken.tokenAt("look at @char and more", 19));
    assertNull(
        "a word merely containing @ is not a reference",
        FileReferenceToken.tokenAt("mail a@b.com", 12));
    assertNull(FileReferenceToken.tokenAt(null, 0));
    assertNull(FileReferenceToken.tokenAt("", 0));

    assertEquals("char", FileReferenceToken.queryOf("@char"));
    assertEquals("", FileReferenceToken.queryOf("@"));
    assertNull(FileReferenceToken.queryOf("char"));
    assertNull(FileReferenceToken.queryOf(null));

    assertEquals(
        "see @src/ChatPage.java now",
        FileReferenceToken.replaceToken("see @char now", 4, 9, "src/ChatPage.java"));
    assertEquals(
        "a pick at the end of the text keeps a trailing space",
        "see @src/ChatPage.java ",
        FileReferenceToken.replaceToken("see @char", 4, 9, "src/ChatPage.java"));
    assertEquals(
        "bad bounds never throw", "text", FileReferenceToken.replaceToken("text", 9, 2, "x"));
  }

  /**
   * CP-10 (FR-CP-10): an {@code @} reference keeps its {@code #line}/{@code #start-end} suffix
   * verbatim end to end - through a completion pick (the word is re-scanned forward from the caret,
   * so a mid-token caret still replaces the whole reference), through the autocomplete query (which
   * strips the suffix so an annotated reference still matches files), and out to the session (no
   * rewrite on send).
   */
  @Test
  public void fileReferenceKeepsItsLineSuffixVerbatimThroughAPick() {
    // typed suffix, caret at the end of the path part: the suffix rides after the picked path
    assertEquals(
        "see @src/auth.ts#20-45 now",
        FileReferenceToken.replaceToken("see @src/au#20-45 now", 4, 9, "src/auth.ts"));

    // caret mid-token: the forward scan still covers the whole word, suffix carried
    assertEquals(
        "see @src/auth.ts#20 now",
        FileReferenceToken.replaceToken("see @au#20 now", 4, 6, "src/auth.ts"));

    // the autocomplete QUERY drops the suffix so an annotated reference still matches files
    assertEquals("src/auth.ts", FileReferenceToken.queryOf("@src/auth.ts#20-45"));
    assertEquals("src/auth.ts", FileReferenceToken.queryOf("@src/auth.ts"));
    assertEquals("", FileReferenceToken.queryOf("@"));

    // the suffix helper: present, token-relative (the # after the @), and null/absent safe
    assertEquals("#20-45", FileReferenceToken.suffixOf("@src/auth.ts#20-45"));
    assertEquals("#L10", FileReferenceToken.suffixOf("@a#L10"));
    assertEquals("", FileReferenceToken.suffixOf("@a/b"));
    assertEquals("", FileReferenceToken.suffixOf("@"));
    assertEquals("", FileReferenceToken.suffixOf(null));

    // ... and the send path does not rewrite it: the session receives the reference verbatim
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "see @src/auth.ts#20-45"));
    assertEquals(1, connection.client.requests.size());
    assertEquals(
        "the suffix reaches the session verbatim",
        "see @src/auth.ts#20-45",
        connection.client.requests.get(0).text());
  }

  /**
   * CP-11 (FR-CP-11 AC2): a steered message appears in the transcript IMMEDIATELY - the echo
   * happens before the delivery job runs (the user never waits for the turn), and the prompt still
   * reaches the session (U-092's direct injection).
   */
  @Test
  public void aSteeredMessageEchoesIntoTheTranscriptImmediately() {
    controller.subscribe();
    host.holdBackground = true; // the steer delivery stays in flight

    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "steer this"),
        "steer");

    assertEquals(
        "the echo renders before the delivery completes",
        "steer this",
        renderer.users.get(renderer.users.size() - 1));

    drainBackground();
    assertEquals("the prompt still went out", 1, connection.client.requests.size());
    assertEquals("steer this", connection.client.requests.get(0).text());
  }

  // ---------- U-105: the governed /goal seam (client-side intake) ----------

  @Test
  public void theGoalCommandIsInterceptedAndNeverReachesTheServer() throws Exception {
    Path goalStoreRoot = Files.createTempDirectory("goal-seam");
    controller.useGoalStore(new TaskStore(goalStoreRoot), "p");

    controller.sendCommand(
        new CommandComposer.CommandSelection(
            CommandComposer.Kind.COMMAND,
            new CommandInfo("goal", "keep working until an objective is met"),
            List.of("Ship", "the", "thing"),
            null));
    drainBackground();

    assertTrue(
        "the typed /goal line echoes into the transcript",
        renderer.users.get(renderer.users.size() - 1).contains("Ship the thing"));
    assertEquals(
        "the server command NEVER runs (the independence seam)",
        0,
        connection.client.requests.size());
    assertTrue(
        renderer.notices.get(renderer.notices.size() - 1).contains("goal captured as T-001"));

    TaskStore check = new TaskStore(goalStoreRoot);
    Task goal = check.get("p", "T-001");
    assertEquals("requirements", goal.stage);
    assertEquals("objective captured verbatim", "Ship the thing", goal.description);

    // pause through the same seam - still zero server traffic
    controller.sendCommand(
        new CommandComposer.CommandSelection(
            CommandComposer.Kind.COMMAND, new CommandInfo("goal", "x"), List.of("pause"), null));
    drainBackground();
    assertEquals("paused", check.get("p", "T-001").status);
    assertEquals("still no server traffic", 0, connection.client.requests.size());
  }

  // ---------- U-014: permission dialog trigger + decision mapping ----------

  @Test
  public void permissionDialogGateOpensOncePerRequestForTheCurrentSessionOnly() {
    ChatPermissionDialogGate gate = new ChatPermissionDialogGate();
    PermissionRequest ask =
        new PermissionRequest(
            "ses_1",
            "per_1",
            "bash",
            List.of("rm -rf build"),
            "git clean",
            PermissionRequest.Status.PENDING);

    assertTrue("the first ask of the current session opens the dialog", gate.offer("ses_1", ask));
    assertFalse(
        "the same ask never opens a second dialog (recovery re-fires it)",
        gate.offer("ses_1", ask));
    assertTrue(
        "a DIFFERENT ask still opens its own dialog",
        gate.offer(
            "ses_1",
            new PermissionRequest(
                "ses_1",
                "per_2",
                "edit",
                List.of("src/A.java"),
                "edit A",
                PermissionRequest.Status.PENDING)));
    assertFalse(
        "another session's ask stays on the banner only",
        gate.offer(
            "ses_2",
            new PermissionRequest(
                "ses_1", "per_3", "bash", List.of(), null, PermissionRequest.Status.PENDING)));
    assertFalse("a view without a session has no current ask to dialog", gate.offer(null, ask));
    assertFalse(
        "an already-answered ask is not dialog material",
        gate.offer(
            "ses_1",
            new PermissionRequest(
                "ses_1", "per_4", "bash", List.of(), null, PermissionRequest.Status.ANSWERED)));
    assertFalse(
        "an ask without an id cannot be answered - banner only",
        gate.offer(
            "ses_1",
            new PermissionRequest(
                "ses_1", null, "bash", List.of(), null, PermissionRequest.Status.PENDING)));
    assertFalse("a null request is tolerated", gate.offer("ses_1", null));
  }

  /**
   * The once/always/reject mapping both the ask banner and the U-014 dialog route through: the wire
   * response verb plus the remember flag of {@code respondToPermission(sessionId, permissionId,
   * response, remember, feedback)}.
   */
  @Test
  public void permissionDecisionsMapOntoTheWireResponseAndRememberFlag() {
    assertEquals("once", ChatPermissionDecision.ONCE.response());
    assertFalse(ChatPermissionDecision.ONCE.remember());
    assertEquals("always", ChatPermissionDecision.ALWAYS.response());
    assertTrue(ChatPermissionDecision.ALWAYS.remember());
    assertEquals("reject", ChatPermissionDecision.REJECT.response());
    assertFalse(ChatPermissionDecision.REJECT.remember());
  }

  // ---------- question prompts / forms (U-014) ----------

  @Test
  public void refreshFormsRendersTheOpenFormsAsLenientCards() {
    controller.resume("ses_42"); // no forms open yet
    connection.client.formListResult =
        List.of(
            formMap("frm_1", "Pick a target", List.of(Map.of("type", "string", "key", "t"))),
            formMap("frm_2", null, List.of()), // no title - generic fallback
            formMap(null, "no id - unanswerable", List.of())); // skipped
    renderer.forms.clear();
    renderer.notices.clear();

    controller.refreshForms();

    List<ChatSessionController.FormCard> cards = renderer.forms.get(renderer.forms.size() - 1);
    assertEquals("forms without an id are skipped (they cannot be answered)", 2, cards.size());
    assertEquals("frm_1", cards.get(0).id());
    assertEquals("Pick a target", cards.get(0).title());
    assertEquals(
        "the fields pass through VERBATIM (the page renders the union leniently)",
        List.of(Map.of("type", "string", "key", "t")),
        cards.get(0).fields());
    assertEquals("a missing title falls back to a generic one", "Question", cards.get(1).title());
    assertEquals(List.of(), cards.get(1).fields());
    assertTrue(
        "the pending-state notice fires for new forms (U-014 AC3)",
        renderer.notices.stream().anyMatch(n -> n.contains("asked a question")));
    assertTrue(host.jobs.contains("Refreshing chat forms ses_42"));
  }

  @Test
  public void refreshFormsWithoutASessionIsANoOp() {
    controller.refreshForms();

    assertTrue(renderer.forms.isEmpty());
    assertTrue(
        "nothing can have asked a question before the first message",
        host.jobs.stream().noneMatch(job -> job.startsWith("Refreshing chat forms")));
  }

  @Test
  public void refreshFormsDegradesWhenTheServerCannotListThem() {
    controller.resume("ses_42");
    renderer.forms.clear();
    connection.client.formListFailure = new OpencodeException("no form endpoint");

    controller.refreshForms();

    assertTrue("the cards stay as they were", renderer.forms.isEmpty());
    assertTrue(host.infos.contains("ERROR form refresh failed for session ses_42"));
  }

  @Test
  public void theFormNoticeFiresOncePerFormIdNotOnEveryPoll() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.resume("ses_42"); // refresh 1 (resume): the notice fires for the new id
    renderer.forms.clear();

    controller.refreshForms(); // poll tick: same form id again
    controller.refreshForms(); // and again

    assertEquals(
        "one pending-state notice per form id (not per refresh)",
        1,
        renderer.notices.stream().filter(n -> n.contains("asked a question")).count());
    assertEquals("but every refresh re-renders the card", 2, renderer.forms.size());
  }

  @Test
  public void resumeAndSendSettlingRefreshTheFormCards() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));

    controller.resume("ses_42");
    assertEquals(
        "resume surfaces the session's open forms",
        1,
        renderer.forms.get(renderer.forms.size() - 1).size());
    int callsAfterResume = connection.client.formListCalls.size();

    // resume = continue the session: the send REUSES ses_42 (no creation)
    controller.send(msg("hello"));

    assertEquals(
        "a settled send re-reads the forms (a form the run raised surfaces)",
        1,
        renderer.forms.get(renderer.forms.size() - 1).size());
    assertTrue(
        "the settle refresh ran after the send settled",
        connection.client.formListCalls.size() > callsAfterResume);
    assertEquals(
        "the refresh targets the session the send ran in (the resumed one)",
        "ses_42",
        connection.client.formListCalls.get(connection.client.formListCalls.size() - 1));
  }

  @Test
  public void newSessionClearsTheFormCards() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.resume("ses_42");

    controller.startNewSession();

    assertEquals(
        "the forms belonged to the old session",
        List.of(),
        renderer.forms.get(renderer.forms.size() - 1));
  }

  @Test
  public void replyFormAnswersThroughTheClientAndRefreshes() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.resume("ses_42");
    renderer.forms.clear();
    Map<String, Object> answers = Map.of("target", "app");

    controller.replyForm("frm_1", answers);

    assertEquals(
        List.of(new FakeClient.FormReplyCall("ses_42", "frm_1", answers)),
        connection.client.formReplies);
    assertTrue(host.infos.contains("form: frm_1 answered"));
    assertTrue("the cards re-read after the answer", renderer.forms.size() == 1);
    assertTrue(host.jobs.contains("Answering chat form frm_1"));
  }

  @Test
  public void replyFormFailureNotifiesAndKeepsTheCard() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.resume("ses_42");
    renderer.forms.clear();
    connection.client.formReplyFailure = new OpencodeException("boom");

    controller.replyForm("frm_1", Map.of("t", "x"));

    assertTrue(renderer.notices.contains("\u26A0 Could not answer the form: boom"));
    assertEquals(
        "the server still lists the form - so does the card",
        1,
        renderer.forms.get(renderer.forms.size() - 1).size());
  }

  @Test
  public void cancelFormCancelsThroughTheClientAndRefreshes() {
    controller.resume("ses_42");
    renderer.forms.clear();

    controller.cancelForm("frm_1");

    assertEquals(List.of("ses_42:frm_1"), connection.client.formCancels);
    assertTrue(host.infos.contains("form: frm_1 cancelled"));
    assertTrue("the cards re-read after the cancel", renderer.forms.size() == 1);
    assertTrue(host.jobs.contains("Cancelling chat form frm_1"));
  }

  @Test
  public void cancelFormFailureNotifiesAndKeepsTheCard() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.resume("ses_42");
    renderer.forms.clear();
    connection.client.formCancelFailure = new OpencodeException("boom");

    controller.cancelForm("frm_1");

    assertTrue(renderer.notices.contains("\u26A0 Could not cancel the form: boom"));
    assertEquals(1, renderer.forms.get(renderer.forms.size() - 1).size());
  }

  @Test
  public void formActionsWithoutASessionOrUsableIdAreANoOp() {
    controller.replyForm("frm_1", Map.of());
    controller.cancelForm("frm_1");
    controller.resume("ses_42");
    controller.replyForm(null, Map.of());
    controller.replyForm("   ", Map.of());
    controller.cancelForm("");

    assertTrue(connection.client.formReplies.isEmpty());
    assertTrue(connection.client.formCancels.isEmpty());
  }

  /**
   * The in-flight poll (U-014): a run blocked on an unanswered form never settles its POST, so the
   * tick - not the settle path - must surface the card. Driven deterministically through the fake's
   * recorded poll ticks (the real host schedules them on a UI timer).
   */
  @Test
  public void formsArePolledWhileASendIsInFlight() {
    connection.client.formListResult = List.of(formMap("frm_1", "Pick", List.of()));
    controller.send(msg("seed")); // creates ses_1, completes inline (one refresh)
    assertEquals(1, connection.client.formListCalls.size());
    host.pollTicks.clear(); // the settled run's tick never fires on its own

    host.holdBackground = true;
    controller.send(msg("hello")); // send job held -> sending stays up
    assertEquals("the send schedules the form poller", 1, host.pollTicks.size());

    host.pollTicks.remove(0).run(); // tick 1: in flight -> refresh + re-arm
    assertEquals("the tick re-arms itself while the run is in flight", 1, host.pollTicks.size());
    // the refresh job the tick queued (behind the held send job) runs the read
    host.queuedBackground.remove(host.queuedBackground.size() - 1).run();
    assertEquals(2, connection.client.formListCalls.size());

    host.pollTicks.remove(0).run(); // tick 2: still in flight
    host.queuedBackground.remove(host.queuedBackground.size() - 1).run();
    assertEquals(3, connection.client.formListCalls.size());

    host.holdBackground = false;
    drainBackground(); // the held send settles (its finally refreshes too)
    int settled = connection.client.formListCalls.size();
    assertTrue("the settle path refreshes as well", settled >= 4);

    host.pollTicks.remove(0).run(); // the next tick finds the run settled
    assertEquals(
        "a settled tick neither refreshes nor re-arms",
        settled,
        connection.client.formListCalls.size());
    assertTrue("the poller stopped", host.pollTicks.isEmpty());
  }

  /** A raw server form map (Form.Info shape, lenient). */
  private static Map<String, Object> formMap(
      String id, String title, List<Map<String, Object>> fields) {
    Map<String, Object> form = new LinkedHashMap<>();
    if (id != null) {
      form.put("id", id);
    }
    if (title != null) {
      form.put("title", title);
    }
    form.put("fields", fields);
    return form;
  }

  // ---------- @-alias reference roots (U-047 remainder) ----------

  @Test
  public void findProposalsMergesAliasesAboveFilesAndCachesTheCatalog() {
    connection.workingDirectory = "C:/work/repo";
    connection.client.references =
        List.of(refEntry("ref_1", "repo-map"), refEntry("ref_2", "api-docs"));
    connection.client.findFilesResult = List.of("src/RepoMap.cpp");
    final List<ChatSessionController.ReferenceProposals> answers = new ArrayList<>();

    controller.findProposals("map", answers::add);
    controller.findProposals("map", answers::add);

    assertEquals(2, answers.size());
    assertEquals(
        "the alias group filters on the name and comes first",
        List.of(new ChatSessionController.ReferenceProposal("ref_1", "repo-map")),
        answers.get(0).aliases());
    assertEquals(
        "the file group still answers below it",
        List.of("src/RepoMap.cpp"),
        answers.get(0).paths());
    assertEquals(
        "the catalog is fetched ONCE and cached for later keystrokes",
        1,
        connection.client.referenceListCalls);
    assertTrue(host.jobs.contains("Searching references and files map"));
  }

  @Test
  public void findProposalsBlankQueryShortCircuitsWithNoServerCalls() {
    final List<ChatSessionController.ReferenceProposals> answers = new ArrayList<>();

    controller.findProposals("", answers::add);
    controller.findProposals(null, answers::add);

    assertEquals(
        List.of(
            new ChatSessionController.ReferenceProposals(List.of(), List.of()),
            new ChatSessionController.ReferenceProposals(List.of(), List.of())),
        answers);
    assertEquals("no server call for an empty query", 0, connection.client.referenceListCalls);
    assertTrue(connection.client.findFileCalls.isEmpty());
  }

  @Test
  public void findProposalsDegradesToFilesOnlyWhenTheCatalogFails() {
    connection.client.referenceListFailure = new OpencodeException("no reference endpoint");
    connection.client.findFilesResult = List.of("src/RepoMap.cpp");
    final List<ChatSessionController.ReferenceProposals> answers = new ArrayList<>();

    controller.findProposals("map", answers::add);
    controller.findProposals("map", answers::add);

    assertEquals(
        "the failed catalog read is not cached - the next query retries",
        2,
        connection.client.referenceListCalls);
    for (ChatSessionController.ReferenceProposals answer : answers) {
      assertEquals("alias roots degrade silently", List.of(), answer.aliases());
      assertEquals("files still answer", List.of("src/RepoMap.cpp"), answer.paths());
    }
    assertTrue(host.infos.contains("ERROR reference catalog failed for @map"));
  }

  @Test
  public void findProposalsWithAnEmptyCatalogAnswersFilesOnly() {
    connection.client.references = List.of(); // this repo's catalog today
    connection.client.findFilesResult = List.of("src/RepoMap.cpp");
    final List<ChatSessionController.ReferenceProposals> answers = new ArrayList<>();

    controller.findProposals("map", answers::add);

    assertEquals(List.of(), answers.get(0).aliases());
    assertEquals(List.of("src/RepoMap.cpp"), answers.get(0).paths());
  }

  @Test
  public void referencesOfMapsTheCatalogLeniently() {
    Map<String, Object> named = new LinkedHashMap<>();
    named.put("id", "ref_1");
    named.put("name", "repo-map");
    Map<String, Object> nameless = new LinkedHashMap<>();
    nameless.put("id", "ref_2");
    Map<String, Object> idless = new LinkedHashMap<>();
    idless.put("name", "orphan-name");
    Map<String, Object> blank = new LinkedHashMap<>();
    blank.put("id", "");
    blank.put("name", "   ");
    Map<String, Object> numericName = new LinkedHashMap<>();
    numericName.put("id", "ref_3");
    numericName.put("name", 42);

    assertEquals(
        List.of(
            new ChatSessionController.ReferenceProposal("ref_1", "repo-map"),
            new ChatSessionController.ReferenceProposal("ref_2", "ref_2"),
            new ChatSessionController.ReferenceProposal("orphan-name", "orphan-name"),
            new ChatSessionController.ReferenceProposal("ref_3", "ref_3")),
        ChatSessionController.referencesOf(List.of(named, nameless, idless, blank, numericName)));
    assertEquals(
        "a null catalog degrades to empty", List.of(), ChatSessionController.referencesOf(null));
  }

  @Test
  public void filterReferenceMatchesFiltersCaseInsensitivelyPrefixFirstAndCaps() {
    List<ChatSessionController.ReferenceProposal> catalog =
        List.of(
            ref("a", "Repo-Map"), // name contains, no prefix
            ref("b", "map-core"), // name prefix
            ref("c", "docs"), // no match
            ref("d", "zmap-extra"), // name contains
            // prefix filler: pushes past the cap of 8
            ref("e", "map1"),
            ref("f", "map2"),
            ref("g", "map3"),
            ref("h", "map4"),
            ref("i", "map5"),
            ref("j", "map6"));
    assertEquals(
        "name-prefix matches first (catalog order), the cap of 8 cuts the rest",
        List.of("b", "e", "f", "g", "h", "i", "j", "a"),
        idsOf(ChatSessionController.filterReferenceMatches(catalog, "map")));
    assertEquals(
        "the match is case-insensitive on the NAME",
        List.of("b"),
        idsOf(ChatSessionController.filterReferenceMatches(catalog, "MAP-CORE")));
    assertEquals(List.of(), ChatSessionController.filterReferenceMatches(catalog, "zzz"));
    assertEquals(
        "a null catalog degrades to empty",
        List.of(),
        ChatSessionController.filterReferenceMatches(null, "map"));
  }

  /** A catalog entry ({@code Reference.Info} shape, lenient). */
  private static Map<String, Object> refEntry(String id, String name) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("id", id);
    entry.put("name", name);
    return entry;
  }

  private static ChatSessionController.ReferenceProposal ref(String id, String name) {
    return new ChatSessionController.ReferenceProposal(id, name);
  }

  private static List<String> idsOf(List<ChatSessionController.ReferenceProposal> proposals) {
    return proposals.stream().map(ChatSessionController.ReferenceProposal::id).toList();
  }

  // ---------- session continuity (U-039) ----------

  @Test
  public void sessionChangedFiresOnCreateResumeAndNewSession() {
    host.sessionChanges.clear();
    controller.send(msg("hello")); // creates ses_1

    assertEquals(List.of("ses_1"), host.sessionChanges);

    controller.resume("ses_42");
    assertEquals(List.of("ses_1", "ses_42"), host.sessionChanges);

    controller.startNewSession();
    assertEquals(
        "New Session clears the persisted id (null)",
        java.util.Arrays.asList("ses_1", "ses_42", null),
        host.sessionChanges);
  }

  // ---------- external shell visibility (T-181) ----------

  /**
   * T-181 AC2 (regression): a shell run created OUTSIDE this writer (the TUI's "!", a bare {@code
   * POST /session/:id/shell}, another client) never reaches the incremental render paths - no
   * delta, no final render - so without this handler the transcript keeps no shell row at all
   * (owner 2026-11-18: "the shell is not visible in the eclipse harness"; live pass 2026-11-23: 0
   * re-renders after the shell landed in the served transcript). The shell lifecycle event for the
   * ACTIVE session must reload the transcript from server truth (carrying the {@code role=shell}
   * row); another session's shell must not touch this transcript.
   */
  @Test
  public void shellLifecycleEventForTheActiveSessionReloadsTheTranscript() {
    controller.subscribe();
    controller.send(msg("hello")); // binds ses_1 and settles
    connection.client.history =
        List.of(
            entry("u1", "user", "hello"),
            shellEntry("msg_sh", "git status", "On branch main", "exited"));
    int before = renderer.histories.size();

    connection.fire(typedEvent("session.shell.started", "{\"sessionID\":\"ses_1\"}"));

    assertEquals(
        "the active session's shell event reloads the transcript",
        before + 1,
        renderer.histories.size());
    List<Map<String, Object>> rows = renderer.histories.get(renderer.histories.size() - 1);
    assertEquals(
        "the reload carries the shell row", "shell", rows.get(rows.size() - 1).get("role"));
    assertEquals("msg_sh", rows.get(rows.size() - 1).get("id"));

    connection.fire(typedEvent("session.shell.ended", "{\"sessionID\":\"ses_other\"}"));

    assertEquals(
        "another session's shell never re-renders this transcript",
        before + 1,
        renderer.histories.size());
  }

  /**
   * T-181 AC2: the deferred half of the contract - a shell event that arrives while a reply is in
   * flight must NOT clobber the streaming transcript (the settle render owns it); it consumes the
   * moment the send settles, so the shell row is still never lost.
   */
  @Test
  public void shellEventDuringAnInFlightSendRefreshesOnlyAfterTheSettle() {
    controller.subscribe();
    controller.send(msg("hello")); // binds ses_1 and settles
    host.holdBackground = true;
    controller.send(msg("again")); // a reply is in flight now
    connection.client.history =
        List.of(
            entry("u1", "user", "hello"),
            shellEntry("msg_sh", "git status", "On branch main", "exited"));

    connection.fire(typedEvent("session.shell.started", "{\"sessionID\":\"ses_1\"}"));

    assertEquals(
        "the in-flight transcript is never clobbered by a reload", 0, renderer.histories.size());

    host.holdBackground = false;
    drainBackground();

    assertEquals("the settle consumes the deferred shell refresh", 1, renderer.histories.size());
    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals("shell", rows.get(rows.size() - 1).get("role"));
  }

  @Test
  public void sendCompletingEnablesUndo() {
    controller.send(msg("hello"));

    assertTrue(controller.canUndo());
    assertFalse(controller.canRedo());
    boolean[] state = host.undoRedoStates.get(host.undoRedoStates.size() - 1);
    assertTrue(state[0]);
    assertFalse(state[1]);
  }

  @Test
  public void commandCompletingEnablesUndo() {
    controller.sendCommand(commandSelection("/build", "build", List.of()));

    assertTrue(controller.canUndo());
  }

  @Test
  public void resumeComputesUndoEnablementFromTheServedHistory() {
    connection.client.history = List.of(entry("u1", "user", "one"));
    controller.resume("ses_42");
    assertTrue(controller.canUndo());
    assertFalse(controller.canRedo());

    connection.client.history = List.of();
    controller.resume("ses_43");
    assertFalse(controller.canUndo());
  }

  @Test
  public void startNewSessionResetsUndoRedoEnablement() {
    controller.send(msg("hello"));
    assertTrue(controller.canUndo());

    controller.startNewSession();

    assertFalse(controller.canUndo());
    assertFalse(controller.canRedo());
    boolean[] state = host.undoRedoStates.get(host.undoRedoStates.size() - 1);
    assertFalse(state[0]);
    assertFalse(state[1]);
  }

  // ---------- live deltas ----------

  @Test
  public void textDeltasForThisSessionRenderLive() {
    controller.subscribe();
    assertEquals(2, connection.listeners.size()); // delta listener + permission adapter

    // before any session exists, deltas are ignored
    connection.fire(
        deltaEvent("{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"m\",\"delta\":\"x\"}"));
    assertTrue(renderer.deltas.isEmpty());

    controller.send(
        new ChatSessionController.OutgoingMessage(
            null, "prov", "m1", null, null, "hi")); // creates ses_1, completes
    // deltas render while a send is in flight (hold the job so the send
    // cannot settle first — a delta after it settled is a late orphan)
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi again"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_1\",\"delta\":\"chunk\"}"));
    assertEquals(
        List.of("start:msg_1"),
        renderer.assistants.stream().filter(a -> a.startsWith("start:")).toList());
    assertEquals(List.of("msg_1:chunk"), renderer.deltas);

    // a reasoning delta streams through the thinking channel, not the body
    connection.fire(
        reasoningEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_1\",\"delta\":\"ponder\"}"));
    assertEquals(1, renderer.deltas.size());
    assertEquals(List.of("msg_1:ponder"), renderer.reasonings);

    // other session / empty delta / foreign event type / missing id: all ignored
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_other\",\"assistantMessageID\":\"msg_1\",\"delta\":\"x\"}"));
    connection.fire(
        deltaEvent("{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_1\",\"delta\":\"\"}"));
    // v2 has its own events per channel, so a tool event is simply not a
    // delta type (v1 filtered on a "field":"tool" member instead)
    connection.fire(
        typedEvent(
            "session.tool.called",
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_1\",\"id\":\"call_1\"}"));
    connection.fire(deltaEvent("{\"sessionID\":\"ses_1\",\"delta\":\"x\"}"));
    assertEquals(1, renderer.deltas.size());
    assertEquals(1, renderer.reasonings.size());
    drainBackground(); // settle the held send

    controller.dispose();
    assertTrue(connection.listeners.isEmpty());
  }

  @Test
  public void reasoningDeltasStreamWhileSendingAndAreIgnoredOtherwise() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            null, "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "hi again"));
    connection.fire(
        reasoningEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_r\",\"delta\":\"ponder\"}"));
    connection.fire(
        reasoningEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_r\",\"delta\":\"ing\"}"));

    assertEquals(List.of("msg_r:ponder", "msg_r:ing"), renderer.reasonings);
    assertTrue(
        "reasoning must not leak into the text body, got: " + renderer.deltas,
        renderer.deltas.isEmpty());
    assertTrue(renderer.assistants.contains("start:msg_r"));
    drainBackground(); // settle the held send

    // once the send settled, a reasoning delta is a late orphan: no bubble
    connection.fire(
        reasoningEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_late\",\"delta\":\"x\"}"));
    assertFalse(
        "late reasoning delta must not create a bubble, got: " + renderer.assistants,
        renderer.assistants.contains("start:msg_late"));
    assertTrue(
        "late reasoning delta must not stream, got: " + renderer.reasonings,
        renderer.reasonings.stream().noneMatch(r -> r.startsWith("msg_late:")));
  }

  // ---------- resume / new session ----------

  @Test
  public void resumeWhileSendingIsRefused() {
    // review N1: the running job would settle the OLD reply into the NEW
    // transcript - same refusal as startNewSession
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "in flight"));
    assertTrue(controller.isSending());

    connection.client.history = List.of(entry("a1", "assistant", "other session"));
    controller.resume("ses_42");

    assertNull(
        "the session must not switch under a running send (none created yet)",
        controller.sessionId());
    assertTrue(renderer.histories.isEmpty());
    assertTrue(renderer.notices.stream().anyMatch(n -> n.contains("still streaming")));

    host.holdBackground = false;
    drainBackground();
  }

  @Test
  public void resumeRendersHistoryAndNotice() {
    connection.client.history =
        List.of(entry("u1", "user", "question"), entry("a1", "assistant", "answer"));
    controller.resume("ses_42");

    assertEquals("ses_42", controller.sessionId());
    assertEquals(1, renderer.histories.size());
    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals(2, rows.size());
    assertEquals("user", rows.get(0).get("role"));
    assertEquals("question", rows.get(0).get("text"));
    assertEquals("a1", rows.get(1).get("id"));
    assertEquals("prov/mod", rows.get(1).get("meta"));
    assertEquals(
        List.of("Resumed session ses_42 - continuing the conversation."), renderer.notices);
    assertTrue(host.jobs.contains("Loading chat history ses_42"));
  }

  @Test
  public void resumePassesToolPartsToTheRenderer() {
    connection.client.history =
        List.of(
            entry("u1", "user", "question"),
            new ChatEntry(
                new ChatMessageInfo(
                    "a1",
                    "ses_1",
                    "assistant",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "prov",
                    "mod",
                    null,
                    null,
                    1_700_000_000_000L),
                List.of(
                    new ChatPart("text", "answer", null, null),
                    new ChatPart("tool", null, "read", new ChatPart.ToolState("completed")),
                    new ChatPart("tool", null, "cmake_build", new ChatPart.ToolState("error")))));
    controller.resume("ses_42");

    List<Map<String, Object>> rows = renderer.histories.get(0);
    assertEquals(List.of(), rows.get(0).get("tools")); // user rows carry an empty list
    @SuppressWarnings("unchecked")
    List<ChatSessionController.ToolLine> tools =
        (List<ChatSessionController.ToolLine>) rows.get(1).get("tools");
    assertEquals(2, tools.size());
    assertEquals("read", tools.get(0).name());
    assertEquals("completed", tools.get(0).state());
    assertEquals("cmake_build", tools.get(1).name());
    assertEquals("error", tools.get(1).state());
  }

  @Test
  public void resumeFailureUpdatesStatus() {
    connection.client.historyFailure = new OpencodeException("gone");
    controller.resume("ses_42");

    assertEquals(List.of("Error loading history: gone"), host.statuses);
    assertTrue(renderer.histories.isEmpty());
  }

  @Test
  public void newSessionClearsTranscriptAndUsesAFreshSessionOnTheNextSend() {
    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "one"));
    assertEquals("ses_1", controller.sessionId());

    controller.startNewSession();
    assertNull(controller.sessionId());
    assertEquals(1, renderer.clears);
    assertTrue(host.statuses.contains("New session (created on first message)"));
    assertTrue(
        renderer.notices.contains("Fresh session - your next message starts a new conversation."));

    controller.send(
        new ChatSessionController.OutgoingMessage(null, "prov", "m1", null, null, "two"));
    assertEquals("ses_2", controller.sessionId());
    assertEquals(2, connection.client.createdSessions.size());
  }

  // ---------- selectors ----------

  @Test
  public void selectorDataDeliversAgentsProvidersAndResolvedDefault() {
    Agent agent =
        new Agent("build", "Build", "d", "primary", Boolean.FALSE, null, null, null, null, null);
    Model model =
        new Model(
            "m1", "m1", "prov", null, null, null, null, null, null, null, null, null, null, null);
    Provider provider =
        new Provider("prov", "Prov", null, null, null, null, null, Map.of("m1", model));
    connection.client.agents = List.of(agent);
    connection.client.providers = new ProviderList(List.of(provider), Map.of());

    final List<Agent> gotAgents = new ArrayList<>();
    final List<String[]> gotDefault = new ArrayList<>();
    controller.loadSelectorData(
        new ChatSessionController.SelectorDataListener() {
          @Override
          public void loaded(List<Agent> agents, ProviderList providers, String[] defaultModel) {
            gotAgents.addAll(agents);
            gotDefault.add(defaultModel);
          }

          @Override
          public void failed(OpencodeException error) {
            throw new AssertionError(error);
          }
        });

    assertEquals(1, gotAgents.size());
    assertSame(agent, gotAgents.get(0));
    assertEquals(1, gotDefault.size());
    assertEquals("prov", gotDefault.get(0)[0]);
    assertEquals("m1", gotDefault.get(0)[1]);
    assertTrue(host.jobs.contains("Loading opencode agents and models"));
  }

  @Test
  public void selectorDataFailureIsForwarded() {
    connection.client.agentsFailure = new OpencodeException("down");
    final List<OpencodeException> failures = new ArrayList<>();
    controller.loadSelectorData(
        new ChatSessionController.SelectorDataListener() {
          @Override
          public void loaded(List<Agent> agents, ProviderList providers, String[] defaultModel) {
            throw new AssertionError("expected failure");
          }

          @Override
          public void failed(OpencodeException error) {
            failures.add(error);
          }
        });

    assertEquals(1, failures.size());
    assertEquals("down", failures.get(0).getMessage());
  }

  // ---------- helpers / fakes ----------

  // ---------- streaming cursor lifecycle ----------

  @Test
  public void finalRenderTargetsTheStreamedBubbleEvenWhenIdsDiffer() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "again"));
    // deltas stream into msg_stream while the POST is still in flight; the
    // reply carries a DIFFERENT id — the final render must hit the streamed
    // bubble or its blinking cursor never stops
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"par\"}"));
    connection.client.reply = entry("msg_reply", "assistant", "done");
    drainBackground();

    assertTrue(
        "final render must target the streamed mid, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.startsWith("final:msg_stream:")));
    assertTrue(
        "stream stop expected after the send settles, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_stream")));
  }

  @Test
  public void failedSendStopsTheStreamingCursor() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "again"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"par\"}"));
    connection.client.sendFailure = new OpencodeException("boom");
    drainBackground();

    assertTrue(renderer.notices.stream().anyMatch(n -> n.startsWith("⚠ Send failed")));
    assertTrue(
        "cursor stop must fire even on failure, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_stream")));
  }

  @Test
  public void abortStopsTheStreamingCursorImmediately() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "again"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"par\"}"));

    controller.abort();

    assertTrue(
        "abort must stop the cursor, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_stream")));
    assertTrue(renderer.notices.contains("⏹ Aborted by user."));
    host.queuedBackground.clear(); // never completes; nothing more to assert
  }

  @Test
  public void toolRoundSecondMessageStopsCursorAndFinalRenderTargetsLastBubble() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "again"));
    // tool round: the assistant streams TWO messages (think -> tool -> answer);
    // both bubbles must lose their cursor, the reply lands in the LAST one
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_a\",\"delta\":\"thinking\"}"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_b\",\"delta\":\"answer\"}"));
    connection.client.reply = entry("msg_reply", "assistant", "done");
    drainBackground();

    assertTrue(
        "final render must target the last streamed mid, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.startsWith("final:msg_b:done")));
    assertTrue(
        "first streamed bubble must also be stopped, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_a")));
    assertTrue(renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_b")));
  }

  @Test
  public void emptyReplyKeepsStreamedBubblesAndStopsCursors() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    host.holdBackground = true;
    controller.send(
        new ChatSessionController.OutgoingMessage("build", "prov", "m1", null, null, "again"));
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_stream\",\"delta\":\"partial table\"}"));
    // observed with tool runs: the POST reply carries no authoritative text;
    // wiping the bubble would lose the streamed answer, so it must be kept
    // (the page finalizes the raw stream as markdown on cursor stop)
    connection.client.reply = entry("msg_reply", "assistant", "");
    drainBackground();

    assertTrue(
        "cursor stop expected, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("stop:msg_stream")));
    assertFalse(
        "empty reply must not wipe the streamed bubble, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.startsWith("final:msg_stream")));
  }

  @Test
  public void lateDeltaAfterSendSettledIsIgnored() {
    controller.subscribe();
    controller.send(
        new ChatSessionController.OutgoingMessage(
            "build", "prov", "m1", null, null, "hello")); // creates ses_1, completes
    // a late SSE event for an unknown mid must not spawn an orphan bubble
    // (nobody would ever stop its blinking cursor)
    connection.fire(
        deltaEvent(
            "{\"sessionID\":\"ses_1\",\"assistantMessageID\":\"msg_late\",\"delta\":\"x\"}"));

    assertFalse(
        "late delta must not create a bubble, got: " + renderer.assistants,
        renderer.assistants.stream().anyMatch(a -> a.equals("start:msg_late")));
    assertTrue(
        "late delta must not stream text, got: " + renderer.deltas,
        renderer.deltas.stream().noneMatch(d -> d.startsWith("msg_late:")));
  }

  /**
   * A v2 streaming delta. The channel is the EVENT NAME ({@code session.text.delta} vs {@code
   * session.reasoning.delta}), and the payload is flat: {@code {sessionID, assistantMessageID,
   * ordinal, delta}} — v1 packed both into one {@code message.part.delta} with a {@code field}
   * discriminator and a {@code messageID}.
   */
  private static OpencodeEvent deltaEvent(String propertiesJson) {
    return typedEvent("session.text.delta", propertiesJson);
  }

  /** A v2 reasoning delta (the thinking channel). */
  private static OpencodeEvent reasoningEvent(String propertiesJson) {
    return typedEvent("session.reasoning.delta", propertiesJson);
  }

  private static OpencodeEvent typedEvent(String type, String propertiesJson) {
    JsonObject properties = new Gson().fromJson(propertiesJson, JsonObject.class);
    return new OpencodeEvent(type, properties);
  }

  private static ChatEntry entry(String id, String role, String text) {
    // trailing stamp: v2's time.completed (14th ChatMessageInfo component)
    ChatMessageInfo info =
        new ChatMessageInfo(
            id,
            "ses_1",
            role,
            null,
            null,
            null,
            null,
            null,
            null,
            "prov",
            "mod",
            null,
            null,
            1_700_000_000_000L);
    return new ChatEntry(info, List.of(new ChatPart("text", text, null, null)));
  }

  /** A shell-run history row (chat parity CP-02): the command plus its captured output tail. */
  private static ChatEntry shellEntry(String id, String command, String output, String status) {
    ChatMessageInfo info =
        new ChatMessageInfo(
            id, "ses_1", "shell", null, null, null, status, null, null, null, null, null, null, 0L);
    return new ChatEntry(info, List.of(), command, output);
  }

  /**
   * A compaction history row (T-147): role {@code compaction} carrying the parsed payload - what
   * GET /message yields after ChatEntryDeserializer maps the wire shape.
   */
  private static ChatEntry compactionEntry(String id, ChatEntry.Compaction compaction) {
    ChatMessageInfo info =
        new ChatMessageInfo(
            id,
            "ses_1",
            "compaction",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0L);
    return new ChatEntry(info, List.of(), null, null, compaction);
  }

  /**
   * A synthetic notice history row (T-149): role {@code synthetic} carrying the parsed notice
   * payload - what GET /message yields for a goal-set marker (metadata.source/goalID +
   * description). The injected objective prompt is NOT modeled here: the deserializer never makes
   * it a part, so building it into parts would test the wrong contract.
   */
  private static ChatEntry noticeEntry(
      String id, String source, String goalId, String description) {
    ChatMessageInfo info =
        new ChatMessageInfo(
            id,
            "ses_1",
            "synthetic",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0L);
    return new ChatEntry(
        info, List.of(), null, null, null, new ChatEntry.Notice(source, goalId, description));
  }

  /** An assistant history row carrying usage (T-149): the strip's context window math. */
  private static ChatEntry assistantUsageEntry(String id, Session.Tokens tokens) {
    return assistantUsageEntry(id, null, tokens);
  }

  /** The CP-06 variant: the same row ALSO carrying the turn's cost - the meta's USD figure. */
  private static ChatEntry assistantUsageEntry(String id, Double cost, Session.Tokens tokens) {
    ChatMessageInfo info =
        new ChatMessageInfo(
            id,
            "ses_1",
            "assistant",
            null,
            null,
            null,
            null,
            cost,
            tokens,
            "prov",
            "mod",
            null,
            null,
            1_700_000_000_000L);
    return new ChatEntry(info, List.of(new ChatPart("text", "answer", null, null)));
  }

  /** Token usage for a history row (T-149): input/output/reasoning + the two cache fields. */
  private static Session.Tokens tokens(
      long input, long output, long reasoning, long cacheRead, long cacheWrite) {
    return new Session.Tokens(input, output, reasoning, new Session.Cache(cacheRead, cacheWrite));
  }

  private static Session sessionWithCost(String id, Double cost) {
    return new Session(id, null, null, null, null, null, null, cost, null, null, null);
  }

  private static final class RecordingRenderer implements ChatSessionController.Renderer {
    final List<String> users = new ArrayList<>();
    final List<String> assistants = new ArrayList<>();
    final List<String> deltas = new ArrayList<>();
    final List<String> reasonings = new ArrayList<>();
    final List<String> notices = new ArrayList<>();
    final List<List<Map<String, Object>>> histories = new ArrayList<>();
    final List<List<ChatSessionController.InboxEntry>> inboxes = new ArrayList<>();
    final List<List<ChatSessionController.FormCard>> forms = new ArrayList<>();
    final List<Boolean> reasoningVisibilities = new ArrayList<>();

    /** T-071 (CP-01): one entry per echo that carried attachments - {@code name|kind,...}. */
    final List<String> attachments = new ArrayList<>();

    /** CP-04: one entry per changed-files row - {@code <messageId>|<path,path,...>}. */
    final List<String> changedFiles = new ArrayList<>();

    /** CP-04: one entry per opened diff surface - {@code <path>|<content>}. */
    final List<String> diffs = new ArrayList<>();

    /** One entry per inline shell strip (chat parity CP-02): {@code command|output|status}. */
    final List<String> shells = new ArrayList<>();

    /** One entry per live compaction row open (T-147): the start/seed calls. */
    final List<String> compactionStarts = new ArrayList<>();

    /** One entry per streamed summary chunk (T-147): the raw delta text. */
    final List<String> compactionDeltas = new ArrayList<>();

    /**
     * One entry per finalized compaction row (T-147): {@code status|label|text|cancelled|usage}.
     */
    final List<String> compactionFinishes = new ArrayList<>();

    /** T-149: one entry per status-strip push: {@code context|cost|goalLabel|goalStatus}. */
    final List<String> statusStrips = new ArrayList<>();

    /** T-149: one entry per live synthetic notice row: {@code source|text|goalId}. */
    final List<String> synthetics = new ArrayList<>();

    int clears;

    @Override
    public void appendUser(String text) {
      users.add(text);
    }

    /** T-071 AC2 oracle: the attachment-aware echo - records the views AND the text. */
    @Override
    public void appendUser(String text, List<ChatSessionController.AttachmentView> files) {
      users.add(text);
      if (files != null && !files.isEmpty()) {
        StringBuilder joined = new StringBuilder();
        for (ChatSessionController.AttachmentView file : files) {
          if (joined.length() > 0) {
            joined.append(',');
          }
          joined.append(file.name()).append('|').append(file.kind());
        }
        attachments.add(joined.toString());
      }
    }

    /** CP-04 AC1 oracle: the per-turn changed-files row. */
    @Override
    public void appendChangedFiles(String messageId, List<String> paths) {
      changedFiles.add(messageId + "|" + String.join(",", paths));
    }

    /** CP-04 AC2 oracle: the in-chat diff surface for one file. */
    @Override
    public void showDiff(String path, String content) {
      diffs.add(path + "|" + content);
    }

    @Override
    public void startAssistant(String messageId) {
      assistants.add("start:" + messageId);
    }

    @Override
    public void appendDelta(String messageId, String text) {
      deltas.add(messageId + ":" + text);
    }

    @Override
    public void appendReasoningDelta(String messageId, String text) {
      reasonings.add(messageId + ":" + text);
    }

    @Override
    public void setAssistantText(
        String messageId,
        String text,
        String reasoning,
        String meta,
        List<ChatSessionController.ToolLine> tools) {
      StringBuilder toolText = new StringBuilder();
      for (ChatSessionController.ToolLine tool : tools) {
        if (toolText.length() > 0) {
          toolText.append(",");
        }
        toolText.append(tool.name()).append("/").append(tool.state());
      }
      assistants.add(
          "final:" + messageId + ":" + text + "|" + reasoning + "|" + meta + "|" + toolText);
    }

    @Override
    public void stopStream(String messageId) {
      assistants.add("stop:" + messageId);
    }

    @Override
    public void setMessages(List<Map<String, Object>> rows) {
      histories.add(rows);
    }

    @Override
    public void setInboxItems(List<ChatSessionController.InboxEntry> items) {
      inboxes.add(items);
    }

    @Override
    public void setForms(List<ChatSessionController.FormCard> cards) {
      forms.add(cards);
    }

    @Override
    public void appendShell(String command, String output, String status) {
      shells.add(command + "|" + output + "|" + status);
    }

    @Override
    public void startCompaction() {
      compactionStarts.add("start");
    }

    @Override
    public void appendCompactionDelta(String text) {
      compactionDeltas.add(text);
    }

    @Override
    public void finishCompaction(
        String status, String label, String text, boolean cancelled, String usage) {
      compactionFinishes.add(status + "|" + label + "|" + text + "|" + cancelled + "|" + usage);
    }

    @Override
    public void setReasoningVisible(boolean visible) {
      reasoningVisibilities.add(visible);
    }

    @Override
    public void setStatusStrip(ChatSessionController.StatusStrip status) {
      statusStrips.add(
          status.context()
              + "|"
              + status.cost()
              + "|"
              + status.goalLabel()
              + "|"
              + status.goalStatus());
    }

    @Override
    public void appendSynthetic(String source, String text, String goalId) {
      synthetics.add(source + "|" + text + "|" + goalId);
    }

    @Override
    public void notice(String text) {
      notices.add(text);
    }

    @Override
    public void clear() {
      clears++;
    }
  }

  private static final class FakeHost implements ChatSessionController.Host {
    final List<String> infos = new ArrayList<>();
    final List<String> jobs = new ArrayList<>();
    final List<String> statuses = new ArrayList<>();
    final List<Boolean> sendingStates = new ArrayList<>();

    /** One entry per fork completion: {@code [forkId, fromId, draft]}. */
    final List<String[]> forks = new ArrayList<>();

    /** One entry per undo/redo enablement change: {@code [canUndo, canRedo]}. */
    final List<boolean[]> undoRedoStates = new ArrayList<>();

    /** Session ids as reported by sessionChanged (null = cleared by New Session). */
    final List<String> sessionChanges = new ArrayList<>();

    /** Reasoning-visibility values reported by reasoningVisibilityChanged. */
    final List<Boolean> reasoningChanges = new ArrayList<>();

    final List<Runnable> queuedBackground = new ArrayList<>();

    /**
     * Poll ticks the controller scheduled (U-014 form poller); the fake ignores the delay and
     * records the task, so tests run ticks on demand - deterministically, exactly like the UI timer
     * would.
     */
    final List<Runnable> pollTicks = new ArrayList<>();

    int queueChanges;
    boolean holdBackground;

    @Override
    public void runInBackground(String jobName, Runnable task) {
      jobs.add(jobName);
      if (holdBackground) {
        queuedBackground.add(task);
      } else {
        task.run();
      }
    }

    @Override
    public void runOnUi(Runnable task) {
      task.run();
    }

    @Override
    public void schedulePoll(long delayMillis, Runnable task) {
      pollTicks.add(task);
    }

    @Override
    public void info(String message) {
      infos.add(message);
    }

    @Override
    public void error(String message, Throwable throwable) {
      infos.add("ERROR " + message);
    }

    @Override
    public void statusChanged(String description) {
      statuses.add(description);
    }

    @Override
    public void sendingChanged(boolean sending) {
      sendingStates.add(sending);
    }

    @Override
    public void forked(String forkSessionId, String fromSessionId, String draftPrompt) {
      forks.add(new String[] {forkSessionId, fromSessionId, draftPrompt});
    }

    @Override
    public void queueChanged() {
      queueChanges++;
    }

    @Override
    public void undoRedoChanged(boolean canUndo, boolean canRedo) {
      undoRedoStates.add(new boolean[] {canUndo, canRedo});
    }

    @Override
    public void sessionChanged(String sessionId) {
      sessionChanges.add(sessionId);
    }

    @Override
    public void reasoningVisibilityChanged(boolean visible) {
      reasoningChanges.add(visible);
    }
  }

  private static final class FakeConnection implements ChatServerConnection {
    final FakeClient client = new FakeClient();
    final List<OpencodeEventListener> listeners = new ArrayList<>();
    String workingDirectory;

    @Override
    public OpencodeClient getClient() {
      return client;
    }

    @Override
    public String workingDirectory() {
      return workingDirectory;
    }

    @Override
    public void addEventListener(OpencodeEventListener listener) {
      listeners.add(listener);
    }

    @Override
    public void removeEventListener(OpencodeEventListener listener) {
      listeners.remove(listener);
    }

    void fire(OpencodeEvent event) {
      for (OpencodeEventListener listener : List.copyOf(listeners)) {
        listener.onEvent(event);
      }
    }
  }

  private static final class FakeClient implements OpencodeClient {
    record CommandCall(String sessionId, String command, List<String> arguments) {}

    record ForkCall(String sessionId, String messageId) {}

    record RevertCall(String sessionId, String messageId) {}

    record InboxUpdate(String sessionId, String messageId, String delivery) {}

    record FormReplyCall(String sessionId, String formId, Map<String, Object> values) {}

    final List<ChatRequest> requests = new ArrayList<>();
    final List<String> createdSessions = new ArrayList<>();
    final List<Path> createdSessionDirs = new ArrayList<>();
    final List<String> abortCalls = new ArrayList<>();
    final List<CommandCall> commandCalls = new ArrayList<>();
    final List<String> compactCalls = new ArrayList<>();
    final List<ForkCall> forkCalls = new ArrayList<>();
    final List<RevertCall> revertCalls = new ArrayList<>();
    final List<String> unrevertCalls = new ArrayList<>();
    int sessionCounter;
    int forkCounter;
    List<Agent> agents = List.of();
    OpencodeException agentsFailure;
    ProviderList providers = new ProviderList(List.of(), Map.of());
    ChatEntry reply = entry("msg_1", "assistant", "done");
    OpencodeException sendFailure;
    OpencodeException commandFailure;
    List<ChatEntry> history = List.of();
    OpencodeException historyFailure;
    OpencodeException abortFailure;
    OpencodeException forkFailure;

    /** Non-null: returned as the fork session; null: a fresh ses_forkN id. */
    Session forkResult;

    Map<String, SessionStatus> sessionStatuses = Map.of();
    OpencodeException statusFailure;
    int busyPolls; // > 0: report ses_1 busy for this many calls, then idle
    int configCalls;
    int providersCalls;
    boolean revertResult = true;
    boolean unrevertResult = true;
    OpencodeException revertFailure;
    OpencodeException unrevertFailure;

    /** Simulates the server dropping restored/re-reverted messages from GET /message. */
    Runnable onRevert;

    Runnable onUnrevert;
    VcsInfo vcs = new VcsInfo("main", "git@github.com:o/r.git");
    List<JsonObject> inbox = List.of();
    final List<InboxUpdate> inboxUpdates = new ArrayList<>();
    final List<String> inboxCancels = new ArrayList<>();
    OpencodeException inboxListFailure;
    OpencodeException inboxUpdateFailure;
    OpencodeException inboxCancelFailure;

    /** What the server's form list answers (raw Form.Info maps); recorded per session. */
    List<Map<String, Object>> formListResult = List.of();

    final List<String> formListCalls = new ArrayList<>();
    OpencodeException formListFailure;
    final List<FormReplyCall> formReplies = new ArrayList<>();
    OpencodeException formReplyFailure;
    final List<String> formCancels = new ArrayList<>();
    OpencodeException formCancelFailure;

    /** The reference catalog (raw Reference.Info maps). */
    List<Map<String, Object>> references = List.of();

    int referenceListCalls;
    OpencodeException referenceListFailure;

    /** What the server's file search answers; recorded with the query+scope. */
    List<String> findFilesResult = List.of();

    OpencodeException findFilesFailure;
    final List<String> findFileCalls = new ArrayList<>();

    @Override
    public HealthStatus getHealth() {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<Agent> getAgents() throws OpencodeException {
      if (agentsFailure != null) {
        throw agentsFailure;
      }
      return agents;
    }

    @Override
    public ProviderList getProviders() {
      providersCalls++;
      return providers;
    }

    @Override
    public ConfigInfo getConfig() {
      configCalls++;
      return null;
    }

    /** CP-05: the switcher's recent sessions ({@code null} keeps the old unsupported default). */
    List<Session> sessions;

    /** CP-05: recorded {@code deleteSession} calls. */
    final List<String> deleteCalls = new ArrayList<>();

    OpencodeException deleteFailure;

    @Override
    public List<Session> getSessions() {
      if (sessions == null) {
        throw new UnsupportedOperationException();
      }
      return sessions;
    }

    @Override
    public void deleteSession(String sessionId) throws OpencodeException {
      deleteCalls.add(sessionId);
      if (deleteFailure != null) {
        throw deleteFailure;
      }
    }

    @Override
    public Map<String, SessionStatus> getSessionStatus() throws OpencodeException {
      if (statusFailure != null) {
        throw statusFailure;
      }
      if (busyPolls > 0) {
        busyPolls--;
        return Map.of("ses_1", new SessionStatus("busy"));
      }
      return sessionStatuses;
    }

    @Override
    public Session createSession(String title, Path directory) {
      createdSessions.add(title);
      createdSessionDirs.add(directory);
      sessionCounter++;
      return new Session(
          "ses_" + sessionCounter, null, title, null, null, null, null, null, null, null, null);
    }

    @Override
    public void registerMcp(String name, McpServerConfig config) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<ChatEntry> getMessages(String sessionId) throws OpencodeException {
      if (historyFailure != null) {
        throw historyFailure;
      }
      return history;
    }

    /** Recorded {@code session:command} shell calls (chat parity CP-02). */
    final List<String> shellCalls = new ArrayList<>();

    /** The shell result the fake answers with ({@code null} = an exited run with its output). */
    ShellResult shellResult;

    OpencodeException shellFailure;

    /** CP-04: {@code <sessionId>:<messageId>} diff reads + the payload the fake answers with. */
    final List<String> diffCalls = new ArrayList<>();

    List<FileDiff> sessionDiffs = List.of();

    @Override
    public List<FileDiff> getSessionDiff(String sessionId, String messageId) {
      diffCalls.add(sessionId + ":" + messageId);
      return sessionDiffs;
    }

    @Override
    public ShellResult runShell(String sessionId, String agent, String command)
        throws OpencodeException {
      shellCalls.add(sessionId + ":" + command);
      if (shellFailure != null) {
        throw shellFailure;
      }
      return shellResult != null
          ? shellResult
          : new ShellResult("msg_shell_1", null, command, "exited", "ok");
    }

    // ---------- T-284: the websearch verbs ----------

    /** What the provider list answers ({@code null} = the empty list). */
    List<Map<String, Object>> websearchProviders;

    OpencodeException websearchProvidersFailure;

    int websearchProviderCalls;

    /** The searches, recorded as {@code query|providerID} ({@code null} providerID = omitted). */
    final List<String> websearchCalls = new ArrayList<>();

    /** The answer the fake's search returns ({@code null} = an empty answer map). */
    Map<String, Object> websearchResult;

    OpencodeException websearchFailure;

    @Override
    public List<Map<String, Object>> listWebsearchProviders() throws OpencodeException {
      websearchProviderCalls++;
      if (websearchProvidersFailure != null) {
        throw websearchProvidersFailure;
      }
      return websearchProviders == null ? List.of() : websearchProviders;
    }

    @Override
    public Map<String, Object> websearch(String query, String providerId) throws OpencodeException {
      websearchCalls.add(query + "|" + providerId);
      if (websearchFailure != null) {
        throw websearchFailure;
      }
      return websearchResult == null ? Map.of() : websearchResult;
    }

    @Override
    public ChatEntry sendMessage(ChatRequest request) throws OpencodeException {
      requests.add(request);
      if (sendFailure != null) {
        throw sendFailure;
      }
      return reply;
    }

    @Override
    public void abortSession(String sessionId) throws OpencodeException {
      abortCalls.add(sessionId);
      if (abortFailure != null) {
        throw abortFailure;
      }
    }

    /** T-300: post-abort reclamation, recorded as {@code sessionId:directory}. */
    final List<String> reclaimCalls = new ArrayList<>();

    volatile OpencodeException reclaimFailure;

    @Override
    public int reclaimSessionShells(String sessionId, String directory) throws OpencodeException {
      reclaimCalls.add(sessionId + ":" + directory);
      if (reclaimFailure != null) {
        throw reclaimFailure;
      }
      return 0;
    }

    @Override
    public Session forkSession(String sessionId, String messageId) throws OpencodeException {
      forkCalls.add(new ForkCall(sessionId, messageId));
      if (forkFailure != null) {
        throw forkFailure;
      }
      if (forkResult != null) {
        return forkResult;
      }
      forkCounter++;
      return new Session(
          "ses_fork" + forkCounter, null, "Fork", null, null, null, null, null, null, null, null);
    }

    @Override
    public ChatEntry runCommand(String sessionId, String command, List<String> arguments)
        throws OpencodeException {
      commandCalls.add(new CommandCall(sessionId, command, arguments));
      if (commandFailure != null) {
        throw commandFailure;
      }
      return reply;
    }

    @Override
    public void compactSession(String sessionId) throws OpencodeException {
      compactCalls.add(sessionId);
    }

    // ---------- T-149: status strip verbs ----------

    /** What {@link #getSession} answers; null cost = "no cost segment". */
    volatile Session sessionResult;

    /** What {@link #getSessionContextUsage} answers (T-292: the strip's context segment source). */
    volatile SessionContextUsage sessionContextUsage;

    volatile OpencodeException contextUsageFailure;

    /** What {@link #getSessionGoal} answers (null = no goal / plugin-less server). */
    volatile SessionGoal goalResult;

    volatile OpencodeException goalFailure;

    /** T-149: fire-and-forget goal actions recorded as {@code action}. */
    final List<String> postSessionCommands = new ArrayList<>();

    volatile OpencodeException postSessionCommandFailure;

    @Override
    public Session getSession(String sessionId) throws OpencodeException {
      return sessionResult;
    }

    @Override
    public SessionContextUsage getSessionContextUsage(String sessionId) throws OpencodeException {
      if (contextUsageFailure != null) {
        throw contextUsageFailure;
      }
      return sessionContextUsage;
    }

    @Override
    public SessionGoal getSessionGoal(String sessionId) throws OpencodeException {
      if (goalFailure != null) {
        throw goalFailure;
      }
      return goalResult;
    }

    @Override
    public void postSessionCommand(String sessionId, String name, String text)
        throws OpencodeException {
      postSessionCommands.add(name + ":" + text);
      if (postSessionCommandFailure != null) {
        throw postSessionCommandFailure;
      }
    }

    @Override
    public boolean revertMessage(String sessionId, String messageId) throws OpencodeException {
      revertCalls.add(new RevertCall(sessionId, messageId));
      if (revertFailure != null) {
        throw revertFailure;
      }
      if (onRevert != null) {
        onRevert.run();
      }
      return revertResult;
    }

    @Override
    public boolean unrevertSession(String sessionId) throws OpencodeException {
      unrevertCalls.add(sessionId);
      if (unrevertFailure != null) {
        throw unrevertFailure;
      }
      if (onUnrevert != null) {
        onUnrevert.run();
      }
      return unrevertResult;
    }

    @Override
    public VcsInfo getVcsInfo() {
      return vcs;
    }

    @Override
    public List<JsonObject> listInbox(String sessionId) throws OpencodeException {
      if (inboxListFailure != null) {
        throw inboxListFailure;
      }
      return inbox;
    }

    @Override
    public void updateInboxItem(String sessionId, String messageId, String delivery)
        throws OpencodeException {
      inboxUpdates.add(new InboxUpdate(sessionId, messageId, delivery));
      if (inboxUpdateFailure != null) {
        throw inboxUpdateFailure;
      }
    }

    @Override
    public void cancelInboxItem(String sessionId, String messageId) throws OpencodeException {
      inboxCancels.add(sessionId + ":" + messageId);
      if (inboxCancelFailure != null) {
        throw inboxCancelFailure;
      }
    }

    @Override
    public List<String> findFiles(String query, String directory) throws OpencodeException {
      findFileCalls.add(query + "@" + directory);
      if (findFilesFailure != null) {
        throw findFilesFailure;
      }
      return findFilesResult;
    }

    @Override
    public List<Map<String, Object>> listForms(String sessionId) throws OpencodeException {
      formListCalls.add(sessionId);
      if (formListFailure != null) {
        throw formListFailure;
      }
      return formListResult;
    }

    @Override
    public void replyForm(String sessionId, String formID, Map<String, Object> values)
        throws OpencodeException {
      formReplies.add(new FormReplyCall(sessionId, formID, values));
      if (formReplyFailure != null) {
        throw formReplyFailure;
      }
    }

    @Override
    public void cancelForm(String sessionId, String formID) throws OpencodeException {
      formCancels.add(sessionId + ":" + formID);
      if (formCancelFailure != null) {
        throw formCancelFailure;
      }
    }

    @Override
    public List<Map<String, Object>> listReferences() throws OpencodeException {
      referenceListCalls++;
      if (referenceListFailure != null) {
        throw referenceListFailure;
      }
      return references;
    }

    @Override
    public void log(String service, String level, String message, Map<String, Object> extra) {
      // not needed here
    }
  }
}
