package com.opencode.ide.ui.views;

import com.opencode.ide.client.OpencodeClient;
import com.opencode.ide.client.OpencodeEventListener;
import com.opencode.ide.client.OpencodeException;
import com.opencode.ide.client.activity.ActivityTracker;
import com.opencode.ide.client.activity.FileActivity;
import com.opencode.ide.client.model.Agent;
import com.opencode.ide.client.model.FileStatus;
import com.opencode.ide.client.model.HealthStatus;
import com.opencode.ide.client.model.McpServerInfo;
import com.opencode.ide.client.model.MigrationStatus;
import com.opencode.ide.client.model.OpencodeEvent;
import com.opencode.ide.client.model.Session;
import com.opencode.ide.client.model.SessionStatus;
import com.opencode.ide.client.model.SkillInfo;
import com.opencode.ide.core.ConnectionsManager;
import com.opencode.ide.core.ManagedConnection;
import com.opencode.ide.core.OpencodeConnection;
import com.opencode.ide.core.context.SessionViewIds;
import com.opencode.ide.ui.internal.PendingQuestionsFeed;
import com.opencode.ide.ui.internal.Refreshable;
import com.opencode.ide.ui.internal.UiActivator;
import com.opencode.ide.ui.internal.ViewLoadSupport;
import com.opencode.ide.ui.model.AgentSessions;
import com.opencode.ide.ui.model.CwdCheck;
import com.opencode.ide.ui.model.LocationReload;
import com.opencode.ide.ui.model.McpServerRows;
import com.opencode.ide.ui.model.MigrationBanner;
import com.opencode.ide.ui.model.PendingQuestions;
import com.opencode.ide.ui.model.ProjectVcs;
import com.opencode.ide.ui.model.ServerLabels;
import com.opencode.ide.ui.model.ServerSelection;
import com.opencode.ide.ui.model.SessionQuestions;
import com.opencode.ide.ui.model.SessionScope;
import com.opencode.ide.ui.model.SessionScopePreferences;
import com.opencode.ide.ui.model.WorkingSet;
import com.opencode.ide.ui.session.ServiceText;
import com.opencode.ide.ui.session.SessionActivity;
import com.opencode.ide.ui.session.SessionBusyPoller;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IAdaptable;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.layout.TreeColumnLayout;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ColumnWeightData;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.TreeViewerColumn;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.part.ViewPart;

/**
 * Per-server explorer: one root per connection of the {@link ConnectionsManager} (the primary
 * opencode server first, then any remote servers from the preferences), each with categories for
 * the available agents and the running sessions (nested by {@code parentID}, so subagents appear
 * under the agent that spawned them). Each agent definition row in the Agents category additionally
 * nests the server's live sessions that currently run as that agent (matched by the session's
 * {@code agent} field, busy first), with subagent sessions nested under their parent session's row
 * within that tree as well (U-041: the same {@code parentID} layer the Sessions category serves) —
 * double-clicking any of them opens its live transcript.
 *
 * <p>The primary root behaves exactly like the former single-root view (including the live {@code
 * /event} activity tracker); remote roots show health + agents + sessions from their own client,
 * with an {@code offline} tag when unreachable. On top of the event stream, one {@link
 * SessionBusyPoller} per connection polls {@code /session/status} so the busy icons stay live for
 * remote roots and survive dropped events. Working sessions are prominent, not just icon-decorated:
 * their rows carry a {@code " • working"} name suffix, parents aggregate the count (agent rows
 * {@code "n working"}, the Agents/Sessions categories, the view header), and the Details column
 * shows <em>what</em> the session is doing — the latest streamed {@code message.part.delta} text,
 * kept and throttled by {@link SessionActivity}. The tree is {@code SWT.VIRTUAL}: tree items are
 * only materialized when their parent is expanded, and child counts come from the already-loaded
 * in-memory lists (no fetching for collapsed roots).
 *
 * <p>Server-level info surfaces (context menu, U-046 slice 2): "Saved permissions…" manages the
 * remembered allow/deny rules ({@code /permission/saved}), "Integrations…" connects the auth-method
 * catalog's key, command and OAuth methods ({@code /integration} connect flows, U-048), and the
 * content description carries the v1-migration banner ({@code /experimental/migration/v1}: info
 * while running, warning on error, hidden otherwise).
 */
public class ServerView extends ViewPart implements Refreshable {

  public static final String ID = "com.opencode.ide.ui.views.ServerView";

  private TreeViewer viewer;
  private Action refreshAction;
  private Action reconnectAction;

  private volatile List<ServerNode> roots = List.of();
  private volatile ServerNode current; // the primary root, while loaded
  private volatile ServerNode
      selectedServer; // root under the cursor; drives the project/VCS header
  private volatile ProjectVcs projectVcs = ProjectVcs.UNKNOWN;
  private OpencodeEventListener eventListener;
  private Runnable trackerListener;
  private Runnable questionsListener;
  private Runnable connectionsListener;
  private boolean refreshPending;
  private boolean reloadPending;

  /**
   * One busy-status poller per live connection client (see {@link #updateBusyPollers}); created,
   * read and disposed on the UI thread only — poll results hop back via {@link
   * #onBusySessions(OpencodeClient, Set)}.
   */
  private final Map<OpencodeClient, SessionBusyPoller> busyPollers = new HashMap<>();

  /**
   * Live "what is it doing" snippets per session id, fed from the primary server's {@code
   * message.part.delta} events ({@link #handleEvent}) and read by the session rows' Details column.
   * UI-thread confined like {@link #busyPollers}; its internal publish throttle bounds the label
   * churn on top of {@link #scheduleRefresh()}.
   */
  private final SessionActivity sessionActivity = new SessionActivity();

  /**
   * The busy set each connection's poller delivered last, so the next poll can spot sessions that
   * <em>stopped</em> working (present then, absent now) and clear their snippets. UI-thread
   * confined; updated in {@link #onBusySessions}.
   */
  private final Map<OpencodeClient, Set<String>> lastBusyByClient = new HashMap<>();

  private final ActivityTracker tracker = new ActivityTracker();

  enum CategoryKind {
    AGENTS,
    SESSIONS,
    QUESTIONS,
    ACTIVE_FILES,
    WORKING_SET,
    MCP_SERVERS,
    SKILLS
  }

  static final class ServerNode {
    final boolean primary;
    final String label;
    final String mode;
    final String url;
    final boolean healthy;
    final String version;
    final Long pid;
    final OpencodeClient client; // for per-connection header loads; null when offline
    final List<Agent> agents;
    final List<Session> sessions; // mutable: updated live from /event
    final Map<String, SessionStatus> statuses; // mutable
    final Map<String, String> activity; // sessionId -> live label ("thinking"/"running tool"/...)
    final List<McpServerInfo> mcpServers;
    final List<SkillInfo> skills;
    final WorkingSet workingSet;

    /** The location scope {@link #mcpServers} was listed with - actions must reuse it (B-023). */
    final String mcpDirectory;

    /** T-179 lazy terminal inventory: sessionId -> rows; fetched once on session-row expansion. */
    final Map<String, List<com.opencode.ide.ui.model.SessionTerminals.Row>> terminals =
        new HashMap<>();

    volatile boolean terminalsLoaded;

    final CategoryNode agentsCategory;
    final CategoryNode sessionsCategory;
    final CategoryNode questionsCategory;
    final CategoryNode filesCategory;
    final CategoryNode workingSetCategory;
    final CategoryNode mcpCategory;
    final CategoryNode skillsCategory;

    ServerNode(
        boolean primary,
        String label,
        String mode,
        String url,
        boolean healthy,
        String version,
        Long pid,
        List<Agent> agents,
        List<Session> sessions,
        Map<String, SessionStatus> statuses) {
      this(
          primary,
          label,
          mode,
          url,
          healthy,
          version,
          pid,
          null,
          agents,
          sessions,
          statuses,
          List.of(),
          List.of(),
          WorkingSet.EMPTY,
          null);
    }

    ServerNode(
        boolean primary,
        String label,
        String mode,
        String url,
        boolean healthy,
        String version,
        Long pid,
        OpencodeClient client,
        List<Agent> agents,
        List<Session> sessions,
        Map<String, SessionStatus> statuses,
        List<McpServerInfo> mcpServers,
        List<SkillInfo> skills,
        WorkingSet workingSet,
        String mcpDirectory) {
      this.primary = primary;
      this.label = label;
      this.mode = mode;
      this.url = url;
      this.healthy = healthy;
      this.version = version;
      this.pid = pid;
      this.client = client;
      this.agents = agents;
      this.sessions = new ArrayList<>(sessions);
      this.statuses = new HashMap<>(statuses);
      this.activity = new HashMap<>();
      this.mcpServers = mcpServers == null ? List.of() : mcpServers;
      this.skills = skills == null ? List.of() : skills;
      this.workingSet = workingSet == null ? WorkingSet.EMPTY : workingSet;
      this.mcpDirectory = mcpDirectory;
      this.agentsCategory = new CategoryNode("Agents", CategoryKind.AGENTS, this);
      this.sessionsCategory = new CategoryNode("Sessions", CategoryKind.SESSIONS, this);
      this.questionsCategory = new CategoryNode("Questions", CategoryKind.QUESTIONS, this);
      this.filesCategory = new CategoryNode("Active files", CategoryKind.ACTIVE_FILES, this);
      this.workingSetCategory = new CategoryNode("Working set", CategoryKind.WORKING_SET, this);
      this.mcpCategory = new CategoryNode("MCP servers", CategoryKind.MCP_SERVERS, this);
      this.skillsCategory = new CategoryNode("Skills", CategoryKind.SKILLS, this);
    }

    /** The pure (SWT-free) projection used for label derivation. */
    ServerLabels.Server info() {
      return new ServerLabels.Server(primary, label, mode, url, healthy, version, pid);
    }
  }

  static final class CategoryNode {
    final String label;
    final CategoryKind kind;
    final ServerNode server;

    CategoryNode(String label, CategoryKind kind, ServerNode server) {
      this.label = label;
      this.kind = kind;
      this.server = server;
    }
  }

  /**
   * A live session row nested under the agent that runs it (Agents category). A wrapper rather than
   * the bare {@link Session} on purpose: the same session also appears in the Sessions category,
   * and a JFace tree maps each element to exactly one item — the two tree positions must be
   * distinct objects. The record's structural equals/hashCode let the viewer keep the row's
   * expansion state across refreshes. Subagent sessions nest under their parent session's wrapper
   * (U-041) — the same {@code parentID} layer the Sessions category serves, so the agent's live
   * tree shows the full spawn hierarchy; each child is a wrapper too and opens its transcript
   * through the same double-click seam.
   */
  record AgentSessionNode(Agent agent, Session session) {}

  @Override
  public void createPartControl(Composite parent) {
    Composite composite = new Composite(parent, SWT.NONE);
    TreeColumnLayout layout = new TreeColumnLayout();
    composite.setLayout(layout);

    // SWT.VIRTUAL: tree items are created lazily when a node is expanded
    // (children are served from the in-memory ServerNode lists, so counts
    // for collapsed roots are never fetched). Hash lookup is required for
    // virtual viewers because item.setData order is not guaranteed.
    viewer =
        new TreeViewer(
            composite,
            SWT.MULTI
                | SWT.H_SCROLL
                | SWT.V_SCROLL
                | SWT.FULL_SELECTION
                | SWT.BORDER
                | SWT.VIRTUAL);
    viewer.setUseHashlookup(true);
    viewer.getTree().setHeaderVisible(true);
    viewer.getTree().setLinesVisible(true);
    viewer.setContentProvider(new TreeContentProvider(tracker));

    TreeViewerColumn nameCol = new TreeViewerColumn(viewer, SWT.NONE);
    nameCol.getColumn().setText("Name");
    nameCol.setLabelProvider(
        new ColumnLabelProvider() {
          @Override
          public String getText(Object element) {
            return name(element);
          }

          @Override
          public Image getImage(Object element) {
            return icon(element);
          }
        });

    TreeViewerColumn detailCol = new TreeViewerColumn(viewer, SWT.NONE);
    detailCol.getColumn().setText("Details");
    detailCol.setLabelProvider(
        new ColumnLabelProvider() {
          @Override
          public String getText(Object element) {
            return detail(element);
          }
        });

    layout.setColumnData(nameCol.getColumn(), new ColumnWeightData(2, 140, true));
    layout.setColumnData(detailCol.getColumn(), new ColumnWeightData(3, 220, true));

    // T-179 AC4: expand-to-poll - the terminal inventory loads the first time a
    // session row expands (one server-wide GET /api/shell) and never on a timer
    viewer.addTreeListener(
        new org.eclipse.jface.viewers.ITreeViewerListener() {
          @Override
          public void treeExpanded(org.eclipse.jface.viewers.TreeExpansionEvent event) {
            if (event.getElement() instanceof Session session) {
              maybeLoadTerminals(session);
            }
          }

          @Override
          public void treeCollapsed(org.eclipse.jface.viewers.TreeExpansionEvent event) {
            // nothing to do
          }
        });

    // double-click: a question row -> the asking session's live output; a
    // terminal row -> its Eclipse console (T-179 AC3: click-through only, no
    // output rendered in the browser); a session nested under its agent ->
    // live output (SessionDetailsView, auto-refreshing); a session in the
    // Sessions category -> resume it in a chat window (unchanged)
    viewer.addDoubleClickListener(
        e -> {
          Object selection = e.getSelection();
          Object first =
              (selection instanceof org.eclipse.jface.viewers.IStructuredSelection structured)
                  ? structured.getFirstElement()
                  : null;
          if (first instanceof PendingQuestions.Row question && question.sessionId() != null) {
            // U-096: the question leads to the session that waits for its answer
            openSessionDetails(question.sessionId());
            return;
          }
          if (first instanceof com.opencode.ide.ui.model.SessionTerminals.Row terminalRow
              && terminalRow.shellId() != null) {
            // T-179 AC3: a terminal opens its Eclipse console, never a transcript here
            openTerminalInConsole(terminalRow);
            return;
          }
          if (!selectedTarget().openSession()) {
            return;
          }
          if (first instanceof AgentSessionNode nested && nested.session().id() != null) {
            openSessionDetails(nested.session().id());
          } else if (first instanceof Session s && s.id() != null) {
            openChatForSession(s.id());
          }
        });

    // the project/VCS header follows the selected connection (primary as the fallback)
    viewer.addSelectionChangedListener(
        event -> {
          ServerNode node = selectedOwner();
          if (node != selectedServer) {
            selectedServer = node;
            updateProjectHeader();
          }
        });

    createContextMenu();
    contributeActions();
    registerConnectionsListener();
    registerQuestionsFeed();
    refresh();
  }

  /**
   * U-096: the collected agent questions - the shared registry is fed from the SSE stream (one
   * install for every consuming surface, idempotent) and its changes trigger the same coalesced
   * refresh as tracker changes: a subagent's question decorates its parent session's row and opens
   * the Questions category the moment it is asked, and clears everywhere when answered.
   */
  private void registerQuestionsFeed() {
    PendingQuestionsFeed.install();
    if (questionsListener == null) {
      questionsListener = this::onQuestionsChanged;
      PendingQuestions.getDefault().addListener(questionsListener);
    }
  }

  /** Called on the SSE thread when the questions registry changes; hop to the UI thread. */
  private void onQuestionsChanged() {
    Display display = Display.getDefault();
    if (display != null && !display.isDisposed()) {
      display.asyncExec(
          () -> {
            if (viewer != null && !viewer.getControl().isDisposed()) {
              scheduleRefresh();
            }
          });
    }
  }

  private void createContextMenu() {
    // context menu on session rows (Sessions category and agent-nested):
    // live output (agent-nested double-click) + the session details view
    org.eclipse.jface.action.MenuManager menu = new org.eclipse.jface.action.MenuManager();
    org.eclipse.jface.action.Action liveOutput =
        new org.eclipse.jface.action.Action("Live output") {
          @Override
          public void run() {
            Session s = selectedSession();
            if (s != null && s.id() != null) {
              openSessionDetails(s.id());
            }
          }
        };
    liveOutput.setToolTipText(
        "Open the live transcript view (auto-refreshes while the agent runs)");
    menu.add(liveOutput);
    org.eclipse.jface.action.Action details =
        new org.eclipse.jface.action.Action("Session details") {
          @Override
          public void run() {
            Session s = selectedSession();
            if (s != null && s.id() != null) {
              openSessionDetails(s.id());
            }
          }
        };
    details.setToolTipText("Open the transcript view (messages, parts, tools, tokens)");
    menu.add(details);
    org.eclipse.jface.action.Action openInChat =
        new org.eclipse.jface.action.Action("Open in Chat") {
          @Override
          public void run() {
            Session s = selectedSession();
            if (s != null && s.id() != null) {
              openChatForSession(s.id());
            }
          }
        };
    openInChat.setToolTipText("Resume this session in a chat window");
    menu.add(openInChat);
    // U-096: answer a selected Questions row inline - the standard reply
    // route (once/always/reject), so the question clears on every surface
    Action answerOnce =
        new Action("Allow once") {
          @Override
          public void run() {
            answerSelectedQuestion("once", false);
          }
        };
    answerOnce.setToolTipText("Answer the selected question: allow this once");
    menu.add(answerOnce);
    Action answerAlways =
        new Action("Allow always") {
          @Override
          public void run() {
            answerSelectedQuestion("always", true);
          }
        };
    answerAlways.setToolTipText("Answer the selected question: allow and remember the rule");
    menu.add(answerAlways);
    Action answerReject =
        new Action("Reject") {
          @Override
          public void run() {
            answerSelectedQuestion("reject", false);
          }
        };
    answerReject.setToolTipText("Answer the selected question: reject");
    menu.add(answerReject);
    org.eclipse.jface.action.Action steer =
        new org.eclipse.jface.action.Action("Steer\u2026") {
          @Override
          public void run() {
            Session s = selectedSession();
            if (s != null && s.id() != null) {
              steerSessionDialog(s.id());
            }
          }
        };
    steer.setToolTipText(
        "U-092: inject a message into this session's RUNNING turn (delivery=steer, no interrupt)");
    menu.add(steer);
    org.eclipse.jface.action.Action copySessionId =
        new org.eclipse.jface.action.Action("Copy session id") {
          @Override
          public void run() {
            Session s = selectedSession();
            if (s != null && s.id() != null) {
              copyToClipboard(s.id());
            }
          }
        };
    menu.add(copySessionId);
    Action abort =
        new Action("Abort session") {
          @Override
          public void run() {
            changeSession(false);
          }
        };
    Action delete =
        new Action("Delete session...") {
          @Override
          public void run() {
            changeSession(true);
          }
        };
    menu.add(abort);
    menu.add(delete);
    menu.add(new org.eclipse.jface.action.Separator());
    org.eclipse.jface.action.Action agentDetails =
        new org.eclipse.jface.action.Action("Show agent details\u2026") {
          @Override
          public void run() {
            Agent a = selectedAgent();
            if (a != null) {
              showAgentDetails(a);
            }
          }
        };
    agentDetails.setToolTipText("Description, tools and model of this agent definition");
    menu.add(agentDetails);
    Action newWithAgent =
        new Action("New session with this agent") {
          @Override
          public void run() {
            Agent agent = selectedAgent();
            if (selectedTarget().newAgentSession()) {
              openChatParameter("agentId", agent.id()); // v2 wants the id, not the display name
            }
          }
        };
    menu.add(newWithAgent);
    // server-level, view-only (tier-0): lists the MCP servers already
    // loaded with the owning node — no IO, no confirmation
    org.eclipse.jface.action.Action pluginsList =
        new org.eclipse.jface.action.Action("Plugins\u2026") {
          @Override
          public void run() {
            showPlugins();
          }
        };
    pluginsList.setToolTipText(
        "The plugins installed for this opencode server (v2 GET /api/plugin)");
    org.eclipse.jface.action.Action pluginsCheck =
        new org.eclipse.jface.action.Action("Check plugin updates") {
          @Override
          public void run() {
            checkPlugins();
          }
        };
    pluginsCheck.setToolTipText("Check installed plugins for updates (v2 POST /api/plugin/check)");
    org.eclipse.jface.action.Action pluginsUpdate =
        new org.eclipse.jface.action.Action("Update plugins") {
          @Override
          public void run() {
            updatePlugins();
          }
        };
    pluginsUpdate.setToolTipText("Update every installed plugin (v2 POST /api/plugin/update)");
    menu.add(pluginsList);
    menu.add(pluginsCheck);
    menu.add(pluginsUpdate);
    org.eclipse.jface.action.Action mcpServers =
        new org.eclipse.jface.action.Action("MCP servers\u2026") {
          @Override
          public void run() {
            showMcpDetails();
          }
        };
    mcpServers.setToolTipText("The MCP servers registered with this opencode server");
    menu.add(new org.eclipse.jface.action.Separator());
    menu.add(mcpServers);
    org.eclipse.jface.action.Action mcpManage =
        new org.eclipse.jface.action.Action("Manage MCP servers\u2026") {
          @Override
          public void run() {
            showMcpManager();
          }
        };
    mcpManage.setToolTipText(
        "Connect, disconnect or remove this server's MCP servers (v2 experimental.mcp)");
    menu.add(mcpManage);
    // U-046 slice 2 + U-048: remembered allow/deny rules (user-global)
    // and the integrations catalog with its connect flows - server-level
    // surfaces like the plugins/MCP entries above
    org.eclipse.jface.action.Action savedPermissions =
        new org.eclipse.jface.action.Action("Saved permissions\u2026") {
          @Override
          public void run() {
            showSavedPermissions();
          }
        };
    savedPermissions.setToolTipText(
        "The remembered allow/deny permission rules (v2 GET /api/permission/saved)");
    menu.add(savedPermissions);
    org.eclipse.jface.action.Action integrations =
        new org.eclipse.jface.action.Action("Integrations\u2026") {
          @Override
          public void run() {
            showIntegrations();
          }
        };
    integrations.setToolTipText(
        "Connect this server's auth-method integrations (v2 /api/integration - key, command and"
            + " OAuth flows)");
    menu.add(integrations);
    // T-288: the stored credentials' label management (rename/activate/remove) -
    // the management counterpart of the integrations connect surface above
    org.eclipse.jface.action.Action credentials =
        new org.eclipse.jface.action.Action("Credentials\u2026") {
          @Override
          public void run() {
            showCredentials();
          }
        };
    credentials.setToolTipText(
        "Rename, activate or remove this server's stored credentials (v2 /api/credential)");
    menu.add(credentials);
    // T-287: reload the service's configuration (v2 POST /api/location/reload) - the
    // config-scoped counterpart of the toolbar's Reconnect (transport only): the long-lived
    // shared service re-reads edited config files HERE. Destructive-adjacent (pending
    // permissions/forms are cancelled), so it confirms before acting.
    org.eclipse.jface.action.Action reloadConfiguration =
        new org.eclipse.jface.action.Action("Reload configuration\u2026") {
          @Override
          public void run() {
            reloadLocationConfiguration();
          }
        };
    reloadConfiguration.setToolTipText(
        "Make this server re-read its configuration files (v2 POST /api/location/reload)");
    menu.add(reloadConfiguration);
    viewer.getControl().setMenu(menu.createContextMenu(viewer.getControl()));
    menu.addMenuListener(
        manager -> {
          ServerSelection target = selectedTarget();
          liveOutput.setEnabled(target.openSession());
          details.setEnabled(target.openSession());
          openInChat.setEnabled(target.openSession());
          boolean questionSelected = selectedQuestion() != null;
          answerOnce.setEnabled(questionSelected);
          answerAlways.setEnabled(questionSelected);
          answerReject.setEnabled(questionSelected);
          copySessionId.setEnabled(target.copySessionId());
          abort.setEnabled(target.abortSession());
          delete.setEnabled(target.deleteSession());
          agentDetails.setEnabled(target.agentDetails());
          newWithAgent.setEnabled(target.newAgentSession());
          mcpServers.setEnabled(target.mcpDetails());
          pluginsList.setEnabled(target.mcpDetails());
          pluginsCheck.setEnabled(target.mcpDetails());
          pluginsUpdate.setEnabled(target.mcpDetails());
          mcpManage.setEnabled(target.mcpDetails());
          savedPermissions.setEnabled(target.mcpDetails());
          integrations.setEnabled(target.mcpDetails());
          reloadConfiguration.setEnabled(target.mcpDetails());
        });
    getSite().registerContextMenu(menu, viewer);
  }

  /**
   * The currently selected session element, or {@code null}. Recognizes both tree positions of a
   * session: the raw {@link Session} rows of the Sessions category and the {@link AgentSessionNode}
   * rows nested under an agent.
   */
  private Session selectedSession() {
    if (viewer.getStructuredSelection().size() != 1) {
      return null;
    }
    Object selection = viewer.getStructuredSelection();
    Object first =
        (selection instanceof org.eclipse.jface.viewers.IStructuredSelection structured)
            ? structured.getFirstElement()
            : null;
    if (first instanceof AgentSessionNode nested) {
      return nested.session();
    }
    return first instanceof Session s ? s : null;
  }

  /** The currently selected Questions row, or {@code null}. */
  private PendingQuestions.Row selectedQuestion() {
    if (viewer.getStructuredSelection().size() != 1) {
      return null;
    }
    Object first = viewer.getStructuredSelection().getFirstElement();
    return first instanceof PendingQuestions.Row question ? question : null;
  }

  /**
   * U-096: answers the selected question off the UI thread (the reply POST may block on server
   * spawn) through the standard reply route; on success the registry drops it immediately ({@code
   * replied} confirms), on failure it stays pending and retryable. The outcome lands on the
   * workbench status line.
   */
  private void answerSelectedQuestion(String decision, boolean remember) {
    PendingQuestions.Row question = selectedQuestion();
    if (question == null || question.sessionId() == null || question.permissionId() == null) {
      return;
    }
    String sessionId = question.sessionId();
    String permissionId = question.permissionId();
    com.opencode.ide.client.WorkerPools.submit(
        "opencode-question-answer",
        () -> {
          String message;
          try {
            boolean accepted =
                OpencodeConnection.getInstance()
                    .getClient()
                    .respondToPermission(sessionId, permissionId, decision, remember);
            if (accepted) {
              PendingQuestions.getDefault().markAnswered(permissionId);
              message = "answered '" + decision + "'";
            } else {
              message = "answer not accepted";
            }
          } catch (Exception e) {
            message = "answer failed: " + e.getMessage();
          }
          String note = message;
          Display display = Display.getDefault();
          if (display != null && !display.isDisposed()) {
            display.asyncExec(
                () -> {
                  if (viewer != null && !viewer.getControl().isDisposed()) {
                    org.eclipse.jface.action.IStatusLineManager statusLine =
                        getViewSite().getActionBars().getStatusLineManager();
                    if (statusLine != null) {
                      statusLine.setMessage(note);
                    }
                    scheduleRefresh();
                  }
                });
          }
        });
  }

  /** Resolve the selected tree path, not a possibly equal row on another server. */
  private ServerNode selectedOwner() {
    if (!(viewer.getSelection() instanceof org.eclipse.jface.viewers.ITreeSelection selection)) {
      return null;
    }
    var paths = selection.getPaths();
    return paths.length == 1 && paths[0].getFirstSegment() instanceof ServerNode node ? node : null;
  }

  private ServerSelection selectedTarget() {
    ServerNode owner = selectedOwner();
    Session session = selectedSession();
    return owner == null
        ? ServerSelection.EMPTY
        : new ServerSelection(
            owner.client,
            owner.primary,
            session,
            selectedAgent(),
            session != null && ServerLabels.isBusy(owner.statuses, session));
  }

  private void changeSession(boolean delete) {
    ServerSelection target = selectedTarget();
    Session session = target.session();
    ServerNode owner = selectedOwner();
    if (delete ? !target.deleteSession() : !target.abortSession()) {
      return;
    }
    String operation = delete ? "Delete" : "Abort";
    if (!org.eclipse.jface.dialogs.MessageDialog.openConfirm(
        getSite().getShell(),
        operation + " session",
        operation
            + " "
            + session.id()
            + " on "
            + owner.label
            + "?"
            + (delete ? "\nThis removes the session and its stored messages." : ""))) {
      return;
    }
    ViewLoadSupport.load(
        operation + " opencode session",
        () -> {
          target.changeSession(delete);
          return session.id();
        },
        ignored -> {
          if (viewer != null && !viewer.getControl().isDisposed()) {
            refresh();
          }
        },
        error -> {
          if (viewer != null && !viewer.getControl().isDisposed()) {
            org.eclipse.jface.dialogs.MessageDialog.openError(
                getSite().getShell(), operation + " failed", ViewLoadSupport.message(error));
          }
        });
  }

  /** The selected agent definition row (Agents category), or {@code null}. */
  private Agent selectedAgent() {
    if (viewer.getStructuredSelection().size() != 1) {
      return null;
    }
    Object selection = viewer.getStructuredSelection();
    Object first =
        (selection instanceof org.eclipse.jface.viewers.IStructuredSelection structured)
            ? structured.getFirstElement()
            : null;
    return first instanceof Agent agent ? agent : null;
  }

  /**
   * Read-only MCP details dialog (Batch C): the MCP servers registered with the selected opencode
   * server, taken from the owning node's already-loaded list (refresh populated it) — tier-0
   * view-only, so no confirmation and no background load.
   */
  private void showMcpDetails() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    org.eclipse.jface.dialogs.MessageDialog.openInformation(
        getSite().getShell(),
        "MCP servers",
        McpServerRows.dialogText(owner.label, owner.mcpServers));
  }

  /** Wave A (2026-09-25): the installed plugins (v2 GET /api/plugin), read-only. */
  private void showPlugins() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    showDocument("Plugins", ServiceText.plugins(safePlugins(owner.client)));
  }

  /** Wave A: check installed plugins for updates (v2 POST /api/plugin/check). */
  private void checkPlugins() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    try {
      showDocument("Plugin updates", ServiceText.list(owner.client.checkPlugins()));
    } catch (Exception e) {
      showDocument("Plugin updates", "(check failed: " + e.getMessage() + ")");
    }
  }

  /** Wave A: update every installed plugin (v2 POST /api/plugin/update). */
  private void updatePlugins() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    java.util.List<String> targets = new java.util.ArrayList<>();
    for (java.util.Map<String, Object> info : safePlugins(owner.client)) {
      Object id = info.get("id");
      if (id != null) {
        targets.add(String.valueOf(id));
      }
    }
    if (targets.isEmpty()) {
      showDocument("Plugin updates", "(no plugins installed)");
      return;
    }
    try {
      showDocument("Plugin updates", ServiceText.list(owner.client.updatePlugins(targets)));
    } catch (Exception e) {
      showDocument("Plugin updates", "(update failed: " + e.getMessage() + ")");
    }
  }

  private static java.util.List<java.util.Map<String, Object>> safePlugins(OpencodeClient client) {
    try {
      java.util.List<java.util.Map<String, Object>> plugins = client.listPlugins();
      return plugins == null ? java.util.List.of() : plugins;
    } catch (Exception e) {
      return java.util.List.of();
    }
  }

  /** Read-only document dialog shared by the plugin and document surfaces. */
  private void showDocument(String title, String text) {
    new com.opencode.ide.ui.session.TextDialog(getSite().getShell(), title, text).open();
  }

  /** Wave A: manage this server's MCP servers (connect/disconnect/remove). */
  private void showMcpManager() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    new McpServersDialog(getSite().getShell(), owner.client, owner.mcpServers, owner.mcpDirectory)
        .open();
  }

  /**
   * U-046 slice 2: the remembered allow/deny rules (user-global, so the owning server only decides
   * WHICH connection to ask). The dialog loads and mutates through {@link ViewLoadSupport}.
   */
  private void showSavedPermissions() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    new SavedPermissionsDialog(getSite().getShell(), owner.client).open();
  }

  /**
   * U-048: the integrations dialog with the real connect flows (command, key and OAuth — per
   * integration and method, each attempt polled, completable and abortable; every failure a notice,
   * nothing fakes success). Unscoped on purpose: auth methods are user-global on the shared
   * service; load failures degrade to the dialog's feedback line, never an error popup.
   */
  private void showIntegrations() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    new IntegrationsDialog(getSite().getShell(), owner.client, owner.label).open();
  }

  /**
   * T-288: the stored credentials' label management (rename/activate/remove). Scoped like the
   * integrations dialog above: the owning server only decides WHICH connection to ask; load and
   * write failures degrade to the dialog's feedback line, never an error popup.
   */
  private void showCredentials() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    new CredentialsDialog(getSite().getShell(), owner.client).open();
  }

  /**
   * T-287: reload the service's configuration (v2 POST /api/location/reload) and report the
   * reloaded location (v2 GET /api/location) — the config-scoped counterpart of {@link
   * #reconnect()}, which only recycles the transport. The openapi semantics are destructive
   * adjacent (every loaded location is shut down and rebuilt; pending permission requests and forms
   * are cancelled), so the action confirms before acting. The reload runs through {@link
   * ViewLoadSupport} like every action's IO; a failed reload is an error dialog, and a reload whose
   * follow-up location read failed still reports honestly (the outcome line stands, the read
   * failure is named).
   */
  private void reloadLocationConfiguration() {
    ServerNode owner = selectedOwner();
    if (owner == null || owner.client == null) {
      return;
    }
    OpencodeClient client = owner.client;
    if (!org.eclipse.jface.dialogs.MessageDialog.openConfirm(
        getSite().getShell(), "Reload configuration", LocationReload.confirmText())) {
      return;
    }
    ViewLoadSupport.load(
        "Reloading configuration",
        () -> {
          client.reloadLocation();
          try {
            return LocationReload.of(client.getLocation());
          } catch (Exception e) {
            return LocationReload.unreadable(e.getMessage());
          }
        },
        info -> {
          if (viewer != null && !viewer.getControl().isDisposed()) {
            showDocument("Reload configuration", info.dialogText());
            refresh();
          }
        },
        error -> {
          if (viewer != null && !viewer.getControl().isDisposed()) {
            org.eclipse.jface.dialogs.MessageDialog.openError(
                getSite().getShell(),
                "Reload failed",
                "The configuration reload did not complete: " + ViewLoadSupport.message(error));
          }
        });
  }

  /** Read-only agent definition dialog: mode, description, model. */
  private void showAgentDetails(Agent agent) {
    StringBuilder sb = new StringBuilder();
    sb.append(agent.name() == null || agent.name().isBlank() ? "(unnamed)" : agent.name());
    if (agent.mode() != null) {
      sb.append("  \u2022  mode: ").append(agent.mode());
    }
    sb.append(agent.isNative() ? "  \u2022  built-in" : "  \u2022  user-defined");
    if (agent.description() != null && !agent.description().isBlank()) {
      sb.append("\n\n").append(agent.description().strip());
    }
    String model = agentModelLabel(agent.model());
    if (model != null) {
      sb.append("\n\nmodel: ").append(model);
    } else {
      sb.append("\n\nmodel: (server default)");
    }
    // TODO(v2): no tools line — v2's Agent.Info moved the per-tool toggles
    // into `request`, which the client deliberately does not model. What v2
    // does expose here is `permissions`; rendering those is a UI decision,
    // not a mechanical port, so the line is dropped rather than guessed.
    org.eclipse.jface.dialogs.MessageDialog.openInformation(
        getSite().getShell(), "Agent " + (agent.name() == null ? "" : agent.name()), sb.toString());
  }

  /** provider/model id (+ variant) or null when the agent uses the server default. */
  private static String agentModelLabel(Agent.ModelRef model) {
    if (model == null) {
      return null;
    }
    // v2 renamed Agent.ModelRef#modelID to #id
    String id = model.id() == null || model.id().isBlank() ? "?" : model.id();
    String label =
        model.providerID() == null || model.providerID().isBlank()
            ? id
            : model.providerID() + "/" + id;
    return model.variant() == null || model.variant().isBlank()
        ? label
        : label + " (" + model.variant() + ")";
  }

  /** Copies text to the clipboard (UI thread — the context menu). */
  private void copyToClipboard(String text) {
    if (text == null || text.isBlank() || viewer == null || viewer.getControl().isDisposed()) {
      return;
    }
    org.eclipse.swt.dnd.Clipboard clipboard =
        new org.eclipse.swt.dnd.Clipboard(viewer.getControl().getDisplay());
    try {
      clipboard.setContents(
          new Object[] {text},
          new org.eclipse.swt.dnd.Transfer[] {org.eclipse.swt.dnd.TextTransfer.getInstance()});
    } finally {
      clipboard.dispose();
    }
  }

  /** Opens the session details view for one session (secondary id = session id). */
  // ---------- T-179: server-browser terminal inventory (lazy, event-refreshed) ----------

  /** The owning server node holding this terminal row in its lazy cache, or {@code null}. */
  private static ServerNode terminalOwner(
      List<ServerNode> roots, com.opencode.ide.ui.model.SessionTerminals.Row row) {
    for (ServerNode node : roots) {
      for (List<com.opencode.ide.ui.model.SessionTerminals.Row> rows : node.terminals.values()) {
        if (rows.contains(row)) {
          return node;
        }
      }
    }
    return null;
  }

  /**
   * Expand-to-poll (T-179 AC4): the first expansion of a session row fetches the server's shell
   * tasks ONCE (one GET /api/shell for every session of that server); later expansions are no-ops
   * and a failed fetch clears the flag so the next expand retries. No timers, no loops.
   */
  private void maybeLoadTerminals(Session session) {
    ServerNode owner = ownerOf(session);
    if (owner == null || owner.client == null || owner.terminalsLoaded) {
      return;
    }
    owner.terminalsLoaded = true;
    reloadTerminals(owner, session);
  }

  /** Re-fetches for every node whose inventory is live (a session.shell.* event just arrived). */
  private void refreshLoadedTerminals() {
    for (ServerNode node : roots) {
      if (node.client != null && node.terminalsLoaded) {
        reloadTerminals(node, null);
      }
    }
  }

  private void reloadTerminals(ServerNode owner, Session focus) {
    final OpencodeClient client = owner.client;
    com.opencode.ide.ui.internal.ViewLoadSupport.load(
        "Loading terminals",
        () -> com.opencode.ide.ui.model.SessionTerminals.load(client),
        rows -> {
          owner.terminals.clear();
          owner.terminals.putAll(rows);
          if (focus != null && viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh(focus);
          } else {
            scheduleRefresh();
          }
        },
        t -> owner.terminalsLoaded = false); // failed: the next expand retries
  }

  /**
   * T-179 AC3: a terminal row opens its shell task in the standard Eclipse console ({@link
   * com.opencode.ide.ui.console.ShellTasksConsole}, the U-041 seam) - output never renders inside
   * the browser.
   */
  private void openTerminalInConsole(com.opencode.ide.ui.model.SessionTerminals.Row row) {
    ServerNode owner = terminalOwner(roots, row);
    if (owner == null || owner.client == null) {
      setContentDescription("Terminal " + row.shellId() + " is not reachable on this server");
      return;
    }
    final OpencodeClient client = owner.client;
    com.opencode.ide.ui.internal.ViewLoadSupport.load(
        "Loading terminal output",
        () -> client.shellTaskOutput(row.shellId()),
        output ->
            com.opencode.ide.ui.console.ShellTasksConsole.open(
                row.shellId(), row.command(), output == null ? "" : output),
        t -> setContentDescription("Terminal output failed: " + t.getMessage()));
  }

  private void openSessionDetails(String sessionId) {
    if (!selectedTarget().openSession()) {
      return;
    }
    try {
      org.eclipse.ui.IWorkbenchPage page = getSite().getPage();
      // T-009 follow-up: focus-first across BOTH variants (plain and
      // the ~live auto-refresh one) - opening a live-watched session
      // here must focus the existing view, never duplicate it.
      // showView on an
      // existing primary+secondary pair activates it.
      String plain = com.opencode.ide.core.context.SessionViewIds.secondaryId(sessionId);
      String live = com.opencode.ide.core.context.SessionViewIds.secondaryId(sessionId, true);
      String target =
          page.findViewReference(
                      com.opencode.ide.core.context.SessionViewIds.SESSION_DETAILS_VIEW_ID, live)
                  != null
              ? live
              : plain;
      page.showView(
          com.opencode.ide.core.context.SessionViewIds.SESSION_DETAILS_VIEW_ID,
          target,
          org.eclipse.ui.IWorkbenchPage.VIEW_ACTIVATE);
    } catch (org.eclipse.ui.PartInitException e) {
      UiActivator.getDefault()
          .getLog()
          .log(
              new org.eclipse.core.runtime.Status(
                  org.eclipse.core.runtime.Status.ERROR,
                  UiActivator.PLUGIN_ID,
                  "Failed to open session details for " + sessionId,
                  e));
    }
  }

  /**
   * Toolbar icon descriptor from the shared action-icon set vendored in {@code
   * com.opencode.ide.core} ({@code generate-action-icons.py}, original artwork). Text-only toolbar
   * actions render as flat labels with no button affordance (user feedback 2026-09-16), so every
   * toolbar action gets an icon.
   */
  private static org.eclipse.jface.resource.ImageDescriptor icon(String name) {
    return org.eclipse.ui.plugin.AbstractUIPlugin.imageDescriptorFromPlugin(
        "com.opencode.ide.core", "icons/actions/" + name + ".png");
  }

  private void contributeActions() {
    refreshAction =
        new Action("Refresh") {
          @Override
          public void run() {
            refresh();
          }
        };
    refreshAction.setToolTipText("Refresh servers, agents and sessions");
    refreshAction.setImageDescriptor(icon("refresh"));
    reconnectAction =
        new Action("Reconnect") {
          @Override
          public void run() {
            reconnect();
          }
        };
    reconnectAction.setToolTipText("Drop the client/server and reconnect");
    reconnectAction.setImageDescriptor(icon("reconnect"));

    Action expandAllAction =
        new Action("Expand All") {
          @Override
          public void run() {
            if (viewer != null && !viewer.getControl().isDisposed()) {
              viewer.expandAll();
            }
          }
        };
    expandAllAction.setToolTipText("Expand all sessions (incl. subagents)");
    expandAllAction.setImageDescriptor(icon("expand-all"));
    Action collapseAllAction =
        new Action("Collapse All") {
          @Override
          public void run() {
            if (viewer != null && !viewer.getControl().isDisposed()) {
              viewer.collapseAll();
            }
          }
        };
    collapseAllAction.setToolTipText("Collapse all categories and sessions");
    collapseAllAction.setImageDescriptor(icon("collapse-all"));

    // U-066 scope toggle: REPO keeps the historical working-directory scoping;
    // MACHINE widens the Sessions list to the whole machine (capped), with each
    // row labeled by its location.directory. The choice persists.
    Action sessionScopeAction =
        new Action("Machine scope", Action.AS_CHECK_BOX) {
          @Override
          public void run() {
            SessionScope next = isChecked() ? SessionScope.MACHINE : SessionScope.REPO;
            sessionScope = next;
            SessionScopePreferences prefs = SessionScopePreferences.forPlugin();
            prefs.set(next);
            try {
              prefs.save();
            } catch (org.osgi.service.prefs.BackingStoreException e) {
              com.opencode.ide.ui.internal.UiActivator.getDefault()
                  .getLog()
                  .log(
                      new org.eclipse.core.runtime.Status(
                          org.eclipse.core.runtime.Status.ERROR,
                          com.opencode.ide.ui.internal.UiActivator.PLUGIN_ID,
                          "Could not save the session scope preference",
                          e));
            }
            refresh();
          }
        };
    sessionScopeAction.setToolTipText(
        "Sessions scope: unchecked = this repository (default), checked = every session on this"
            + " machine");
    sessionScopeAction.setChecked(sessionScope == SessionScope.MACHINE);

    IToolBarManager toolBar = getViewSite().getActionBars().getToolBarManager();
    toolBar.add(refreshAction);
    toolBar.add(reconnectAction);
    toolBar.add(expandAllAction);
    toolBar.add(collapseAllAction);
    toolBar.add(sessionScopeAction);
  }

  /**
   * Connections came and went (or a remote's liveness changed): reload on the UI thread. The
   * listener is called from arbitrary threads.
   */
  private void registerConnectionsListener() {
    if (connectionsListener != null) {
      return;
    }
    connectionsListener =
        () -> {
          Display display = Display.getDefault();
          if (display != null && !display.isDisposed()) {
            display.asyncExec(
                () -> {
                  if (viewer != null && !viewer.getControl().isDisposed()) {
                    refresh();
                  }
                });
          }
        };
    ConnectionsManager.getDefault().addListener(connectionsListener);
  }

  /**
   * Resumes the given session in a chat window (via the openChat command from the ONE seam — no
   * chat-bundle dependency).
   */
  private void openChatForSession(String sessionId) {
    if (!selectedTarget().openSession()) {
      return;
    }
    openChatParameter("sessionId", sessionId);
  }

  private void openChatParameter(String parameter, String value) {
    try {
      var commands = getViewSite().getService(org.eclipse.ui.commands.ICommandService.class);
      var command = commands.getCommand(SessionViewIds.CHAT_OPEN_COMMAND_ID);
      if (!command.isDefined()) {
        return; // chat bundle not installed
      }
      var parameterized =
          new org.eclipse.core.commands.ParameterizedCommand(
              command,
              new org.eclipse.core.commands.Parameterization[] {
                new org.eclipse.core.commands.Parameterization(
                    command.getParameter(SessionViewIds.chatCommandParameter(parameter)), value)
              });
      var handlers = getViewSite().getService(org.eclipse.ui.handlers.IHandlerService.class);
      handlers.executeCommand(parameterized, null);
    } catch (Exception e) {
      UiActivator.getDefault()
          .getLog()
          .log(
              new org.eclipse.core.runtime.Status(
                  org.eclipse.core.runtime.Status.ERROR,
                  UiActivator.PLUGIN_ID,
                  "Failed to open chat for " + parameter + " " + value,
                  e));
    }
  }

  @Override
  public void refresh() {
    setContentDescription("Loading...");
    ViewLoadSupport.load(
        "Loading opencode servers",
        () -> {
          List<ServerNode> nodes = new ArrayList<>();
          nodes.add(loadPrimaryNode());
          ConnectionsManager manager = ConnectionsManager.getDefault();
          for (ManagedConnection connection : manager.connections()) {
            if (!connection.primary()) {
              nodes.add(loadRemoteNode(manager, connection));
            }
          }
          return nodes;
        },
        this::showNodes,
        this::showError);
  }

  /** The scope the auxiliary lists were last queried with (shown in the description). */
  private volatile String lastScopeDir;

  /**
   * U-066: the Sessions scope toggle - REPO (default, byte-identical historical behavior) or
   * MACHINE (every session on this machine, labeled by its directory). Read from the persisted
   * preference at construction; written on the UI thread by the toolbar toggle.
   */
  private volatile SessionScope sessionScope = SessionScopePreferences.forPlugin().get();

  /**
   * The v1-migration banner line of the last refresh (U-046 slice 2): {@code null} = nothing to
   * show (completed, absent endpoint, or not yet answered). Delivered async by {@link
   * #updateMigrationBanner} - the content description picks it up via {@link #migrationSuffix()}.
   */
  private volatile MigrationBanner.Line migrationLine;

  /** The primary root: exactly the former single-root load (unchanged behavior). */
  private ServerNode loadPrimaryNode() throws Exception {
    OpencodeConnection connection = OpencodeConnection.getInstance();
    connection.getClient(); // ensure spawned/connected
    HealthStatus health = connection.getClient().getHealth();
    // v2 auxiliary lists resolve per location: scope them all to the
    // connection's working directory, or the shared service answers for
    // the user's home (wrong project's agents/skills/MCP servers)
    String scopeDir = connection.getWorkingDirectory();
    // A scope that is not an opencode repo is a WRONG scope: an attached
    // shared service resolves to the user home (its own cwd) and then
    // every directory-scoped list answers EMPTY (2026-09-23 live probe:
    // GET /api/mcp answers [] for the home directory but tasks/graphics
    // for the repo - the servers were alive all along). Preference
    // order: the explicit working-directory setting, then the active
    // project's repo root, then the connection's own resolution - and
    // every candidate must BE a repo (carry an opencode marker).
    String configured = connection.getConfiguredWorkingDirectory();
    java.nio.file.Path configuredRepo = repoRootOrSelf(configured);
    if (configuredRepo != null) {
      scopeDir = configuredRepo.toString();
    }
    if (repoRootOrSelf(scopeDir) == null) {
      java.nio.file.Path project = activeProjectLocation();
      if (project != null) {
        java.nio.file.Path repo = OpencodeConnection.repoRootOf(project);
        if (OpencodeConnection.isRepoMarker(repo)) {
          scopeDir = repo.toString();
        }
      }
    }
    lastScopeDir = scopeDir;
    List<Agent> agents = connection.getClient().getAgents(scopeDir);
    // v2 session state is global per user: REPO scope keeps the historical
    // scoping (the connection's working directory - otherwise every project
    // on the machine would show up here); MACHINE (U-066) widens ONLY the
    // Sessions list to the whole machine, labeled per row - the agents/skills/
    // MCP lists stay repo-scoped in both modes. BOTH scopes pass LIST_LIMIT:
    // the server's default page (50) silently truncated any project past 50
    // sessions, and the owner wants ALL sessions shown (2026-10-11).
    List<Session> sessions =
        connection
            .getClient()
            .getSessions(SessionScope.dirFor(sessionScope, scopeDir), SessionScope.LIST_LIMIT);
    Map<String, SessionStatus> statuses = connection.getClient().getSessionStatus();
    List<McpServerInfo> mcpServers = safeMcp(connection.getClient(), scopeDir);
    List<SkillInfo> skills = safeSkills(connection.getClient(), scopeDir);
    WorkingSet workingSet =
        WorkingSet.load(connection.getClient(), scopeDir); // lenient: never throws
    String mode = connection.getMode();
    String url = connection.getConnectConfig().baseUrl().toString();
    Long pid = connection.getSpawnedProcessId();
    return new ServerNode(
        true,
        "primary",
        mode,
        url,
        health.healthy(),
        health.version(),
        pid,
        connection.getClient(),
        agents == null ? Collections.emptyList() : agents,
        sessions == null ? Collections.emptyList() : sessions,
        statuses == null ? Collections.emptyMap() : statuses,
        mcpServers == null ? Collections.emptyList() : mcpServers,
        skills == null ? Collections.emptyList() : skills,
        workingSet,
        scopeDir); // the MCP actions reuse the list's scope (B-023)
  }

  /**
   * A remote root: health + agents + sessions from its own client. A failure yields an offline node
   * (tagged in the label) instead of an error - one unreachable remote must not take the view down.
   */
  private ServerNode loadRemoteNode(ConnectionsManager manager, ManagedConnection connection) {
    String url =
        connection.config() != null ? connection.config().baseUrl().toString() : connection.id();
    String label = connection.label() == null ? url : connection.label();
    try {
      OpencodeClient client = connection.client();
      HealthStatus health = client.getHealth();
      List<Agent> agents = manager.agents(connection); // cached (30s TTL / disconnect)
      List<Session> sessions = client.getSessions(null, SessionScope.LIST_LIMIT);
      Map<String, SessionStatus> statuses = client.getSessionStatus();
      List<McpServerInfo> mcpServers = safeMcp(client, null);
      List<SkillInfo> skills = safeSkills(client, null);
      WorkingSet workingSet = WorkingSet.load(client); // lenient: never throws
      return new ServerNode(
          false,
          label,
          null,
          url,
          health != null && health.healthy(),
          health == null ? null : health.version(),
          null,
          client,
          agents == null ? Collections.emptyList() : agents,
          sessions == null ? Collections.emptyList() : sessions,
          statuses == null ? Collections.emptyMap() : statuses,
          mcpServers == null ? Collections.emptyList() : mcpServers,
          skills == null ? Collections.emptyList() : skills,
          workingSet,
          null); // remote lists are unscoped, so its actions stay unscoped
    } catch (Exception e) {
      return new ServerNode(
          false,
          label,
          null,
          url,
          false,
          null,
          null,
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyMap());
    }
  }

  /**
   * The auxiliary sections (MCP servers, skills) must never take the view down: any endpoint
   * failure or shape mismatch degrades to an empty section (the client already tolerates 404/shape
   * issues; this catches transport errors too).
   */
  private static List<McpServerInfo> safeMcp(OpencodeClient client, String directory) {
    try {
      List<McpServerInfo> servers = client.getMcpServers(directory);
      return servers == null ? List.of() : servers;
    } catch (Exception e) {
      return List.of();
    }
  }

  private static List<SkillInfo> safeSkills(OpencodeClient client, String directory) {
    try {
      List<SkillInfo> skills = client.getSkills(directory);
      return skills == null ? List.of() : skills;
    } catch (Exception e) {
      return List.of();
    }
  }

  private void reconnect() {
    setContentDescription("Reconnecting...");
    ViewLoadSupport.load(
        "Reconnecting opencode",
        () -> {
          OpencodeConnection.getInstance().refresh();
          return null;
        },
        ignored -> refresh(),
        this::showError);
  }

  private void showNodes(List<ServerNode> nodes) {
    if (viewer.getControl().isDisposed()) {
      return;
    }
    roots = List.copyOf(nodes);
    current = nodes.stream().filter(n -> n.primary).findFirst().orElse(null);
    if (selectedServer != null) {
      String selectedUrl = selectedServer.url;
      selectedServer =
          nodes.stream()
              .filter(n -> java.util.Objects.equals(n.url, selectedUrl))
              .findFirst()
              .orElse(null);
    }
    // Subscribe once to live server events so the Sessions tree self-updates.
    if (eventListener == null) {
      eventListener = this::onEvent;
      OpencodeConnection.getInstance().addEventListener(eventListener);
    }
    if (trackerListener == null) {
      trackerListener = this::onTrackerChanged;
      tracker.addListener(trackerListener);
    }
    // Backstop the SSE-driven busy icons with one /session/status
    // poller per connection: remote roots have no event stream here,
    // and any connection can drop or miss events. Reconciled per poll
    // into the owning node's statuses (busy set in, stale busy out).
    updateBusyPollers(nodes);
    // Drop snippets of sessions no loaded server knows (e.g. the server
    // restarted): they could never be displayed again.
    Set<String> knownIds = new HashSet<>();
    for (ServerNode node : nodes) {
      for (Session session : node.sessions) {
        if (session.id() != null) {
          knownIds.add(session.id());
        }
      }
    }
    sessionActivity.retainAll(knownIds);
    // Pass a list as input (NEVER a tree element itself): if the input
    // equals a tree element, the TreeViewer's expansion logic can misbehave.
    viewer.setInput(roots);
    // Default: every server + categories expanded so agents and the
    // top-level sessions are visible, but the subagent children stay
    // collapsed (use Expand All to open them).
    List<Object> expanded = new ArrayList<>();
    for (ServerNode node : nodes) {
      expanded.add(node);
      expanded.add(node.agentsCategory);
      expanded.add(node.sessionsCategory);
      expanded.add(node.questionsCategory);
      expanded.add(node.filesCategory);
      expanded.add(node.workingSetCategory);
      expanded.add(node.mcpCategory);
      expanded.add(node.skillsCategory);
    }
    viewer.setExpandedElements(expanded.toArray());
    updateContentDescription();
    updateProjectHeader();
    updateMigrationBanner(nodes);
  }

  // ---------- v1 migration banner (U-046 slice 2) ----------

  /**
   * One {@code GET /experimental/migration/v1} pass per refresh across the loaded connections'
   * clients (aggregated by {@link MigrationBanner#merge}): {@code running} shows the persistent
   * info line, {@code error} the warning line, everything else nothing. Endpoint failures -
   * including the 404 of older builds without the route - read as unknown and stay hidden; they
   * never break the view.
   */
  private void updateMigrationBanner(List<ServerNode> nodes) {
    List<OpencodeClient> clients = new ArrayList<>();
    for (ServerNode node : nodes) {
      if (node.client != null && !clients.contains(node.client)) {
        clients.add(node.client);
      }
    }
    if (clients.isEmpty()) {
      migrationLine = null;
      return;
    }
    ViewLoadSupport.load(
        "Checking v1 migration status",
        () -> {
          MigrationBanner.Line banner = null;
          for (OpencodeClient client : clients) {
            try {
              MigrationStatus status = client.getV1MigrationStatus();
              banner =
                  MigrationBanner.merge(
                      banner, MigrationBanner.of(status == null ? null : status.status()));
            } catch (Exception e) {
              // absent on older builds (404) or transiently unreadable:
              // unknown stays hidden - never an error surface here
            }
          }
          return banner;
        },
        banner -> {
          migrationLine = banner;
          if (viewer != null && !viewer.getControl().isDisposed()) {
            updateContentDescription();
          }
        },
        error -> {
          migrationLine = null; // loader-side catch-all: unknown/hidden
        });
  }

  /** The migration part of the description line; empty while no banner is showing. */
  private String migrationSuffix() {
    MigrationBanner.Line line = migrationLine;
    if (line == null) {
      return "";
    }
    return line.warning() ? "  |  \u26a0 " + line.text() : "  |  " + line.text();
  }

  // ---------- live updates (driven by /event SSE via core) ----------

  /**
   * Called on the SSE thread; feeds the tracker, then hops to the UI thread to mutate the viewer's
   * model.
   */
  private void onEvent(OpencodeEvent event) {
    tracker.apply(event);
    Display display = Display.getDefault();
    if (display != null && !display.isDisposed()) {
      display.asyncExec(() -> handleEvent(event));
    }
  }

  /**
   * Called on the SSE thread when derived activity changes; hop to the UI thread for a coalesced
   * refresh.
   */
  private void onTrackerChanged() {
    Display display = Display.getDefault();
    if (display != null && !display.isDisposed()) {
      display.asyncExec(
          () -> {
            if (viewer != null && !viewer.getControl().isDisposed()) {
              scheduleRefresh();
            }
          });
    }
  }

  // ---------- live busy state (polled /session/status backstop) ----------

  /**
   * Ensures exactly one {@link SessionBusyPoller} runs per loaded connection client, and disposes
   * pollers whose client vanished (a reconnect creates a new client, so the old poller retires with
   * it). Called on the UI thread from {@link #showNodes}; results arrive on {@link
   * #onBusySessions(OpencodeClient, Set)}. Offline roots (no client) are skipped — they have
   * nothing to poll until a refresh reloads them.
   */
  private void updateBusyPollers(List<ServerNode> nodes) {
    Set<OpencodeClient> wanted = new HashSet<>();
    OpencodeClient primaryClient = null;
    for (ServerNode node : nodes) {
      if (node.client != null) {
        wanted.add(node.client);
        if (node.primary) {
          primaryClient = node.client;
        }
      }
    }
    busyPollers
        .entrySet()
        .removeIf(
            entry -> {
              if (wanted.contains(entry.getKey())) {
                return false;
              }
              entry.getValue().dispose();
              lastBusyByClient.remove(entry.getKey());
              return true;
            });
    for (OpencodeClient client : wanted) {
      boolean primary = client == primaryClient;
      busyPollers.computeIfAbsent(
          client,
          c -> {
            SessionBusyPoller poller =
                new SessionBusyPoller(
                    c, SessionBusyPoller.DEFAULT_INTERVAL_MILLIS, this::logBusyPollError);
            poller.addListener(
                busy -> {
                  onBusySessions(c, busy); // deliver the busy set first (UI freshness)
                  if (primary) {
                    reconcileQuestions(c); // U-096 floor: the primary's pending asks
                  }
                });
            poller.start();
            return poller;
          });
    }
  }

  /**
   * Transition flag for {@link #reconcileQuestions}: one WARNING per outage, not one per poll - the
   * rule {@link #logBusyPollError} already establishes for the status poll itself.
   */
  private volatile boolean questionsReconcileFailed;

  /**
   * U-096's floor: the questions registry is fed from the primary connection's SSE stream, but a
   * dropped or missed event - or an ask raised before any surface installed the feed - would stay
   * invisible forever. This periodic {@code GET /permission/request} (UNSCOPED, exactly like {@link
   * PendingQuestionsFeed}'s warm pass - the stream itself is global, so the floor must be too)
   * re-offers the service's own pending list, so the registry catches up; the list is a FLOOR,
   * never a replacement ({@link PendingQuestions#reconcile}). Carried by this view's busy poller
   * since the Background view's poll was removed (owner feedback 2026-11-19) - runs on the poller
   * thread right after a successful status poll, at the poller's 2s cadence.
   */
  private void reconcileQuestions(OpencodeClient client) {
    try {
      PendingQuestions.getDefault().reconcile(client.listPermissionRequests());
      questionsReconcileFailed = false;
    } catch (OpencodeException | RuntimeException e) {
      // one WARNING per outage (transition only): a failing endpoint at the
      // poller's cadence must not flood the error log (logBusyPollError's rule)
      if (!questionsReconcileFailed) {
        questionsReconcileFailed = true;
        logQuestionsReconcileFailure(e);
      }
    }
  }

  /**
   * Logs one reconcile failure. WARNING, not ERROR, and only on the transition into failure - the
   * next successful pass clears the flag, so a recovered server logs nothing.
   */
  private void logQuestionsReconcileFailure(Exception error) {
    UiActivator activator = UiActivator.getDefault();
    if (activator != null) {
      activator
          .getLog()
          .log(
              new Status(
                  Status.WARNING,
                  UiActivator.PLUGIN_ID,
                  "Reconciling pending questions from /permission/request failed; "
                      + "the registry stays on the streamed truth until it recovers",
                  error));
    }
  }

  /**
   * One poller's fresh busy set (poller thread): reconcile it into every node sharing that client —
   * the same UI-thread hop the SSE listeners use — and coalesce a viewer refresh when anything
   * actually changed (unchanged polls stay silent, so the tree never flickers at the poll rhythm).
   * Sessions that left the busy set also lose their streamed snippet (see {@link
   * #clearFinishedActivity}).
   */
  private void onBusySessions(OpencodeClient client, Set<String> busy) {
    Display display = Display.getDefault();
    if (display == null || display.isDisposed()) {
      return;
    }
    display.asyncExec(
        () -> {
          if (viewer == null || viewer.getControl().isDisposed()) {
            return;
          }
          boolean changed = false;
          for (ServerNode node : roots) {
            if (node.client == client && SessionBusyPoller.mergeInto(node.statuses, busy)) {
              changed = true;
            }
          }
          if (clearFinishedActivity(client, busy)) {
            changed = true;
          }
          if (changed) {
            scheduleRefresh();
          }
        });
  }

  /**
   * A poll's busy set names sessions that stopped working since the previous poll (present then,
   * absent now — absent means idle since opencode 1.18.23): drop their streamed snippets so the row
   * stops showing text the moment the work ended, even when the SSE idle and completion events were
   * both missed. Called on the UI thread from {@link #onBusySessions}.
   *
   * @return whether any snippet was dropped (drives the refresh)
   */
  private boolean clearFinishedActivity(OpencodeClient client, Set<String> busy) {
    Set<String> current = busy == null ? Set.of() : busy;
    Set<String> previous = lastBusyByClient.put(client, Set.copyOf(current));
    if (previous == null) {
      return false; // first poll for this client: nothing to compare against
    }
    boolean changed = false;
    for (String id : previous) {
      if (!current.contains(id) && sessionActivity.snippet(id) != null) {
        sessionActivity.clear(id);
        changed = true;
      }
    }
    return changed;
  }

  /**
   * Logs one poll failure. WARNING, not ERROR: transient by construction — the poller reports only
   * the transition into failure and keeps polling, so an unreachable server cannot flood the error
   * log while the view stays open.
   */
  private void logBusyPollError(Exception error) {
    UiActivator activator = UiActivator.getDefault();
    if (activator != null) {
      activator
          .getLog()
          .log(
              new Status(
                  Status.WARNING,
                  UiActivator.PLUGIN_ID,
                  "Polling /session/status failed; busy icons may go stale until it recovers",
                  error));
    }
  }

  private void handleEvent(OpencodeEvent event) {
    ServerNode node = current;
    if (node == null || event == null || event.type() == null) {
      return;
    }
    switch (event.type()) {
      case "session.created", "session.renamed", "session.moved" -> {
        // v2 lifecycle events carry only ids/titles, not the full Session
        // object v1 nested under "info" - reload the node instead of
        // reconstructing a half-populated session.
        scheduleReload();
      }
      case "session.deleted" -> {
        String sid = sessionIdOf(event);
        if (sid != null) {
          node.sessions.removeIf(x -> sid.equals(x.id()));
          node.statuses.remove(sid);
          node.activity.remove(sid);
          sessionActivity.clear(sid);
          scheduleRefresh();
        }
      }
      case "session.status" -> {
        String sid = event.string("sessionID");
        String statusType = extractStatusType(event);
        if (sid != null) {
          if (statusType != null) {
            node.statuses.put(sid, new SessionStatus(statusType));
          }
          if (!"busy".equalsIgnoreCase(statusType) && !"retry".equalsIgnoreCase(statusType)) {
            node.activity.remove(sid); // idle -> stop showing thinking/running
            sessionActivity.clear(sid); // ...and the streamed snippet
          }
          scheduleRefresh();
        }
      }
      case "session.idle" -> {
        String sid = event.string("sessionID");
        if (sid != null) {
          node.statuses.put(sid, new SessionStatus("idle"));
          node.activity.remove(sid);
          sessionActivity.clear(sid);
          scheduleRefresh();
        }
      }
      case "session.execution.succeeded",
          "session.execution.failed",
          "session.execution.interrupted" -> {
        // defense in depth: the turn is over, even if session.idle was missed
        // (v1 read the same signal off a completed "message.updated")
        String sid = event.string("sessionID");
        if (sid != null) {
          node.statuses.put(sid, new SessionStatus("idle"));
          node.activity.remove(sid);
          sessionActivity.clear(sid);
          scheduleRefresh();
        }
      }
      case "session.shell.started", "session.shell.ended" -> {
        // T-179 AC4: the terminal inventory updates from the events already
        // flowing through the SSE stream - no polling loop
        refreshLoadedTerminals();
        scheduleRefresh();
      }
      case "session.text.started",
          "session.reasoning.started",
          "session.tool.called",
          "session.tool.input.started",
          "session.tool.progress" -> {
        String sid = event.string("sessionID");
        String label = ServerLabels.activityLabel(event.type());
        if (sid != null && label != null) {
          node.activity.put(sid, label);
          scheduleRefresh();
        }
      }
      case "session.text.delta", "session.reasoning.delta" -> {
        // live "what is it doing": fold the streamed delta into the
        // session's snippet (throttled ~2/s per session inside
        // SessionActivity); a published change schedules the
        // already-coalesced refresh, everything else stays silent.
        // Subagents stream their own sessionID and are covered by
        // the same path.
        String field = "session.reasoning.delta".equals(event.type()) ? "reasoning" : "text";
        if (sessionActivity.onDelta(event.string("sessionID"), field, event.string("delta"))) {
          scheduleRefresh();
        }
      }
      default -> {
        // other event types ignored for now
      }
    }
  }

  /** The session id of a v2 session event (flat {@code sessionID}). */
  private static String sessionIdOf(OpencodeEvent event) {
    return event.string("sessionID");
  }

  /** Reads the status label from a session event. */
  private static String extractStatusType(OpencodeEvent event) {
    String flat = event.string("status");
    return flat != null ? flat : event.at("status.type");
  }

  // activity label mapping lives in ServerLabels (pure, tested)

  /**
   * Coalesce session-lifecycle events into one full reload (~2s). v2's {@code session.created}
   * carries ids only, so the node has to be refetched rather than patched in place.
   */
  private void scheduleReload() {
    if (viewer == null || viewer.getControl().isDisposed() || reloadPending) {
      return;
    }
    reloadPending = true;
    Display.getDefault()
        .timerExec(
            2000,
            () -> {
              reloadPending = false;
              if (viewer == null || viewer.getControl().isDisposed()) {
                return;
              }
              refresh();
            });
  }

  /** Coalesce rapid events into one viewer refresh (~3/sec). */
  private void scheduleRefresh() {
    if (viewer == null || viewer.getControl().isDisposed()) {
      return;
    }
    if (refreshPending) {
      return;
    }
    refreshPending = true;
    Display.getDefault()
        .timerExec(
            300,
            () -> {
              refreshPending = false;
              if (viewer == null || viewer.getControl().isDisposed()) {
                return;
              }
              viewer.refresh();
              updateContentDescription();
            });
  }

  private void updateContentDescription() {
    List<ServerNode> nodes = roots;
    if (nodes == null || nodes.isEmpty()) {
      return;
    }
    ServerNode primary = current;
    if (nodes.size() == 1 && primary != null) {
      // single root: exactly the former description, but with the
      // working count derived from the busy set (poller + SSE) so it
      // is right for any connection, not just the event-streamed one
      long working = ServerLabels.busyCount(primary.sessions, primary.statuses);
      setContentDescription(
          (primary.healthy ? "Connected" : "Unreachable")
              + ": "
              + primary.url
              + "  •  live  •  "
              + primary.agents.size()
              + " agents, "
              + primary.sessions.size()
              + " sessions"
              + (working > 0 ? "  •  " + working + " working" : "")
              + questionsSuffix()
              + projectVcsSuffix()
              + scopeSuffix()
              + migrationSuffix());
      return;
    }
    long up = nodes.stream().filter(n -> n.healthy).count();
    int agents = nodes.stream().mapToInt(n -> n.agents.size()).sum();
    int sessions = nodes.stream().mapToInt(n -> n.sessions.size()).sum();
    StringBuilder sb = new StringBuilder();
    if (primary != null) {
      sb.append(primary.healthy ? "Connected" : "Unreachable").append(": ").append(primary.url);
    } else {
      sb.append("opencode servers");
    }
    sb.append("  •  ")
        .append(nodes.size())
        .append(" servers (")
        .append(up)
        .append(" up)")
        .append("  •  ")
        .append(agents)
        .append(" agents, ")
        .append(sessions)
        .append(" sessions");
    if (primary != null) {
      long working = ServerLabels.busyCount(primary.sessions, primary.statuses);
      if (working > 0) {
        sb.append("  •  ").append(working).append(" working");
      }
      sb.append(questionsSuffix());
    }
    sb.append(projectVcsSuffix());
    sb.append(scopeSuffix());
    sb.append(migrationSuffix());
    setContentDescription(sb.toString());
  }

  /**
   * The U-096 count badge of the content description: {@code " \u2022 n question(s) waiting"} while
   * any agent question pends on the primary server - an unanswered question is never silent.
   */
  private static String questionsSuffix() {
    int pending = PendingQuestions.getDefault().pendingCount();
    if (pending <= 0) {
      return "";
    }
    return "  \u2022  " + pending + (pending == 1 ? " question waiting" : " questions waiting");
  }

  /**
   * Where the auxiliary lists are scoped - an empty MCP/skills list must never look like "nothing
   * installed" (2026-09-23 live finding).
   */
  private String scopeSuffix() {
    String scope = lastScopeDir;
    return scope == null || scope.isBlank() ? " | no scope directory" : " | scoped to: " + scope;
  }

  /**
   * The repo root of a user-supplied directory, or {@code null} when it is blank, unparseable or
   * not inside a repo. {@code Path.of("")} is the JVM's cwd and a bad preference string must never
   * take the view down (2026-09-23 review findings); nested configured folders climb to their repo
   * root exactly like the spawn resolution does.
   */
  private static java.nio.file.Path repoRootOrSelf(String dir) {
    if (dir == null || dir.isBlank()) {
      return null;
    }
    try {
      java.nio.file.Path repo = OpencodeConnection.repoRootOf(java.nio.file.Path.of(dir));
      return OpencodeConnection.isRepoMarker(repo) ? repo : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  // ---------- project/VCS header (SWT-free logic in ProjectVcs) ----------

  /** Loads the project/VCS line of the selected connection (the primary root as the fallback). */
  private void updateProjectHeader() {
    ServerNode node = selectedServer != null ? selectedServer : current;
    if (node == null || node.client == null) {
      projectVcs = ProjectVcs.UNKNOWN;
      setTitleToolTip("");
      updateContentDescription();
      return;
    }
    OpencodeClient client = node.client;
    ViewLoadSupport.load(
        "Loading project VCS",
        () -> ProjectVcs.load(client, null),
        vcs -> showProjectVcs(client, vcs),
        error -> showProjectVcs(client, ProjectVcs.UNKNOWN));
  }

  /** Applies a loaded header; results superseded by a newer selection or refresh are dropped. */
  private void showProjectVcs(OpencodeClient client, ProjectVcs vcs) {
    if (viewer == null || viewer.getControl().isDisposed()) {
      return;
    }
    ServerNode node = selectedServer != null ? selectedServer : current;
    if (node == null || node.client != client) {
      return;
    }
    projectVcs = vcs;
    setTitleToolTip(headerToolTip(vcs));
    updateContentDescription();
  }

  /**
   * The header tooltip: the project/VCS detail, prefixed with the cwd mismatch warning when the
   * server's project and the active workspace project point at different directories (see {@link
   * CwdCheck}).
   */
  private String headerToolTip(ProjectVcs vcs) {
    String tooltip = vcs.tooltip();
    String warning = CwdCheck.check(vcs.projectPath(), activeProjectLocation()).warningLine();
    if (warning.isEmpty()) {
      return tooltip;
    }
    return tooltip.isEmpty() ? warning : warning + "\n" + tooltip;
  }

  /**
   * The location of the active workspace project, derived from the workbench page's selection (the
   * selected resource's project, adaptable elements included); {@code null} when the selection
   * yields no resource.
   */
  private Path activeProjectLocation() {
    Object selection = getSite().getPage().getSelection();
    Object first =
        (selection instanceof org.eclipse.jface.viewers.IStructuredSelection structured
                && !structured.isEmpty())
            ? structured.getFirstElement()
            : null;
    IResource resource =
        first instanceof IResource res
            ? res
            : first instanceof IAdaptable adaptable ? adaptable.getAdapter(IResource.class) : null;
    if (resource == null) {
      return null;
    }
    var location = resource.getProject().getLocation();
    return location == null ? null : location.toFile().toPath();
  }

  /** The project/VCS part of the description line; empty while unknown (degrades silently). */
  private String projectVcsSuffix() {
    String summary = projectVcs.summary();
    return summary.isEmpty() ? "" : "  •  " + summary;
  }

  private void showError(Throwable e) {
    if (viewer.getControl().isDisposed()) {
      return;
    }
    viewer.setInput(null);
    setContentDescription("Error: " + ViewLoadSupport.message(e));
    projectVcs = ProjectVcs.UNKNOWN;
    migrationLine = null;
    setTitleToolTip("");
    UiActivator.getDefault()
        .getLog()
        .log(new Status(Status.ERROR, UiActivator.PLUGIN_ID, "Failed to load opencode server", e));
  }

  // ---------- label helpers (delegate to the SWT-free ServerLabels) ----------

  /**
   * @return the root node owning the given session (sessions nest within their own server).
   */
  private ServerNode ownerOf(Session session) {
    return ServerLabels.ownerOf(roots, session, node -> node.sessions, current);
  }

  /**
   * U-066: machine scope appends the session's project directory to every session row (both tree
   * positions - the Sessions category and agent-nested rows); repo scope never changes a label.
   */
  private String sessionScopeSuffix(Session s) {
    return sessionScope == SessionScope.MACHINE ? ServerLabels.sessionDirectoryLabel(s) : "";
  }

  String name(Object element) {
    if (element instanceof ServerNode node) {
      return com.opencode.ide.client.Emojis.SERVER + " " + ServerLabels.serverName(node.info());
    }
    if (element instanceof CategoryNode c) {
      // U-093: colorful category headers (one emoji per section, matching the rows beneath)
      String sectionEmoji =
          switch (c.kind) {
            case AGENTS -> com.opencode.ide.client.Emojis.AGENT;
            case SESSIONS -> com.opencode.ide.client.Emojis.SESSION;
            case QUESTIONS -> com.opencode.ide.client.Emojis.QUESTION;
            case ACTIVE_FILES -> com.opencode.ide.client.Emojis.FILE;
            case WORKING_SET -> com.opencode.ide.client.Emojis.FILE;
            case MCP_SERVERS -> com.opencode.ide.client.Emojis.MCP;
            case SKILLS -> com.opencode.ide.client.Emojis.SKILL;
          };
      int count =
          switch (c.kind) {
            case AGENTS -> c.server.agents.size();
            case SESSIONS -> c.server.sessions.size();
            case QUESTIONS -> PendingQuestions.getDefault().pendingCount();
            case ACTIVE_FILES -> tracker.snapshot().files().size();
            case WORKING_SET -> c.server.workingSet.size();
            case MCP_SERVERS -> c.server.mcpServers.size();
            case SKILLS -> c.server.skills.size();
          };
      // the two session-bearing categories aggregate their working
      // state in the name, so activity is visible while collapsed
      int working =
          switch (c.kind) {
            case AGENTS -> workingAgents(c.server);
            case SESSIONS -> (int) ServerLabels.busyCount(c.server.sessions, c.server.statuses);
            default -> 0;
          };
      return sectionEmoji + " " + ServerLabels.categoryName(c.label, count, working);
    }
    if (element instanceof FileActivity f) {
      return com.opencode.ide.client.Emojis.FILE + " " + ServerLabels.fileActivityName(f);
    }
    if (element instanceof FileStatus file) {
      return com.opencode.ide.client.Emojis.FILE + " " + WorkingSet.entryLabel(file);
    }
    if (element instanceof McpServerInfo mcp) {
      return com.opencode.ide.client.Emojis.MCP
          + " "
          + (mcp.id() == null || mcp.id().isEmpty() ? "(unnamed)" : mcp.id());
    }
    if (element instanceof SkillInfo skill) {
      return com.opencode.ide.client.Emojis.SKILL
          + " "
          + (skill.name() == null || skill.name().isEmpty() ? "(unnamed)" : skill.name());
    }
    if (element instanceof Agent a) {
      // definition row: bare name, plus " — n running" while live
      // sessions run as this agent and "n working" while any of them
      // works (prominently, in the name column)
      ServerNode owner = AgentSessions.serverOfAgent(roots, a, node -> node.agents);
      int running = owner == null ? 0 : AgentSessions.runningCount(owner.sessions, a);
      int working =
          owner == null ? 0 : AgentSessions.workingCount(owner.sessions, owner.statuses, a);
      return AgentSessions.agentName(a.name(), running, working);
    }
    if (element instanceof PendingQuestions.Row question) {
      return com.opencode.ide.client.Emojis.QUESTION + " " + question.question();
    }
    if (element instanceof AgentSessionNode nested) {
      // nested under the agent row: bare title (the agent is the parent row)
      return ServerLabels.nestedSessionName(
              nested.session(), isWorking(agentNodeOwner(nested.agent()), nested.session()))
          + sessionScopeSuffix(nested.session())
          + questionMarker(nested.session());
    }
    if (element instanceof com.opencode.ide.ui.model.SessionTerminals.Row terminalRow) {
      return terminalRow.label();
    }
    if (element instanceof Session s) {
      return ServerLabels.sessionName(s, isWorking(ownerOf(s), s))
          + sessionScopeSuffix(s)
          + questionMarker(s);
    }
    return String.valueOf(element);
  }

  /**
   * U-096: the session row's pending-question badge - the question emoji (with a count when several
   * wait) while a question of this session's SUBTREE awaits an answer, so a subagent's question is
   * visible on the parent's row without opening the subagent.
   */
  private String questionMarker(Session session) {
    if (session == null || session.id() == null) {
      return "";
    }
    ServerNode owner = ownerOf(session);
    int count =
        SessionQuestions.countForSubtree(
            session.id(),
            owner == null ? List.of() : owner.sessions,
            PendingQuestions.getDefault().pending());
    return PendingQuestions.marker(count);
  }

  /**
   * U-092: prompts for a message and injects it into the session's RUNNING turn (delivery=steer,
   * fire-and-forget) - works on any session row, including running subagents (parentID set). The
   * turn's own stream surfaces the injected message and the answer; no refresh needed here.
   */
  private void steerSessionDialog(String sessionId) {
    org.eclipse.jface.dialogs.InputDialog dialog =
        new org.eclipse.jface.dialogs.InputDialog(
            getSite().getShell(),
            "Steer session",
            "Message to inject into the running turn (" + sessionId + "):",
            null,
            s -> s == null || s.isBlank() ? "Enter a non-empty message" : null);
    if (dialog.open() != org.eclipse.jface.window.Window.OK) {
      return;
    }
    String text = dialog.getValue().trim();
    try {
      OpencodeConnection.getInstance().getClient().steerSession(sessionId, text);
    } catch (Exception e) {
      org.eclipse.jface.dialogs.MessageDialog.openError(
          getSite().getShell(), "Steer failed", String.valueOf(e.getMessage()));
    }
  }

  /**
   * A session reads as working while it is busy itself or any subagent under it works (a parent
   * waiting on a busy child session included) — drives the row's {@code " • working"} suffix in
   * both tree positions.
   */
  private static boolean isWorking(ServerNode owner, Session session) {
    if (owner == null || session == null) {
      return false;
    }
    return ServerLabels.isBusy(owner.statuses, session)
        || ServerLabels.hasBusyDescendant(owner.sessions, owner.statuses, session.id());
  }

  /**
   * @return the server whose Agents category holds the given agent definition.
   */
  private ServerNode agentNodeOwner(Agent agent) {
    return AgentSessions.serverOfAgent(roots, agent, node -> node.agents);
  }

  /** How many agent definitions of the server have a currently working live session. */
  private static int workingAgents(ServerNode server) {
    int working = 0;
    for (Agent agent : server.agents) {
      if (AgentSessions.workingCount(server.sessions, server.statuses, agent) > 0) {
        working++;
      }
    }
    return working;
  }

  String detail(Object element) {
    if (element instanceof PendingQuestions.Row question) {
      return question.attribution();
    }
    if (element instanceof com.opencode.ide.ui.model.SessionTerminals.Row terminalRow) {
      return terminalRow.running()
          ? "running · " + terminalRow.shellId()
          : terminalRow.status() + " · " + terminalRow.shellId();
    }
    if (element instanceof AgentSessionNode nested) {
      element = nested.session(); // same rendering as the Sessions category rows
    }
    if (element instanceof ServerNode sn) {
      return ServerLabels.serverDetail(sn.info());
    }
    if (element instanceof CategoryNode c) {
      if (c.kind == CategoryKind.SESSIONS) {
        return ServerLabels.sessionsCategoryDetail(c.server.sessions, c.server.statuses);
      }
      if (c.kind == CategoryKind.QUESTIONS) {
        return PendingQuestions.categoryDetail(
            PendingQuestions.getDefault().rows(c.server.sessions, System.currentTimeMillis()));
      }
      if (c.kind == CategoryKind.WORKING_SET) {
        return c.server.workingSet.summary();
      }
      return "";
    }
    if (element instanceof McpServerInfo mcp) {
      return mcp.status() == null ? "" : mcp.status();
    }
    if (element instanceof SkillInfo skill) {
      String description = skill.description();
      if (description == null || description.isBlank()) {
        return "";
      }
      return description.length() <= 90 ? description : description.substring(0, 90) + "…";
    }
    if (element instanceof Agent a) {
      return ServerLabels.agentDetail(a);
    }
    if (element instanceof Session s) {
      // what it is doing, most specific first: the streamed text
      // snippet (message.part.delta — usually absent while a tool
      // runs, so it naturally alternates with the tracker's tool
      // label within a turn), then the derived tracker label, then
      // the legacy part label; the status type only when nothing
      // live is known
      ServerNode owner = ownerOf(s);
      String snippet = sessionActivity.snippet(s.id());
      String live =
          (owner != null && owner.primary)
              ? ServerLabels.trackerLabel(tracker.snapshot(), s.id())
              : null;
      if (live == null && owner != null) {
        live = owner.activity.get(s.id());
      }
      if (snippet != null) {
        live = snippet;
      }
      return questionPrefix(owner, s)
          + ServerLabels.sessionDetail(
              s, live, ServerLabels.statusType(owner == null ? null : owner.statuses, s));
    }
    return "";
  }

  /**
   * U-096: the Details column leads with the waiting question while one pends inside the session's
   * subtree ("question emoji + the display line" - the agent STALLS here, more specific than any
   * activity label); empty while nothing waits.
   */
  private static String questionPrefix(ServerNode owner, Session session) {
    if (session == null || session.id() == null) {
      return "";
    }
    com.opencode.ide.client.activity.PermissionRequest first =
        SessionQuestions.firstForSubtree(
            session.id(),
            owner == null ? List.of() : owner.sessions,
            PendingQuestions.getDefault().pending());
    return first == null
        ? ""
        : com.opencode.ide.client.Emojis.QUESTION + " " + first.display() + "  \u2022  ";
  }

  /**
   * U-093: every row's ONE icon is the emoji in its label text (colorful, DPI-proof, no image
   * files) - so this returns {@code null} for everything and the icon column carries no images.
   */
  Image icon(Object element) {
    return null;
  }

  /**
   * Tree content provider: servers -> categories -> items; sessions nest by parentID within their
   * own server, and agent definition rows nest the live sessions running as that agent (wrapped,
   * busy first). Compatible with {@code SWT.VIRTUAL}: {@link #getChildren(Object)} serves the
   * in-memory lists only (no IO), so the viewer can resolve items lazily on expand.
   */
  private static final class TreeContentProvider implements ITreeContentProvider {
    private final ActivityTracker tracker;
    private List<ServerNode> roots = List.of();

    TreeContentProvider(ActivityTracker tracker) {
      this.tracker = tracker;
    }

    @Override
    public Object[] getElements(Object input) {
      if (input instanceof ServerNode node) {
        return new Object[] {node};
      }
      if (input instanceof Object[] array) {
        return array;
      }
      if (input instanceof java.util.Collection<?> collection) {
        return collection.toArray();
      }
      return new Object[0];
    }

    @Override
    public Object[] getChildren(Object parent) {
      if (parent instanceof ServerNode node) {
        List<Object> children = new ArrayList<>();
        children.add(node.agentsCategory);
        children.add(node.sessionsCategory);
        if (node.primary && PendingQuestions.getDefault().pendingCount() > 0) {
          // U-096: the collected agent questions, straight after the sessions -
          // visible only while something waits (the Active files rule)
          children.add(node.questionsCategory);
        }
        if (node.primary && !tracker.snapshot().files().isEmpty()) {
          children.add(node.filesCategory); // hidden while nothing is being worked on
        }
        children.add(node.workingSetCategory);
        children.add(node.mcpCategory);
        children.add(node.skillsCategory);
        return children.toArray();
      }
      if (parent instanceof CategoryNode category) {
        if (category.kind == CategoryKind.AGENTS) {
          return category.server.agents.toArray();
        }
        if (category.kind == CategoryKind.SESSIONS) {
          return ServerLabels.topLevelSessions(category.server.sessions).toArray();
        }
        if (category.kind == CategoryKind.QUESTIONS) {
          return PendingQuestions.getDefault()
              .rows(category.server.sessions, System.currentTimeMillis())
              .toArray();
        }
        if (category.kind == CategoryKind.ACTIVE_FILES) {
          return activeFiles();
        }
        if (category.kind == CategoryKind.WORKING_SET) {
          return category.server.workingSet.entries().toArray();
        }
        if (category.kind == CategoryKind.MCP_SERVERS) {
          return category.server.mcpServers.toArray();
        }
        if (category.kind == CategoryKind.SKILLS) {
          return category.server.skills.toArray();
        }
        return new Object[0];
      }
      if (parent instanceof Agent agent) {
        // live sessions running as this agent (top-level only, busy
        // first) — wrapped so they stay distinct from their row in
        // the Sessions category (one element = one tree item)
        ServerNode owner = AgentSessions.serverOfAgent(roots, agent, node -> node.agents);
        if (owner == null) {
          return new Object[0];
        }
        return AgentSessions.sessionsOf(owner.sessions, agent, owner.statuses).stream()
            .map(session -> new AgentSessionNode(agent, session))
            .toArray();
      }
      if (parent instanceof AgentSessionNode nested) {
        // U-041: subagents nest under their parent session's row
        // inside the Agents category too — the same parentID layer
        // the Sessions category serves, wrapped so every tree
        // position stays a distinct element
        ServerNode owner = AgentSessions.serverOfAgent(roots, nested.agent(), node -> node.agents);
        if (owner == null) {
          return new Object[0];
        }
        return ServerLabels.childrenOf(owner.sessions, nested.session().id()).stream()
            .map(child -> new AgentSessionNode(nested.agent(), child))
            .toArray();
      }
      if (parent instanceof Session session) {
        ServerNode owner = ownerOf(session);
        if (owner == null) {
          return new Object[0];
        }
        // T-179: subagents first (U-041), then the lazy terminal inventory
        List<Object> sessionChildren =
            new ArrayList<>(ServerLabels.childrenOf(owner.sessions, session.id()));
        sessionChildren.addAll(owner.terminals.getOrDefault(session.id(), List.of()));
        return sessionChildren.toArray();
      }
      return new Object[0];
    }

    /**
     * The tree parent of an element (used by the viewer to preserve expansion state across
     * refreshes): the category's server, the agent's agents category, the agent of an agent-nested
     * session row, the session's parent session (or the owning server's Sessions category for
     * top-level sessions) and the primary's Active files category for file activities.
     */
    @Override
    public Object getParent(Object element) {
      if (element instanceof CategoryNode category) {
        return category.server;
      }
      if (element instanceof AgentSessionNode nested) {
        // a subagent row hangs under its parent session's wrapper
        // (when that session is loaded); top-level rows hang off the
        // agent definition row
        if (nested.session().parentID() != null) {
          ServerNode owner =
              AgentSessions.serverOfAgent(roots, nested.agent(), node -> node.agents);
          Session parentSession =
              owner == null ? null : ServerLabels.parentSession(owner.sessions, nested.session());
          if (parentSession != null) {
            return new AgentSessionNode(nested.agent(), parentSession);
          }
        }
        return nested.agent();
      }
      if (element instanceof com.opencode.ide.ui.model.SessionTerminals.Row terminalRow) {
        // T-179: the terminal hangs under the session it is bound to
        // (metadata.sessionID), so the tree can restore expansion state
        ServerNode owner = terminalOwner(roots, terminalRow);
        if (owner != null) {
          for (String sessionId : owner.terminals.keySet()) {
            if (owner.terminals.get(sessionId).contains(terminalRow)) {
              Session ownerSession = null;
              for (Session candidate : owner.sessions) {
                if (sessionId.equals(candidate.id())) {
                  ownerSession = candidate;
                  break;
                }
              }
              if (ownerSession != null) {
                return ownerSession;
              }
            }
          }
        }
        return null;
      }
      if (element instanceof Agent agent) {
        // identity-first lookup: two servers can define structurally
        // equal agents, and the viewer passes the exact element
        ServerNode owner = AgentSessions.serverOfAgent(roots, agent, node -> node.agents);
        return owner != null ? owner.agentsCategory : null;
      }
      if (element instanceof McpServerInfo mcp) {
        for (ServerNode node : roots) {
          if (node.mcpServers.contains(mcp)) {
            return node.mcpCategory;
          }
        }
        return null;
      }
      if (element instanceof SkillInfo skill) {
        for (ServerNode node : roots) {
          if (node.skills.contains(skill)) {
            return node.skillsCategory;
          }
        }
        return null;
      }
      if (element instanceof FileStatus file) {
        for (ServerNode node : roots) {
          if (node.workingSet.entries().contains(file)) {
            return node.workingSetCategory;
          }
        }
        return null;
      }
      if (element instanceof Session session) {
        ServerNode owner = ownerOf(session);
        if (owner == null) {
          return null;
        }
        Session parent = ServerLabels.parentSession(owner.sessions, session);
        return parent != null ? parent : owner.sessionsCategory;
      }
      if (element instanceof PendingQuestions.Row) {
        // a question row hangs off the primary server's Questions category
        for (ServerNode node : roots) {
          if (node.primary) {
            return node.questionsCategory;
          }
        }
        return null;
      }
      if (element instanceof FileActivity) {
        for (ServerNode node : roots) {
          if (node.primary) {
            return node.filesCategory;
          }
        }
        return null;
      }
      return null;
    }

    @Override
    public boolean hasChildren(Object parent) {
      if (parent instanceof ServerNode) {
        return true;
      }
      if (parent instanceof CategoryNode category) {
        if (category.kind == CategoryKind.AGENTS) {
          return !category.server.agents.isEmpty();
        }
        if (category.kind == CategoryKind.SESSIONS) {
          return category.server.sessions.stream().anyMatch(s -> s.parentID() == null);
        }
        if (category.kind == CategoryKind.QUESTIONS) {
          return PendingQuestions.getDefault().pendingCount() > 0;
        }
        if (category.kind == CategoryKind.ACTIVE_FILES) {
          return !tracker.snapshot().files().isEmpty();
        }
        if (category.kind == CategoryKind.WORKING_SET) {
          return !category.server.workingSet.isEmpty();
        }
        if (category.kind == CategoryKind.MCP_SERVERS) {
          return !category.server.mcpServers.isEmpty();
        }
        if (category.kind == CategoryKind.SKILLS) {
          return !category.server.skills.isEmpty();
        }
      }
      if (parent instanceof Agent agent) {
        ServerNode owner = AgentSessions.serverOfAgent(roots, agent, node -> node.agents);
        return owner != null && AgentSessions.hasSessions(owner.sessions, agent);
      }
      if (parent instanceof AgentSessionNode nested) {
        ServerNode owner = AgentSessions.serverOfAgent(roots, nested.agent(), node -> node.agents);
        return owner != null
            && ServerLabels.hasSessionChildren(owner.sessions, nested.session().id());
      }
      if (parent instanceof Session session) {
        ServerNode owner = ownerOf(session);
        return owner != null && ServerLabels.hasSessionChildren(owner.sessions, session.id());
      }
      return false;
    }

    @Override
    public void inputChanged(Viewer viewer, Object oldInput, Object newInput) {
      // Input is a List of ServerNodes (see ServerView.showNodes). Keep
      // the roots so session->subagent nesting can resolve the owner.
      if (newInput instanceof java.util.Collection<?> collection) {
        List<ServerNode> resolved = new ArrayList<>();
        for (Object element : collection) {
          if (element instanceof ServerNode node) {
            resolved.add(node);
          }
        }
        roots = List.copyOf(resolved);
      } else if (newInput instanceof ServerNode node) {
        roots = List.of(node);
      } else {
        roots = List.of();
      }
    }

    @Override
    public void dispose() {
      // stateless beyond roots
    }

    /**
     * @return the root whose session list contains the given session's id (shared logic in
     *     ServerLabels).
     */
    private ServerNode ownerOf(Session session) {
      return ServerLabels.ownerOf(
          roots, session, node -> node.sessions, roots.isEmpty() ? null : roots.get(0));
    }

    private Object[] activeFiles() {
      return tracker.snapshot().files().values().stream()
          .sorted(Comparator.comparing(FileActivity::file))
          .toArray();
    }
  }

  @Override
  public void dispose() {
    // stop the busy pollers first: they feed asyncExec callbacks that
    // all re-check the viewer's disposal, so a late callback is harmless
    for (SessionBusyPoller poller : busyPollers.values()) {
      poller.dispose();
    }
    busyPollers.clear();
    lastBusyByClient.clear();
    sessionActivity.clearAll();
    if (trackerListener != null) {
      tracker.removeListener(trackerListener);
      trackerListener = null;
    }
    if (questionsListener != null) {
      PendingQuestions.getDefault().removeListener(questionsListener);
      questionsListener = null;
    }
    if (eventListener != null) {
      try {
        OpencodeConnection.getInstance().removeEventListener(eventListener);
      } catch (Throwable ignored) {
        // best-effort during dispose
      }
      eventListener = null;
    }
    if (connectionsListener != null) {
      try {
        ConnectionsManager.getDefault().removeListener(connectionsListener);
      } catch (Throwable ignored) {
        // best-effort during dispose
      }
      connectionsListener = null;
    }
    super.dispose();
  }

  @Override
  public void setFocus() {
    if (viewer != null && !viewer.getControl().isDisposed()) {
      viewer.getControl().setFocus();
    }
  }
}
