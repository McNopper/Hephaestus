# Phase-4 trial findings register (T-264)

## About this document

- **Kind:** `doc` / findings register - the durable consolidation of the
  harness findings (bugs and missing features) that the Phase-4 MarkdownViewer
  trial surfaced in Hephaestus. The findings were recorded as comments on the
  store ticket `.harness/tasks/hephaestus/T-264.md` in the `hephaestus`
  project, under the owner directive quoted below.
- **Read by:** anyone who wants to know which harness defects and missing
  capabilities the trial surfaced, what became of each one, and how the next
  finding should be recorded and dispatched.
- **Related:** the store ticket named above (the live register - findings
  still land there as comments, and it is the source of truth for everything
  this file summarizes), `AGENTS.md` (the ticket workflow every split finding
  ran through), `.opencode/docs/contracts.md` (the contract truth that several
  findings concern), `docs/design-stage-pipeline.md` and the stage skills under
  `.opencode/skills/` (the guidance surfaces two findings point at), and
  `docs/HISTORY.md` (the chronological record of what landed when).

## The register and its source of truth

During the Phase-4 trial - a second project, MarkdownViewer, run end to end
through this repository's store and V pipeline - the owner directed
(chat, 2026-11-27, verbatim): "so, one more thing, while executing this test
project, if you find bugs or features missing in Hephaestus, implement and fix
them." Ticket T-264 was created for this on the same day as a deliberately
stage-less register outside the V pipeline: a worker or reviewer who surfaces a
defect or a missing capability in the harness records it on the ticket with its
quoted evidence; the entry is classified there first; and once a finding is
confirmed it is split into its own ticket in the `hephaestus` project and
dispatched through the same claim, artifact, review and engine-verdict
discipline as every other piece of work. The v1.0.0 arc had run this same loop
earlier (T-240, T-241, T-242, T-258, T-259, T-260); the Phase-4 trial ran it
again.

Two rules keep this document durable. First, **the store is the status
source**: this file never restates a ticket status or a count as a live fact.
Read `task_get` or `task_list` against the `hephaestus` project for the current
state, and treat every concrete value below as a fact about the date it was
read. Second, **the register's scope line holds**: it collects harness defects
and missing capabilities only. MarkdownViewer's own defects (its acceptance
evidence saga on the project's T-019, its design gap on T-023, the anchor
contradiction, the tally miscounts) stayed in the `markdownviewer` project and
appear here only as context.

## Coverage, as read on 2026-12-15

The register thread on T-264 carried eleven comments between 2026-11-27 and
2026-11-30 (read with `task_get` on 2026-12-15; an initial consolidation pass
the same day had counted ten, and the rework recount corrected it). They
consolidate into the thirteen entries below: eleven findings in scope, one
standing documentation
convention, and one entry kept for completeness although it sits outside the
register's scope. The store's own labels for these entries are inconsistent by
accident of history - the letter (C) was used twice for unrelated entries, and
the later round's labels F1, F2 and F3 sit next to an unrelated earlier
candidate (F) - so this document assigns its own stable identifiers, PF-01
through PF-13, and names the store label alongside each.

Of the eleven in-scope findings, four were confirmed and split into four
tickets: T-265, T-266 and T-267 (the right-leg basis confirmation, one finding
class in three legs) and T-271 (durable artifact references). Read on
2026-12-15, all four tickets are done: the first three sit in the store's
archive with a done verdict in their front matter (`task_get` answers
"archived" for them), and T-271 is done in the working set, accepted on
2026-12-01 per its review close-out comment. Two further findings were fixed
inside the recording session itself, with proof and deliberately without a
ticket (commits a011f28 and 84d472c). The remaining entries were dispositioned
in the register without a split - recorded for a named future surface, ruled on
by the owner, or classified as out of scope. `task_doctor` on the `hephaestus`
project answered ok on 2026-12-15, the day this consolidation was written.

## The findings

### PF-01 - Stage documents state implementation status and go false mid-flight

Registered 2026-11-27 (store label: candidate (A)). Stage documents that carry
implementation-status claims - phrases such as "not yet code", "eleven today",
"documentation-only" and "TO BE CREATED" - go false the moment the named code
lands while the work is still mid-flight. The trial ran a corrective status
pass six or more times on 2026-11-27 alone (across architecture rounds, a
system round and the repository doctrine file), and the pattern recurred
through the later amendment rounds of the trial.

The harness-side fix candidate recorded in the register is to teach the pattern
rather than chase instances: a short note in the stage-pipeline skill or the
contracts stating that definition documents carry implementation-status claims,
that a status pass is the corrective when the named code lands, and which claim
classes to grep for. **Disposition:** recorded, not split (trial close,
2026-11-28). The note stays a candidate for the stage-pipeline skill if the
pattern recurs in a future trial; the register ticket holds the current state.

### PF-02 - Artifacts predicted ticket ids that did not exist yet

Registered 2026-11-27 (store label: candidate (B)). A scaffold artifact in the
trial project predicted "part 2 (T-006)", but the store minted T-006 for a
different, earlier ticket. Nothing enforces waiting for a minted id, since
workers can read the store - the guess simply had no contract behind it.

**Disposition:** trivial, never ticketed. The process lesson the register keeps
is: never cite a not-yet-minted ticket id in an artifact.

### PF-03 - opencode-side quirks, outside this repository

Registered 2026-11-27 (store label: candidate (C), first use of that letter -
the same letter was later reused for PF-05 and PF-06, which is why the stable
identifiers exist). Two quirks were noted while running the trial: a subagent
follow-up required the agent key even when a session id was supplied (worked
around at the time), and one review run failed on a provider-blocked response
that a re-dispatch cleared.

**Disposition:** recorded for completeness only. These are not Hephaestus
defects; the register's scope line places them outside this repository's
tickets.

### PF-04 - Architecture diagrams: mermaid source with C4 notation

Registered 2026-11-27 (store label: O12, from the trial's requirements round).
The owner stated a standing preference (verbatim, as recorded on the register):
"one more thing, when you make architecture diagrams, use mermaid for
documenttation and C4 notation." The register classified this as a minor
convention, not a bug, and adopted it for Hephaestus-side documents as well as
the trial's: architecture diagrams are mermaid source (the repository's lint
already checks mermaid content) and use C4 notation - the C4 context, container
and component levels - for architecture views.

**Disposition:** a standing documentation convention, no ticket. It applies
when a Hephaestus document next gains an architecture diagram; the register
noted an optional one-line follow-through in the documentation conventions if
that ever needs spelling out.

### PF-05 - The division rule and the horizontal-partner rule disagree on the right leg

Registered 2026-11-27, confirmed the same day (store label: candidate (C),
part C1). Dividing the trial's test-implementation ticket (T-012) into its
test-design ticket (T-014), the coordinator applied the contract's division
formula - the basis is the completing ticket - mechanically. The engine's own
doctor then flagged the freshly minted basis as an error, because its pairing
rule rejects a right-leg ticket whose basis is another right-leg ticket. Three
other sources in the repository (the agent doctrine, the stage skill and the
traceability pairing) all agree on the rule the division step actually needs:
for the right leg, the basis is the ticket's horizontal definition partner, not
the dividing ticket. Two documented rules governed the same step with no
reconciliation at the point where they diverge.

**Disposition:** confirmed by the T-014 review on 2026-11-27 and split as
T-265 (documentation-only reconciliation). Read on 2026-12-15, T-265 is done
(archived): commit e08f45a states the rule in both directions at the sites
that carry it - the left leg keeps "the completing ticket", the right leg
names the horizontal partner.

### PF-06 - A wrong basis could be minted and then only repaired by hand

Registered 2026-11-27, confirmed the same day (store label: candidate (C),
part C2). The same event exposed the tooling gap behind the documentation gap:
ticket creation accepted a basis that the engine's own consistency check then
rejected, and the update verb had no basis field, so the only sanctioned repair
was a hand edit of the ticket file - the one write path the store's write
discipline otherwise discourages. The worker performed it as the smallest
sanctioned edit with the reasoning disclosed in the ticket, and the consistency
check remained the safety net that caught the error at birth; the defect was
that the error was mintable at all.

**Disposition:** confirmed on 2026-11-27 and split as T-266. Read on
2026-12-15, T-266 is done (archived): commit 609545e made the pairing rule
refuse at mint time - the error can no longer be created - and added a basis
field to the update verb, so a wrong basis is healed by a verb instead of a
hand edit. The register also carries T-266's deploy note from the trial close
(2026-11-28): a stale deployed jar advertises the old update schema, and that
note rides the next release rather than a ticket of its own.

### PF-07 - Historical one-direction phrasings of the division formula

Registered 2026-11-27 (store label: candidate (C), part C3, the follow-up leg
of the PF-05 confirmation). Once the two-direction rule of PF-05 landed, eight
older passages in the repository's documents still carried the one-direction
formula without the right-leg qualification, and a reader comparing them
against the reconciled rule would see a contradiction.

**Disposition:** split as T-267 (a documentation sweep qualifying the
historical hits). Read on 2026-12-15, T-267 is done (archived): commit 1fc99b1
added the exception clause to the eight hits.

### PF-08 - The right leg found the defects, but an interim build shipped first

Registered 2026-11-27 (store label: candidate (D)). The owner reported two
dead gestures on an interim trial build and asked why the right leg of the V
had not caught them. The store showed that it had: both defects appear as
quoted remains on the trial's test-design and test-architecture tickets, and
the live gesture oracles were division-assigned to the acceptance stage - the
fifth of the five stages - which had not dispatched yet when the owner ran the
build. The completed stages could not have observed the defects by
construction, since none of them runs a live GUI session.

The register's two process candidates from this: interaction-heavy oracles
(live gestures, keyboard focus) sink to the last stage and go unattempted, and
should be pulled forward into the measured stage once the boundary allows a
portable launch and capture; and any build that leaves the machine - even
informally - must carry its known-unknowns visibly, with a failed observation
counting as open rather than neutral. The handover gate itself had been
planned but the owner moved faster than the pipeline; what failed was not the
handover but the travelling of the interim build's known-unknowns with it.

**Disposition:** recorded, not split (trial close, 2026-11-28). The two
candidates apply to the stage-pipeline skill's division guidance and the
test-stage skills' oracle-ownership wording when the harness next touches
them. The trial-side consequence was immediate: the acceptance stage's criteria
gained the live-capture legs, and the two defects were fixed before acceptance
ran.

### PF-09 - No verb reopens a done ticket for an amendment round

Registered 2026-11-28 (store label: candidate (E)). Appending owner inputs to a
done requirements ticket in the trial, the ordered status updates were refused
by the terminal-status guard - correctly, since a done ticket must stay one-way
for the chain and the consistency check to rely on - but the tool surface offers
no sanctioned amendment-round verb either; the refusal message itself names the
missing verb. The workaround that the trial actually used (record the round as
assignee, artifacts and comments while the status stays done) ran cleanly
across roughly six amendment rounds on two tickets.

**Disposition:** recorded, not split. Severity is low - status hygiene only,
since a ticket reads done while a round is mid-flight and reviewers need to
know the convention. The fix candidates stand: an explicit amend verb that
records history without breaking the terminal contract, or the convention
documented in the contract reference.

### PF-10 - Temp-directory evidence dangles when the temp directory is cleaned

Registered 2026-11-28 (store label: candidate (F)). After a restart of the
owner's machine wiped the agent temp directory, the store's consistency check
reported roughly two dozen unresolvable artifact references across six done
tickets, all pointing at temp evidence files. Removal turned out to be the only
way to green the check again; the ticket history preserved every removal as an
event, and the evidence content itself survived quoted in the ticket comments.
The register named two gaps: the tool surface has no archived or expired marker
for artifacts, so "file gone" and "inconsistency" are conflated; and the
evidence guidance never flagged the fragility of temp-directory evidence even
though the trial accepted it throughout.

The owner ruled on the path question the same day (verbatim, chat,
2026-11-28): "for temp data, use C:\Temp\HephaestusTest", and every remaining
dispatch carried that rule. The register's final entry on the subject
(2026-11-30 round) records the later movement: trial evidence now lives under
`.harness/trash/evidence` inside the repository following the relocation known
as O45, and the old Temp path survives only in history, which is append-only by
design.

**Disposition:** recorded, not split. What remains Hephaestus-side after the
ruling and the relocation - expiry-aware artifact handling so "file gone" can
be distinguished from an inconsistency, and guidance that makes durable
locations the default for evidence - stays register material; read T-264 for
its current state rather than trusting this summary.

### PF-11 - A test fixture pinned a live calendar date

Registered 2026-11-30 (store label: F1). The trial's store push failed its
pre-push gate with two failures out of twenty-two in a usage-limits test: the
test expected a reset date rendered as "Nov 30" and the code answered "12:00 AM
today". The fixture had pinned the real current date, and the code under test
correctly renders a day equal to today as "today" - so the test passed on every
day except the one it was pinned to, and died the day the calendar reached it.
The register classifies this as a class of defect, not an instance: a second
fixed date existed latently in the same fixtures, while a third fixture pinned
an epoch date that is stable by construction.

**Disposition:** fixed in the recording session itself, commit a011f28 - the
fixtures moved to past days (which can never equal today), and the expectations
plus the class documentation gained the missing time rule. Deliberately no
split ticket: the proof is the pre-push gate going green on the same push,
with all four CI steps passing.

### PF-12 - The pre-push markdown lint walked gitignored evidence

Registered 2026-11-30 (store label: F2). The same push attempt failed before
the fixture problem surfaced: roughly four hundred markdown findings, all under
the relocated evidence archive. The lint configuration's include pattern covered
every markdown file in the repository, while its ignore list only carried the
task store - the carve-out written for runtime data predated the evidence
archive's current location.

**Disposition:** fixed in commit 84d472c, which added the evidence archive to
the lint's ignore list together with a rationale comment; the entry sits in
`.markdownlint-cli2.yaml` as of the 2026-12-15 read. Deliberately no split
ticket; the subsequent push's lint step proved the fix.

### PF-13 - Artifact references are machine-absolute

Registered 2026-11-30, confirmed on the spot (store label: F3). The owner moved
the markdownviewer checkout to a new directory and deleted the Temp data area;
roughly three hundred artifact references across ninety-one store files stopped
resolving in one motion, and the consistency check went from green to hundreds
of findings - whose message, the register notes, even misdirects diagnosis by
naming the harness while the reference is an absolute path elsewhere on the
machine. The repair was a surgical repoint of ninety-four files in commit
84d472c plus re-materialising one simulated file: a bulk hand edit of the
store, exactly the kind of edit the write discipline exists to avoid. The
store is the coordination blackboard, and its references - the hand-off
contract of every ticket - should survive a checkout move without one.

**Disposition:** confirmed as a missing feature and split as T-271. Read on
2026-12-15, T-271 is done, accepted 2026-12-01: the engine now writes file and
path references in durable forms - repository-relative where the target lives
inside the store's own repository, named-root references through a
machine-local registry otherwise - a migration verb (`task_migrate_refs`)
rewrites existing references idempotently, and the store tests pin resolution,
refusal wording and the append-only guarantee on history and comments. On the
real store, the migration rewrote the twenty-six live absolute references in
the `markdownviewer` project and changed nothing else, and the consistency
check read green on both projects before and after (2026-12-01 review
close-out).

## What the trial exercised without producing a finding

The register's seed entry (2026-11-27) also keeps an honest positive
inventory, and it belongs in the consolidation because it bounds what the
findings mean: the multi-project store carried a second project alongside
`hephaestus` with the consistency check green per project throughout; the
division, basis and readiness chain worked across the trial's tickets
including the paused and ready semantics; the post-verdict and precision-round
machinery ran repeatedly; the blocked, rework and re-review flow completed
several cycles; workers read and followed the stage skills; an unclear tool
error led directly to a discovery rather than a workaround; the tasks server
recovered cleanly after being killed; and the build guard was honored by every
worker with no bypasses recorded. These are observations of 2026-11-27, not
claims about the current tree; the store and the feature matrix are the
current-state sources.

## How a finding becomes a fix

The register's mechanism, proven twice over: record the observation on T-264
with quoted evidence and a classification; when a review or a diagnosis
confirms it, split it into its own `hephaestus` ticket with the role and stage
its class calls for; and let that ticket run the standard claim, artifact,
review and verdict path. The right-leg basis finding (PF-05 to PF-07) went from
record to three reviewed fixes inside one day; the absolute-reference finding
(PF-13) went from a recorded incident to a reviewed engine feature across a
weekend. Findings that are real but small stay on the register with their
trigger named - they become tickets only when their pattern recurs or their
surface is next touched.

## Register inventory

Every row is dated or store-anchored; the "where it went" column carries the
durable facts (ticket ids, commits) and the verdicts as read on 2026-12-15.

| id | Registered as | Subject | Where it went |
|---|---|---|---|
| PF-01 | candidate (A), 2026-11-27 | Stage documents state implementation status and go false mid-flight | recorded, not split; stage-pipeline note if it recurs |
| PF-02 | candidate (B), 2026-11-27 | Artifacts predicted not-yet-minted ticket ids | recorded; lesson only, no ticket |
| PF-03 | candidate (C), 2026-11-27 | opencode-side quirks, outside this repository | recorded for completeness; out of scope |
| PF-04 | O12, 2026-11-27 | Architecture diagrams: mermaid source, C4 notation | standing doc convention; follow-through on the next diagram |
| PF-05 | candidate (C1), 2026-11-27 | Division rule vs horizontal-partner rule on the right leg | T-265, done as read 2026-12-15; commit e08f45a |
| PF-06 | candidate (C2), 2026-11-27 | A wrong basis mintable; no correction verb | T-266, done as read 2026-12-15; commit 609545e |
| PF-07 | candidate (C3), 2026-11-27 | Historical one-direction division phrasings | T-267, done as read 2026-12-15; commit 1fc99b1 |
| PF-08 | candidate (D), 2026-11-27 | Remains found on the right leg; interim build shipped first | recorded, not split; stage-pipeline and test-stage guidance |
| PF-09 | candidate (E), 2026-11-28 | No amendment-round verb on done tickets | recorded, not split; convention proven over six rounds |
| PF-10 | candidate (F), 2026-11-28 | Temp-directory evidence dangles after a restart | owner-ruled path, then the O45 relocation; leftovers open |
| PF-11 | F1, 2026-11-30 | A test fixture pinned a live calendar date | fixed same session; commit a011f28 |
| PF-12 | F2, 2026-11-30 | Markdown lint walked gitignored evidence | fixed; commit 84d472c |
| PF-13 | F3, 2026-11-30 | Artifact references are machine-absolute | T-271, done, accepted 2026-12-01 |

## What the register still holds open

These are conditions, not schedules - each entry names the trigger that would
turn it into a ticket, and the store read (`task_get` on T-264) remains the
authoritative state:

- PF-01's stage-pipeline note, if the staleness pattern recurs in a future
  trial.
- PF-08's two candidates, when the stage-pipeline skill's division guidance or
  the test-stage skills' oracle wording is next edited.
- PF-09's choice between an amend verb and a documented convention, if another
  amendment round hits the refusal.
- PF-10's Hephaestus-side leftovers (expiry-aware artifact handling,
  durable-by-default evidence guidance), whenever the artifact contract is
  next revisited.
- T-266's deploy note (a stale deployed jar advertises the old update schema),
  recorded 2026-11-28 to ride the next release.

New findings do not edit this document first: they land as comments on T-264,
and this consolidation is brought along when the register's content changes in
a way a reader would need to know about.
