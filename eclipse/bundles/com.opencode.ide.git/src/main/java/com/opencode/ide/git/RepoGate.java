package com.opencode.ide.git;

import java.util.function.Supplier;

/**
 * Cross-process serializer for mutations of shared repository state — the store's commit →
 * pull-rebase → push discipline (the fleet-era worktree/branch lifecycle and merge-back were
 * retired with the worktree isolation layer, T-306).
 *
 * <p>Why it exists: git does not queue on {@code .git/index.lock} — it fails fast. Without a shared
 * gate, two concurrent engines (or an engine and a store sync) intermittently lost that race and
 * surfaced as blocked tickets; worse, a per-instance Java lock (like the old the fleet engine's
 * merge lock, removed in U-110) only serialized ONE engine while the Board and a chat session each
 * built their own. The gate uses the canonical common git directory, so linked worktrees and path
 * aliases share a permanent OS lock file ({@code <git-common-dir>/opencode-build/repository.lock} —
 * the neutral tooling home under the git dir, T-306). Nested calls on the owning thread are
 * reentrant.
 *
 * <p>Pure Java, no Eclipse/OSGi. The lock map never evicts: one entry per distinct repository per
 * process lifetime is bounded by usage.
 */
public final class RepoGate {

  private RepoGate() {}

  /** Runs {@code action} while holding the repo's gate (value form). */
  public static <T> T with(java.nio.file.Path repoRoot, Supplier<T> action) {
    return FileGate.with(lockPath(repoRoot), action);
  }

  /**
   * The gate's lock file: {@code <git-common-dir>/opencode-build/repository.lock}. Resolves the
   * canonical common git directory (worktree pointer → {@code commondir} → real path) so linked
   * worktrees and path aliases share one permanent OS lock; {@code .git/opencode-build/} is the
   * neutral home for opencode tooling state under the git dir (T-306 — the fleet-named root died
   * with the worktree isolation layer).
   */
  private static java.nio.file.Path lockPath(java.nio.file.Path repoRoot) {
    repoRoot = repoRoot.toAbsolutePath().normalize();
    java.nio.file.Path git = repoRoot.resolve(".git");
    try {
      if (java.nio.file.Files.isRegularFile(git)) {
        String pointer = java.nio.file.Files.readString(git).trim();
        if (!pointer.startsWith("gitdir:")) {
          throw new IllegalStateException("invalid git directory pointer: " + git);
        }
        git = repoRoot.resolve(pointer.substring("gitdir:".length()).trim()).normalize();
        java.nio.file.Path common = git.resolve("commondir");
        if (java.nio.file.Files.isRegularFile(common)) {
          git = git.resolve(java.nio.file.Files.readString(common).trim()).normalize();
        }
      }
      // Canonicalize existing metadata so aliases share JVM locks as well
      // as the same OS lock. Non-repository test roots remain supported.
      if (java.nio.file.Files.exists(git)) {
        git = git.toRealPath();
      }
      return git.resolve("opencode-build").resolve("repository.lock");
    } catch (java.io.IOException e) {
      throw new IllegalStateException("cannot resolve git directory in " + repoRoot, e);
    }
  }

  /** Runs {@code action} while holding the repo's gate (void form). */
  public static void with(java.nio.file.Path repoRoot, Runnable action) {
    with(
        repoRoot,
        () -> {
          action.run();
          return null;
        });
  }
}
