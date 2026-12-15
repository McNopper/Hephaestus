package com.opencode.ide.ui.model;

import java.util.Map;

/**
 * SWT-free read of the service's location info ({@code GET /api/location} -> {@code
 * Location.PublicInfo}: {@code {directory, project:{id, directory, canonical}}}) plus the two
 * human-readable texts of the Server view's reload-configuration action (T-287) — the {@link
 * ProjectVcs}/{@link McpServerRows} seam: lenient by design, every absent, blank or wrongly typed
 * field degrades instead of throwing, so the reload feedback always renders.
 *
 * <p>The client verb {@link com.opencode.ide.client.OpencodeClient#getLocation()} hands over the
 * already-flattened {@code Location.PublicInfo} object (the {@code data} envelope is unwrapped
 * client-side), so {@link #of} reads the fields at the top level only — no envelope handling here,
 * no parallel machinery with the client's parsing.
 */
public final class LocationReload {

  /** The degradation instance: nothing readable was served. */
  public static final LocationReload UNKNOWN = new LocationReload(null, null, null, null, null);

  private final String directory;
  private final String projectId;
  private final String projectDirectory;
  private final String projectCanonical;
  private final String unreadable; // why the follow-up location read failed; null when read

  private LocationReload(
      String directory,
      String projectId,
      String projectDirectory,
      String projectCanonical,
      String unreadable) {
    this.directory = directory;
    this.projectId = projectId;
    this.projectDirectory = projectDirectory;
    this.projectCanonical = projectCanonical;
    this.unreadable = unreadable;
  }

  /**
   * Lenient read of the map the location verb returns; the schema is {@code directory} (required)
   * plus {@code project} (an object with {@code id}, {@code directory}, {@code canonical} — all
   * required on the wire, but leniently skipped here when absent, blank or not an object). A map
   * with nothing readable degrades to {@link #UNKNOWN}.
   */
  public static LocationReload of(Map<String, Object> location) {
    if (location == null || location.isEmpty()) {
      return UNKNOWN;
    }
    String directory = text(location.get("directory"));
    String id = null;
    String projectDirectory = null;
    String canonical = null;
    Object project = location.get("project");
    if (project instanceof Map<?, ?> p) {
      id = text(p.get("id"));
      projectDirectory = text(p.get("directory"));
      canonical = text(p.get("canonical"));
    }
    if (directory == null && id == null) {
      return UNKNOWN;
    }
    return new LocationReload(directory, id, projectDirectory, canonical, null);
  }

  /**
   * The honest degradation for a reload that succeeded while its follow-up location read failed:
   * the feedback still reports the reload outcome and names the read failure instead of hiding it.
   */
  public static LocationReload unreadable(String reason) {
    return new LocationReload(
        null, null, null, null, reason == null || reason.isBlank() ? "unknown reason" : reason);
  }

  /** Whether a location was actually read (the feedback can show the resolved location). */
  public boolean known() {
    return unreadable == null && (directory != null || projectId != null);
  }

  /**
   * The confirmation disclosure of the reload action. The openapi semantics are destructive
   * adjacent (every loaded location is shut down and rebuilt; pending permission requests and forms
   * are cancelled), so the action must disclose exactly that before acting.
   */
  public static String confirmText() {
    return "Re-read the server's configuration?\n\n"
        + "The server shuts down and rebuilds every loaded location. Pending permission requests"
        + " and forms are cancelled; running sessions continue with fresh services at the next"
        + " step boundary.";
  }

  /** The dialog text of the reload feedback: the outcome line plus the resolved location. */
  public String dialogText() {
    if (unreadable != null) {
      return "Configuration reloaded.\n\nThe reloaded location could not be read ("
          + unreadable
          + ").";
    }
    if (!known()) {
      return "Configuration reloaded.\n\nThe server did not report its location.";
    }
    StringBuilder sb = new StringBuilder("Configuration reloaded.\n\nResolved location:\n");
    if (directory != null) {
      sb.append("  Directory: ").append(directory).append("\n");
    }
    if (projectId != null) {
      sb.append("  Project: ").append(shortId(projectId)).append("\n");
    }
    if (projectDirectory != null) {
      sb.append("  Project directory: ").append(projectDirectory).append("\n");
    }
    // the canonical directory only adds information when it differs from the project directory
    if (projectCanonical != null && !projectCanonical.equals(projectDirectory)) {
      sb.append("  Canonical directory: ").append(projectCanonical).append("\n");
    }
    return sb.toString();
  }

  /** Long service project ids (40-char hex on the live server) shorten to a scannable prefix. */
  private static String shortId(String id) {
    return id.length() <= 12 ? id : id.substring(0, 10) + "\u2026";
  }

  /** Null-tolerant string read: null and blank degrade to null. */
  private static String text(Object value) {
    if (!(value instanceof String s) || s.isBlank()) {
      return null;
    }
    return s;
  }
}
