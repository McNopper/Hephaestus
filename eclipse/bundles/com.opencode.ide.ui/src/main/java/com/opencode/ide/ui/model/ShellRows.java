package com.opencode.ide.ui.model;

import com.opencode.ide.client.model.ShellExecutable;
import java.util.List;

/**
 * Rows for the interactive terminal's shell picker (T-285): converts the client's {@code GET
 * /config/shell} list (a BARE array of {@code path}/{@code name}/{@code acceptable} objects) into
 * picker rows whose {@link Row#path()} is exactly what the PTY create spawns. SWT-free so the
 * mapping is unit-testable; the dialog only renders. Server order is KEPT - the first acceptable
 * entry is the spawn default the automatic path has always used.
 */
public final class ShellRows {

  private ShellRows() {}

  /**
   * @param shells the client's list (may be {@code null}); entries without a usable path are
   *     skipped - they could never be spawned
   * @return rows in server order (NOT sorted: the order is the server's discovery order and the
   *     first acceptable entry is the default)
   */
  public static List<Row> rows(List<ShellExecutable> shells) {
    if (shells == null) {
      return List.of();
    }
    return shells.stream()
        .filter(shell -> shell != null && shell.path() != null && !shell.path().isBlank())
        .map(shell -> new Row(shell.path(), nameOf(shell), shell.acceptable()))
        .toList();
  }

  private static String nameOf(ShellExecutable shell) {
    if (shell.name() != null && !shell.name().isBlank()) {
      return shell.name();
    }
    return shell.path(); // path-only payloads render under their path
  }

  /**
   * @return the row index to preselect - the FIRST acceptable shell (exactly the entry the
   *     automatic path in {@code InteractiveTerminalDialog} spawns today), {@code -1} when no row
   *     is acceptable (no preselection; the user picks consciously)
   */
  public static int defaultIndex(List<Row> rows) {
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i).acceptable()) {
        return i;
      }
    }
    return -1;
  }

  /** One picker row: the spawn path, the display name and the server's acceptable flag. */
  public record Row(String path, String name, boolean acceptable) {

    /** The display name for the picker's first column; unacceptable shells are marked. */
    public String label() {
      return acceptable ? name : name + " (may not work)";
    }
  }
}
