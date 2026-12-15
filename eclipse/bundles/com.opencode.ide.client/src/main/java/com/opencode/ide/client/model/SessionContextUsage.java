package com.opencode.ide.client.model;

/**
 * The SERVER's context accounting for a session's active epoch - T-292's replacement of the
 * client-side TUI-port derivation. Route: {@code experimental.session.contextUsage}, {@code GET
 * /api/experimental/session/{sessionID}/context/usage} (new at opencode 2.4.6, #68429; live-probed
 * 2026-12-15 at 2.5.1; experimental - may change without compatibility guarantees).
 *
 * <p>Consumed fields only. The route answers more ({@code throughSeq}, {@code compacted}, {@code
 * compactionCount}, {@code cache}, {@code media}, {@code prompt}, {@code buckets[]}, {@code
 * steps[]} - the inspector-side breakdown the Rune side-panel renders); Gson ignores unmapped
 * members, so this record stays at exactly what the Eclipse surfaces render.
 *
 * <p>Probed payload (root Hephaestus session, 34 compactions): {@code estimatedTotal} 783,626,
 * {@code window} {@code {measured: 779175, limit: 1000000, compactionTrigger: 850000, reserve:
 * 150000, lastOutput: 357, lastReasoning: 388, model: {...}}}. {@code window.measured} is the last
 * step's provider prompt ({@code input + cacheRead} - what the context actually holds); the old
 * client-side five-field sum differs by {@code lastOutput + lastReasoning} (-745 on the probed
 * session, -0.1%) with the SAME rounded percent (78%). The reference consumer (anomalyco/
 * opencode-rune PR #2521, {@code analyze.js:217}) likewise computes {@code usagePct =
 * round(measured / limit * 100)} and takes the limit from {@code window.limit} - no model-catalog
 * fetch.
 */
public record SessionContextUsage(String sessionID, long estimatedTotal, Window window) {

  /** The resolved context window: what the prompt measures against and what it measured. */
  public record Window(long measured, long limit) {}
}
