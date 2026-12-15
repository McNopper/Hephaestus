package com.opencode.ide.client;

import com.opencode.ide.client.model.Agent;
import com.opencode.ide.client.model.ChatEntry;
import com.opencode.ide.client.model.CommandInfo;
import com.opencode.ide.client.model.ConfigInfo;
import com.opencode.ide.client.model.FileDiff;
import com.opencode.ide.client.model.FileNode;
import com.opencode.ide.client.model.FileStatus;
import com.opencode.ide.client.model.GenerateResult;
import com.opencode.ide.client.model.HealthStatus;
import com.opencode.ide.client.model.IntegrationInfo;
import com.opencode.ide.client.model.McpServerInfo;
import com.opencode.ide.client.model.MigrationStatus;
import com.opencode.ide.client.model.Model;
import com.opencode.ide.client.model.OauthStart;
import com.opencode.ide.client.model.OpencodeEvent;
import com.opencode.ide.client.model.ProjectSummary;
import com.opencode.ide.client.model.ProviderAuth;
import com.opencode.ide.client.model.ProviderList;
import com.opencode.ide.client.model.SavedPermission;
import com.opencode.ide.client.model.Session;
import com.opencode.ide.client.model.SessionGoal;
import com.opencode.ide.client.model.SessionStatus;
import com.opencode.ide.client.model.ShellExecutable;
import com.opencode.ide.client.model.ShellResult;
import com.opencode.ide.client.model.SkillInfo;
import com.opencode.ide.client.model.UsageLimits;
import com.opencode.ide.client.model.VcsInfo;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Client for an opencode v2 server. Request methods perform synchronous HTTP and throw {@link
 * OpencodeException} on failure.
 *
 * <p>The wire contract is the server's OpenAPI spec at {@code /openapi.json}. Session prompt and
 * shell operations queue work and poll for completion.
 */
public interface OpencodeClient {

  /** {@code GET /api/info} - server health and version. */
  HealthStatus getHealth() throws OpencodeException;

  /** {@code GET /api/agent} - all available agent definitions. */
  List<Agent> getAgents() throws OpencodeException;

  /**
   * {@code GET /api/agent?location[directory]=…} - agent definitions scoped to a project directory.
   * v2 resolves these auxiliary lists per location: an unscoped call on the shared background
   * service answers for the user's home directory, i.e. the wrong project's agents/skills/MCP
   * servers.
   *
   * @param directory project/worktree path, or {@code null} for the server default
   */
  default List<Agent> getAgents(String directory) throws OpencodeException {
    return getAgents();
  }

  /** {@code GET /api/provider} and {@code /api/model} - providers and their models. */
  ProviderList getProviders() throws OpencodeException;

  /** Scoped variant (see {@link #getAgents(String)}): the catalog can differ per project config. */
  default ProviderList getProviders(String directory) throws OpencodeException {
    return getProviders();
  }

  /** {@code GET /api/config} - server config (default model etc.). */
  ConfigInfo getConfig() throws OpencodeException;

  /**
   * {@code GET /api/config?location[directory]=…} - scoped variant (see {@link
   * #getAgents(String)}).
   */
  default ConfigInfo getConfig(String directory) throws OpencodeException {
    return getConfig();
  }

  /** {@code GET /api/session} - sessions, including subagent children. */
  List<Session> getSessions() throws OpencodeException;

  /**
   * {@code GET /api/session?directory=…} - sessions scoped to one project/worktree directory.
   * Matters in v2: session state is global per user (every server lists every session of every
   * project), so project views must filter.
   *
   * @param directory project/worktree path, or {@code null} for all sessions
   */
  default List<Session> getSessions(String directory) throws OpencodeException {
    return getSessions();
  }

  /**
   * {@code GET /api/session[?directory=…][&limit=…]} - the session list with an explicit result cap
   * (U-066's machine-wide overview). {@code directory} scopes exactly like {@link
   * #getSessions(String)} ({@code null} = every project on this machine); {@code limit} raises the
   * server's default cap of the newest 50 sessions, which truncates a machine-wide list on a busy
   * box (2026-10-07 live probe on 2.0.24: 135 sessions across 7 project directories, 50 without the
   * parameter; the directory rides {@code location.directory} on each session). {@code limit <= 0}
   * omits the parameter, staying byte-identical with {@link #getSessions(String)}.
   *
   * <p>Wire note: unlike the auxiliary lists, this route scopes by the PLAIN {@code directory}
   * parameter - the bracket form {@code location[directory]=…} is accepted but silently IGNORED
   * here (same probe: HTTP 200 with the full cross-location list).
   */
  default List<Session> getSessions(String directory, int limit) throws OpencodeException {
    return getSessions(directory);
  }

  /**
   * {@code GET /api/session/active} - active sessions mapped to client status; absent means idle.
   */
  Map<String, SessionStatus> getSessionStatus() throws OpencodeException;

  /**
   * {@code POST /api/session} - create a new session.
   *
   * @param title optional title (may be {@code null})
   */
  default Session createSession(String title) throws OpencodeException {
    return createSession(title, null);
  }

  /**
   * {@code POST /api/session} with {@code location.directory} in the JSON body - create a session
   * in a project directory or git worktree.
   *
   * @param title optional title (may be {@code null})
   * @param directory working directory the session operates in (may be {@code null} = server
   *     default)
   */
  Session createSession(String title, Path directory) throws OpencodeException;

  /**
   * Renames a session (v2 {@code PATCH /api/session/{id}} with a {@code title} body). Adoption
   * 2026-09-25: U-002 was skipped for "no title-update endpoint" - the v2 contract has one. Default
   * throws so test fakes stay minimal.
   */
  default void renameSession(String sessionId, String title) throws OpencodeException {
    throw new UnsupportedOperationException("renameSession");
  }

  /**
   * v2 adoption wave A (2026-09-25): move a session to another directory ({@code POST
   * /api/session/{id}/move}, body {@code {directory}}) - scope moves without a re-chat. Default
   * throws so test fakes stay minimal.
   */
  default void moveSession(String sessionId, String directory) throws OpencodeException {
    throw new UnsupportedOperationException("moveSession");
  }

  /**
   * {@code POST /api/session/{id}/agent} - switch the session's agent mid-run (body {@code
   * {agent}}).
   */
  default void switchSessionAgent(String sessionId, String agent) throws OpencodeException {
    throw new UnsupportedOperationException("switchSessionAgent");
  }

  /**
   * {@code POST /api/session/{id}/model} - switch the session's model mid-run (body {@code
   * {model}}) - the cost lever on a live session.
   */
  default void switchSessionModel(String sessionId, String model) throws OpencodeException {
    throw new UnsupportedOperationException("switchSessionModel");
  }

  /**
   * {@code POST /api/session/{id}/compact} - compact a long session's context (long-run control for
   * fleet workers).
   */
  default void compactSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("compactSession");
  }

  /**
   * {@code GET /api/session/{sid}} - ONE session (cost, tokens, model, revert) - T-149: the status
   * strip's initial cost after resume. v2 serves the resource object under the {@code data}
   * envelope.
   */
  default Session getSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("getSession");
  }

  /**
   * {@code POST /api/rpc/opencode.goal/get} body {@code {"input":{"sessionID":sid}}} -> the {@code
   * Goal.State} under {@code output}, or {@code null} - T-149. Tolerant by contract: a server
   * WITHOUT the goal plugin answers an error and the chat simply shows no goal (the TUI does the
   * same: {@code feature-plugins/prompt/goal.tsx:20-26}), so every failure resolves to {@code null}
   * instead of throwing.
   */
  default SessionGoal getSessionGoal(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("getSessionGoal");
  }

  /**
   * {@code POST /api/session/{sid}/command} body {@code {name, text}} - T-149: fire-and-forget
   * variant for the goal dialog's pause/resume/clear. Deliberately NOT {@link #runCommand}: that
   * verb polls for an assistant reply up to {@code PROMPT_TIMEOUT} (60 min) and a goal command
   * answers 204 with no reply at all (probed 2026-11-16). The caller refreshes the goal from the
   * {@code rpc.opencode.goal.changed} event / a re-fetch instead.
   */
  default void postSessionCommand(String sessionId, String name, String text)
      throws OpencodeException {
    throw new UnsupportedOperationException("postSessionCommand");
  }

  /**
   * {@code GET /api/model} - the flat model catalog with {@code limit.context} - T-149: the
   * context-window percent of the status strip matches the last assistant message's model against
   * this list (the TUI's {@code util/session.ts:56-60}).
   */
  default List<Model> getModels(String directory) throws OpencodeException {
    throw new UnsupportedOperationException("getModels");
  }

  /**
   * {@code GET /api/experimental/session/{id}/export} - the session export document as RAW text.
   * Raw on purpose: the export format is the service's, we never re-encode it.
   */
  default String exportSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("exportSession");
  }

  /** {@code GET /api/experimental/session/{id}/log} - the session log, raw. */
  default String sessionLog(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("sessionLog");
  }

  /**
   * {@code GET /api/experimental/session/stats} - session statistics straight from the service (no
   * message-list math on our side).
   */
  default java.util.Map<String, Object> sessionStats() throws OpencodeException {
    throw new UnsupportedOperationException("sessionStats");
  }

  /**
   * v2 adoption wave A (2026-09-25): the service's location (config root) - {@code GET
   * /api/location} -> {@code Location.PublicInfo}.
   */
  default java.util.Map<String, Object> getLocation() throws OpencodeException {
    throw new UnsupportedOperationException("getLocation");
  }

  /** {@code POST /api/location/reload} - reload the service's configuration. */
  default void reloadLocation() throws OpencodeException {
    throw new UnsupportedOperationException("reloadLocation");
  }

  /** {@code PATCH /api/project/{id}} - update a project (body {@code {name}}). */
  default void updateProject(String projectId, String name) throws OpencodeException {
    throw new UnsupportedOperationException("updateProject");
  }

  /** {@code GET /api/reference} - the reference catalog the service exposes. */
  default java.util.List<java.util.Map<String, Object>> listReferences() throws OpencodeException {
    throw new UnsupportedOperationException("listReferences");
  }

  /** {@code GET /api/plugin} - installed plugins and their state. */
  default java.util.List<java.util.Map<String, Object>> listPlugins() throws OpencodeException {
    throw new UnsupportedOperationException("listPlugins");
  }

  /**
   * {@code GET /api/credential} - the server's stored credentials (T-288). The summaries carry no
   * secret material: the wire entries' {@code value} object (the live OAuth/key payload) is
   * deliberately not mapped - see {@link com.opencode.ide.client.model.CredentialSummary}.
   */
  default java.util.List<com.opencode.ide.client.model.CredentialSummary> listCredentials()
      throws OpencodeException {
    throw new UnsupportedOperationException("listCredentials");
  }

  /** {@code PATCH /api/credential/{id}} - relabel a credential (body {@code {label}}). */
  default void renameCredential(String credentialId, String label) throws OpencodeException {
    throw new UnsupportedOperationException("renameCredential");
  }

  /** {@code POST /api/credential/{id}/activate} - make a credential the active one. */
  default void activateCredential(String credentialId) throws OpencodeException {
    throw new UnsupportedOperationException("activateCredential");
  }

  /** {@code DELETE /api/credential/{id}} - remove a credential. */
  default void removeCredential(String credentialId) throws OpencodeException {
    throw new UnsupportedOperationException("removeCredential");
  }

  /** {@code GET /api/websearch/provider} - available web-search providers. */
  default java.util.List<java.util.Map<String, Object>> listWebsearchProviders()
      throws OpencodeException {
    throw new UnsupportedOperationException("listWebsearchProviders");
  }

  /** {@code POST /api/websearch} - search the web (body {@code {query, providerID}}). */
  default java.util.Map<String, Object> websearch(String query, String providerId)
      throws OpencodeException {
    throw new UnsupportedOperationException("websearch");
  }

  /** {@code GET /api/pty} - PTY sessions (interactive terminals). */
  default java.util.List<java.util.Map<String, Object>> listPtys() throws OpencodeException {
    throw new UnsupportedOperationException("listPtys");
  }

  /** {@code POST /api/pty} - create a PTY session (body {@code {command, args, cwd, title}}). */
  default java.util.Map<String, Object> createPty(
      String command, java.util.List<String> args, String cwd, String title)
      throws OpencodeException {
    throw new UnsupportedOperationException("createPty");
  }

  /** {@code DELETE /api/pty/{id}} - remove a PTY session. */
  default void removePty(String ptyId) throws OpencodeException {
    throw new UnsupportedOperationException("removePty");
  }

  /**
   * {@code PUT /api/pty/{id}} (operationId {@code pty.update}) - title/resize only; stdin rides the
   * {@link #connectPty} WebSocket. Body per the pinned 2.5.1 schema (T-287-probe-openapi.json:
   * {@code title} optional string, {@code size} object with required integer&gt;0 {@code
   * rows}/{@code cols}, {@code additionalProperties:false}, no top-level required member) - a
   * resize alone is a complete body. T-286.
   */
  default void updatePty(String ptyId, int rows, int cols) throws OpencodeException {
    throw new UnsupportedOperationException("updatePty");
  }

  /**
   * {@code GET /api/pty/{id}/connect} - the interactive PTY stream (the WebSocket the openapi marks
   * {@code x-websocket:true}: "streaming PTY output and accepting terminal input"). This is the
   * ONLY stdin route that exists - the REST surface is title/resize only (live-probed 2026-11-23 on
   * 2.4.0: raw text frames both ways, Basic auth without a connect ticket, control frames binary
   * with a leading {@code 0x00} - see {@link PtyStdin} for the payload rules).
   *
   * <p>Blocks until the socket is open (or fails with {@link OpencodeException}); output then flows
   * through {@code listener} on the transport thread. The PTY process itself outlives the socket -
   * terminate it with {@link #removePty}.
   */
  default PtyStream connectPty(String ptyId, PtyStream.Listener listener) throws OpencodeException {
    throw new UnsupportedOperationException("connectPty");
  }

  /**
   * {@code GET /api/experimental/session/{id}/terminal/read} - the session's controlled terminal as
   * {@code PersistentPty.ReadResult} (rendered {@code screen} + {@code foregroundProcess}). The
   * read-only terminal pane rides this - no emulator on our side.
   */
  default java.util.Map<String, Object> readSessionTerminal(String sessionId)
      throws OpencodeException {
    throw new UnsupportedOperationException("readSessionTerminal");
  }

  /**
   * {@code GET /api/experimental/persistent-pty/{id}/snapshot} - terminal snapshot (text + cursor +
   * checkpoint) for scrollback capture.
   */
  default java.util.Map<String, Object> persistentPtySnapshot(String ptyId)
      throws OpencodeException {
    throw new UnsupportedOperationException("persistentPtySnapshot");
  }

  /**
   * {@code POST /api/plugin/check} - check installed plugins for updates. Empty body on purpose
   * (live-probed 2026-09-25: the check takes no arguments; a {@code target} argument is rejected
   * with 400).
   */
  default java.util.List<java.util.Map<String, Object>> checkPlugins() throws OpencodeException {
    throw new UnsupportedOperationException("checkPlugins");
  }

  /** {@code POST /api/plugin/update} - update the named plugins (body {@code {targets}}). */
  default java.util.List<java.util.Map<String, Object>> updatePlugins(
      java.util.List<String> targets) throws OpencodeException {
    throw new UnsupportedOperationException("updatePlugins");
  }

  /**
   * {@code GET /api/experimental/session/{id}/terminal} - the session's controlled terminal info
   * ({@code PersistentPty.Info}).
   */
  default java.util.Map<String, Object> sessionTerminal(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("sessionTerminal");
  }

  /**
   * {@code POST /api/experimental/session/{id}/terminal} - create the session's controlled terminal
   * ({@code PersistentPty.CreateInput}: command, args, cwd, title - the service's DECLARED schema;
   * the route and its body validation were live-probed 2026-09-25).
   */
  default java.util.Map<String, Object> createSessionTerminal(
      String sessionId, String command, java.util.List<String> args, String cwd, String title)
      throws OpencodeException {
    throw new UnsupportedOperationException("createSessionTerminal");
  }

  /**
   * The SERVER's context accounting for the session's active epoch ({@code GET
   * /api/experimental/session/{id}/context/usage}, {@link
   * com.opencode.ide.client.model.SessionContextUsage} for the consumed shape) - T-292 live probe
   * 2026-12-15 (2.5.1): the route answers {@code {data:{sessionID, estimatedTotal,
   * window:{measured, limit, ...}, ...}}} and 404s as {@code SessionNotFoundError} on an unknown id
   * like every session route. Throws on failure - callers hide the context segment/block (the TUI
   * hides too); default throws so test fakes stay minimal.
   */
  default com.opencode.ide.client.model.SessionContextUsage getSessionContextUsage(String sessionId)
      throws OpencodeException {
    throw new UnsupportedOperationException("getSessionContextUsage");
  }

  /**
   * {@code GET /api/experimental/usage/limits} - the workspace budgets behind the TUI's {@code
   * usage.show} dialog (T-152, gap G4; live since 2.1.0). T-152 probe 2026-11-17 (local 2.3.0):
   * authenticated like every other {@code /api} route (401 without a token), answers {@code
   * {location, data:{workspace, budgets:[...]}}} under the v2 envelope. Throws on failure - the
   * caller degrades honestly ("unavailable", no numbers), which is the contract the Providers view
   * renders.
   */
  default UsageLimits getUsageLimits() throws OpencodeException {
    throw new UnsupportedOperationException("getUsageLimits");
  }

  /**
   * v2 snapshots: restore the staged snapshot ({@code revert/commit}) - the one verb the H5 surface
   * lacked.
   */
  default void commitSessionRevert(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("commitSessionRevert");
  }

  /**
   * v2 worktrees: list a project's worktrees (slice 2 - 2026-09-25). The service REQUIRES a {@code
   * projectID} (the service-side project id from {@link #getProjects()}, not a path - a path 404s);
   * callers resolve the id from the project list first.
   */
  default java.util.List<java.util.Map<String, Object>> listWorktrees(String projectID)
      throws OpencodeException {
    throw new UnsupportedOperationException("listWorktrees");
  }

  /** v2 worktrees: create one (from/branch/directory/name are optional). */
  default java.util.Map<String, Object> createWorktree(
      String projectID, String from, String branch, String directory, String name)
      throws OpencodeException {
    throw new UnsupportedOperationException("createWorktree");
  }

  /**
   * v2 worktrees: rescan after external git activity. The body REQUIRES {@code projectID} (live
   * probe 2026-09-25: an empty body answers 400 "Missing key at [projectID]"); after the refresh
   * the service lists git-CLI-created worktrees with {@code strategy:"git"}.
   */
  default void refreshWorktrees(String projectID) throws OpencodeException {
    throw new UnsupportedOperationException("refreshWorktrees");
  }

  /**
   * v2 forms: the open forms of one session (slice 3 - 2026-09-25). The service owns the form
   * SCHEMA - fields come back verbatim and replies echo values keyed by those names; we never guess
   * the shape.
   */
  default java.util.List<java.util.Map<String, Object>> listForms(String sessionId)
      throws OpencodeException {
    throw new UnsupportedOperationException("listForms");
  }

  /** v2 forms: answer one ({@code POST .../form/{formID}/reply}). */
  default void replyForm(String sessionId, String formID, java.util.Map<String, Object> values)
      throws OpencodeException {
    throw new UnsupportedOperationException("replyForm");
  }

  /** v2 forms: cancel one ({@code DELETE .../form/{formID}}). */
  default void cancelForm(String sessionId, String formID) throws OpencodeException {
    throw new UnsupportedOperationException("cancelForm");
  }

  /**
   * {@code POST /api/experimental/session/{sessionID}/wait} - long-poll until the session settles
   * (204, no content). Returns {@code false} when the route is absent or the call fails (older
   * builds, busy service) so callers fall back to their poll loop.
   *
   * @param timeout the HTTP deadline for one wait call - the wire has no timeout parameter, the
   *     caller bounds the long-poll
   */
  default boolean waitForSession(String sessionId, java.time.Duration timeout)
      throws OpencodeException {
    throw new UnsupportedOperationException("waitForSession");
  }

  /** v2 MCP management: remove a configured server (experimental.mcp.remove). */
  default void removeMcp(String name) throws OpencodeException {
    removeMcp(name, null);
  }

  /**
   * {@code DELETE /api/experimental/mcp/:server?location[directory]=…} - scoped variant (see {@link
   * #getAgents(String)}).
   */
  default void removeMcp(String name, String directory) throws OpencodeException {
    throw new UnsupportedOperationException("removeMcp");
  }

  /** v2 MCP management: reconnect a server (experimental.mcp.connect). */
  default void connectMcp(String name) throws OpencodeException {
    connectMcp(name, null);
  }

  /**
   * {@code POST /api/experimental/mcp/:server/connect?location[directory]=…} - scoped variant (see
   * {@link #getAgents(String)}).
   */
  default void connectMcp(String name, String directory) throws OpencodeException {
    throw new UnsupportedOperationException("connectMcp");
  }

  /** v2 MCP management: disconnect a server (experimental.mcp.disconnect). */
  default void disconnectMcp(String name) throws OpencodeException {
    disconnectMcp(name, null);
  }

  /**
   * {@code POST /api/experimental/mcp/:server/disconnect?location[directory]=…} - scoped variant
   * (see {@link #getAgents(String)}).
   */
  default void disconnectMcp(String name, String directory) throws OpencodeException {
    throw new UnsupportedOperationException("disconnectMcp");
  }

  /**
   * {@code PUT /api/experimental/mcp/:name} - register an MCP server so its tools become available
   * to agents.
   *
   * @param name the MCP server name (e.g. {@code "eclipse-build"})
   * @param config the endpoint to register
   */
  void registerMcp(String name, McpServerConfig config) throws OpencodeException;

  /**
   * {@code GET /api/mcp} - the MCP servers registered with the opencode server (their ids and
   * transport types). Default returns empty so test fakes and partial implementations stay
   * compiling.
   */
  default List<McpServerInfo> getMcpServers() throws OpencodeException {
    return List.of();
  }

  /**
   * {@code GET /api/mcp?location[directory]=…} - scoped variant (see {@link #getAgents(String)}).
   */
  default List<McpServerInfo> getMcpServers(String directory) throws OpencodeException {
    return getMcpServers();
  }

  /**
   * {@code GET /api/skill} - the skills loaded from the working directory's {@code
   * .opencode/skills/}. Default returns empty so test fakes and partial implementations stay
   * compiling.
   */
  default List<SkillInfo> getSkills() throws OpencodeException {
    return List.of();
  }

  /**
   * {@code GET /api/skill?location[directory]=…} - scoped variant (see {@link #getAgents(String)}).
   */
  default List<SkillInfo> getSkills(String directory) throws OpencodeException {
    return getSkills();
  }

  /**
   * {@code GET /api/skill} under its list-verb name. v2.0.19 live probe: {@code {location,
   * data:[{id, name, description, ...}]}} - data items carry the full skill body, of which {@link
   * SkillInfo} models the display fields (unknown fields are ignored by the mapping). Delegates to
   * {@link #getSkills()} - the same endpoint and record.
   */
  default List<SkillInfo> listSkills() throws OpencodeException {
    return getSkills();
  }

  /** Scoped variant of {@link #listSkills()} (see {@link #getAgents(String)}). */
  default List<SkillInfo> listSkills(String directory) throws OpencodeException {
    return getSkills(directory);
  }

  /** {@code GET /api/session/:id/message} - the message history of a session. */
  List<ChatEntry> getMessages(String sessionId) throws OpencodeException;

  /**
   * {@code GET /api/session/:id/message} - the RAW message array (the unwrapped {@code data} list,
   * untouched by the chat-shaped parsing). Consumers needing the full fidelity - tool input and
   * shell detail, which the {@link ChatEntry} mapping deliberately drops - read this raw array.
   * Default returns an empty array so test fakes stay compiling.
   */
  default com.google.gson.JsonArray getMessagesJson(String sessionId) throws OpencodeException {
    return new com.google.gson.JsonArray();
  }

  /**
   * {@code POST /api/session/:id/prompt} - queue a user prompt, then poll the message history for
   * its completed assistant reply. Streaming display uses the {@code /api/event} SSE stream.
   *
   * @param request model/agent/variant/system + the prompt (see {@link ChatRequest})
   */
  ChatEntry sendMessage(ChatRequest request) throws OpencodeException;

  /**
   * {@link #sendMessage(ChatRequest)} with an explicit reply-wait budget. The default delegates to
   * the single-argument method; unattended callers pass their run budget so a long, active turn is
   * allowed to complete.
   *
   * @param promptTimeout how long to wait for the queued turn's final reply
   */
  /**
   * {@code POST /api/session/:id/prompt} - send and wait for the reply (v2: the POST is async, the
   * reply is polled).
   */
  default ChatEntry sendMessage(ChatRequest request, java.time.Duration promptTimeout)
      throws OpencodeException {
    return sendMessage(request);
  }

  /**
   * The full send form with explicit delivery (T-005 send-time parity): {@code "queue"} parks the
   * prompt in the session inbox instead of steering the active run (v2 Alt+Enter). Default
   * delegates without the delivery so simple fakes stay source-compatible.
   */
  default ChatEntry sendMessage(
      ChatRequest request, java.time.Duration promptTimeout, String delivery)
      throws OpencodeException {
    return sendMessage(request, promptTimeout);
  }

  /**
   * {@link #sendMessage(ChatRequest, java.time.Duration, String)} with an explicit no-progress
   * window for the reply wait (B-024); the default is {@code ClientTuning.REPLY_STALL_WINDOW}.
   */
  default ChatEntry sendMessage(
      ChatRequest request,
      java.time.Duration promptTimeout,
      java.time.Duration replyStallWindow,
      String delivery)
      throws OpencodeException {
    return sendMessage(request, promptTimeout, delivery);
  }

  /**
   * {@code POST /api/session/:id/prompt} with {@code delivery=steer} - U-092 direct injection:
   * injects {@code text} into the session's RUNNING turn. The user message lands mid-turn and the
   * model incorporates it (live probe 2026-10-12, service 2.0.27: HTTP 200, the reply continues
   * without an interrupt). Fire-and-forget - returns as soon as the server accepted the prompt; the
   * running turn's own stream delivers the answer. Works on any session id, including subagent
   * sessions (parentID set) and idle sessions (where it behaves like a fresh prompt).
   */
  default void steerSession(String sessionId, String text) throws OpencodeException {
    throw new UnsupportedOperationException("steerSession requires the HTTP client");
  }

  /**
   * {@code POST /api/session/:id/interrupt} - interrupt the running agent. A 404 is treated as
   * already idle; other HTTP and transport errors raise {@link OpencodeException}.
   *
   * <p>Default implementation throws {@link UnsupportedOperationException} so in-repo test fakes
   * that never abort stay source-compatible; {@code HttpOpencodeClient} overrides it.
   */
  default void abortSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("abortSession");
  }

  /** Deletes a session and its stored messages. */
  default void deleteSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("deleteSession");
  }

  /**
   * Write an entry to the harness's client-side log.
   *
   * @param service free-form service identifier (e.g. {@code "opencode-eclipse"})
   * @param level one of {@code DEBUG}, {@code INFO}, {@code WARN}, {@code ERROR}
   * @param message the log message
   * @param extra optional structured payload (may be {@code null})
   */
  void log(String service, String level, String message, Map<String, Object> extra)
      throws OpencodeException;

  // ---------- session lifecycle and workspace operations ----------

  /**
   * {@code GET /api/session/:id/diff} - the session's file diffs (authoritative, server-side; works
   * for taken-over and external sessions too).
   *
   * @param sessionId the session
   * @param messageId optional message id to diff up to (may be {@code null})
   */
  default List<FileDiff> getSessionDiff(String sessionId, String messageId)
      throws OpencodeException {
    return List.of();
  }

  /** {@code POST /api/session/:id/fork} - fork a session at a message (explore a variant). */
  default Session forkSession(String sessionId, String messageId) throws OpencodeException {
    throw new UnsupportedOperationException("forkSession");
  }

  /**
   * {@code POST /api/session/:id/revert/stage} - stage a conversation revert to before a whole
   * message ({@code messageID}).
   */
  default boolean revertMessage(String sessionId, String messageId) throws OpencodeException {
    throw new UnsupportedOperationException("revertMessage");
  }

  /** {@code DELETE /api/session/:id/revert} - clear the staged revert. */
  default boolean unrevertSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("unrevertSession");
  }

  /**
   * {@code POST /api/session/:id/compact} - compact a long session (provider/ model pick; the
   * server then maintains the summary itself).
   */
  default boolean summarizeSession(String sessionId, String providerId, String modelId)
      throws OpencodeException {
    throw new UnsupportedOperationException("summarizeSession");
  }

  /**
   * {@code POST /api/session/:id/permission/:requestID/reply} - answer a permission request an
   * unattended session raised.
   *
   * @param response {@code "once"}, {@code "always"} or {@code "reject"}
   * @param remember send an {@code always} decision for an approval
   */
  default boolean respondToPermission(
      String sessionId, String permissionId, String response, boolean remember)
      throws OpencodeException {
    throw new UnsupportedOperationException("respondToPermission");
  }

  /**
   * The full answer form (T-004): same single answer path, plus optional REJECT FEEDBACK that
   * travels to the agent in the request's {@code message} field (v2 reply body). Default delegates
   * without the feedback so simple fakes stay source-compatible.
   */
  default boolean respondToPermission(
      String sessionId, String permissionId, String response, boolean remember, String feedback)
      throws OpencodeException {
    return respondToPermission(sessionId, permissionId, response, remember);
  }

  /**
   * {@code GET /api/permission/request} - every PENDING permission ask of unattended sessions
   * (U-045/v2 parity). The poll-based read path: SSE events are not replayed after a reconnect,
   * this list is the recovery surface for asks raised while no listener was attached.
   */
  default List<com.opencode.ide.client.activity.PermissionRequest> listPermissionRequests(
      String directory) throws OpencodeException {
    throw new UnsupportedOperationException("listPermissionRequests");
  }

  /** Unscoped variant (see {@link #getAgents(String)}). */
  default List<com.opencode.ide.client.activity.PermissionRequest> listPermissionRequests()
      throws OpencodeException {
    return listPermissionRequests(null);
  }

  /**
   * {@code POST /api/session/:id/background} - background the session's blocking tools so the
   * session continues while long tools run (v2's Ctrl+B). U-045/v2 parity.
   */
  default void backgroundSession(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("backgroundSession");
  }

  /**
   * {@code GET /api/shell?location[directory]=…} - the shell tasks scoped to {@code directory}
   * (v2's Shell tab; unscoped, the shared service resolves the list for the server's cwd). T-300:
   * the abort-reclamation enumeration surface.
   */
  default List<com.opencode.ide.client.model.ShellTask> listShellTasks(String directory)
      throws OpencodeException {
    throw new UnsupportedOperationException("listShellTasks");
  }

  /** Unscoped variant (see {@link #listShellTasks(String)}). */
  default List<com.opencode.ide.client.model.ShellTask> listShellTasks() throws OpencodeException {
    return listShellTasks(null);
  }

  /** {@code GET /api/shell/:id/output} - a shell task's captured output tail. */
  default String shellTaskOutput(String id) throws OpencodeException {
    throw new UnsupportedOperationException("shellTaskOutput");
  }

  /** {@code DELETE /api/shell/:id} - reap a finished shell task. */
  default void removeShellTask(String id) throws OpencodeException {
    throw new UnsupportedOperationException("removeShellTask");
  }

  /**
   * T-300 tier-1 verb: forcibly terminates the process tree rooted at {@code pid} (a shell wrapper
   * plus every descendant) and returns the number of terminated processes. The native subtree
   * interrupt is NOT REST-reachable (the T-289 ruling), so the harness resolves and kills the tree
   * itself, using the repo's established {@code destroyForcibly} mechanism (cf. {@code
   * OpencodeServerLauncher.stop()}). Two layouts are covered (live-probed 2026-12-15): a live
   * wrapper resolves via {@code descendants()}; an ALREADY-DEAD wrapper (the T-289 transcript-3
   * layout - its work process survives as an orphan carrying the dead pid) resolves over the OS
   * process table's raw ppid, since neither the JDK's {@code parent()} nor {@code taskkill /T /F}
   * can follow ancestry through a dead root.
   */
  default int killProcessTree(long pid) {
    throw new UnsupportedOperationException("killProcessTree");
  }

  /**
   * T-300: post-abort reclamation - reclaims the aborted session's in-flight shell work. The REST
   * interrupt ({@link #abortSession(String)}) stops only the agent loop; the command's process tree
   * survives it (live-proven, T-289). This verb enumerates the shell records at {@code directory}
   * ({@link #listShellTasks(String)}), selects EXACTLY the records whose {@code metadata.sessionID}
   * equals {@code sessionId} (sessionless {@code metadata:{}} records are OUT of abort scope by
   * design - a blanket directory kill is forbidden), tree-kills each selected record's wrapper pid
   * via {@link #killProcessTree(long)} and removes each selected record that is still running via
   * {@link #removeShellTask(String)}, logging one reclamation entry per reclaimed shell (session id
   * + shell id + wrapper pid).
   *
   * @return the number of reclaimed shells (tree-kill terminated processes and/or a still-running
   *     record removed).
   */
  default int reclaimSessionShells(String sessionId, String directory) throws OpencodeException {
    throw new UnsupportedOperationException("reclaimSessionShells");
  }

  /** {@code GET /api/session/:id/inbox} - queued/steered pending prompts (v2's Alt+Enter queue). */
  default List<com.google.gson.JsonObject> listInbox(String sessionId) throws OpencodeException {
    throw new UnsupportedOperationException("listInbox");
  }

  /**
   * {@code PATCH /api/session/:id/inbox/:msgID} - deliver a pending prompt as {@code steer} or
   * {@code queue}.
   */
  default void updateInboxItem(String sessionId, String messageId, String delivery)
      throws OpencodeException {
    throw new UnsupportedOperationException("updateInboxItem");
  }

  /** {@code DELETE /api/session/:id/inbox/:msgID} - cancel a pending prompt. */
  default void cancelInboxItem(String sessionId, String messageId) throws OpencodeException {
    throw new UnsupportedOperationException("cancelInboxItem");
  }

  /** {@code GET /api/command} - the project's custom slash commands. */
  default List<CommandInfo> getCommands() throws OpencodeException {
    return List.of();
  }

  /** Scoped variant (see {@link #getAgents(String)}): commands live in the project's config. */
  default List<CommandInfo> getCommands(String directory) throws OpencodeException {
    return getCommands();
  }

  /**
   * {@code POST /api/session/:id/command} - execute a custom slash command in a session and wait
   * for the reply.
   */
  default ChatEntry runCommand(String sessionId, String command, List<String> arguments)
      throws OpencodeException {
    throw new UnsupportedOperationException("runCommand");
  }

  /**
   * {@code POST /api/session/:id/shell} - execute a shell command in the session context. The
   * client sends {@code {command}} and polls {@code GET /api/session/:id/message} for its
   * completion. The reply is the shell message, mapped leniently into {@link ShellResult}.
   */
  default ShellResult runShell(String sessionId, String agent, String command)
      throws OpencodeException {
    throw new UnsupportedOperationException("runShell");
  }

  /** {@code GET /api/project} - all projects the server knows. */
  default List<ProjectSummary> getProjects() throws OpencodeException {
    return List.of();
  }

  /** {@code GET /api/vcs} - VCS state of the current project. */
  default VcsInfo getVcsInfo() throws OpencodeException {
    return new VcsInfo(null, null);
  }

  /**
   * {@code GET /api/vcs?location[directory]=…} - VCS state scoped to one project directory. Matters
   * on the shared v2 service, whose own cwd is the user's home.
   */
  default VcsInfo getVcsInfo(String directory) throws OpencodeException {
    return getVcsInfo();
  }

  /**
   * {@code GET /api/fs/list?path=…} - one level of the workspace file tree (empty path or {@code
   * "."} = the project root).
   */
  default List<FileNode> listFiles(String path) throws OpencodeException {
    return List.of();
  }

  /** {@code GET /api/fs/list?path=…&location[directory]=…} - listing scoped to a project. */
  default List<FileNode> listFiles(String path, String directory) throws OpencodeException {
    return listFiles(path);
  }

  /**
   * {@code GET /api/fs/find?query=…&location[directory]=…} - file-name search scoped to a project.
   */
  default List<String> findFiles(String query, String directory) throws OpencodeException {
    return findFiles(query);
  }

  /** {@code GET /api/fs/find?query=…&type=file} - fuzzy file-name search (paths). */
  default List<String> findFiles(String query) throws OpencodeException {
    return List.of();
  }

  /**
   * {@code PATCH /api/experimental/config} - apply partial config changes (e.g. switch the default
   * model) and get the updated config back.
   *
   * @param changes JSON-serializable partial config (e.g. {@code {"model":"x/y"}})
   */
  default ConfigInfo patchConfig(Map<String, Object> changes) throws OpencodeException {
    throw new UnsupportedOperationException("patchConfig");
  }

  /**
   * Report whether a TUI action was driven. The v2 HTTP implementation returns {@code false}
   * without a request because there is no TUI-control endpoint; callers use that result to display
   * unsupported-operation feedback.
   *
   * @param action the TUI action name
   * @param body JSON-serializable payload (may be {@code null} for no-arg actions)
   */
  default boolean tuiAction(String action, Map<String, Object> body) throws OpencodeException {
    throw new UnsupportedOperationException("tuiAction");
  }

  // ---------- file status/content, provider auth, global events ----------

  /**
   * {@code GET /api/vcs/status} - the git status of all changed files in the project. Default
   * returns empty so test fakes and partial implementations stay compiling.
   */
  default List<FileStatus> getFileStatus() throws OpencodeException {
    return List.of();
  }

  /**
   * Scoped variant (see {@link #getAgents(String)}): v2 resolves {@code /vcs/status} per location.
   */
  default List<FileStatus> getFileStatus(String directory) throws OpencodeException {
    return getFileStatus();
  }

  /**
   * {@code GET /api/fs/read/<path>} - a file's raw content ({@code null} when the file does not
   * exist, HTTP 404).
   */
  default String getFileContent(String path) throws OpencodeException {
    return null;
  }

  /** {@code GET /api/fs/read/<path>?location[directory]=…} - content scoped to a project. */
  default String getFileContent(String path, String directory) throws OpencodeException {
    return getFileContent(path);
  }

  /**
   * {@code GET /api/integration} - the available auth methods, flattened into one {@link
   * ProviderAuth} per method. Default returns empty so test fakes and partial implementations stay
   * compiling.
   */
  default List<ProviderAuth> getProviderAuths() throws OpencodeException {
    return List.of();
  }

  /** Scoped integration catalog (see {@link #getAgents(String)}). */
  default List<ProviderAuth> getProviderAuths(String directory) throws OpencodeException {
    return getProviderAuths();
  }

  /**
   * Read {@code /api/integration}, select the first OAuth method, and call {@code POST
   * /api/integration/:id/connect/oauth} with its {@code methodID}. Return the authorization URL and
   * instructions so the caller can open it. Parsed leniently: an HTTP error, an empty or malformed
   * body, or a missing url yields an {@link OauthStart} with a {@code null} {@code url} ("not
   * started"); transport errors still throw.
   */
  default OauthStart beginProviderOauth(String providerId) throws OpencodeException {
    throw new UnsupportedOperationException("beginProviderOauth");
  }

  /**
   * Boolean convenience for {@link #beginProviderOauth(String)}: {@code true} iff the server
   * answered with a non-blank authorization URL.
   */
  default boolean startProviderOauth(String providerId) throws OpencodeException {
    OauthStart started = beginProviderOauth(providerId);
    return started != null && started.url() != null && !started.url().isBlank();
  }

  // ---------- U-046 first slice: shell config, migration, saved permissions, integrations,
  // generate, view ----------

  /**
   * {@code GET /api/config/shell} - the acceptable shell executables. v2.0.19 live probe: a BARE
   * JSON array of {@code {path, name, acceptable}} objects - no {@code {location, data}} envelope.
   * Default throws so test fakes stay minimal.
   */
  default List<ShellExecutable> getShellConfig() throws OpencodeException {
    throw new UnsupportedOperationException("getShellConfig");
  }

  /**
   * {@code GET /api/experimental/migration/v1} - the v1-to-v2 storage migration status. v2.0.19
   * live probe: {@code {status: "completed" | "required" | "running" | "error", ...}} - {@code
   * running} may carry progress fields, which are tolerated (ignored), not modelled.
   */
  default MigrationStatus getV1MigrationStatus() throws OpencodeException {
    throw new UnsupportedOperationException("getV1MigrationStatus");
  }

  /**
   * {@code GET /api/permission/saved} - the remembered allow/deny rules (the persisted counterpart
   * of an {@code always} permission decision). v2.0.19 live probe: a {@code {data:[...]}} envelope
   * whose items carry an {@code id} plus fields {@link SavedPermission} does not pin. Not
   * location-scoped - remembered rules are user-global.
   */
  default List<SavedPermission> listSavedPermissions() throws OpencodeException {
    throw new UnsupportedOperationException("listSavedPermissions");
  }

  /** {@code DELETE /api/permission/saved/{id}} - forget one remembered rule. */
  default void deleteSavedPermission(String id) throws OpencodeException {
    throw new UnsupportedOperationException("deleteSavedPermission");
  }

  /**
   * {@code PATCH /api/permission/saved/{id}} (2.1, operationId {@code permission.saved.update},
   * ADOPT L302) - change a remembered rule's action or resource. The server answers <b>409</b> when
   * the project already has a rule with that pair, so a conflict surfaces as an error and never as
   * a silent success (live-openapi-probed 2026-11-17: body {@code {action, resource}}, response
   * {@code {data: PermissionSaved.Info}}). CP-07 AC2.
   */
  default SavedPermission updateSavedPermission(String id, String action, String resource)
      throws OpencodeException {
    throw new UnsupportedOperationException("updateSavedPermission");
  }

  /**
   * {@code GET /api/integration} - the typed integration catalog. v2.0.19 live probe: {@code
   * {location, data:[{id, name, methods:[{type:"key" |"env", names:[...]}], connections:[]}]}}
   * ({@code connections} not modelled - empty in probes). Default throws so test fakes stay
   * minimal.
   */
  default List<IntegrationInfo> listIntegrations() throws OpencodeException {
    throw new UnsupportedOperationException("listIntegrations");
  }

  /** Scoped variant (see {@link #getAgents(String)}): auth methods resolve per project config. */
  default List<IntegrationInfo> listIntegrations(String directory) throws OpencodeException {
    return listIntegrations();
  }

  /**
   * {@code POST /api/session/{id}/generate} - ONE transient LLM completion (body {@code {prompt}},
   * answer {@code {data:{text}}}; v2.0.19 live probe). Never mutates the session history: unlike
   * {@link #sendMessage} nothing is queued or polled - the POST blocks until the text is back.
   *
   * @return the completion text, or {@code null} when the answer carries none
   */
  default GenerateResult generateOnSession(String sessionId, String prompt)
      throws OpencodeException {
    throw new UnsupportedOperationException("generateOnSession");
  }

  /**
   * {@code POST /api/session/{id}/view} - mark a session viewed (read-marker bookkeeping for the
   * server's unread tracking). v2.0.19 live probe: body {@code {idle: <epoch-millis>}}; the server
   * answers 2xx with no content, which is tolerated.
   */
  default void markSessionViewed(String sessionId, long idleMillis) throws OpencodeException {
    throw new UnsupportedOperationException("markSessionViewed");
  }

  /**
   * EXPERIMENTAL {@code POST /api/experimental/session/{id}/skill} - activate ("attach") a skill on
   * a session: the server appends a {@code skill} message to the history and resumes execution. The
   * request shape follows the v2.0.19 spec (opencode v2 API reference "Activate skill", operationId
   * {@code v2.session.skill}, research-verified 2026-09-29): the body is {@code {skill: <skill
   * id>}} - {@code skill} is the REQUIRED member; the optional {@code id} member of that schema is
   * a {@code msg_} message anchor, NOT the skill id. Answers 204 no-content; an unknown skill
   * answers 404 {@code SkillNotFoundError}. Route pinned under the {@code /experimental} prefix at
   * the 2.0.19 pin - later builds' published spec lists it without the prefix, so re-probe on
   * server upgrade. Default throws so test fakes stay minimal.
   */
  default void attachSkill(String sessionId, String skillId) throws OpencodeException {
    throw new UnsupportedOperationException("attachSkill");
  }

  /**
   * {@link #attachSkill(String, String)} with the documented {@code resume} flag: {@code false}
   * appends the skill message WITHOUT resuming the session ({@code true} resumes - the server
   * default, the flag is then omitted from the body).
   */
  default void attachSkill(String sessionId, String skillId, boolean resume)
      throws OpencodeException {
    throw new UnsupportedOperationException("attachSkill");
  }

  // ---------- U-048 client verbs: integration connect flows, session environment, session import
  // ----------

  /**
   * {@code POST /api/integration/{id}/connect/command} - start a command-line connect attempt (body
   * {@code {methodID, label?}}: {@code methodID} required, {@code label} omitted when {@code
   * null}). The answer is the started attempt as a LENIENT map - the {@code Integration.Attempt*}
   * wire shapes stay unmodelled (slice-1 precedent); its {@code attemptID} is the handle for
   * polling and aborting.
   */
  default Map<String, Object> startIntegrationCommand(
      String integrationId, String methodId, String label) throws OpencodeException {
    throw new UnsupportedOperationException("startIntegrationCommand");
  }

  /**
   * {@code POST /api/integration/{id}/connect/key} - connect with a static key/token (body {@code
   * {key, label?}}: {@code key} required, {@code label} omitted when {@code null}). The answer is
   * the created connection as a lenient map.
   */
  default Map<String, Object> startIntegrationKey(String integrationId, String key, String label)
      throws OpencodeException {
    throw new UnsupportedOperationException("startIntegrationKey");
  }

  /**
   * {@code POST /api/integration/{id}/connect/oauth} - start an OAuth attempt (body {@code
   * {methodID, label?}}). The generic verb under {@link #beginProviderOauth(String)}'s convenience
   * flow, which picks the first OAuth method itself; the answer is the started attempt ({@code
   * attemptID}, {@code url}, {@code instructions}, {@code mode}) as a lenient map.
   */
  default Map<String, Object> startIntegrationOauth(
      String integrationId, String methodId, String label) throws OpencodeException {
    throw new UnsupportedOperationException("startIntegrationOauth");
  }

  /**
   * {@code GET /api/integration/{id}/connect/command/{attemptID}} - a command attempt's current
   * status (poll use), as a lenient map.
   */
  default Map<String, Object> integrationCommandAttempt(String integrationId, String attemptId)
      throws OpencodeException {
    throw new UnsupportedOperationException("integrationCommandAttempt");
  }

  /**
   * {@code GET /api/integration/{id}/connect/oauth/{attemptID}} - an OAuth attempt's current status
   * (poll use), as a lenient map.
   */
  default Map<String, Object> integrationOauthAttempt(String integrationId, String attemptId)
      throws OpencodeException {
    throw new UnsupportedOperationException("integrationOauthAttempt");
  }

  /**
   * {@code POST /api/integration/{id}/connect/oauth/{attemptID}/complete} - finish an OAuth attempt
   * (body {@code {code?}}; a {@code null} code sends an empty object - some flows complete without
   * one). The answer is the created connection as a lenient map.
   */
  default Map<String, Object> completeIntegrationOauth(
      String integrationId, String attemptId, String code) throws OpencodeException {
    throw new UnsupportedOperationException("completeIntegrationOauth");
  }

  /**
   * {@code DELETE /api/integration/{id}/connect/command/{attemptID}} - abort a command attempt.
   * 404/409 are tolerated as already-gone (expired, completed or aborted elsewhere) - the outcome
   * the caller wanted.
   */
  default void abortIntegrationCommandAttempt(String integrationId, String attemptId)
      throws OpencodeException {
    throw new UnsupportedOperationException("abortIntegrationCommandAttempt");
  }

  /**
   * {@code DELETE /api/integration/{id}/connect/oauth/{attemptID}} - abort an OAuth attempt;
   * 404/409 tolerated as already-gone (see {@link #abortIntegrationCommandAttempt(String,
   * String)}).
   */
  default void abortIntegrationOauthAttempt(String integrationId, String attemptId)
      throws OpencodeException {
    throw new UnsupportedOperationException("abortIntegrationOauthAttempt");
  }

  /**
   * {@code PUT /api/session/{sessionID}/environment} - FULL-REPLACE the session's environment
   * variables (body {@code {variables: {...}}}; a {@code null} or empty map CLEARS the environment
   * - the required {@code variables} member is always sent). There is NO GET counterpart on the
   * wire: callers must source the current values elsewhere before calling, because anything omitted
   * here is removed.
   */
  default void replaceSessionEnvironment(String sessionId, Map<String, String> variables)
      throws OpencodeException {
    throw new UnsupportedOperationException("replaceSessionEnvironment");
  }

  /**
   * EXPERIMENTAL {@code POST /api/experimental/session/import} - import a session from
   * caller-assembled {@code info} and {@code messages} (the counterpart of {@link
   * #exportSession(String)}; body {@code {info, messages, location?}}, required {@code [info,
   * messages]}). {@code location.directory} scopes the import the same way {@link
   * #createSession(String, Path)}'s location BODY does and is omitted when the directory is {@code
   * null}. The imported session comes back as a lenient map.
   */
  default Map<String, Object> importSession(
      Map<String, Object> info, List<Map<String, Object>> messages, String directoryOrNull)
      throws OpencodeException {
    throw new UnsupportedOperationException("importSession");
  }

  /**
   * {@code GET /api/event} - the SSE stream of events across all projects. The parser maps each
   * frame's {@code data} payload and {@code location.directory} into {@link OpencodeEvent}. Returns
   * a not-yet-started {@link OpencodeEventStream}; the caller owns {@code start()} and {@code
   * stop()}.
   */
  default OpencodeEventStream getGlobalEvents(
      Consumer<OpencodeEvent> sink, Consumer<Boolean> connectionListener) {
    throw new UnsupportedOperationException("getGlobalEvents");
  }
}
