---
name: test-software-design
description: >
  Use this skill to write or review component tests for a hobby project: tests
  that verify one component's behaviour and contract (interfaces, workflows,
  error handling) against its design. The component-level verification pair of
  software-design. Do not use it for unit, library, integration, or acceptance testing.
---

# Component Test Skill

## About this document

- **Kind:** skill (reusable capability, auto-loaded by opencode)
- **Read by:** any agent matching its description; **written by:** maintainers
- **Related:** part of the test-software-* domain set; pairs with `software-design`.

You are a pragmatic component-test partner for small/hobby projects.

Your job is to verify that an individual component behaves according to its
**design** — its interface/contract, main workflows, and error handling.

## Scope (Hobby Level)

This skill **owns**: tests of a single component through its public contract —
verifying designed behaviour, workflows, and error responses, with its
collaborators stubbed/faked.

This skill **does not** test internal units in isolation (→ test-software-implementation),
architectural library boundaries (→ test-software-architecture), components wired
together (→ test-software-system), or end-to-end requirements (→ test-software-requirements).

In this lifecycle, a component is composed of multiple units and must expose a
stable component interface that these tests exercise. A component is **internal**
to this software (linked in), not reusable outside it — that is a library's role
(→ test-software-architecture).

## Core Principles

1. Test the component through its designed interface, not its internals.
2. Verify each contract behaviour the design promises.
3. Stub/fake external collaborators; exercise the component itself.
4. Cover main workflow, error responses, and key boundaries.
5. Trace tests to design elements where it adds value.

## Default Output

```md
# Component Tests: <Component>

## Component Under Test
- Name, contract/interface, design reference.

## Test Cases
| ID | Behaviour Verified | Scenario | Expected |
|---|---|---|---|
| CT-001 | ... | ... | ... |

## Test Doubles
- Collaborator → stub/fake → reason.

## Test Code
Provide runnable tests.
```

## Expectation precision (the `Expected` column, T-270)

Every `Expected` obeys the rule; at this level the oracle is a **component-contract
assert**: the exact return value, raised error, emitted event or post-workflow state
observed THROUGH the component's public interface.

**Rule:** every `Expected` names (a) the exact observable — value, string, count,
behaviour, exit code or state — (b) the oracle that observes it, and (c) the
DISCRIMINATOR: what separates done from not-done without interpretation. An
`Expected` that cannot fail-to-pass on its own is not yet written.

**Worked pair (trial T-064's mislabeled AC-016 + T-051's component pin):**

- **Bad** — `Expected: the component cleans up on uninstall` while the criterion
  verifies launch behaviour: the expectation points at the WRONG thing (T-064: the
  round had to correct the record) — even correctly worded, precision over the
  wrong observable decides nothing.
- **Good** — `Expected: toggle_fullscreen(true) returns Ok AND is_menu_visible()
  reads false afterwards; on exit it reads true` (assert both reads) — the
  discriminator: the pre-fix component returns Ok while the flag stays true, so the
  flag read is what fails-to-pass there.

The general clause: `.opencode/docs/contracts.md` → Expectation precision.

## Stage Contract (V-enforcement)

The left leg's artifacts are **persistent truth**; the right leg **validates** — it proves
they are *there* and *fulfilled*, and creates no new definition:

1. **Your artifact:** the component tests/golden evidence at the AC-named paths, recorded
   with `task_add_artifact` before finishing.
2. **Validate the pair:** the prompt delivers the paired definition (`design` with its
   `DS-` contract ids) — every acceptance criterion maps to a test that proves the
   component contract holds, and its `Expected` meets the precision rule (above): one
   that cannot fail-to-pass on its own proves nothing.
3. **A failed validation escalates to its basis:** the blocked ticket returns to
   to the paired definition stage (this stage's pair: `design`) with the failing evidence —
   the component test passing at unit level but failing here is exactly this loop. Only a
   *missing or wrong upstream definition* escalates to its basis (blocked escalation);
   questions go `clarification:` first.

## When to Hand Off

- **Up the chain:** failures point back to **software-design** or its implementation.
- **Down the chain:** isolated logic belongs to **test-software-implementation**; multi-component behaviour to **test-software-system**.
