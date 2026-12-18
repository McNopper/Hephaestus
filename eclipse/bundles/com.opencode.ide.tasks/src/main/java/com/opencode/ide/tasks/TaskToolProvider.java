package com.opencode.ide.tasks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.opencode.ide.tools.McpTool;
import com.opencode.ide.tools.McpToolResult;
import com.opencode.ide.tools.ParamError;
import com.opencode.ide.tools.ToolProvider;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The task-board pack of the {@code eclipse-build} MCP server: the {@code task_*} tools over the
 * {@link TaskStore} (one Markdown file per task under {@code <root>/<project>/}). Tool-per-tool
 * these replace the retired Python {@code pm} MCP server ({@code pm_*} tools) with identical
 * semantics - claim ordering and null-when-empty, lax update rules, traceability pairing - so
 * worker agents and the {@code pm-*} skills keep working after a pure rename. The pipeline is the
 * LINKED stage graph (U-110): tickets are born in their stage, {@code task_create} links them to
 * their basis ({@code basis} = the upstream work product), and completing a ticket divides it into
 * linked downstream tickets. {@code task_readiness} exposes the {@link StageReadiness} dispatch
 * verdicts so the stage tickers can ask what's runnable right now.
 *
 * <p>Parameter names keep the historical {@code ticket_id}/{@code project} spellings for
 * compatibility with existing agent prose ("task" and "ticket" name the same thing; the store calls
 * them task files).
 *
 * <p>Error channel: missing/ill-typed parameters raise {@link ParamError} (JSON-RPC -32602); domain
 * errors (not found, invalid value, bad state) return {@link McpToolResult#error(String)} text
 * results. A claim that finds nothing returns the JSON literal {@code null} - worker loops
 * terminate on it, exactly as with the pm server.
 */
public final class TaskToolProvider implements ToolProvider {

  private static final Gson PRETTY =
      new GsonBuilder().setPrettyPrinting().serializeNulls().create();
  private static final List<McpTool> TOOLS = buildTools();

  private final Path root;

  /**
   * @param root the store root; each {@code project} argument addresses a subdirectory. Use {@code
   *     .harness/tasks} of the repository the agents work in (the stdio launcher defaults to that
   *     relative to its working directory).
   */
  public TaskToolProvider(Path root) {
    this.root = root;
  }

  @Override
  public String language() {
    return "tasks";
  }

  @Override
  public List<McpTool> tools() {
    return TOOLS;
  }

  @Override
  public McpToolResult call(String toolName, JsonObject arguments) {
    JsonObject args = arguments == null ? new JsonObject() : arguments;
    try {
      return dispatch(toolName, args);
    } catch (TaskStore.NotFound | TaskStore.Invalid e) {
      return McpToolResult.error(e.getMessage());
    } catch (TaskStore.UncheckedIo e) {
      return McpToolResult.error("task store IO error: " + e.getMessage());
    }
  }

  private McpToolResult dispatch(String name, JsonObject a) {
    TaskStore store = new TaskStore(root);
    switch (name) {
      case "task_create":
        {
          TaskStore.CreateSpec spec =
              new TaskStore.CreateSpec(
                  reqStr(a, "title"),
                  optStr(a, "description", ""),
                  orDefault(optStr(a, "type", null), "task"),
                  orDefault(optStr(a, "role", null), "developer"),
                  orDefault(optStr(a, "priority", null), "medium"),
                  a.has("story_points") ? reqInt(a, "story_points") : 0,
                  strList(a, "acceptance_criteria"),
                  strList(a, "labels"),
                  orDefault(optStr(a, "id_prefix", null), "T"),
                  a.has("blocked") && !a.get("blocked").isJsonNull() ? reqBool(a, "blocked") : null,
                  optStr(a, "blocker", null),
                  optStr(a, "basis", null),
                  optStr(a, "review", null));
          String project = reqStr(a, "project");
          Task created = store.create(project, spec, optStr(a, "stage", null));
          String model = optStr(a, "model", null);
          if (model != null) {
            created = store.update(project, created.id, Map.of("model", model));
          }
          return json(created.toJson());
        }
      case "task_get":
        return json(store.get(reqStr(a, "project"), reqStr(a, "ticket_id")).toJson());
      case "task_list":
        {
          String status = optStr(a, "status", null);
          List<Task> out =
              store.list(
                  reqStr(a, "project"),
                  optStr(a, "role", null),
                  status,
                  a.has("blocked") && !a.get("blocked").isJsonNull()
                      ? reqBool(a, "blocked")
                      : null);
          if ("ready".equals(status)) {
            // T-032: the standalone backlog tool folded into the list - the
            // prioritized order is the ready-queue contract
            out.sort(TaskStore.prioritized());
          }
          JsonArray arr = new JsonArray();
          out.forEach(t -> arr.add(t.toJson()));
          return json(arr);
        }
      case "task_update":
        {
          // C-M1-1 (acceptance-run design, T-095/T-127): stage: is immutable
          // V-pipeline ownership (U-110) - set at creation by division
          // (task_create), never rewritten through the actor verb surface.
          // The Board's owner override mutates stages in-process, not here.
          if (a.has("stage")) {
            throw new TaskStore.Invalid(
                "stage: is immutable V-pipeline ownership (U-110) - it is set at"
                    + " creation by division (task_create) and never rewritten;"
                    + " tickets are stationary");
          }
          Map<String, Object> changes = new LinkedHashMap<>();
          for (String field :
              List.of(
                  "title",
                  "description",
                  "type",
                  "status",
                  "story_points",
                  "priority",
                  "role",
                  "model",
                  "assignee",
                  "acceptance_criteria",
                  "labels",
                  "basis",
                  "review")) {
            JsonElement v = a.get(field);
            if (v == null) {
              continue;
            }
            if (v.isJsonNull() && "story_points".equals(field)) {
              continue; // cannot null an int; leave unchanged (pm parity)
            }
            changes.put(field, v); // explicit nulls pass through and clear the field
          }
          return json(store.update(reqStr(a, "project"), reqStr(a, "ticket_id"), changes).toJson());
        }
      case "task_set_blocked":
        return json(
            store
                .setBlocked(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqStr(a, "blocker"),
                    optStr(a, "by", null))
                .toJson());
      case "task_clear_blocked":
        return json(
            store
                .clearBlocked(reqStr(a, "project"), reqStr(a, "ticket_id"), optStr(a, "by", null))
                .toJson());
      case "task_route_review_doubt":
        return json(
            store
                .routeReviewDoubt(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqStr(a, "reason"),
                    optStr(a, "by", null))
                .toJson());
      case "task_stage_agents":
        return json(PRETTY.toJsonTree(store.stageAgents(reqStr(a, "project"))));
      case "task_set_stage_agent":
        return json(
            PRETTY.toJsonTree(
                store.setStageAgent(
                    reqStr(a, "project"), reqStr(a, "stage"), optStr(a, "agent", null))));
      case "task_claim":
        {
          Task claimed =
              store.claim(
                  reqStr(a, "project"),
                  reqStr(a, "role"),
                  orDefault(optStr(a, "status", null), "ready"),
                  optStr(a, "by", null));
          return json(claimed == null ? JsonNull.INSTANCE : claimed.toJson());
        }
      case "task_release":
        return json(
            store
                .release(reqStr(a, "project"), reqStr(a, "ticket_id"), optStr(a, "by", null))
                .toJson());
      case "task_add_comment":
        return json(
            store
                .addComment(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqStr(a, "comment"),
                    optStr(a, "by", null))
                .toJson());
      case "task_add_artifact":
        return json(
            store
                .addArtifact(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqStr(a, "kind"),
                    reqStr(a, "ref"),
                    optStr(a, "note", ""),
                    optStr(a, "by", null))
                .toJson());
      case "task_remove_artifact":
        return json(
            store
                .removeArtifact(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqInt(a, "index"),
                    optStr(a, "by", null))
                .toJson());
      case "task_todo":
        {
          String action = reqStr(a, "action");
          Task t;
          if ("add".equals(action)) {
            t =
                store.addTodo(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqStr(a, "text"),
                    optBool(a, "done", false),
                    optStr(a, "by", null));
          } else if ("toggle".equals(action)) {
            t =
                store.toggleTodo(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqInt(a, "index"),
                    optStr(a, "by", null));
          } else if ("remove".equals(action)) {
            t =
                store.removeTodo(
                    reqStr(a, "project"),
                    reqStr(a, "ticket_id"),
                    reqInt(a, "index"),
                    optStr(a, "by", null));
          } else {
            throw new ParamError("parameter 'action' must be add, toggle or remove");
          }
          return json(t.toJson());
        }
      case "task_links":
        return json(PRETTY.toJsonTree(store.links(reqStr(a, "project"), reqStr(a, "ticket_id"))));
      case "task_board":
        {
          JsonObject o = new JsonObject();
          store
              .board(reqStr(a, "project"))
              .forEach(
                  (status, tasks) -> {
                    JsonArray arr = new JsonArray();
                    tasks.forEach(t -> arr.add(t.toJson()));
                    o.add(status, arr);
                  });
          return json(o);
        }
      case "task_archive_done":
        {
          Map<String, Object> r =
              store.archiveDone(
                  reqStr(a, "project"), optStr(a, "by", "chat"), optStr(a, "before", null));
          JsonObject o = new JsonObject();
          JsonArray moved = new JsonArray();
          ((List<String>) r.get("archived")).forEach(moved::add);
          JsonArray skipped = new JsonArray();
          ((List<String>) r.get("skipped")).forEach(skipped::add);
          o.add("archived", moved);
          o.add("skipped", skipped);
          return json(o);
        }
      case "task_traceability":
        {
          Map<String, Object> out = store.traceability(reqStr(a, "project"));
          return json(PRETTY.toJsonTree(out));
        }
      case "task_readiness":
        {
          JsonArray arr = new JsonArray();
          for (Map<String, Object> row : store.readiness(reqStr(a, "project"))) {
            arr.add(PRETTY.toJsonTree(row));
          }
          return json(arr);
        }
      case "task_doctor":
        {
          JsonObject o = new JsonObject();
          JsonArray arr = new JsonArray();
          store.inconsistencies(reqStr(a, "project")).forEach(arr::add);
          o.add("inconsistencies", arr);
          o.addProperty("ok", arr.isEmpty());
          return json(o);
        }
      case "task_migrate_refs":
        {
          Map<String, Object> out =
              store.migrateArtifactRefs(reqStr(a, "project"), optBool(a, "dry_run", false));
          return json(PRETTY.toJsonTree(out));
        }
      default:
        return McpToolResult.error("unknown tool '" + name + "'");
    }
  }

  private static McpToolResult json(JsonElement payload) {
    return new McpToolResult(PRETTY.toJson(payload), false);
  }

  // -- parameter extraction -------------------------------------------------

  private static String reqStr(JsonObject a, String key) {
    JsonElement e = a.get(key);
    if (e == null || e.isJsonNull()) {
      throw new ParamError("missing required string parameter '" + key + "'");
    }
    if (!e.isJsonPrimitive()) {
      throw new ParamError("parameter '" + key + "' must be a string");
    }
    return e.getAsString();
  }

  private static String optStr(JsonObject a, String key, String dflt) {
    JsonElement e = a.get(key);
    if (e == null || e.isJsonNull()) {
      return dflt;
    }
    if (!e.isJsonPrimitive()) {
      throw new ParamError("parameter '" + key + "' must be a string");
    }
    return e.getAsString();
  }

  private static boolean optBool(JsonObject a, String key, boolean dflt) {
    JsonElement e = a.get(key);
    if (e == null || e.isJsonNull()) {
      return dflt;
    }
    if (!e.isJsonPrimitive()) {
      throw new ParamError("parameter '" + key + "' must be a boolean");
    }
    return e.getAsBoolean();
  }

  private static int reqInt(JsonObject a, String key) {
    JsonElement e = a.get(key);
    if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
      throw new ParamError("parameter '" + key + "' must be an integer");
    }
    try {
      return e.getAsInt();
    } catch (NumberFormatException ex) {
      throw new ParamError("parameter '" + key + "' must be an integer");
    }
  }

  private static boolean reqBool(JsonObject a, String key) {
    JsonElement e = a.get(key);
    if (e == null || !e.isJsonPrimitive()) {
      throw new ParamError("parameter '" + key + "' must be a boolean");
    }
    return e.getAsBoolean();
  }

  private static List<String> strList(JsonObject a, String key) {
    List<String> out = new ArrayList<>();
    JsonElement e = a.get(key);
    if (e == null || e.isJsonNull()) {
      return out;
    }
    if (!e.isJsonArray()) {
      throw new ParamError("parameter '" + key + "' must be an array of strings");
    }
    for (JsonElement item : e.getAsJsonArray()) {
      if (!item.isJsonPrimitive()) {
        throw new ParamError(
            "parameter '"
                + key
                + "' must be an array of strings"
                + " (null and nested items are rejected)");
      }
      out.add(item.getAsString());
    }
    return out;
  }

  private static String orDefault(String v, String dflt) {
    return v == null ? dflt : v;
  }

  // -- schemas ---------------------------------------------------------------

  private static List<McpTool> buildTools() {
    List<McpTool> out = new ArrayList<>();
    String roleDesc =
        "Discipline that owns/claims the task. Known roles: architect, developer, "
            + "tester, pm, cpp-engineer, graphics-engineer (extensible - any non-empty string accepted).";

    out.add(
        new McpTool(
            "task_create",
            "Create a task (ticket) in a project - born ready (or paused while its basis is open),"
                + " or blocked when blocked=true (U-067: the status moves to blocked and"
                + " resume_to remembers the birth state).",
            schema(
                new String[] {"project", "title"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("title", strP());
                  obj.add("description", strP());
                  obj.add("type", enumP(Task.VALID_TYPES));
                  obj.add("role", strP(roleDesc));
                  obj.add("stage", stageP());
                  obj.add(
                      "model",
                      strP(
                          "fleet model override: provider/model[#variant]; omitted = server default"));
                  obj.add("priority", enumP(List.of("low", "medium", "high", "critical")));
                  obj.add("story_points", intP());
                  obj.add("acceptance_criteria", arrP());
                  obj.add("labels", arrP());

                  obj.add("id_prefix", strP());
                  obj.add("blocked", boolP());
                  obj.add(
                      "blocker",
                      strP(
                          "Required with blocked=true: why the ticket is born blocked (U-067: "
                              + "status moves to blocked, resume_to remembers the birth state"
                              + " (ready/paused))."));
                  obj.add(
                      "basis",
                      strP(
                          "U-110: the BASIS work product this ticket derives from - the id of the"
                              + " upstream ticket whose completion spawned it (the derivation edge"
                              + " of the linked stage pipeline); omit for entry-stage tickets."));
                  obj.add(
                      "review",
                      strP(
                          "human | ai - who must verdict this ticket: human = the OWNER's verdict"
                              + " (first/last stage only), ai/absent = the engine review pass"
                              + " (T-155)."));
                })));
    out.add(
        new McpTool(
            "task_get",
            "Get one task by id.",
            schema(
                new String[] {"project", "ticket_id"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                })));
    out.add(
        new McpTool(
            "task_list",
            "List tasks, optionally filtered by role/status/blocked.",
            schema(
                new String[] {"project"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("role", strP(roleDesc));
                  obj.add("status", enumP(Task.VALID_STATUSES));
                  obj.add("blocked", boolP());
                })));
    out.add(
        new McpTool(
            "task_update",
            "Update mutable fields of a task (id/created_at/history/comments are protected;"
                + " stage is immutable ownership - U-110).",
            schema(
                new String[] {"project", "ticket_id"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("title", strP());
                  obj.add("description", strP());
                  obj.add("type", enumP(Task.VALID_TYPES));
                  obj.add("status", enumP(Task.VALID_STATUSES));
                  obj.add("story_points", intP());
                  obj.add("priority", enumP(List.of("low", "medium", "high", "critical")));
                  obj.add("role", strP(roleDesc));
                  obj.add(
                      "model",
                      strP(
                          "fleet model override: provider/model[#variant]; explicit null clears it"));
                  obj.add("assignee", strP());
                  obj.add("acceptance_criteria", arrP());
                  obj.add("labels", arrP());

                  obj.add(
                      "basis",
                      strP(
                          "Re-point the derivation edge (U-110): an upstream/derivation ticket id,"
                              + " validated live+archive; explicit null clears - the sanctioned"
                              + " correction route (owner rule 2026-11-19: re-joining is a VERB,"
                              + " not a hand edit). The two-direction pairing gate (T-266) refuses"
                              + " a test-* ticket joining another right-leg ticket: a test-*"
                              + " ticket's basis is its HORIZONTAL definition partner."));
                  obj.add(
                      "review",
                      strP(
                          "human | ai - who must verdict this ticket (T-155); explicit null"
                              + " clears back to the ai/engine default; human only on the"
                              + " first/last stage."));
                })));
    out.add(
        new McpTool(
            "task_set_blocked",
            "Mark a task blocked with a reason (orthogonal flag).",
            schema(
                new String[] {"project", "ticket_id", "blocker"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("blocker", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_clear_blocked",
            "Clear the blocked flag on a task.",
            schema(
                new String[] {"project", "ticket_id"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_route_review_doubt",
            "Route an UNCLEAR review verdict back to the originator: the ticket returns to ready"
                + " for one retry per stage visit ('review doubt retry (n/N)' history marker); a"
                + " doubt recurring inside the same stage visit escalates it to blocked"
                + " (needs-a-human). Requires a staged ticket.",
            schema(
                new String[] {"project", "ticket_id", "reason"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("reason", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_stage_agents",
            "The store-backed per-stage dispatch agent map (stage -> agent, U-104): what the ticker"
                + " spawns each stage's workers with; an empty map means every stage uses its"
                + " default agent definition (the STAGE-AGENT MAP).",
            schema(
                new String[] {"project"},
                obj -> {
                  obj.add("project", strP());
                })));
    out.add(
        new McpTool(
            "task_set_stage_agent",
            "Set (or clear with a blank agent) the dispatch agent for one V stage - configurable"
                + " from the chat/Board without file edits (U-104); rejects a non-V stage loudly.",
            schema(
                new String[] {"project", "stage"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("stage", strP());
                  obj.add("agent", strP());
                })));
    out.add(
        new McpTool(
            "task_claim",
            "Atomically claim the next matching task (-> in-progress). Different agents get different tasks. Returns null when nothing is claimable.",
            schema(
                new String[] {"project", "role"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("role", strP(roleDesc));
                  JsonObject status = enumP(List.of("ready"));
                  status.addProperty(
                      "description", "Only ready, unassigned tickets are claimable.");
                  obj.add("status", status);
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_release",
            "Release a task back to ready (so another agent can pick it up).",
            schema(
                new String[] {"project", "ticket_id"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_add_comment",
            "Append a comment to a task.",
            schema(
                new String[] {"project", "ticket_id", "comment"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("comment", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_add_artifact",
            "Record where a produced artifact lives (file/git/path/url/doc) so the next agent can find it.",
            schema(
                new String[] {"project", "ticket_id", "kind", "ref"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("kind", enumP(List.of("file", "git", "path", "url", "doc")));
                  obj.add("ref", strP());
                  obj.add("note", strP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_remove_artifact",
            "Remove a task's artifact by 0-based index (correcting a wrong ref: remove it, then re-record "
                + "via task_add_artifact).",
            schema(
                new String[] {"project", "ticket_id", "index"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("index", intP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_todo",
            "Manage a task's todos: action=add (text, done?) or action=toggle/remove (0-based index).",
            schema(
                new String[] {"project", "ticket_id", "action"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                  obj.add("action", strP());
                  obj.add("text", strP());
                  obj.add("index", intP());
                  obj.add("done", boolP());
                  obj.add("by", strP());
                })));
    out.add(
        new McpTool(
            "task_links",
            "The link graph around a ticket: up = the basis chain to the entry ticket; down = direct derivation children; back = siblings (same basis).",
            schema(
                new String[] {"project", "ticket_id"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("ticket_id", strP());
                })));
    out.add(
        new McpTool(
            "task_board",
            "Kanban grouped by status (all seven status columns always present - "
                + "owner model 2026-11-20: no backlogs).",
            schema(
                new String[] {"project"},
                obj -> {
                  obj.add("project", strP());
                })));
    out.add(
        new McpTool(
            "task_archive_done",
            "T-183: archive the board's DONE history chain-safely - every done ticket"
                + " no live basis-chain ticket still needs moves to _archive/ (project-wide variant"
                + " of U-060's rule); recent work stays. Optional 'before' (ISO-8601"
                + " instant) keeps tickets created at/after it visible. Reports archived + skipped"
                + " (id:reason).",
            schema(
                new String[] {"project"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("by", strP());
                  obj.add(
                      "before",
                      strP(
                          "ISO-8601 instant (e.g. 2026-11-14T00:00:00Z); only older done"
                              + " tickets are candidates"));
                })));
    out.add(
        new McpTool(
            "task_traceability",
            "Build a definition<->verification traceability matrix for a project: pairs by role+basis link, a ticket that walked both legs of the V (self-pair) and test-shaped artifacts; pm counts as a definition; rows carry via/self_verified.",
            schema(new String[] {"project"}, obj -> obj.add("project", strP()))));
    out.add(
        new McpTool(
            "task_readiness",
            "Per-ticket V-model dispatch readiness (H6): one {id, stage, kind, reason} row per ticket, ordered "
                + "by severity (STALE, BLOCKED, WAIT_UPSTREAM, RUNNING, READY, NOT_APPLICABLE) then id - "
                + "what's runnable right now.",
            schema(new String[] {"project"}, obj -> obj.add("project", strP()))));
    out.add(
        new McpTool(
            "task_doctor",
            "Store self-check (lint): reports ticket files the store cannot parse (invisible to every "
                + "other task_* read), inconsistent flag combinations per ticket (done but blocked, "
                + "an unknown status outside the seven-state model), forged chain markers (a stored "
                + "blocker claiming the reserved '[chain: ' prefix that is not the engine's minted "
                + "'[chain: <id>] ' marker with a live-or-archived origin) and file/path artifact refs that do not resolve "
                + "under their base - the repo root for repo-relative refs, the registered root for "
                + "../<root>/... refs (glob/brace/prose-like refs are skipped, and so is the plain-ref "
                + "check when the store root is not <repo>/.harness/tasks); ok=true when the store "
                + "is consistent.",
            schema(new String[] {"project"}, obj -> obj.add("project", strP()))));
    out.add(
        new McpTool(
            "task_migrate_refs",
            "T-271: rewrite the LIVE pool's file/path artifact refs into their durable form "
                + "(repo-relative inside the store's repo, ../<root>/... for a registered root) - "
                + "idempotent and re-runnable, so it also heals an absolute ref an older engine "
                + "records afterwards; history/comment lines, _archive and git/url/doc refs are "
                + "never touched. dry_run reports the changes without writing.",
            schema(
                new String[] {"project"},
                obj -> {
                  obj.add("project", strP());
                  obj.add("dry_run", boolP());
                })));
    return List.copyOf(out);
  }

  private interface Props {
    void accept(JsonObject props);
  }

  private static JsonObject schema(String[] required, Props fill) {
    JsonObject props = new JsonObject();
    fill.accept(props);
    JsonArray req = new JsonArray();
    for (String r : required) {
      req.add(r);
    }
    JsonObject schema = new JsonObject();
    schema.addProperty("type", "object");
    schema.add("properties", props);
    schema.add("required", req);
    return schema;
  }

  private static JsonObject strP() {
    JsonObject o = new JsonObject();
    o.addProperty("type", "string");
    return o;
  }

  private static JsonObject strP(String description) {
    JsonObject o = strP();
    o.addProperty("description", description);
    return o;
  }

  private static JsonObject intP() {
    JsonObject o = new JsonObject();
    o.addProperty("type", "integer");
    return o;
  }

  private static JsonObject boolP() {
    JsonObject o = new JsonObject();
    o.addProperty("type", "boolean");
    return o;
  }

  private static JsonObject arrP() {
    JsonObject o = new JsonObject();
    o.addProperty("type", "array");
    JsonObject items = new JsonObject();
    items.addProperty("type", "string");
    o.add("items", items);
    return o;
  }

  private static JsonObject enumP(List<String> values) {
    JsonObject o = new JsonObject();
    o.addProperty("type", "string");
    JsonArray arr = new JsonArray();
    values.forEach(arr::add);
    o.add("enum", arr);
    return o;
  }

  private static JsonObject stageP() {
    JsonObject o = enumP(VStages.STAGES);
    o.addProperty(
        "description",
        "V-model pipeline stage: definition leg (requirements, system, "
            + "architecture, design, implementation) then verification leg (test-implementation, "
            + "test-design, test-architecture, test-system, test-requirements).");
    return o;
  }
}
