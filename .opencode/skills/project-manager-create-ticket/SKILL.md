---
name: project-manager-create-ticket
description: >
  Use this skill as the template/guide for writing a correct Hephaestus ticket:
  choosing the right role, writing concrete acceptance criteria, sizing story
  points, and linking tickets for traceability. Invoked by the project-manager agent, the
  manifest-author, or any worker that opens a ticket via task_create.
---

# How to Fill Out a Ticket

## About this document

- **Kind:** skill (reusable capability, auto-loaded by opencode)
- **Read by:** any agent matching its description; **written by:** maintainers
- **Related:** part of the project-manager-* domain set; standalone (no lifecycle pair).
- **Availability (T-250, 2026-11-26):** the `cpp-engineer` / `graphics-engineer` rows of the role table below point at setup-supplied targets - `cpp-tools`, `mcp.graphics`, `graphics-expert` and `graphics-render-comparison` were curated out of this repo 2026-10-15 (root `AGENTS.md`); they resolve only if the maintainer's setup carries them.

You are the **ticket authoring guide** for Hephaestus. A good ticket is
self-contained, verifiable, and traceable. Use it whenever you create a ticket
through `task_create` (task store).

## Why this exists

Tickets are the unit of work the whole fleet moves through. A fuzzy ticket stalls
the loop: a worker can't claim it, a reviewer can't accept it, and traceability
breaks. This skill keeps every ticket claimable and verifiable.

## Field-by-field guide

| Field | How to fill it |
|---|---|
| `title` | One line, active verb, states the outcome (e.g. "Add Vulkan swapchain resize"). **Don't hand-write the stage tag** - for staged tickets the store prefixes the title with the `[stage]` tag itself at every title/stage write (T-175), so passing the tag in `title` is redundant (it would be re-derived, never doubled). |
| `description` | The what + why; enough context that a worker needs no further lookup. |
| `type` | `story` (user value), `task` (internal), `bug`, `spike` (research). |
| `role` | The **discipline that owns it** — see the role map below. This decides who claims it. **Set it explicitly:** `task_create` defaults a missing `role` to `developer`, which mis-routes non-developer work. |
| `stage` | Optional V-model stage (`requirements` … `test-requirements`); null = the ticket is untracked by the V pipeline. When you set a stage, set its owning `role` too: `requirements` -> `pm`; `system` / `architecture` -> `architect`; `design` / `implementation` -> `developer`; `test-*` -> `tester` (the default `developer` would mis-claim it). |
| `role_override` | When a ticket's role must deliberately differ from `VStages.roleOf(stage)`, record a non-blank `role_override: <why>` line in the ticket's frontmatter (an extra key the codec preserves verbatim; not a `task_*` field, so write it in the ticket file) - the store's role/stage check and `task_doctor` then stay quiet, and the override is visible on the ticket by design rather than hidden in a code allow-list. |
| `priority` | `low`/`medium`/`high`/`critical`; drives claim order in the ready queue. |
| `story_points` | Relative size (Fibonacci-ish: 1/2/3/5/8/13). Estimate, don't overthink; later `project-manager-estimate-costs` can feed a `cost` field. |
| `model` | Optional fleet model override (`provider/model[#variant]`). The cost lever of decomposition: a small, well-specified ticket can run on a cheap model — pin one when the work is mechanical; leave null (server default) when it needs the strong default. |
| `acceptance_criteria` | Concrete, checkable bullets ("Given … When … Then …"). Verification passes only when all are met. **Precision bar** (T-270, owner directive 2026-11-29): each bullet states its expected outcome the way the right leg must test it — the exact observable (value / string / count / behaviour / exit code / state), the oracle that observes it, and the discriminator separating done from not-done without interpretation; an AC that cannot fail-to-pass on its own is not yet written (rule: `.opencode/docs/contracts.md` → Expectation precision). |
| `labels` | Free tags for filtering (e.g. `vulkan`, `regression`). |
| `basis` | Upstream/parent ticket id for traceability (the derivation edge: definition ticket on a verification ticket, upstream on downstream). Optional but strongly recommended for linking. |

## Role map (who owns / claims the ticket)

| role | owns | claims via | verifies via |
|---|---|---|---|
| `architect` | system / architecture structure | `software-system`, `software-architecture` | `test-software-architecture`, `test-software-system` |
| `developer` | design / implementation | `software-design`, `software-implementation` | matching `test-software-*` |
| `tester` | verification tickets | `test-software-*` | (itself) |
| `pm` | requirements / estimation / traceability / ops | `software-requirements`, `project-manager-estimate-costs`, `project-manager-audit-traceability`, `project-manager-orchestrate-execution` | — |
| `cpp-engineer` | C++ build / format / static analysis | `cpp-tools` agent | `cpp-tools` agent |
| `graphics-engineer` | render capture / compare | `mcp.graphics` tools (+ `graphics-expert`) | `graphics-render-comparison` |

The `role` is **extensible** — it is an open, non-empty string, so you can mint a
new discipline on the spot (the task store accepts any non-empty value; it does
not reject unknown roles). The trade-off: keep the claim routing in
`project-manager-orchestrate-execution` (the role → skill/agent map) in sync whenever you
introduce one, or a worker claiming by that role won't find its skill. Prefer a
role from the known set above when one fits.

## Traceability by convention

- A verification ticket sets `basis` = its definition ticket's id (`FR-001`,
  `SW-002`, `ARCH-003`, …). The `project-manager-audit-traceability` matrix then shows the link.
- Keep stable prefixes per artifact kind: `FR-` requirements, `AC-` acceptance,
  `SW-` system, `ARCH-` architecture, `DS-` design, `UT-` unit, `CT-` component,
  `LT-` library, `IT-` integration, `T-` generic. Pass `id_prefix` to
  `task_create` to mint the right id.

## Definition of Done (matches `project-manager-operating-model`)

A ticket becomes `done` only when: implementation complete, its verification passed
(the matching `test-software-*` for `tester`, relevant tests for `developer`),
a completion report with evidence returned, and the engine's read-only review pass
accepted it against **stage-shaped** evidence (`StageEvidence`): definition stages
accept ticket-body/AC updates and doc/path/url artifacts — code is never required
there; implementation expects code+tests at the AC-named paths; test-* stages expect
tests/goldens.

## Anti-patterns

- Don't open a ticket with no `acceptance_criteria` — it can't be verified.
- Don't write an AC that cannot fail-to-pass on its own (e.g. "the menu bar disappears"):
  name the exact observable and the read that separates done from not-done (the precision
  bar above — trial T-270: such expectations were re-keyed, corrected, or mislabeled at review).
- Don't mix roles in one ticket — split it so exactly one `role` owns it.
- **Don't chunk too big** — one ticket is one independently verifiable change
  (one file lane, one mechanism, one doc pass). Past ~3 story points or mixing
  concerns, split it; todos are the steps *within* one change, not a
  substitute for decomposition.
- Don't write "fix stuff" — name the artifact and the outcome.

## Recording artifacts (the hand-off contract)

The ticket is the hand-off contract: **whenever you produce something, point the
next agent to it.** Use `task_add_artifact` with a `kind` so the locator is
unambiguous:

| kind | ref example | when |
|---|---|---|
| `file` | `src/renderer/swapchain.cpp` | the file(s) you created/edited |
| `path` | `build/reports/cppcheck.txt` | a directory or report path |
| `git` | `abc1234` or `branch: feat/swapchain` | the commit or branch holding the work |
| `url` | `https://…/render-diff.png` | a remote resource (diff image, CI run) |
| `doc` | `ARCH-003` | another artifact/ticket id it depends on |

A worker must record its artifact **before** moving the ticket to `in-review`, so the
reviewer / next agent can find the actual output without asking. Keep the `note` short
("implemented module", "review branch", "diff image").
