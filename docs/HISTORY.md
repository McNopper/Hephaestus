# History

## About this document

- **Kind:** `doc` / changelog - the chronological record of milestones,
  sessions and findings.
- **Read by:** anyone reconstructing *why* the current state is what it is;
  **written by:** maintainers.
- **Related:** `ROADMAP.md` (current state and open work). Historical
  evolution is kept **only** here.

## H0 — Consolidation ✅ 2026-08-17

Full reactor build green (~181 Java + 105 JS). Root hygiene, path
independence, `ActivityTracker` port. See git history for detail.

## H1 — Task board on Maven storage ✅ 2026-08-18

Store + tools landed 2026-08-17; v2 + mojos + dogfood landed 2026-08-18.
Dogfood cutover: `hephaestus` project seeded, S-01 carried the first
delivery tickets. Operational lesson: MCP servers started by a session
outlive config changes — restart sessions so tools rebind. The stdio tasks
server holds the tasks/tools jars open — during builds use
`-Dmaven.clean.failOnError=false` or stop the server PIDs.

## H2 — Eclipse surfaces ✅ 2026-08-18

Board + Fleet views, provider logos, Server view. Code-level; live UI check
rides the deferred Eclipse pass.

## H3 — Scale & depth ✅ 2026-08-18

Plural connections with virtualized viewers, SSE-driven fleet completion,
session detail window, chat abort/tool-parts/copy-code, first CDT
ProjectContext + markers bridge.

## H4 — CDT integration & chat polish ✅ 2026-08-18

Code-level; live checks ride the deferred pass.

## H5 — opencode deep integration ✅ 2026-08-23 (waves 1–6)

Every endpoint the client calls exists in the opencode v1.18.21 spec; the
entire previously-unused surface was consumed (TUI take-over, permissions
queue, command/shell, find/file, session lifecycle, project/vcs, config
PATCH, provider auth, global events). Six waves in one day.

## H6 — Dataflow V-pipeline ✅ functionally complete 2026-08-23

Stage field + advance/send-back, readiness machinery, V-pipeline board with
unmissable blocked state, per-stage fleet dispatch with SelfClaimPrompt.
Adopted as async pipeline (no phase gates).

## H7 — Chat-first control plane (adopted 2026-08-25)

Chat is the PRIMARY interface; Eclipse views are conveniences. `fleet_*`
MCP tools over stdio; store is the ground truth (never chat-rooted).
First cut landed 2026-08-25.

## Session 2026-08-25 — docs reconciliation

Split contracts.md/domains.md; review-wave defect fixes (32 files); docs
aligned with repo reality via four audit agents; positioning note (the
harness is deliberate weight for complex projects; the plain TUI suffices
for simple ones).

## Milestone P — Permissions & safety ✅ 2026-08-26 (S-04)

`fleet_permissions`/`fleet_permissions_answer` tools; the PermissionQueue
wired into the headless engine; generated server passwords
(`FleetControl.resolvePassword`); auto-dispatch defaults hardened
(`AutoDispatch.of(4, 5, false)`). Also landed: GitHub Actions CI
(`verify.yml`, windows-latest), `ServerVersionPin` (1.18.21),
store auto-sync after headless launches, staged live smoke suite
(`FleetLiveSmokeTest`), context-menu spike (U-001).

## Milestone V — First real fleet run ✅ PASSED 2026-08-28

The marker-file smoke (V-007) ran end-to-end: spawn/auth → pre-claim commit
→ worktree → executor worker (1345 tokens, $0.00) → completion detection →
merge-back → artifacts + `fleet actuals` → store auto-sync (which also
committed and pushed). **Seven defects found live, all fixed:** B-001
(worktree discovery by branch ref, not path); readiness probes didn't
authenticate (401s); the fixed 5-minute prompt cap killed longer runs;
`/session/status` busy-only semantics (absence = idle, TWICE — in the
poller AND in isComplete); the missing pre-claim commit (merge refused over
the engine's own dirty ticket file); the 90s store-clean flake (the sync
staged the TaskStore's transient `.lock` file — dirty forever once staged).
The quickstart landed as `docs/fleet-quickstart.md`.

## Session 2026-08-29 — watchdog redesign

Prompt POST on its own thread; probe-authoritative completion; stall
= idle-and-silent only; `fleet_job_details`; merge guard proven live
(W-004 auto-committed; a lazy worker refused honestly). Navi chain 4/6
stages MERGED (R/S/A/D verified against the pinned binding table).

## Session 2026-09-13 — review + rubberduck + opencode-docs + hardening

Store git discipline path-scoped to `.harness/tasks` (repo-wide `add -A`
auto-committed+pushed unrelated WIP). Watchdog v2 (busy resets the stall
clock; permission waits pause it; budget timeout aborts). Peer store writes
committed before merge. `SelfClaimPrompt` explicit write scope. opencode API
verified stable 1.18.21→1.18.30 (pin bump recommended with an OpenAPI
`/doc` smoke; `prompt_async`, `DELETE/PATCH /session/:id`, `/children`
available since our pin). Stop-list confirmed. Full-repo docs consistency
audit applied. Evening session: F-001 (release-on-failure + readiness
BLOCKED>RUNNING + total-failure contract), R2 RepoGate, R3 (drain-then-kill -
crash cleanup), F-002 (`fleet_reset`, merge reaping, startup
reconciliation), F-003 (cross-engine dispatch guard via atomic marker file)
— all landed, tested, pushed.

## Session 2026-09-16 — the board goes empty

Parallel-wave session: four agent workstreams landed (peer-job Fleet view,
pristine Board labels + icons, store hardening with line quarantine,
chat-web polish) plus the live-complaint fixes - chat late-reply recovery
(a timed-out POST no longer strands a still-busy session; the watcher
settles from history, Stop stays armed, 30-min cap aborts), the model pin
(enabled_providers whitelist), and task_doctor (store lint as the 22nd
task_* tool). MCP endpoint token auth (G-003); U-005 type badges, B-002
peer-write Board visibility (watcher checksum, sprint auto-select,
repo-adoption root), U-007 live busy-session icons, U-002 batch C
(open-in-editor via temp-file FileStoreEditorInput - IStorageEditorInput is
gone from the platform - plus the MCP-servers dialog), G-004 tuning sweep
completed. V-006 fleet daemon slices a+b: authed TCP core, FLEET_DAEMON
stdio proxy with detach semantics, detached launcher; default stays off.
An independent clean-architecture review ran over the session diff; every
MUST/SHOULD finding fixed with regression tests (UI-thread store locks,
quarantine gap, x-friends coupling, mutable knob statics, read-side
materialization). Full reactor green throughout; documentation aligned
(README with/without-Eclipse matrix, JDK 21 everywhere, daemon quickstart).
Remaining: in-Eclipse verification pass only.

## Session 2026-09-20 - the wave runs, and the loop shows its teeth

Board focused on autonomy (wave-2026-09-20: reliability bugs B-004..B-007,
V-semantics U-029/030/031, features U-021/023/026/034 + new U-036/U-037).
B-006: dispatch reclaims stale merged branch residue in
GitWorktreeManager.createGuarded (5 real-git pins; 27/27 reactor green) -
the four-ticket stage-boundary stall class is gone, and it proved itself
live within the hour (B-004's stale merged branch reclaimed at dispatch).
The first full wave after the v2 migration then exposed the next layer:
TEN workers stalled identically (PT5M idle-silent). Root cause: opencode
resolves local MCP commands relative to the SESSION directory, worker
sessions live in worktrees, worktrees carry no target/ jars - every worker
silently lost its task_*tools and spiraled into hand-replicating store
semantics until the watchdog fired. Fixed in both MCP launchers
(worktree-aware resolution via git common-dir; verified by an MCP
handshake from inside a worktree). Second live gap: v2 completion
detection missed a FINISHED session - B-007's requirements worker
completed and reported, then got stall-aborted, and the settle never
merged its uncommitted deliverable (rescued by hand as 475d164; pinned on
B-008, which also tracks the PT30M budget killing busy U-024). U-024's and
U-030's WIP rescued on wip/* branches; the other stalls likewise. New
tickets: U-036 (daemon default flip), U-037 (live auto-dispatch
acceptance), U-038 (graceful full-stack shutdown - JDK-upgrade trigger;
includes the engine-addressing bug: a waves_stop via chat MCP hit the
chat's LOCAL engine, not the daemon), U-039 (chat session+model
persistence across restarts), U-040 (Fleet view as a tree), U-041 (v2
subagents+console tasks parity), U-042 (v2 background tasks), B-008
(watchdog semantics). Daemon lifecycle is scripted now (drive/status/stop
over the TCP protocol; docs updated: AGENTS.md, fleet-quickstart).

## H7.1 - Hardening, waves and the v2 migration (2026-09-14 to 2026-09-23)

The engine's reliability era. 2026-09-14: the production-readiness sweep
(G-001..G-006), UI batches A-C, the cross-process git/admission gates and the
first live deployment. 2026-09-16: the tuning-table sweep (G-004) and the V-006
fleet daemon slices. 2026-09-20: the v1 to v2 API migration (27/27 green,
commit df28c93), the waves-era run that filed B-008..B-013 plus U-036..U-043,
and host discipline adopted: "opencode or Eclipse - everything else is
reinventing the wheel". 2026-09-21: the v2-only cleanup cross-checked against
the live 2.0.11 service. 2026-09-22: new-machine bring-up (machine traps fixed,
cb82e17) and the no-hidden-work rule. 2026-09-23: the defect wave resolved
(B-008/B-011/B-012/B-013 - message-ordering normalization and the Turns
completion judge), the JobManager everywhere move, and v2/TUI feature parity
(plan mode = the plan agent, permission-ask recovery, background tasks,
T-004/T-005 chat surfaces). Tickets are the record of each finding.

## H8 - v2 capability alignment - 2026-09-25

Strict reuse policy audited against the live `GET /openapi.json` contract
(130+ operations, docs/opencode-v2-adoption.md): a capability comes from the
first tier that has it - opencode v2, then Eclipse, our own code only where
neither host has the thing; capability parity, not TUI simulation. Adopted:
session rename, background, shells, snapshots, fork, schema-driven forms
(the declared Form.Field types drive the typed Form.Reply answer), context
usage, permission REST reconciliation (floor semantics, wired into the
watchdog), the v2 worktree API for peer job reconstruction, MCP management
verbs. Quality: mojibake repaired repo-wide (124 sequences), B-010 (prose is
never paths), G-004 (timeout failures name their knob), javadoc placements.
Paired verification law (AGENTS.md): verification criteria are created and
linked at definition-stage entry. T-006 verified live (Defender exclusions:
git spawns ~22 ms). Squashed to one commit on top of v0.1.0 for push; the
sliced review trail is on wip/slices-v2-adoption. Remaining v2 rows stay in
the adoption matrix as 'adopt next'.

## H9 - Stage-aware acceptance and the wave hardening pass - 2026-09-29

- **B-007 stage-aware acceptance** (the big one): `StageEvidence` beside
  `VStages` is the single per-stage evidence matrix all three checkpoints
  consult (FR-005) - definition legs accept ticket/doc/store work and never
  trip the merge gate (the U-026 false rejection is regression-pinned),
  implementation keeps the AC-path rule, test-* stages expect tests/goldens.
  Store-side deliveries count as produced work (the settle check gained the
  `allowEmptyDiff` allowance), reviewer doubt round-trips to the ORIGINATOR
  (`review doubt retry (1/1)`, one per stage visit) before anything blocks,
  and the review prompt quotes the matrix row. Paired tests: StageEvidenceTest
  (one row per V stage), ReviewDoubtTest, StageAwareAcceptanceTest,
  ReviewDoubtRoutingTest, plus the git-level empty-branch allowance case.
- **Board polish pack (U-028)**: nine directional chevron connectors along
  the V reading order (derived from VStageLayout) and WIP counts - per
  column and board-wide on the readiness badge - strictly a count, no
  WIP-limit concept (BoardPolishPackTest).
- **O-002 project actions**: New project / Reset project on the Board store
  row (scaffold + explicit-confirm wipe of ONE project; ProjectActionsTest) -
  no more hand-deleting task-store files.
- **U-034 auto-deploy**: Eclipse-facing merge-backs trigger the reactor
  build + dropins refresh asynchronously (AutoDeploy + auto-deploy.ps1);
  red builds never deploy and surface as NEEDS-HUMAN; the user is told
  "restart Eclipse" only when jars landed.
- **U-045/B-005 shutdown + launcher hardening**: the `fleet_shutdown` tool
  and `eclipse/fleet-stop.ps1` complete U-038's one-action surfaces; both
  stdio launchers stage their jars into versioned dirs (the B-005 class of
  build-vs-running-server corruption is gone on the living processes).
- **U-026** requirements leg delivered (docs/requirements/U-026-v-flow-visibility.md)
  and the chain advanced to `system`; **U-030** coherence pass aligned 11
  skill/agent files with wave terminology and the autonomy contract.
- **Review leg run over the 17-ticket in-review queue**: 13 accepted
  (B-006, B-008, B-011, B-012, B-013, T-001, U-010, U-016..U-020, U-022 -
  the U-022 store record's conflict markers repaired), 4 sent back blocked
  with precise gaps (T-004/T-005/T-009/U-009). Store truth-up also closed
  verified-landed work (U-011, B-004, U-015) and retired U-024 (the daemon
  is gone).

## H10 - The autonomous feature-completion round - 2026-09-29 (afternoon)

Four parallel workers on disjoint file lanes, gated centrally, one amend:

- **Board polish complete**: equal column growth on resize (U-033 - root cause:
  style-only GridData never set grabExcess), refresh-on-activate via a 5s rate
  gate + visible freshness stamp (U-035), the Board Shutdown button wired
  through a new FleetLauncher seam to the public TaskFleet.shutdownForMaintenance
  (U-045's last surface; engine-less shutdown parks the gate directly).
- **U-046 slice 2 - the v2.0.19 surface gets its UI**: Saved-permissions manager
  (list + remove), read-only Integrations view, v1-migration banner,
  Attach-skill in Session Details (SkillInfo gained the id; the attach body is
  {"skill": id} per the official spec - the OpenAPI's "id" member is a msg_
  anchor, caught before shipping a 400), and Suggest-title via generateOnSession
  (prefills Rename; never auto-renames).
- **U-047 TUI parity - chat side**: /init /help /thinking (the /help list derives
  from the same registry recognition uses - it cannot drift), @-file fuzzy
  references in the composer (U-012; existing client fs/find, no content
  injection), chat continuity across restart (U-039: last session + model in
  DialogSettings, primary-view restore, silent degrade), and /share + /unshare as
  honest not-implemented notices - the v2 TUI itself toasts "Sharing is not
  implemented for V2 sessions yet" (verified against its source).
- **Attention parity**: jface NotificationPopup (the org.eclipse.ui.notification
  package does not exist in the 2026-06 target - verified, not guessed) +
  Display.beep, off by default like the TUI; permission asks, session errors and
  completed sessions classified from the live event stream via the existing
  public OpencodeConnection seam; IStartup-registered, zero edits to existing
  views. QUESTION kind reserved until a form-ask SSE type is confirmed.

Also this round: deploy of the morning commit to C:\eclipse-cpp, six tickets
claimed and closed in the store, and the roadmap now reflects the true
remainders (U-043 deliberately deferred - it changes core store semantics).

## H11 - The full-surface round (quota-split) - 2026-09-29 (afternoon)

Five parallel workers landed wave 1, then the shared model quota died mid-wave-2;
the orchestrator (this session's model) completed the remaining four lanes and the
gate caught what unverified worker output hides (7 test bugs, all fixed in-review):

- **U-048 - the v2 surface remainder is complete**: integration connect flows
  (command/key/oauth with attempt polling + abort in the Integrations dialog),
  the fleet watchdog long-polls session/wait (deadline-aware window, anti-spin,
  pause-while-asks-pending, poll fallback; 204 = settled), Session Details marks
  viewed, two-phase revert/undo/commit actions, environment full-replace dialog,
  session import with preview. waitForSession verb + 10 integration/env/import
  verbs (16 component tests).
- **U-041 - subagents and console/shell tasks for every session**: nested under
  their parent in the Server view AND Session Details AND the Fleet tree; shell
  tasks carry status/exit and their output tail opens in an Eclipse console
  (Session Details) or an in-board dialog (the board bundle has no ui dep).
- **U-040 - the Fleet view is a tree**: engine -> wave -> job (ticket badges in
  the Board's U-005/U-006 language) -> session -> subagents -> shells, live
  activity per node, tokens/cost rolled up, level-appropriate actions, peer
  engines as a named first-class root.
- **U-026 - V-flow visibility**: per-card stage progress (visited/10), the
  stage-journey trace in ticket details (advance/send-back/pass with reasons),
  the wave digest. Caught a real defect: TicketRow.stageDepth() NPE'd on
  role-untrackable tickets (List.of().indexOf(null)) - one such ticket crashed
  the entire board refresh; fixed null-safely with a regression test.
- **U-014 - chat prompts**: evaluation first (banner path existed); the in-chat
  permission dialog (one per request, current session only), answerable
  question-form cards polled while a send is in flight (no form-ask SSE type
  exists), pending-state notices. @alias reference roots merged into the
  @-dropdown (empty catalogs degrade).
- **O-001 - repo-driven self-configuration remainder**: the OpenCode repo
  nature + the Board's "Adopt repo..." action (root .project writer, nested-
  project refusal with the auto-discovery explanation, pruned scan).
- **T-003 root-caused (upstream)**: v2 renames the per-server off-switch to
  `disabled` and silently drops the legacy `enabled` key (normalize.ts +
  mcp/index.ts citations in docs/new-machine-setup.md); our opencode.json now
  spells "disabled": true for fleet. Also landed: the mojibake repair sweep
  (AGENTS.md carried QUINTUPLE damage; TaskStore.java's comment triangles
  forensically reversed with round-trip proof), the PTY-host finding (no TM
  Terminal in the target; no stdin REST route - parked), and a build.ps1
  3-arg Join-Path fix (PS 5.1 broke with JAVA_HOME set).

## H12 - v0.1.1 and the coherence review - 2026-09-29 to 2026-10-02

**v0.1.1** (annotated tag on `04f5013`, 2026-09-29) = v0.1.0 + the H8-H11 rounds
(`98ad91b`) + **T-010**: the chat (and every `sendMessage` caller) settled a turn
at the boundary BETWEEN two tool calls - the narration step was complete with
`finish=tool-calls`, the first tool part terminal, and the 2 s quiet window
elapsed while the second tool ran; the Eclipse panel rendered only the 68-char
narration while the server held the full answer. `Turns.replyEvidence` now
rejects evidence whose finish reason is tool-calls (the regression test replays
the live wire shape).

The **coherence review** of the released state (2026-10-02: three read-only
review lanes plus an engine/store lane) found the release less consistent than
its green gate suggested:

- **Mojibake regression shipped in v0.1.1.** `BoardView.java` was clean at
  v0.1.0 and double-encoded by a Windows PowerShell 5.1 edit later in the same
  round that ran the H11 repair sweep - user-visible on the Board toolbar (the
  Auto/Waves toggles), the readiness badge, the legend and the tooltips.
  Repaired segment-wise (73 runs, plus a test comment and three fleet comments
  in the store) and guarded: `check-architecture.ps1` layer 3 fails the gate on
  double-encoded UTF-8 in the harness sources and docs.
- **The task store had silently lost a ticket.** A direct store-write script
  (2026-09-29) replaced every `ts` substring with its timestamp: U-045 became
  unparsable (the `story_points` key, the Artifacts/Comments headers, the JSON
  `ts` keys) and vanished from every read while `task_doctor` said ok; U-028 and
  U-034 artifact refs were corrupted; U-030/U-034/U-036 stayed done-but-blocked.
  Reversed exactly; `task_doctor` now reports unparsable ticket files; AGENTS.md
  gained a write-discipline rule.
- **Fabricated traceability removed.** The 2026-09-29 backfill had given two
  implementation tickets (W-007/W-008) the tester role, inventing verification
  pairs for W-001; corrected, together with W-005's invalid role.
- **Readiness:** done tickets that entered the V pipeline mid-way no longer
  read WAIT_UPSTREAM forever (now NOT_APPLICABLE); a done downstream of an
  upstream in rework still waits, then goes STALE.
- **Gate:** the architecture check runs once per reactor, as QUALITY.md always
  said (it ran in all 27 modules); its path exclusions now work on Linux.
- **Store hygiene:** three abandoned waves closed (U-037 back to the backlog),
  wrong artifact paths fixed, unresolvable ones annotated on their tickets.
- **Handed off, not fixed:** five documented mechanisms exist only as library
  methods that tests call (stage pass-through, resolution-first ticks,
  archive-aware readiness, auto-archive on close, the `inputs changed:`
  markers); the fleet MCP server ships disabled while the docs present it as
  ready; AGENTS.md, the audit skill and the tool define traceability three
  different ways. The open work is in ROADMAP.md (*Coherence debt*) [that
  section was removed in 7ee665b, 2026-11-18 - all rows resolved] and the
  store.

## H13 - The coherence wave - 2026-10-02

E-006 executed as **wave-2026-10-02**: 25 tickets across 12 parallel
file-lane workers (subagents), one orchestrator running the single central
gate - the repo's biggest parallel round. Every doc, skill and agent now
describes what the engine actually does; the small engine defects the review
found are fixed; the bigger wiring work is decomposed and queued
(chunk-small rule, adopted this wave: one ticket = one independently
verifiable change).

**Engine and store gains:** `task_remove_artifact` (the 23rd `task_*` tool)
and a task_doctor check that `file`/`path` artifact refs resolve under the
repo root - its first run caught three wrong refs (B-012, H-001, H2-001).
`RuntimeTuning` is seeded from `FleetTuning`, so `FLEET_STALL_TIMEOUT_MS` /
`FLEET_TICKET_BUDGET_MS` finally take effect and abort messages name the knob
that applied. One task-store root for the Board and the `eclipse-build`
endpoint (`TasksRootResolution` moved to core, the activator bridges the
resolved root). ui's mirrored view/command ids routed through
`SessionViewIds`. MCP connect/disconnect/remove carry the repo location (they
acted on the home instance before). Fleet sessions are titled
`[<id>] …` / `[<id>] review: …`. The worker prompt teaches the
`clarification:` loop before blocking. The clang-tidy lane clears its log per
run; `build.ps1`'s JDK registry lookup works (the read-only `$home`
assignment); the opencode-tasks mojo is invocable as documented;
`plugin_customization.ini` ships no machine path (enforced by a new
check-architecture layer).

**Docs:** AGENTS.md truth pass (fleet ships disabled; pump runs in whichever
host starts it; FAIL routing; NEEDS-HUMAN; traceability = role+epic today) +
a **Debugging discipline** section (the 2026-09-23 retro's six rules, adopted

- its 5 s output-drain window is 60 s now). READMEs, INSTALL, ARCHITECTURE,
QUALITY, DISTRIBUTED-FLEETS, chat-web/mojo READMEs, the runbooks and the
adoption matrix made current; `docs/status-quo-review.md` and
`docs/process-retro-2026-09-23.md` deleted (history below);
`eclipse/ROADMAP.md` retired into this file; every requirements doc carries a
per-FR delivery status (delivered / not delivered with ticket / amended).

**Recorded late** (folded from the retiring files and lane hand-offs):

- **Releases as events:** v0.1.0 = `0e008e2` ("the platform does the
  plumbing: JobManager everywhere, daemon retired" - the 2026-09-23 V-006
  daemon retirement). T-004/T-005/T-009 were re-accepted in the 2026-09-29
  review round. The `wip/slices-v2-adoption` branch named in H8 no longer
  exists.
- **2026-09-14, first real deploy-dev.ps1 deployment** (from
  status-quo-review + the install-recovery runbook): a p2 reconciliation
  interrupted mid-start left the Eclipse install with a damaged profile -
  instant "Unable to acquire application service" exits, `bundles.info`
  stripped, relative `reference:file:` entries in `config.ini`. Four bugs no
  headless test caught, fixed the same day; the first: `CoreActivator.start()`
  eagerly built `OpencodeConnection`/`ConnectionsManager` before the instance
  area existed (fixed with lazy OSGi ServiceFactory registrations). The full
  four-bug list is preserved on ticket T-018; the recovery steps live on in
  `docs/eclipse-deploy-recovery.md`.
  (Cross-note 2026-11-26: the relative `reference:file:` entries above were
  not the damage per se - a bare relative `osgi.bundles` line is what
  framework-admin itself writes and it boots (live-verified 2026-11-23;
  `docs/eclipse-deploy-recovery.md` step 1); what broke was an entry that did
  not resolve, so `bundles.info` was never read.)
- **2026-09-23 quality campaign** (from QUALITY.md): SpotBugs found the
  weak-randomness trio (MCP token, spawn password, fleet password), a
  hash-absolute-value hazard, floating-point equality, platform-default
  encodings, a swallowed exception and a dead store; CPD found seven
  copy-pasted blocks; the tests found a starve-the-pool defect in the then-new
  worker conversion. All fixed at the root, zero suppressions.
- **2026-08-15, M1-M3** (from ARCHITECTURE.md): M1 client split (69 tests
  moved, core.tests deleted, the Eclipse-import ban); M2 chat-web extraction;
  M3 the bridge contract checks.
- **2026-09-25 adoption wave** (from the adoption matrix): six parallel
  client methods were added and removed again as duplicates of the existing
  surface - the lesson ("a capability audit MUST include our own layers")
  survives as the doc's standing rule. Operational recipe kept: a server
  stuck at `status:failed` revives via
  `POST /api/experimental/mcp/{name}/connect?location[directory]=<repo>`.
- **Phases 0-6, pre-H0** (from eclipse/ROADMAP.md, now retired): toolchain
  presets; core/ui/cdt bundles; feature + p2 repo; spawn + connect modes;
  readiness probe + retry; JVM shutdown hook (no orphaned servers); the
  unified Server view (Agents/Sessions nested by parentID, live via SSE).

**Interruptions during the wave:** the opencode service restarted mid-wave
(2.0.19 -> **2.0.21**; endpoint smoke + pin bump = U-063) - the restarted
`tasks` MCP server served the 23-tool jar before the gate even ran, a
live dogfood of U-053. One worker started the quality gate itself; the run
was terminated by the orchestrator (the gate is centralized per dispatch;
a gate over a mid-edit tree measures noise).

## H14 - The decisions round - 2026-10-07

The four parked questions and the flow doctrine were decided, and the
batch implemented what is testable now:

- **Decisions:** D-001 traceability = three signals (role+epic, own V-journey,
  test artifacts; `pm` counts as a definition) - **landed as U-070** with
  `via`/`self_verified` rows and anti-inflation tests; D-002 release versioning
  = set the real version on the release commit, tag, bump (T-030 queued);
  D-003 STALE = structured-input changes only, folded into U-052; D-004
  **revised the same day** - NO model ids are committed anywhere (the k3 pins
  for rubberduck and graphics-expert were removed; agents reference tiers and
  each setup resolves via `/models`).
- **Flow doctrine recorded in AGENTS.md:** the flow is either **along the V**
  or **horizontal for validation** - the reporting lines. Success divides the
  result and passes it further; a block returns to the origin where a
  requirement can clarify it; the loop is automatable to a degree because the
  harness tracks effort (`fleet actuals:`) and results (ticket artifacts).
- **Research:** `docs/spice-alignment.md` maps the harness onto ISO/IEC 15504
  / Automotive SPICE - process x capability dimensions, work products as
  evidence, problem-resolution loops - and states what is deliberately not
  adopted (assessor bureaucracy).
- **Landed and deployed this round:** U-064 (background from the composer),
  B-024 (progress-aware reply budget - no more "Send failed 300s"), U-063
  (pin 2.0.21 + surface snapshot), U-065 (columnar cards in every Group-by
  mode - status/type/blocked all emoji, no card images, click-to-sort
  on every card column - replacing
  the composed-string cards). Also this round: hover tooltips across the
  board (status definitions, lane/blocked counts, column sort help), the
  chat queue as a numbered table with emoji actions (U-071/U-074, plus
  docs/emoji-vocabulary.md), the per-stage model policy with dialog
  pickers (U-072/U-073: run override > ticket model > stage > server
  default), a competitive-landscape review plus the
  animated V-model GIF embedded in the README (docs, U-076/U-077), and
  **blocked is now a STATE** (U-067/U-068/U-069: 7-status enum with
  resume_to, legacy flag files migrate on read, every transition runs
  through Task.enterBlocked/leaveBlocked, commit enforces the invariant,
  surfaces read the state - pulled forward mid-round; the same round also
  fixed the standing rule into AGENTS.md: 'No hacks - always the
  proper solution').
- **Queued next round:** U-052 (inputs-changed stamp),
  T-030 (release script), U-075 (why the TUI feels faster - a measured
  investigation), the tester guide (`docs/TESTING.md`) that this round
  added for external testers.

## H15 - The V-enforcement round - 2026-10-11

The process contract - seven rules (the requirements
for this round) - landed across agents, skills and the harness as wave S-07
(U-078..U-082). The framing: *an automated ASPICE process using
software agents; the maintainer only adds the requirements.*

- **Definition stages cannot exit bare (U-080):** `task_advance` rejects a
  requirements/system/architecture/design exit with zero recorded artifacts
  (a rationale doc counts; `passStage` stays the no-impact route), and
  `task_doctor` lints legacy done/in-review definition tickets without one -
  the "architecture was not done" detective.
- **Top-down coverage is automatic (U-079):** the dispatch prompt injects the
  governing UPSTREAM DEFINITIONS (epic-chain tickets + artifact refs), raises
  GOVERNING DEFINITION MISSING on a "done" upstream with nothing recorded,
  and forces non-bug work with nothing above it at all to write the missing
  abstraction first. The prompt also carries the coverage, done-as-verdict
  and right-leg-proof protocol lines plus the two-loop routing table.
- **Evidence beats labels (U-081):** readiness reports WAIT_UPSTREAM for an
  upstream that claims done with no artifact ("record it with
  task_add_artifact first"); backfilling unblocks the downstream. Across
  gates #20-#22 this rule caught ~16 of the round's OWN test fixtures that
  claimed unproven upstreams - the harness enforcing its process on its own
  developers before it ever enforced it on a fleet.
- **Done is a gate verdict, not a claim:** artifact - coverage (upstream ids
  cited) - every acceptance criterion verified - quality gate ran; the worker
  claims `in-review`, the reviewer checks the four boxes, "it works" is proven
  on the paired `test-*` stage (rule 6/7 of the contract).
- **The horizontal loop became an agent tool (U-082):**
  `task_report_horizontal` (24th task_* tool) lands a failed validation at the
  V-level pair (test-design -> design), and the reviewer's FAIL verdict routes
  by stage kind - verification stages sideways, definition stages vertical,
  first stage/unstaged blocked in place. The right leg is a ladder of
  validation (unit -> implementation ... acceptance -> requirements) whose
  failures cross, never slide down.
- **Docs:** all ten software-*/test-software-* skills carry a Stage Contract
  (persistent artifact + coverage step + two-trigger routing; the test skills
  state "left leg = persistent truth, right leg = validation"); the four
  worker/reviewer agents carry the four-box contract; AGENTS.md has the
  V-enforcement block; `docs/spice-alignment.md` maps the enforcement onto
  SPICE work products; README states the ASPICE framing and the scope model
  (requirements = scope, sub-scopes via epics, human only on scope change).
- **Research (independent, background):** no shipped harness combines these
  mechanisms - Spec Kit / AWS Kiro gate at prompt level, Rel(AI)Build is
  deterministic but un-V-paired, the IBM iX V-model agent blueprint exists on
  paper only (`docs/competitive-landscape.md` for the prior round; sources in
  the research synthesis).

## H16 — v0.2.0 released — 2026-11-14

The first post-pipeline release, cut by the harness's own release mechanics
(`eclipse/releng/release.ps1`, D-002) after the U-110 arc removed the fleet
engine. The round since H15:

- **The linked stage pipeline (U-110):** the FleetRunner, the dispatch waves,
  the fleet tool surface and the wandering-V verbs
  (`task_advance`/`task_send_back`/`task_pass_stage`/`task_report_horizontal`)
  were removed; tickets are stationary, stages link by `basis`/`epic`,
  completion divides into the downstream children, and ONE unified
  `ticker-v` schedule walks the whole V in canonical order.
- **Store contract:** done-time artifact guard (a definition-stage done
  without artifacts is refused), basis-chain readiness, plan-then-claim,
  `auto_archive` on `task_close_sprint` (U-060), `task_todo` and
  `task_links` (up/down/back) — the tool surface consolidated 24 → 19.
- **Intake discipline:** the owner posts requirements and bugs; the
  Product-Owner seat agent (`product-owner`) registers and verifies and
  never implements; Build belongs to the machine; the owner can override.
- **Reliability:** the tasks stdio launcher resolves gate-stable jars
  (dropins -> targets -> staged, B-027) and the MCP reconnect recipe
  (`POST /api/experimental/mcp/tasks/connect`) revives a dead server
  without restarts; deploy-dev remains a reconnect event.
- **Docs as documentation:** AGENTS.md doctrine re-based on the linked
  model, ROADMAP rewritten around the release definition, contracts.md
  carries the mental model, the fleet docs marked RETIRED, the coherence
  sweep aligned every live doc; lint clean throughout.

## H17 — the tasks-MCP reliability round — 2026-11-15

The tasks MCP was dying under the wave load; the round fixed it at the root
and made the ticker enable/disable reliable:

- **T-044 (the crash class):** the stdio serve loop catches **Throwable per
  request** — a handler Error (stale jars mid-flight, store contention)
  answers -32603 and the loop keeps serving; the regression test poisons a
  handler and proves the loop survives (`StdioServerTest`, 7 green).
- **T-052 (the cycling, root cause):** the task store relocated **out of the
  watched `.opencode` config tree** to `.harness/tasks` (78+ references) —
  the store writes no longer trip opencode's config reload, which cycled the
  MCP server. PROVEN by observation window: **5 transport deaths per 28 min
  before vs 0 deaths in 55+ min after, under heavier load**. The doctor's
  silent repo-root skip under the new layout found by its own regression
  tests and fixed (`repoRootOrNull`, tasks.tests 192 green).
- **The ticker enable/disable made reliable:** the self-healing watchdog
  (`.harness/ticker-watchdog.ps1`, a scheduled task every 5 min, survives
  reboots) reconciles the ticker-v schedule with the desired-state flag
  (`.harness/ticker-state.json`); enable re-arms through the cycling,
  disable is durable. The enable/disable procedure documented in the
  stage-pipeline skill.
- **The wave:** ticker-v's passes ran the first full verdict cycle on the
  hardened server — 22+ tickets done with review verdicts, the division
  cascade minted (T-101..T-114, the CP children T-057..T-094), the system
  and test children fulfilled, one honest verification FAIL (T-051 → the
  W-008 scratch-tree loss) caught, escalated, re-delivered as T-054
  (committed this time), re-verified PASS, and the chain closed. A-002's
  FAIL escalated the actor-stamping gap to the system basis (the re-spec
  landed and verified).
- **Process:** the intake discipline landed (the product-owner seat agent,
  the workers implement); the lint-clean requirement moved into the
  fulfillment brief; the autonomy spectrum and the release-cadence ruleset
  documented (T-042/T-041).

## H18 - v0.4.0 released - the TUI visible-surface arc - 2026-11-16

Owner objective for the day: review what the opencode TUI/GUI shows the
user, give Eclipse the same functionality and visibility (context window,
current goal, …), and align the tabs/views with that functionality and
wording. Delivered, live-accepted by the owner's clicks, and released the
same day:

- **T-148 (review):** `docs/tui-visible-surface-review.md` - every TUI
  surface with source `file:line` citations, probed wire contracts, gaps
  G1-G6; scope split confirmed (chat = the TUI surface; tabs/views = the
  harness layer).
- **T-149 (status strip):** context usage (`517.2K (49%)`), session cost
  (`$9.96`) and the goal chip (`goal` / `goal paused` / `goal met`) pinned
  above the chat input, with the goal dialog (objective/status/reason +
  pause/resume/clear over the fire-and-forget `{name,text}` command - never
  `runCommand`, which would poll 60 min for a reply that never comes); goal
  synthetic messages render as the TUI's `◎` notice rows instead of
  full-text assistant bubbles. Gates: ChatSessionControllerTest 144/144,
  ContextUsageTest 9/9, T149 contract tests 6/6, chat-web checks green;
  live: intercept `status strip rendered …` ×N, `goal dialog opened:
  status=complete` (owner click), JS ERROR 0.
- **T-151 (Context block):** Session Details shows the TUI's verbatim
  `Context / 1,234 tokens / 57% used / $9.96 spent` under the header, over
  the new shared `ContextUsage` seam (both surfaces derive from it and can
  no longer drift); consumes the previously **unconsumed** `getSessionContext`
  (live shape probed: `{data:[contextItems]}`); live intercept:
  `context=833,393 tokens | 79% used | $9.96 spent`.
- **Live defect caught by the owner's screen check:** the goal-notice retry
  invoked the UI-thread-only `Display.timerExec` from a background job →
  "Invalid thread access" error dialog; fixed at the owning layer -
  `Host.schedulePoll` marshals through `asyncExec` with a disposed-display
  guard (`84d9b99`), hardening the U-014 form poller's first arm too.
- **Release:** D-002 via `eclipse/releng\release.ps1 -ReleaseVersion 0.4.0
  -Push` — CI green locally first (lint / D-004 / `clean verify` / SCA,
  plus the `-Pquality` release gate), annotated tag `v0.4.0`, `Prepare
  0.4.1-SNAPSHOT`, push re-ran the full CI through the hook; deployed to
  the local Eclipse (10 jars) and acceptance-clicked live (Eclipse kept
  minimized, interception-only discipline).
- **Docs/currency:** chat-web bridge table completed (T-147 + T-149 rows),
  TESTING checklist rows, feature-matrix parity rows, emoji vocabulary
  (◎/◈), adoption matrix (context row moved to consumed), T-150's §4b
  wording-alignment table with the two-goal rule and the `Shell tasks`
  wording decision.
- **Registered next:** T-152 (usage-limits surface — live probe recorded:
  `{workspace, budgets[{limit, spent, scope, per, coverage, resetsAt}]}`),
  T-153 (model-combo detail), ROADMAP row for launched shells in the
  server browser.

## H19 - v0.4.1 tagged - 2026-11-17

Tag cut and pushed; no GitHub release published. Build guard (T-177), pre-release
docs-equals-code alignment, the stageless-verdict lane and the stage encoded in the
ticket name (50 commits since v0.4.0).

## H20 - v0.4.2 tagged - 2026-11-18

Tag only. opencode 2.3.2 pin bump; the schedule surface migrated to automations
(T-178); deploy recorded as a release-definition step.

## H21 - v0.4.3 tagged - 2026-11-18

Tag only. `eclipse-build` reverted (deprecated); lint scoped to tracked files
(T-184); chain-safe archive sweep landed (T-183).

## H22 - v0.4.4 tagged - 2026-11-20

Tag only. The `epic` field removed (basis is the chain edge); basis-only doctor
and release-blocker fixes; owner feedback round on views.

## H23 - v0.4.5 tagged - 2026-11-20

Tag only. The seven-state status model: both backlogs removed, Board and docs
rekeyed (T-202).

## H24 - v0.4.6 - 2026-11-23

Published GitHub release "the CI-stability patch". Coverage-manifest gate made
environment-tolerant so both CI legs pass, opencode 2.4.0 adopted, the V-lane wave
closed every non-owner ticket, docs-code alignment sweep (T-210..T-215). The
precedent for "releases must be visible under Releases".

## H25 - v1.0.0 - the first coherent post-pipeline release - 2026-11-27

The initial release of ROADMAP's release definition, cut when all nine conditions
held and published on GitHub (commit `3b2662e`). A rubberduck review and its fix
lanes preceded it, and phase 4 (the trial on a new project) followed the cut.

## H26 - v1.0.1 - the store-invariants patch - 2026-11-30

Published patch cut on the owner's directive before the end of the day, carrying
the stable status quo after the trial experiments.

## H27 - v1.1.0 - the store-invariants minor - 2026-12-06

Published minor ("commit and push as a minor release"): a new engine verb and
readiness-semantics changes (durable references, the readiness trio) on
opencode v2.4.5. Commit `855c5b9`.

## H28 - v1.2.0 - the December wave - 2026-12-20

Published minor on opencode 2.6.6: the interactive terminal host, post-abort
reclamation, five UI consumers, in-place ticker edits, context usage read from
server truth and the chain-marker hardening. Cross-checked on Eclipse 2026-12
(4.42) before the cut; commit `fc6f9c1`.

## H29 - the harness declared done - 2026-12-25

The owner declared the harness done and closed all remaining tickets ("let define
the harness as done, so [all] remaining tickets are done", commit `d3c9101`).
Six acceptance instances are done by the owner's declaration, their check lines
not run at the keyboard; eight features, fixes and measurements are
`not-implemented`. A chain-safe sweep archived every remaining ticket (40 files,
none skipped) and the working set was empty. The Status section of ROADMAP.md
defines maintenance mode: no work is generated on its own, new work starts from
a goal the owner asks for, and opencode is adopted on demand.

## H30 - the maintenance-mode documentation pass - 2026-12-25 (T-318)

Opened on the owner's request to "optimize, consolidate the documents in
this harness", the day the harness was declared done. The pass removes the
document features that kept generating work of their own and builds on the
audit of 2026-11-26 (T-229) instead of repeating it. No document was merged or retired.
An earlier draft of this entry gave the reason as a hard rule: 103 of the 149
documents and support files outside the store are cited as ticket artifacts and
the store's write verbs refuse archived tickets. The review found that too
strict: this lane's rule 1 allowed listing the citing tickets in evidence
instead, so a file carried in full could have moved. The result stands on the
merits: V-pairs are structure, dated records are not carried elsewhere, and the
retired fleet documents are deliberate pointer paths.

- **The docs index stopped carrying a census.** `docs/README.md` had restated
  its file count in every adoption round - eight values between 2026-12-01
  and this session (90, 91, 92, 93, 94, 96 and 97 committed, 98 in the
  working tree) - and was one short the whole time: at `d3c9101` it read
  "97 files: 71 Markdown documents ... plus 26 support files", while
  `git ls-files docs` returned 98 (72 Markdown, 26 support), the group table
  having left out the index itself. The census, the table's count column, the
  per-cluster counts and the note that explained the earlier discrepancy are
  gone. The index now gives the three `git ls-files` commands that count the
  directory and says that the newest API snapshot is the one with the highest
  version in its name.
- **Counts that had already gone false or been refitted.** `docs/TESTING.md`
  called the build "green (27 modules)"; the reactor builds 26 projects (the
  summary of 2026-11-30 and today's root POM agree). "22 tools" stood in
  `.opencode/docs/contracts.md`, `eclipse/ARCHITECTURE.md` and
  `eclipse/INSTALL.md`, last changed on 2026-12-01 when the durable-ref work
  added `task_migrate_refs`. The agent count in the root `README.md` and the
  skill and agent counts in `.opencode/docs/domains.md` were of the same
  kind. Each now points at the list or the command that gives the number.
- **Line-number citations.** 226 were counted across the tracked documents.
  The 216 in dated records stay as they are, and 2 are worked examples about a
  hypothetical project rather than citations. The 8 in live documents that
  cited this repository's source now name the symbol or the section instead:
  `StageReadiness.of`, `GoalIntake.capture`, the `task_create` case of
  `TaskToolProvider.dispatch`, `Find-ServerJar` in `eclipse/tasks-tools.ps1`,
  and the `guards` section of `eclipse/releng/release.ps1`. The product-owner
  agent's example of "live" GOAL roots named T-217 and U-112, archived on
  2026-12-20 and 2026-12-25; the example went with the citation.
- **Moved here from the docs index, in substance:** the Phase-A audit of
  2026-11-26 counted 64 prose documents, a re-count with `git ls-files docs`
  gave 70 Markdown files at the time, and the audit's own buckets summed to
  331 of the 332 tracked Markdown files then - one file sat outside its map.
- **Not done, by rule.** `AGENTS.md` was inventoried (65 units over 523
  lines: 88 lines of plain doctrine, 390 of doctrine wrapped in ticket and
  date references, none of pure narrative) but not tightened - the per-rule
  mapping the doctrine file demands was more than this pass could complete
  rigorously. The inventory and a proposed diff are recorded on T-318.
- **Moved from AGENTS.md (the AGENTS.md follow-up):** two pieces of dated evidence that stood twice and once there are now stated once, here. The U-111 acceptance evidence (the AE-6 comment on the archived ticket): requirements T-031, linked system child A-001, engine verdicts throughout - the stage-pipeline arc ran through its engine verdicts. The worked example beside it (2026-11-14): an unattended ticker-v run drove the wave end-to-end and the owner's review and acceptance cut release v0.2.0 (H16 records the release itself).
