package com.opencode.ide.ui.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.opencode.ide.client.model.ShellExecutable;
import com.opencode.ide.ui.model.ShellRows.Row;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * Unit tests for {@link ShellRows} (the SWT-free row building behind the interactive terminal's
 * shell picker, T-285): no SWT, no HTTP.
 */
public class ShellRowsTest {

  @Test
  public void rowsKeepServerOrderAndSkipEntriesWithoutUsablePath() {
    List<Row> rows =
        ShellRows.rows(
            Arrays.asList(
                null,
                new ShellExecutable("  ", "blank-path", true),
                new ShellExecutable("C:\\Windows\\system32\\cmd.exe", "cmd", true),
                new ShellExecutable("/usr/bin/pwsh", "pwsh", true)));

    assertEquals(2, rows.size());
    assertEquals(
        "the server's discovery order is kept (the first acceptable entry is the default)",
        "cmd",
        rows.get(0).name());
    assertEquals("pwsh", rows.get(1).name());
    assertEquals("C:\\Windows\\system32\\cmd.exe", rows.get(0).path());
    assertTrue(rows.get(0).acceptable());
  }

  @Test
  public void nullListYieldsEmptyRows() {
    assertTrue(ShellRows.rows(null).isEmpty());
  }

  /** The display name: the server's {@code name}, the path as the fallback (path-only payloads). */
  @Test
  public void nameFallsBackToThePath() {
    List<Row> rows =
        ShellRows.rows(
            List.of(
                new ShellExecutable("/bin/zsh", "zsh", true),
                new ShellExecutable("/bin/ksh", "  ", true)));

    assertEquals("zsh", rows.get(0).name());
    assertEquals("/bin/ksh", rows.get(1).name());
    assertEquals("the fallback also drives the label", "/bin/ksh", rows.get(1).label());
  }

  /** An unacceptable shell stays offered (the array is the server's truth) but is marked. */
  @Test
  public void unacceptableShellsStayOfferedButAreMarked() {
    Row row =
        ShellRows.rows(List.of(new ShellExecutable("C:\\Windows\\System32\\cmd.exe", "cmd", false)))
            .get(0);

    assertFalse(row.acceptable());
    assertEquals("cmd", row.name());
    assertEquals("cmd (may not work)", row.label());
  }

  /** The preselection: the FIRST acceptable row - the automatic default's exact choice. */
  @Test
  public void defaultIndexIsTheFirstAcceptableRow() {
    assertEquals(
        1,
        ShellRows.defaultIndex(
            ShellRows.rows(
                List.of(
                    new ShellExecutable("/bin/ksh", "ksh", false),
                    new ShellExecutable("/bin/zsh", "zsh", true),
                    new ShellExecutable("/bin/sh", "sh", true)))));
    assertEquals("an empty picker has no preselection", -1, ShellRows.defaultIndex(List.of()));
    assertEquals(
        "no acceptable row either",
        -1,
        ShellRows.defaultIndex(
            ShellRows.rows(List.of(new ShellExecutable("/bin/ksh", "ksh", false)))));
  }
}
