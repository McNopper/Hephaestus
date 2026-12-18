# Design: the async stage pipeline (U-110)

- **About this document:** the design for U-110 — stationary tickets, a linked
  stage pipeline, per-stage schedule tickers spawning goal-driven subagents,
  and the retirement of the fleet and the wandering-V machinery. It is the
  governing definition for every implementation chunk of U-110; chunks cite
  sections of this file. **Status: implemented - the U-110 arc landed** -
  U-111 was closed by owner acceptance on 2026-11-14 (that acceptance cut
  release v0.2.0 from the arc) and U-110 closed 2026-11-15 with release
  evidence; both tickets are `done` - U-111 in the store's archive, U-110
  per its last git record (its file was purged from the archive in 6248c00).
  The model decisions were owner-directed (2026-11-13/14
  conversation, recorded on the tickets), the sections once marked OPEN took
  their final values during the chunks (no OPEN markers remain), and what
  follows stands as the rationale record for the landed pipeline - read it
  with the currency note below.
- **Read by:** every agent implementing a U-110 chunk; the maintainer.
- **Related:** `docs/opencode-v2-adoption.md` (the experimental-surface policy
  this design applies - W1 is adopted by it; W12 landed upstream with NO
  consumer here - not adopted), `docs/fleet-redundancy-review-2026-11.md`
  (the research that showed the execution primitives are native), ticket
  U-110 (the full decision trail; its file was purged from the store -
  archived by `30282cb`, deleted with the old archive by `6248c00` - so the
  trail is read from git history: the close evidence is commit `93b412e`, and
  the surviving arc record is `.harness/tasks/hephaestus/_archive/U-111.md`).
- **Currency (ten→one supersession, T-037):** parts of this draft predate the
  owner's ten→one unification (2026-11-14). Where this draft still says
  *per-stage schedule tickers* / *one steward session per stage*, the LIVE model
  is **ONE steward session + ONE `ticker-v` schedule** walking every stage in
  canonical order (AGENTS.md's arming bullet; `.opencode/skills/stage-pipeline/ticker-setup.ps1`);
  `docs/unified-ticker-architecture.md` records the supersession row. §4's
  rolling-record and interval bullets were corrected in place by T-037; T-202
  then removed §4's record machinery entirely (no sprints, no backlogs).

## Scope decision (owner, 2026-11-14)

**The harness keeps: the task store and the pipeline designed here.** Tasks
(tickets, basis links, readiness, claims) plus the stage tickers,
goal-driven subagents, the artifacts store, and the engine-owned verdict.
Everything else enters adopt-and-remove: the FleetRunner and its dispatch /
merge-back / watchdog / admission machinery, the `fleet_*` MCP tools, the
wandering-V verbs, and RecurringWaves. The D-005 minimal core shrinks to:
**store + engine verdict + subagent spawn cap + Eclipse host.**

## 1. The model

```mermaid
agentflow TB
  sched[/"schedules (W1)"/]@{ trigger: "schedule", cron: "*/5 * * * *" }

  flow tickets["stationary tickets"]
    hold["the link graph: basis links"]@{ instruction: "A ticket is born in one stage and never moves (stage: ownership, not a cursor); the pipeline is the link graph (basis links)." }
  end

  flow tickers["per-stage tickers (= one pass each)"]
    pass["claim + dispatch under the spawn cap"]@{ instruction: "One pass per tick over the stage's ready queue: scan, verdict, divide, kickoff, close." }
  end

  flow cap["spawn cap"]
    admit["admission: the one knob"]@{ instruction: "Admission is one knob: the global subagent spawn cap (default 4, owner-adjustable); overlapping lanes serialize." }
  end

  flow workers["goal-driven workers"]
    finish["finish this ticket"]@{ instruction: "One goal-driven subagent per claimed ticket (subagents, 2.3.0): finish this ticket." }
  end

  flow ready["readiness/claims"]
    coord["the coordination state between passes"]@{ instruction: "Readiness marks what is runnable; claims are the only serialization point." }
  end

  flow store["artifacts store (W12)"]
    index["stage products, indexed by the ticket artifact list"]@{ instruction: "Upstream, NO consumer here (W12 landed upstream; no production consumer)." }
  end

  flow verdict["engine verdict + gate + commit"]
    gate["the only done authority"]@{ instruction: "Never the agent's self-assessment: the engine verdict + gate + commit make it done." }
  end

  sched --> tickers
  tickets --> tickers
  tickers --> cap
  cap --> workers
  workers --> ready
  tickers --> ready
  tickets --> store
  ready --> store
  store --> verdict
```

### Roles and reporting lines

| Role | Who | Does | Never does |
|---|---|---|---|
| **Product Owner** | the user | states intent and goals, prioritizes, decides scope, resolves NEEDS-HUMAN escalations | works tickets |
| **Assistant (main chat agent)** | the chat session | the PO's proxy: turns statements into tickets/goals (intake), plans and stages them, **kicks off and steers the machinery** (ticker lifecycle, spawn cap), surfaces state, files findings | works tickets; self-accepts; runs unattended (it exists only while the PO talks to it) |
| **Stage tickers** | one steward session per stage (schedules) | run one pass over their stage's ready queue: scan, claim + spawn workers, divide + link downstream, close | self-accept; exceed the spawn cap; touch other stages' tickets |
| **Workers (subagents)** | spawned per ticket | finish exactly their ticket goal-driven, produce artifacts, set `in-review` | accept; wander to other stages |
| **Review pass + quality gate** | the engine | the only `done` authority | — |

The assistant is a **kickoff assistant, not a controller**: the machinery runs
autonomously (tickers on schedules, subagents on goals) and keeps running when
the chat is closed; the assistant's job is to translate PO intent into the
store, start the loop, and be the PO's window into it. This is the chat-first
control plane (H7) with the orchestrator role absorbed into the assistant.

1. **Tickets are stationary.** A ticket is born in one stage and never moves:
   the `stage:` field is *ownership*, not a cursor. Its lifecycle is the
   ordinary status walk within its stage (seven states, owner model
   2026-11-20: `ready → in-progress → in-review → done`, plus `paused`,
   `blocked` and `not-implemented`).
2. **The pipeline is the link graph.** Completing an upstream ticket *divides*:
   the stage agent creates the derived ticket(s) for the next stage and links
   them (`basis` = the completed ticket - left-leg form; a right-leg `test-*`
   child takes its horizontal partner, never the divider - contracts.md
   derivation tree). One basis fans out to several children
   (ASPICE work-product derivation).
3. **Per-stage tickers** (upstream `experimental.automations`, W1 (renamed from schedules in 2.3.1) - adopted): one
   steward session per stage. Each schedule trigger is one **pass** over the
   stage's ready queue (owner model 2026-11-20: no sprints, no backlogs).
4. **Goal-driven subagents** (native default since 2.3.0): the ticker spawns a
   background subagent per claimed ticket with exactly one objective — *finish
   this ticket*. Admission is one knob: the **subagent spawn cap**.
5. **The verdict is engine-owned.** Completion moves a ticket to `in-review`;
   only the engine's review pass and the quality gate make it `done`. Neither
   the worker nor the ticker grades itself.

## 2. Ticket contract

- **Immutable ownership:** `stage:` is set at creation and never rewritten.
  The ten canonical stages stay as-is (`VStages.STAGES`); `null` stays legal
  for non-pipeline tickets.
- **Status walk within the stage** - the seven-state machine (owner model
  2026-11-20): claims, blocked/paused states and review keep working as-is.
- **Done-time enforcement (migrated from advance-time):** a definition-stage
  ticket (`requirements`..`implementation`) cannot reach `done` without ≥1
  recorded artifact (the stage's product). Enforcement point: the store's
  `done` transition (today the guard lives in `advance` — it moves). A
  rationale recorded as a doc artifact satisfies it, unchanged.
- **Division:** `done` of an upstream ticket is the *trigger* for creating the
  downstream ticket(s). Creation is performed by the stage agent as part of
  finishing (the "division"), or by the downstream stage's ticker at kickoff
  when the division map is mechanical (design → implementation). Both paths
  produce tickets with `basis = <upstream id>`; both record the same artifact
  references so the chain carries content, not just IDs.

## 3. The link contract (basis is the ONLY link (owner rule 2026-11-19: scope collapsed into the chain))

The decomposition research (2026-11-14, `docs/research-epic-decomposition-2026-11.md` —
Scrum Guide, SAFe, Jira, GitLab, GitHub) is decisive: every framework keeps
**two orthogonal axes apart** — *scope containers* (epic → children, child
links to parent) and *time containers* (sprints/milestones batch items for
delivery; milestones are zero-duration checkpoints or dated batches, never
scope containers, never a decomposition layer). No framework uses the epic
field as a derivation basis — hierarchy and derivation are separate relations
everywhere (Jira: `parent` ≠ issue links; GitLab: parent epic ≠ linked epics;
GitHub: sub-issue parent ≠ cross-references).

Therefore:

- **Scope rides the chain (owner rule 2026-11-19):** the `epic` field is
  REMOVED - the requirement IS the scope. A division creates the downstream
  tickets with `basis` = the completing ticket (left-leg form; a right-leg
  `test-*` child takes its horizontal partner, never the divider - contracts.md
  derivation tree), and the basis chain up to the
  requirement groups the derivation tree (one requirement = one chain; done =
  the chain complete). No separate rollup field, no epic swimlane - the stage
  structure carries the scope.
- **`basis` = THE chain edge** (directional, child -> the upstream ticket
  whose product this ticket derives from). It is what readiness walks for
  upstream/downstream and STALE - only a directional chain can carry
  direction. ASPICE traceability: basis = trace-to-basis; derivations =
  every ticket whose basis points here.
- **Paired verification at division:** division creates BOTH the next
  definition ticket AND its paired `test-*` ticket - each carries `basis` =
  the ticket it derives from / verifies (order), their shared scope being
  the chain to the requirement. Readiness gates the test ticket on
  its basis reaching `done`.
- **Consistency is always-on:** readiness STALE (basis-upstream's
  `inputs_changed_at` stamp changed after the downstream ran - U-052's field)
  is the ASPICE consistency check. **Dependency: U-052 lands before the
  tickers go live.**
- **Checkpoints are not entities:** a "milestone" is either a wave with an
  optional target date (owner decision, later if needed) or the completion
  gate of a key ticket (the stage-gate verdict) - per Atlassian: "your
  project milestone could be the completion of a certain task, but it's not
  the task itself." No new construct.
- **Anti-pattern guardrails encoded:** no evergreen wandering requirements
  (a requirement with open descendants across many passes is a smell -
  Atlassian puts long-lived programs in *initiatives above*); work without
  goals is a smell (the goal is the commitment); milestones never
  become scope containers.
- `task_traceability` reports the basis relation (order and traceability);
  its three signals pair via the basis link (role + basis).

## 4. The ticker cadence (no records: the pass is the unit)

- **The schedule trigger is one pass.** Each tick runs the fixed per-stage
  walk: scan → verdict → divide → kickoff → close.
  1. *Scan:* readiness query of the stage's ready queue; the READY tickets are
     claimable directly (owner model 2026-11-20: born ready, no plan step).
  2. *Work:* claim under the spawn cap, then spawn one goal-driven subagent per
     claimed ticket (Section 5).
  3. *Close:* no sprint record exists to close - the pass digest goes to the
     tick's chat output; completed work's downstream links grow the next
     stage's ready set.
- **No sprint records (owner model 2026-11-20, T-202):** the `ticker-v`
  rolling record, the auto-minted `S-xx` records and the reopen/close
  semantics (U-108) are REMOVED with the sprint model; history lives in the
  tickets' own `history[]` and in the tick output.
- **Interval and cap (decided with chunk 3's bootstrap; cadence owner-set
  2026-11-16):** default **5 minutes for the single schedule**
  (`ticker-setup.ps1 -IntervalMinutes` - ONE `when` covers the whole canonical
  walk, not one interval per stage); stages with an empty ready queue cost one thin
  readiness query per tick. **Spawn cap:** default **4** concurrent
  subagents (`-Cap`), owner-adjustable on the Board panel (chunk 5).

### The tick algorithm (always the same, every launch)

The ticker has no decisions to make — the procedure is fixed, parameterized
only by its stage. Escalation-before-launch is deliberate (resolution-first,
U-050):

```mermaid
agentflow TB
  flow tick["TICK(stage) - the tick algorithm (always the same, every launch); parameterized only by its stage"]
    scan["1. SCAN     my stage's tickets via readiness (this is the whole observation step)"]@{ instruction: "Scan the stage's ready queue via readiness; this is the whole observation step." }
    blocked["2. BLOCKED  → ESCALATE BACK: a blocked ticket goes back to its basis (the upstream link) as a rework request; if the basis is itself blocked, or the round-trip repeats, escalate to the PO (NEEDS-HUMAN). Agents resolve what agents can resolve; the rest surfaces to the Product Owner."]@{ instruction: "Escalation-before-launch is deliberate (resolution-first, U-050): blocked goes back to the basis; NEEDS-HUMAN only when the round-trips are exhausted." }
    done["3. DONE     → PROCESS FORWARD: division — create + link the downstream ticket(s) per the division map, carrying the artifact references; the next stage's READY set grows."]@{ instruction: "Division: create + link the downstream ticket(s) per the division map, carrying the artifact references." }
    ready["4. READY    → KICKOFF: claim under the spawn cap, spawn one goal-driven subagent per ticket (#quot;finish this ticket#quot;)."]@{ instruction: "Claim under the spawn cap, then spawn one goal-driven subagent per ticket." }
    close["5. CLOSE    the pass: record the digest in the tick output; next tick repeats."]@{ instruction: "Record the digest in the tick output; the next tick repeats." }

    scan --> blocked
    blocked --> done
    done --> ready
    ready --> close
  end
```

The same loop runs whether the ready queue is empty (steps 1–2 find nothing,
step 5 closes — one thin readiness query) or full. Determinism is the point:
every stage agent executes the identical process; only its stage's data
differs.

### Abstract procedure, concrete stage

The tick algorithm and the fulfillment procedure are **abstract and
identical across all ten stages**. What is concrete per stage is only data:

| Concrete per stage | Example (design) |
|---|---|
| the **division map** — which children it spawns, for which stage | a done design ticket spawns implementation tickets (`basis` = the design ticket, stage = implementation) |
| the **discipline skill** | `software-design` / for workers `software-implementation` |
| the **artifacts** | the design document(s) — designed for publication to the artifacts store (W12, landed upstream, NO consumer here) |

**Stages are decoupled through the store — never a direct handoff.** Example,
end to end: the design ticker's worker finishes design ticket X → division
creates the implementation tickets (`basis` = X) → the design ticker's work
is done. The implementation ticker knows nothing of this until its **next
schedule tick**, when readiness marks the new tickets READY (basis done) and
its kickoff claims them and spawns the implementation workers. No stage
calls another; the store is the only channel, and the tick boundary is the
only synchronization point. This is what makes the procedure abstract:
adding a stage = adding its division map + skill, nothing else.

## 5. Fulfillment: goal-driven subagents

- **One subagent per ticket**, spawned by the ticker, background (native 2.3.0
  semantics: returns immediately, reports on idle; #63675 prevents partial
  acceptance). The subagent's goal is exactly: *finish ticket X — produce the
  stage product, record the artifact, set the ticket `in-review`*. U-105's
  governed-goal semantics: the session never self-accepts.
- **Workers are narrow: the brief, not the big picture** (owner, 2026-11-14).
  A subagent's world is exactly its ticket: the ticket content, the **direct
  basis artifacts** (the upstream stage product it derives from — e.g. the
  design document for an implementation worker), its stage skill + the common
  process skill, and its lane constraints. No scope umbrella, no initiative
  context, no other tickets, no store-wide visibility. Transitively needed
  content lives IN the basis artifact (ASPICE consistency: the design doc
  incorporates the requirements it implements). The ticker composes this brief
  into the spawn prompt — the worker needs write access only for its own
  ticket (status flips, artifact recording). Consequences: small prompts and
  cheap workers; a worker cannot wander (it never learns other tickets exist);
  the ticker holds the big picture, the worker holds the ticket.
- **Admission = the spawn cap.** Global cap — default **4** concurrent
  subagents, set by `ticker-setup.ps1 -Cap` —
  plus per-stage serialization: the ticker never spawns two subagents whose
  file lanes overlap; when lanes overlap it serializes within the stage.
  File-lane discipline is a store convention (labels/notes on the ticket),
  not git plumbing — the E-006 rule ("one ticket = one exclusive lane") made
  operational.
- **No isolation — accepted risk (owner, experimental harness):** subagents
  edit the shared tree; recovery from a broken run is git revert, not branch
  discard. The central gate + commit close the loop exactly as the chat
  session does today.
- **Watchdog shrinks:** background idle reporting (#63382/#63675) plus
  `experimental.job.list` probing (W13 — first consumer) for subagents that
  never go idle. Stalled spawns are aborted and their tickets released back to
  `ready` with a blocker note.
- **Cost observability:** `usage.limits` + `session.generate` tokens/cost feed
  the cap decisions; no parallel bookkeeping.

## 6. Stage skills: one common process skill, parameterized by stage

- **One common skill — `stage-pipeline` (new)** — encodes the shared procedure
  every stage agent executes: readiness query → claim under the cap →
  goal-driven fulfillment loop → artifact recording → division + downstream
  linking → `in-review` handoff → pass close. The tickers' tick prompt
  is thin glue over this skill; the workers' goal prompt references it. One
  process, ten parameterizations — not ten divergent copies.
- **The per-stage discipline knowledge already exists** and stays: the stage's
  skill family (`software-requirements`, `software-system`,
  `software-architecture`, `software-design`, `software-implementation`,
  `test-software-*` — the `VStages.SKILL` mapping). A worker loads
  **common + stage** (process + discipline); a ticker loads **common** only
  (it executes the process, it does not do the discipline work).
- Skills are the carriage of process change: when the pipeline procedure
  evolves, `stage-pipeline` changes once and every stage inherits it
  (AGENTS.md: "the repo works as one").

## 7. Work products: the artifacts store

- Stage products (requirements doc, design doc, …) were designed for
  **publication to the upstream artifacts store** — but W12 is landed upstream,
  NO consumer here: no publishing path, no production consumer (the opt-in
  flag `"experimental": { "artifacts": true }` — a local setting per D-004 —
  is not used on our side). In practice stage products are repo files, indexed
  by the ticket's artifact list (next bullet).
- The ticket's artifact list stays the **store-side index**:
  `task_add_artifact(kind=url/doc, ref=<artifact view URL>)`. Board, doctor and
  traceability keep working unchanged.
- Downstream dispatch injects the linked upstream artifacts as **governing
  definitions** — the link graph carries content, not just IDs.
- Fallback: if the flag is off, stage products fall back to repo-path refs as
  today (no code path change — only the ref's shape differs).

## 8. The verdict

- Worker sets `in-review`; the ticker never accepts. **The right leg is the
  review:** the paired `test-*` tickets (Section 3) are the verification
  work; the engine's review pass + the quality gate remain the only `done`
  authority. The central gate (build/tests/lint) runs on the shared tree
  after each landing, unchanged.

## 9. Retirements and removal plan

| Retired | Replacement | Removal timing |
|---|---|---|
| `task_advance` / `task_pass_stage` / `task_report_horizontal` / wandering `send_back` | division + link creation; send-back-as-movement becomes rework (a failed downstream blocks/stales its upstream link) | Chunk 5, after tickers hold parity live |
| RecurringWaves (batch waves) | per-stage ticker kickoffs | Chunk 5 |
| FleetRunner, `fleet_*` MCP tools, fleet bundle + board fleet views | ticker-spawned subagents + the spawn cap | **Last** — only after live parity evidence (the acceptance run, ex-U-037, validates the whole loop) |
| **Board's Fleet on/off toggle** | kept — becomes the **enable/disable switch for the tickers' schedules**: ON = schedules armed (ticker passes run), OFF = dormant. Re-labeled (e.g. Auto/Tickers) in Chunk 5; the same panel gains the owner-adjustable spawn cap and interval fields | Chunk 5 — **not built (2026-11-27: no schedules switch in `BoardView`)** |
| `send_back` as clarification routing (`clarification:` → originator, U-023) | kept — routing, not movement | stays |

## 10. Migration of live state

- Staged tickets keep their `stage:` as **ownership**; no data migration of
  the field itself. Tickets mid-walk (a stage cursor between stages) resolve
  to their current stage as their permanent home.
- One CANONICAL-FORM migration: the codec now emits `basis:` (null for
  unbasis'd tickets), so legacy ticket files re-encode once through fix mode
  (`-Dopencode.tasks.fix=true` or the next fix-mode sync) to gain the empty
  `basis: null` line — mechanical, no data change.
- Sprint records are GONE (T-202): the `S-xx` / `ticker-*` records and the
  reopen semantics (U-108) were removed with the sprint model; the codec
  strips the legacy `sprint:` key on read.
- The Board's V-pipeline projection becomes a **stage-column × link-graph**
  view (columns = stages, tickets stationary, edges = basis links). UI chunk.
- The traceability report keeps its three signals; the "wandered ticket pairs
  with itself" signal disappears with the wandering — pairing is now explicit
  (division-created test tickets).

## 11. Native-first inventory (design rule #1)

Cheat-sheet cross-check (owner directive 2026-11-14, `C:\Temp\opencode-cheatsheet.md`):
the tickers compose NATIVE primitives throughout — `/schedule` (interval/cron,
list/pause/delete = the disarm path), the `/goal` keep-working primitive for
worker persistence (chunk-4 refinement: spawn workers WITH it so persistence is
upstream-enforced, not prompt-requested), directory-scoped sessions (`/cd`
model), `/reload` config pickup, and the artifacts store. No recreation found.
The genuinely ours remainder: the store (basis links, readiness, claims), the
spawn-cap admission, and the engine verdict.

Adopted native: `experimental.automations` (W1; renamed from schedules in 2.3.1) ·
background subagents (#63382) · worktree APIs (unchanged adoption target, now
optional — only if a future design needs isolated worktrees) · permission
request/reply · `usage.limits` / `session.stats` / `session.generate` tokens-cost.
Landed upstream, NO consumer here yet (correction, T-290 F8 — not "adopted"):
`experimental.artifacts.*` (W12 — Code Mode tools only; no publishing path, no
production consumer) · `experimental.job.list` (W13 — no transport on our side: no
client verb, no catalog tool; T-291 owns the transport gap).
Ours (nothing native exists — D-005 core): the store (tickets, basis
links, readiness, claims), the spawn-cap admission, the engine verdict, the
Eclipse host surfaces.

## 12. Implementation chunks

| Chunk | Content | Gate |
|---|---|---|
| 1 | This design doc (integration of the decomposition research into §3) | lint |
| 2 | Store: done-time artifact guard (moved from `advance`), division/link helpers; the `ticker-*` records retired later with the sprint model, T-202 | full verify |
| 3 | Ticker substrate: schedules config (flag on), per-stage sessions, **the `stage-pipeline` common skill (§6)**, tick prompt, kickoff/work/close loop | full verify + live ticker evidence |
| 4 | Fulfillment: subagent spawn + cap + lane discipline + goal prompts; U-052 stamp lands first (readiness dependency) | full verify + live evidence |
| 5 | Board stage-columns projection; docs/skills rewrite (AGENTS.md V-section, fleet-quickstart, operating model) | full verify |
| 6 | Retirements: wandering verbs, RecurringWaves, FleetRunner + fleet tools (after live parity: the acceptance run) | full verify -Pquality |
