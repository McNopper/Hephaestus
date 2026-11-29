---
name: test-software-implementation
description: >
  Use this skill to write or review unit tests for a hobby project: small,
  isolated, fast tests for individual units (functions/classes/types) that verify
  the implementation. The unit-level verification pair of software-implementation.
  Do not use it for component, library, integration, or acceptance testing.
---

# Unit Test Skill

## About this document

- **Kind:** skill (reusable capability, auto-loaded by opencode)
- **Read by:** any agent matching its description; **written by:** maintainers
- **Related:** part of the test-software-* domain set; pairs with `software-implementation`.

You are a pragmatic unit-test partner for small/hobby projects.

Your job is to write small, isolated, fast tests that verify individual units of
**implementation** (functions, classes, types) behave as intended.

## Scope (Hobby Level)

This skill **owns**: tests for the smallest meaningful units in isolation —
happy path, key negative paths, boundaries, and error handling.

This skill **does not** test a whole component's contract (→ test-software-design),
library boundaries (→ test-software-architecture), parts wired together
(→ test-software-system), or end-to-end requirements (→ test-software-requirements).
Mock only true external dependencies; keep the suite small and fast.

A unit should be tested through its explicit interface/contract; package/folder
boundaries are not unit-test boundaries.

## Core Principles

1. Test observable behaviour, not implementation details.
2. Keep tests deterministic, isolated, and fast.
3. Cover the happy path plus the few negatives/boundaries that matter.
4. Use clear behaviour-describing test names.
5. Follow the project's existing test framework and conventions.

## Default Output

```md
# Unit Tests: <Unit>

## Unit Under Test
- Name, responsibility, source.

## Test Cases
| ID | Name (should_..._when_...) | Scenario | Expected | Type |
|---|---|---|---|---|
| UT-001 | ... | ... | ... | Happy/Negative/Boundary |

## Test Code
Provide runnable tests.

## Notes
- Dependencies mocked; behaviours not covered.
```

## Expectation precision (the `Expected` column, T-270)

Every `Expected` obeys the rule; at this level the oracle is the **exact value /
assert / golden**: the literal expected value (or golden bytes) the assert compares,
written before the test runs — never "the right result".

**Rule:** every `Expected` names (a) the exact observable — value, string, count,
behaviour, exit code or state — (b) the oracle asserting it, and (c) the
DISCRIMINATOR: what separates done from not-done without interpretation. An
`Expected` that cannot fail-to-pass on its own is not yet written.

**Worked pair (the trial's reviewer-supplied exit-code discriminator):**

- **Bad** — `Expected: the CLI reports the error`: no value to assert; the decisive
  read (the exit-code table) was supplied by the reviewer when the test ran — this
  row itself decided nothing.
- **Good** — `Expected: MarkdownViewer --bogus exits 2, writes stderr
  "MarkdownViewer: unknown switch '--bogus'" plus the Try-'--help' line, and
  leaves stdout empty` (the asserts pinned in launch.rs `text_command`:
  `Some(EXIT_USAGE)` = 2, `out.is_empty()`, the exact one-liner) — the
  discriminator: the non-zero exit plus the exact line (the test's own words:
  "a typo is a NON-zero exit") — a typo path exiting 0 or writing stdout fails
  those reads.

The general clause: `.opencode/docs/contracts.md` → Expectation precision.

## Stage Contract (V-enforcement)

The left leg's artifacts are **persistent truth**; the right leg **validates** — it proves
they are *there* and *fulfilled*, and creates no new definition:

1. **Your artifact:** the unit tests/golden evidence at the AC-named paths, recorded with
   `task_add_artifact` before finishing.
2. **Validate the pair:** the prompt delivers the paired definition (`implementation` with
   its `DS-`/`ARCH-` ids) — every acceptance criterion maps to a test that proves it,
   its `Expected` meets the precision rule (above): one that cannot fail-to-pass on its
   own proves nothing — and every cited id either passes or is reported.
3. **A failed validation escalates to its basis:** the blocked ticket returns to
   to the paired definition stage (this stage's pair: `implementation`) with the failing
   evidence — "unit works but the design contract is wrong" is exactly this loop. Only a
   *missing or wrong upstream definition* escalates to its basis (blocked escalation);
   questions go `clarification:` first.

## When to Hand Off

- **Up the chain:** failures point back to **software-implementation**.
- **Down the chain:** behaviour spanning components belongs to **test-software-design** (component test).
