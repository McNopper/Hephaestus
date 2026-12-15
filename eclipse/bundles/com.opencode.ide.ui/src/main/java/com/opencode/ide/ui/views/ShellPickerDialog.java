package com.opencode.ide.ui.views;

import com.opencode.ide.ui.model.ShellRows;
import java.util.List;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

/**
 * Picker for the session's "Interactive terminal" action (T-285): lists the shells the service
 * discovered ({@code GET /api/config/shell}, a bare array of {@code path}/{@code name}/{@code
 * acceptable}) and returns the chosen row's spawn path - exactly what the PTY create spawns. The
 * first acceptable shell is preselected, so Enter keeps the automatic default's behavior. Follows
 * {@link SkillPickerDialog}'s hand-rolled table pattern; the rows come prebuilt from {@link
 * ShellRows}.
 */
public final class ShellPickerDialog extends Dialog {

  private final List<ShellRows.Row> rows;
  private Table table;
  private String selected;

  /**
   * @param rows the prebuilt, server-ordered picker rows (may be empty)
   */
  public ShellPickerDialog(Shell parent, List<ShellRows.Row> rows) {
    super(parent);
    this.rows = rows == null ? List.of() : rows;
  }

  @Override
  protected Control createDialogArea(Composite parent) {
    Composite area = (Composite) super.createDialogArea(parent);
    getShell().setText("Pick a shell");
    table = new Table(area, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION);
    table.setHeaderVisible(true);
    TableColumn shell = new TableColumn(table, SWT.NONE);
    shell.setText("Shell");
    shell.setWidth(220);
    TableColumn path = new TableColumn(table, SWT.NONE);
    path.setText("Path");
    path.setWidth(420);
    for (ShellRows.Row row : rows) {
      TableItem item = new TableItem(table, SWT.NONE);
      item.setText(0, row.label());
      item.setText(1, row.path());
      item.setData(row.path()); // the spawn path travels with the row
    }
    table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
    int defaultIndex = ShellRows.defaultIndex(rows);
    if (defaultIndex >= 0) {
      table.select(defaultIndex);
    }
    // double-click accepts the picked row
    table.addListener(SWT.DefaultSelection, event -> okPressed());
    return area;
  }

  @Override
  protected void createButtonsForButtonBar(Composite parent) {
    createButton(parent, Window.OK, "Open", true);
    createButton(parent, Window.CANCEL, "Cancel", false);
    getShell().setDefaultButton(getButton(Window.OK));
  }

  @Override
  protected void okPressed() {
    TableItem[] selection = table.getSelection();
    if (selection.length == 0) {
      return; // nothing picked - OK stays inert (the list names the shells)
    }
    Object path = selection[0].getData();
    selected = path instanceof String p ? p : null;
    super.okPressed();
  }

  /**
   * @return the spawn path of the picked shell after {@link #open()} answered {@link Window#OK};
   *     {@code null} when cancelled or nothing was picked
   */
  public String selectedShellPath() {
    return selected;
  }
}
