package com.opencode.ide.tasks;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The local root registry and the durable artifact-ref forms (T-271, T-264 finding F3): a path
 * artifact ref must survive a checkout move without a bulk repoint, so it is stored relative to a
 * NAMED base instead of a machine-absolute path.
 *
 * <p>Three forms a {@code file}/{@code path} ref can take:
 *
 * <ul>
 *   <li><b>repo-relative</b> - {@code docs/system.md}: the target lives in the repository that owns
 *       the store ({@code <repo>/.harness/tasks}). No configuration is involved - the store knows
 *       its repo by layout ({@code TaskStore.repoRootOrNull}) and the ref survives a move of that
 *       repo, a clone, or another machine as-is.
 *   <li><b>named-root</b> - {@code ../MarkdownViewer/docs/system.md}: the target lives under a
 *       REGISTERED root outside the store's repository. The {@code ../} marks "outside the store's
 *       repo" and the next path segment names the root; root-name -&gt; machine path lives in the
 *       REGISTRY ({@link #registryFile()}), a machine-local file kept OUTSIDE the store - the
 *       {@code releng/init-local-settings.ps1} local-settings pattern, never committed. The
 *       registry is the AUTHORITY when it knows the name, so a checkout can move and heal by
 *       editing one entry; a store with no registry yet falls back to the layout convention (a
 *       sibling directory of that name), so a fresh clone resolves without configuration.
 *   <li><b>absolute</b> - kept as recorded when the target is under no known root (machine-local
 *       one-offs such as a temp log or an installed dropins folder), or when a pre-T-271 engine
 *       recorded it. Absolute refs keep resolving exactly as stored; {@code task_migrate_refs}
 *       rewrites the first two shapes into their durable form.
 * </ul>
 *
 * <p>Only {@code file}/{@code path} kinds are rewritten: {@code git} (a commit/branch), {@code url}
 * and {@code doc} (an id) are not filesystem paths - the same kinds/scope AGENTS.md's artifact rule
 * already describes. History and comment lines are append-only and are NEVER rewritten: they keep
 * the absolute path that was current when the entry happened, and the doctor never reads them.
 */
public final class TaskRoots {

  private static final Logger LOG = Logger.getLogger(TaskRoots.class.getName());

  /** JVM property override for the registry file (tests, one-off runs). */
  public static final String PROPERTY = "opencode.taskRoots";

  /** Environment override for the registry file (same purpose, for launchers). */
  public static final String ENV = "OPENCODE_TASK_ROOTS";

  /** Marks a ref as named-root: {@code ../<name>/<path>}. */
  static final String NAMED_PREFIX = "../";

  private final Path registryFile;

  /** Uses the machine-local default registry ({@link #defaultRegistryFile()}). */
  public TaskRoots() {
    this(null);
  }

  /**
   * @param registryFile the registry to read, or {@code null} for {@link #defaultRegistryFile()}
   *     (tests inject a fixture file so they never depend on the machine's own registry)
   */
  public TaskRoots(Path registryFile) {
    this.registryFile = registryFile == null ? defaultRegistryFile() : registryFile;
  }

  /**
   * Where the machine-local mapping lives: {@code opencode.taskRoots} property, then the {@code
   * OPENCODE_TASK_ROOTS} environment variable, then {@code ~/.config/opencode/task-roots.json} -
   * beside the local opencode settings the {@code releng/init-local-settings.ps1} pattern writes.
   * Never inside the store: the mapping is machine state, the store is shared truth.
   */
  public static Path defaultRegistryFile() {
    String property = System.getProperty(PROPERTY);
    if (property != null && !property.isBlank()) {
      return Path.of(property.trim());
    }
    String env = System.getenv(ENV);
    if (env != null && !env.isBlank()) {
      return Path.of(env.trim());
    }
    return Path.of(System.getProperty("user.home", "."), ".config", "opencode", "task-roots.json");
  }

  /** The registry file this instance reads. */
  public Path registryFile() {
    return registryFile;
  }

  /**
   * The registry contents, read fresh on every call (a checkout move heals by editing the file - no
   * restart may pin a stale map). A missing file is the normal fresh-machine state and yields an
   * empty map; an unreadable or malformed file logs a warning and also yields an empty map, which
   * degrades to the layout convention instead of inventing a mapping.
   */
  public Map<String, Path> roots() {
    Map<String, Path> out = new LinkedHashMap<>();
    if (registryFile == null || !Files.isRegularFile(registryFile)) {
      return out;
    }
    String text;
    try {
      text = Files.readString(registryFile, StandardCharsets.UTF_8);
    } catch (IOException e) {
      LOG.log(Level.WARNING, "cannot read the root registry " + registryFile, e);
      return out;
    }
    if (text.isBlank()) {
      return out;
    }
    try {
      JsonElement parsed = JsonParser.parseString(text);
      if (!parsed.isJsonObject()) {
        LOG.warning("root registry " + registryFile + " is not a JSON object - treated as empty");
        return out;
      }
      JsonObject object = parsed.getAsJsonObject();
      for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
        if (!entry.getValue().isJsonPrimitive()) {
          continue;
        }
        try {
          Path path = Path.of(entry.getValue().getAsString()).toAbsolutePath().normalize();
          out.put(entry.getKey(), path);
        } catch (InvalidPathException badValue) {
          LOG.warning(
              "root registry " + registryFile + " entry '" + entry.getKey() + "' is not a path");
        }
      }
    } catch (RuntimeException malformed) {
      LOG.log(Level.WARNING, "root registry " + registryFile + " is not valid JSON", malformed);
    }
    return out;
  }

  /**
   * The registered root a name points at: exact key first, then a case-insensitive match (the
   * registry is hand-editable, Windows paths are case-insensitive). {@code null} = unregistered.
   */
  public Path rootForName(String name) {
    if (name == null || name.isBlank()) {
      return null;
    }
    Map<String, Path> roots = roots();
    Path exact = roots.get(name);
    if (exact != null) {
      return exact;
    }
    for (Map.Entry<String, Path> entry : roots.entrySet()) {
      if (entry.getKey().equalsIgnoreCase(name)) {
        return entry.getValue();
      }
    }
    return null;
  }

  /**
   * The registered root a machine-absolute target sits under (the longest such root, so nested
   * registrations stay unambiguous), or {@code null} when it sits under no registered root.
   */
  public String nameForTarget(Path target) {
    if (target == null) {
      return null;
    }
    Path abs = target.toAbsolutePath().normalize();
    String best = null;
    int bestLength = -1;
    for (Map.Entry<String, Path> entry : roots().entrySet()) {
      Path base = entry.getValue();
      if (abs.startsWith(base) && base.toString().length() > bestLength) {
        best = entry.getKey();
        bestLength = base.toString().length();
      }
    }
    return best;
  }

  /** Whether a ref uses the named-root form ({@code ../<name>/<path>}). */
  public static boolean isNamedRef(String ref) {
    return namedRefName(ref) != null;
  }

  /**
   * The root name a named-root ref carries, or {@code null} when the ref is not in the form (no
   * {@code ../} prefix, no tail after the name, or a {@code .}/{@code ..} name - those stay plain
   * relative refs).
   */
  public static String namedRefName(String ref) {
    if (ref == null || !ref.startsWith(NAMED_PREFIX)) {
      return null;
    }
    String rest = ref.substring(NAMED_PREFIX.length());
    int slash = rest.indexOf('/');
    if (slash <= 0 || slash == rest.length() - 1) {
      return null; // no name, or no path after the name
    }
    String name = rest.substring(0, slash);
    if (".".equals(name) || "..".equals(name)) {
      return null; // ../../x is a plain (possibly unreachable) relative path, not a root name
    }
    return name;
  }

  /**
   * The path under the root a named-root ref carries ({@code ../A/b/c.md} -&gt; {@code b/c.md}).
   */
  public static String namedRefTail(String ref) {
    String name = namedRefName(ref);
    if (name == null) {
      return null;
    }
    return ref.substring(NAMED_PREFIX.length() + name.length() + 1);
  }

  /**
   * The durable form a path artifact ref is RECORDED in (T-271 AC2): repo-relative for a target
   * inside the store's own repository, named-root for a target under a registered root, and the
   * input unchanged otherwise (already relative, machine-local absolute, or not a path at all).
   *
   * <p>Idempotent by construction: a ref that is already durable is not absolute, so it is returned
   * unchanged. A cross-volume target that cannot be expressed relative to its base (a {@code
   * relativize} across drive roots throws) keeps its absolute form, which still names it.
   *
   * @param repoRoot the store's repository root, or {@code null} when the layout gives none
   * @param ref the ref as the caller supplied it
   */
  public String durableRef(Path repoRoot, String ref) {
    if (ref == null || ref.isBlank()) {
      return ref;
    }
    Path target;
    try {
      target = Path.of(ref);
    } catch (InvalidPathException notAPath) {
      return ref;
    }
    if (!target.isAbsolute()) {
      return ref;
    }
    Path abs = target.toAbsolutePath().normalize();
    if (repoRoot != null) {
      Path repo = repoRoot.toAbsolutePath().normalize();
      if (abs.startsWith(repo)) {
        try {
          return separators(repo.relativize(abs));
        } catch (IllegalArgumentException differentRoots) {
          return ref;
        }
      }
    }
    String name = nameForTarget(abs);
    if (name != null) {
      Path base = rootForName(name);
      try {
        return NAMED_PREFIX + name + "/" + separators(base.relativize(abs));
      } catch (IllegalArgumentException differentRoots) {
        return ref;
      }
    }
    return ref;
  }

  /**
   * The doctor's REFUSAL clause for one path ref: {@code null} when it resolves, otherwise the text
   * between the ticket id and the ref (the caller prefixes {@code <id>: } and suffixes {@code :
   * <ref>}). Resolution order: a named-root ref resolves through the registry (the authority) and,
   * when the name is unregistered, through the layout convention under the repo root; any other ref
   * resolves under the repo root, absolute refs to themselves. A plain ref with no known repo root
   * keeps the pre-T-271 skip (the dedicated-store caveat in contracts.md); a named-root ref is
   * resolvable without a repo root because its base is the registry.
   *
   * @param repoRoot the store's repository root, or {@code null} when the layout gives none
   * @param kind the artifact kind, kept in the message so the wording stays exactly what a
   *     pre-T-271 doctor printed for this shape
   * @param ref the ref as stored
   */
  public String refusalBecause(Path repoRoot, String kind, String ref) {
    String name = namedRefName(ref);
    if (name != null) {
      Path registered = rootForName(name);
      if (registered != null) {
        return exists(registered, namedRefTail(ref))
            ? null
            : "artifact " + kind + " ref does not resolve under " + registered;
      }
      if (repoRoot != null && exists(repoRoot, ref)) {
        return null; // layout convention: a sibling checkout of that name, no registry yet
      }
      return "artifact "
          + kind
          + " ref does not resolve (root '"
          + name
          + "' not in "
          + registryFile
          + (repoRoot == null ? "" : "; not under " + repoRoot)
          + ")";
    }
    if (repoRoot == null) {
      return null;
    }
    return exists(repoRoot, ref)
        ? null
        : "artifact " + kind + " ref does not resolve under " + repoRoot;
  }

  /**
   * {@code Files.exists} under a base that tolerates a relative ref no {@link Path} can be built
   * for - that is exactly the corruption the doctor exists to surface, so it counts as missing
   * instead of throwing out of the report.
   */
  private static boolean exists(Path base, String relative) {
    try {
      return Files.exists(base.resolve(relative));
    } catch (InvalidPathException notAPath) {
      return false;
    }
  }

  /** Forward-slash refs: store files and docs are portable text, Windows separators are not. */
  private static String separators(Path path) {
    return path.toString().replace('\\', '/');
  }
}
