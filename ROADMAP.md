# Hephaestus ROADMAP

## About this document

- **Kind:** `doc` / the forward-looking plan — open work only. The past
  lives in the changelog (`docs/HISTORY.md`); live status lives in the task
  store (`task_board`, project `hephaestus`).
- **Read by:** anyone planning the next step — human or agent; **written
  by:** maintainers with the product owner.
- **Related:** `AGENTS.md` (the process doctrine — where a row here
  contradicts it, `AGENTS.md` is right); `docs/HISTORY.md` (changelog);
  `docs/feature-matrix.md` (the shipped-state matrix); the task store
  (the status source of record - this file points at tickets, it does not
  duplicate their state).

## Status

**The harness is done and sits in maintenance mode** (owner, 2026-12-25). The
owner closed the last fourteen tickets that day ("let define the harness as
done, so [all] remaining tickets are done"); with that the store's open set
went to zero, and every ticket after that point is work the owner asked for.
The chain-safe sweep that followed moved every remaining ticket to
`_archive/` (40 files, none chain-held any longer once the acceptance
instances closed), so the working set was empty. The last release is `v1.2.0`
(2026-12-20) on opencode 2.6.6, built against the Eclipse 2026-06 target and
verified on Eclipse 2026-12.

Maintenance mode means three things:

- Nothing generates work on its own: no ticker-v record exists, both
  watchdog tasks are disabled, and a ticket is opened only when the owner
  asks for one.
- New work starts from a new goal, registered in the store as its own
  ticket. The Vision below is the standing direction, not an open item.
- Upstream opencode releases are adopted on demand rather than on a
  schedule; `docs/opencode-v2-adoption.md` records where the pin stands.

How the last tickets closed, so the record is not misread later:

- The six live-acceptance instances (T-161, T-162, T-165, T-167, T-171,
  T-173) are `done` by the owner's declaration. Their check lines were not
  run at the keyboard, and each ticket says so.
- T-040, T-156, T-194, T-195, T-196, T-315, U-013 and U-098 are
  `not-implemented`: the features, the fix and the measurements they asked
  for are not built. Closing T-315 leaves two chain-marker seams as known
  behaviour, described on that ticket.

## Vision

**Product Goal.** Any objective, stated in plain language, becomes verified
software: agents expand it along a V-model — every definition stage creates
its own verification pair, nothing is *done* until a gate proves it — and
walk it end-to-end, unattended, on opencode's substrate. The store keeps
every step an auditable event; the maintainer stays the exception handler,
never the dispatcher. Every run sits on the **autonomy spectrum**
(`AGENTS.md`, the operating model): the harness runs until this goal is
reached, releases are cut only where a human review accepts, and the owner
sets each run's position with two dials — the goal horizon (time-boxed vs
run-to-goal) and the review cadence.

**This section is the Product Goal** (the Scrum-Guide commitment for the
backlog): the long-term objective the whole store is ordered toward. GOAL
tickets are its governed decomposition - goal intake turns an owner
objective into one ticket, division expands it into the derivation tree.

One repository. Intelligence lives in `.opencode/` (agents, skills) and MCP
servers; the Eclipse plugin (`eclipse/`) is the harness: it hosts, services,
and observes agents working through the linked stage pipeline — stationary tickets,
the ticker-v schedule (halted since 2026-11-17), store-mediated coordination. The
maintainer uses Eclipse as PM + reviewer; agents self-organize via the task store.
**Prime rule: never build in the plugin what Hephaestus or upstream opencode
already provides.** For a simple project the plain opencode TUI suffices — this
harness is deliberate weight for complex projects, chosen on purpose.

## The durable core (D-005, amended by U-110)

The task store (coordination blackboard), the engine verdicts (done is a
gate verdict, not an agent's claim), the spawn cap, and the Eclipse host
integration. Everything below that layer — worktree lifecycle, session
retry/resume, model selection, scheduling, background-job accounting, the
permission-reply protocol — is adopted from upstream as it lands, never
rebuilt (evidence and per-vendor verdicts:
`docs/fleet-redundancy-review-2026-11.md`). The fleet engine was removed
outright in U-110, and the worktree layer with it (retired in T-306,
2026-12-18 — replaced by upstream worktrees + `location.scratch`); what
remains are the client's `listWorktrees`/`createWorktree`/`refreshWorktrees`
verbs (the service's `/worktree` API).

## Release definition

The release contract of the post-pipeline harness. Version number is
set on the release commit per D-002 (script: T-030); the script takes
an **explicit plain `X.Y.Z`** via its mandatory `-ReleaseVersion`
(the format guard rejects suffixed values; the bump to the next
version is a separate on-demand motion behind `-BumpNext` - doctrine:
`docs/release-cadence-architecture.md`, restated T-263 2026-11-30).
`v1.0.0` was cut under these conditions on 2026-11-27 and the patch
`v1.0.1` on 2026-11-30; the same nine gate every later cut. The release
is cut when all of the following hold:

1. **Store at steady state** — the working set carries open tickets only;
   done work flows to `_archive/` via the chain-safe `task_archive_done`
   sweep (U-060; the wave-close auto-archiver retired with the sprint model,
   T-202), and readiness consults the archive
   (U-059).
2. **Store correctness** - U-109 (nextId POST-FILTER prefix validation)
   closed; no known id/malformation bypasses.
3. **Docs coherent** — README, `eclipse/` docs, `AGENTS.md` and the skills
   read as documentation and match the code (2026-11-14 alignment pass;
   keep it true through the cut).
4. **Quality gate green** — `cd eclipse; .\build.ps1 clean verify
   -Pquality` on the release commit.
5. **CI decided** — GitHub Actions runs `.github/workflows/verify.yml` on
   every push/PR (restored by owner directive 2026-11-14, commit `61b9434`,
   closing T-027) and mirrors the local `releng/pre-push.ps1` steps; the
   local `clean verify -Pquality` gate stays the green-light authority for
   a cut.
6. **Live pass** — T-002, the standing end-of-arc Eclipse verification
   (owner at the keyboard).
7. **Arc closed** — U-111's engine verdict lands; the pipeline's acceptance
   chain (AE-6) is the release's process evidence.
8. **Cut** - `eclipse/releng/release.ps1 -ReleaseVersion <X.Y.Z>` (explicit
   argument, mandatory; format guard rejects suffixed versions) - the script
   runs the full gate, tags, and bumps on demand (`-BumpNext`).
9. **Deploy** - `eclipse/deploy-dev.ps1` with Eclipse closed, immediately
   after the cut (owner directive 2026-11-17: "this is the reason why i
   asked before we make a release" - a release is not delivered until the
   install carries it; v0.4.1 followed this: cut 16:0x, pushed, CI green,
   deployed to `C:\eclipse-cpp`, verified by byte-checking the deployed
   jars).

## Release path (ordered)

| Ticket | Why it gates the release |
|---|---|
| U-109 | ✅ done: store id correctness - the composed malformed-id bypass is closed |
| U-059 | ✅ done: archive-aware production readiness (all three production sites + `staleCause` pass the archive pool; per-host tests green) |
| T-007 | ✅ done: build perf phase 1 (target-platform diet, dev/gate profiles, jgit qualifier) - accepted 2026-11-18 (AC3 re-scoped) |
| T-008 | ✅ done: build perf phase 2 - hybrid test lane + coverage manifest (plain-surefire lane + coverage-manifest gate; accepted 2026-11-23 - no deferral to record) |
| T-027 | ✅ resolved: CI runs `verify.yml` on push (owner directive 2026-11-14, `61b9434`) |
| T-177 | ✅ done: build guard - concurrent-build cap + commit-headroom floor in `build.ps1` (owner directive 2026-11-17, landed so the gate and the cut can run without starving the machine) |
| - | store steady state (condition 1): `_archive/` holds the 4 chain-traversed nodes kept by the owner-directed purge of 200 archive entries (A-001, U-075, W-001, W-008; `6248c00`) plus the first chain-safe `task_archive_done` sweep of 2026-11-26 (T-217, `55fac09`: done work archived, `chain-needed` nodes skipped) and the second sweep of 2026-11-30 for the patch cut (6 archived: T-259/260/265/266/267/270; 46 `chain-needed` holds quoted in full on T-217; doctor `ok:true` both projects). The condition is judged against the store itself - a `task_archive_done` / `task_doctor` run and a `task_list` read of the working set - never against a count written in this file: the earlier "sweep still owed for the 185 done tickets" wording was obsolete the same morning it was written |
| U-110 / U-111 | ✅ the stage-pipeline arc closed: engine verdicts landed (U-111 done) |
| T-002 | the owner's live Eclipse verification pass (recurring, T-039 - non-blocking pattern) |
| - | release cut via `eclipse/releng/release.ps1 -ReleaseVersion <X.Y.Z>` (**human-only edge**, DENY-5: no machine actor runs it; the owner's explicit in-chat authorization is the go - v1.0.0 cut 2026-11-27, the patch cut 2026-11-30 - once the quality gate below is green on a clean tree) - then **deploy** via `eclipse/deploy-dev.ps1` (definition step 9, owner directive 2026-11-17) |

## Post-release backlog (adopt-and-govern)

Landed 2026-11-17; all five have since left the store's `in-review` set -
U-075 sits in `_archive/` as `done`, and U-102/U-104/U-105/U-052 do not exist
in the working set or the archive (purged per owner directive - their work
landed, e.g. U-104's `task_stage_agents` / `task_set_stage_agent` are in the
live tool registry). For the record, what each delivered:

- **U-102** - `fs.watch` probe-first verdict: the store is blind to the whole `fs.*` family, `TaskStoreWatcher` stays the single notification path.
- **U-104** - per-stage dispatch: ten `hephaestus-*` stage agent definitions + `task_stage_agents` / `task_set_stage_agent` (the store-settable STAGE-AGENT MAP).
- **U-105** - governed `/goal`: client-side intake to a requirements ticket, store-mapped pause/resume/clear, engine-only completion.
- **U-052** - `inputs changed:` markers (D-003 option B) - stamp + idempotent production-tick marker.
- **U-075** - TUI-vs-Eclipse responsiveness spike (report-only; interactive half parked as T-156).

Left as notes when the harness was declared done (no tickets behind them; see Status):

- **Pipeline continuation** - the ONE schedule ran the whole V and **halted on owner directive 2026-11-17** ("stop the ticker, implement here without subagents to become stable"): schedule deleted, durable disable in `.harness/ticker-state.json` (that state file was retired in T-293; the disable is now the absence of a ticker-v record, confirmed 2026-12-25), steward replied `HALTED`. Re-arming is `ticker-setup.ps1` (owner's call). Six stageless verdicts were owed when it stopped (T-091, U-052, U-075, U-102, U-104, U-105 - recorded as deferred-with-reason on T-177); they have since resolved out of the queue: **T-091 is `done`**, U-075 is archived `done`, and U-052/U-102/U-104/U-105 were purged per owner directive (their work landed). A-002/A-003/A-004: **done**.
- **T-176** - `eclipse-build` MCP endpoint never starts in a deployed Eclipse
  (minted from T-040's failed live pass) - **not-implemented: it will not
  land**; `eclipse-build` was deprecated and reverted 2026-11-18. T-040 is
  retired with it (`not-implemented`, 2026-12-25); a NEW Agent-Tools design,
  if ever wanted, starts from a new requirement.
- **Launched shells in the server browser** - keep the Server view's
  visibility of a session's launched shells first-class (owner requirement
  2026-11-16: "i also see the launched shells in the server browser"). Today
  that visibility rides the session activity/status plus Session Details'
  *Shell tasks* (U-041) and the chat's inline `!` strips (CP-02) - the Fleet
  tree that nested shells under sessions went away in U-110; add a dedicated
  shell row in the Server view if the activity feed is not enough. Wording
  per T-150 §4b (`Shell tasks` in tabs, `shells` only in the TUI-counts row).

## Active product lanes (pointers into the store)

The store is the status source; these are the lanes the open tickets cluster into, so "what is still to do" is readable here without re-counting tickets.
They are the durable lanes only - the working set beyond them (the v1.0.0 goal `T-217` and the tickets it branches into) is read from the store (`task_list` / the Board):

- **Chat TUI parity** — ✅ implementation lane closed: `T-059…T-070` (CP-04…CP-14) all **done** with their paired unit tests `T-071…T-082` (CP-01/T-057 and CP-02/T-058 landed earlier); their criteria tickets `T-170` / `T-172` (CP-03 `/btw`, CP-13 PTY probes) were built and are now **done**. *TUI parity is the floor* (Standing rules).
- **Acceptance-run / autonomy spectrum** — ✅ closed: `T-132`/`T-134`/`T-136`/`T-138` done with their test pairs `T-133`/`T-135`/`T-137`/`T-139` and the criteria tickets `T-108`, `T-124`, `T-126`, `T-128`, `T-131` - all nine FAIL round-trips reworked and re-verdicted PASS 2026-11-17.
- **Build perf** — ✅ closed: `T-007` (phase 1) and `T-008` (phase 2) both **done** - target-platform diet + dev/gate profiles + jgit qualifier, then the plain-surefire lane + coverage manifest.
- **Docs de-fleet & coherence** — ✅ closed: `T-087…T-092` all **done** (T-091 accepted after the ticker halt), `T-037` closed (rework PASS), umbrella `E-006` accepted (7ee665b: 47/47 children done, coherence rows resolved).
- **Gaps on record, not ticketed** - G2 (assistant footer parity) and G3 (subagent/shell live counts), from `docs/tui-visible-surface-review.md`. They stayed unticketed through the done-declaration and remain documented gaps there unless the owner reopens them.
- **opencode adoption & replacement** - registered 2026-12-13 (owner-ordered review + rubberduck): the verdicts live in the store as `T-283`-`T-294`, all **closed** by 2026-12-18 (the six consumers landed, the six verdicts recorded) - six consumer candidates, the `session.interrupt` ruling, the adoption-record integrity pass (false justifications + watch-list holes + fired revisit conditions), the W13 job-transport gap, the `contextUsage` replacement (server truth vs the TUI-port math), the ticker arming-surface migration and the MCP-resilience re-evaluation. Strict-policy core verdict: the store/steering/PM machinery **keeps** its necessity claim at 2.5.1 (zero task/ticket/todo routes in the 212-op contract); every KEEP row carries a quoted justification, every REPLACE row a probe gate. Detail: the tickets + `docs/opencode-v2-adoption.md`.
- **Owner-gated** - closed 2026-12-25 with the done-declaration (see Status): T-040, T-156, U-098, U-013 and the six `owner-acceptance` instances (T-161/T-162/T-165/T-167/T-171/T-173).
- **Awaiting a verdict** (store `in-review`) - none since 2026-12-25, when the six `owner-acceptance` instances closed. Should the set ever be non-empty again, its live membership is the store's answer (`task_list(status=in-review)` or the Board's in-review column), never a figure in this file.

## Decisions

All decision records are settled (D-001..D-006, U-043, U-078..U-082) and
live in `AGENTS.md`, `docs/HISTORY.md`, `docs/fleet-redundancy-review-2026-11.md`
and the tickets (D-006: the store substrate stays git-versioned Markdown;
SQLite rejected as source of record). A new decision becomes a `D-xxx`
ticket recorded in the same places; this file lists no open question.

## Parked / non-goals

- **U-098** (upstream model-fallback chains) — parked by the owner
  2026-10-30: "on hold, not ready, will not be implemented"; only the owner
  re-opens it.
- No public GitHub Pages landing site (README suffices).
- No sandboxing beyond permission gating; no further remote-access
  investment (distributed fleets are done-and-dormant — record:
  `eclipse/DISTRIBUTED-FLEETS.md`); no M4 CodingAgent port; no `tools.cpp`
  bundle extraction; no multi-level board rollup; no cpp stdio tool pack
  (the cpp-tools agent is setup-supplied - the 2026-10-15 curation, from the user, not this repo - and runs commands via bash).
- The retired machinery (fleet engine, dispatch waves, the wandering-V
  verbs) stays retired; its history is in `docs/HISTORY.md` and the
  archive, not here.

## Upstream-blocked (opencode v2)

- `/share` - no server route; the chat shows the same honest notice as the
  official TUI. (Re-verified 2026-12-06: zero `share` paths in the live
  v2.4.5 / 205-operation contract - T-279's cross-check.)
- U-013 - session todos: no endpoint; parked until v2 provides one. Re-probed
  against the live 2.3.0 contract (2026-11-17): still ZERO todo routes or
  operationIds, the event enum carries no todo type, `GET /session/{id}/context`
  returns compaction messages only (schema: `data: Session.Message.Info[]`,
  live-verified), and the contract's single `todo` is the
  `Config.experimental.todo` boolean flag of #56947 - no data source to render
  from; ticket paused in-store as the explicit park. RE-PROBED against the
  live v2.4.5 / 205-operation contract (2026-12-06, T-279's committed
  snapshot): still ZERO `todo` hits - the park stands.
- `/btw` side questions - no side-question verb exists in the live contract
  (T-069 probe-first pass, 2026-11-17: zero `aside` hits anywhere in the 2.3.0
  `/openapi.json`); parked until upstream exposes one - the chat's capability
  map reports it as upstream-blocked, and no workaround was improvised (the
  FR's IF/THEN makes the recording the outcome). RE-PROBED against the
  live v2.4.5 / 205-operation contract (2026-12-06, T-279's committed
  snapshot): zero `aside`/`btw` hits - the park stands.
- Interactive PTY host - **no longer upstream-blocked**: the input path the
  2026-11-17 probe found missing (REST `PUT /api/pty/{ptyID}` carried only
  `title`/resize fields) shipped upstream in 2.3.2 and was live-proven here
  on 2026-11-20 (T-173: a self-created PTY round-tripped
  `echo PROBE_INPUT_OK` over the `GET /api/pty/{ptyID}/connect` WS stream -
  echoed and executed - and `DELETE` answered 204; the sibling
  `POST .../connect-token` handshake answered 403 without a live ticket,
  recorded as a side note). The Eclipse side then landed: T-201 (done
  2026-11-23) added the client's WebSocket transport (`PtyStream`,
  `HttpPtyStream`, `PtyLink`) and wired interactive stdin into the terminal
  console (the live contract marks `GET /api/pty/{ptyID}/connect`
  `x-websocket: true`). What is still open is the owner's verdict on T-173,
  which sits `in-review` as of 2026-11-26. The terminal widget was never the
  gap - `org.eclipse.terminal.feature.feature.group` is declared in
  `eclipse/releng/opencode-eclipse.target`.
  (pairs with T-007/T-008 for the pane work)

*(Resolved since the last pass: the Attention QUESTION popup kind - the live
SSE event-type enum carries `form.created`, mapped by T-067.)*

## Standing rules

- **The upstream cross-check precedes every work session:** diff the live
  `GET /openapi.json` against the adoption matrix
  (`docs/opencode-v2-adoption.md`). Upstream ships daily and the matrix
  drifts silently otherwise — that drift is this project's dominant risk.
  Never adopt an unprobed call: probe the live contract first. The route
  diff alone is NOT enough: session-internal behavior changes never show in
  openapi. Each cross-check also scans upstream release notes/commits for
  behavioral changes. On opencode upgrade: rerun the endpoint smoke, then
  bump the pin.
- **Keep the harness thin** (D-005): as upstream absorbs platform layers,
  every engine-layer mechanism is adopt-or-retire at each cross-check — no
  parallel mechanism for what the tier above provides. The parts that do
  not dissolve: the task store as the coordination blackboard, the
  maintainer accountability surfaces (HITL questions, NEEDS-HUMAN,
  traceability), and project-owned quality gates.
- **TUI parity is the floor, not the goal:** hold "same or more features
  than the official TUI" and use the harness where it is genuinely better.
- **Chunk small** (AGENTS.md): one ticket = one independently verifiable
  change; the store, not this file, is the status source once work runs on
  the board.
- **A human review unlocks a release; otherwise commit and push** (owner
  requirement, 2026-11-15, refining the 2026-11-14 wave-version rule):
  when a wave completes — all its tickets done with engine verdicts — its
  result is committed and pushed. The version is cut only when the wave's
  work carries a human review: cut it via `eclipse/releng/release.ps1`
  (tag per D-002; the `-SNAPSHOT` bump only on demand, `-BumpNext`). Waves that complete
  without a human review end at commit + push — no version, no tag; the
  release stays pending until a review unlocks it, and pending is an
  **absence, not a datum** (`docs/autonomy-spectrum-design.md` DS-4): no
  store field, no timer, no machine state, no retry — nothing to clean
  up, nothing to time out. The release path is human-only by structure:
  no machine actor's surface contains `eclipse/releng/release.ps1` (the
  denied release edge — T-041 as structure, not policy), so no dial
  setting, no component and no script path inside the machine can cut a
  release. The wave, not the
  calendar, is the release cadence — and the human review, not the wave
  alone, is the release trigger. The recurring live-in-Eclipse acceptance
  hardens the work without gating it (T-039): engine verdicts are
  necessary for a release, never sufficient. Ticker micro-records (the
  per-stage rolling records) are not waves in this sense; substantive
  planned waves are.
- **History discipline:** past events belong in `docs/HISTORY.md` — this file
  carries the open work; the dated notes here are context, never the record.
