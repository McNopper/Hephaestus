package com.opencode.ide.ui.views;

import com.opencode.ide.client.OpencodeClient;
import com.opencode.ide.client.model.CredentialSummary;
import com.opencode.ide.ui.internal.ViewLoadSupport;
import com.opencode.ide.ui.model.CredentialRows;
import java.util.List;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

/**
 * Manage the stored credentials of one opencode server (T-288): lists {@code GET /api/credential}
 * and acts per row - rename via {@code PATCH /api/credential/{id}} ({@code {label}}), activate via
 * {@code POST /api/credential/{id}/activate}, remove via {@code DELETE /api/credential/{id}} after
 * a confirm. Follows {@link SavedPermissionsDialog} (table + action buttons + feedback line); loads
 * and writes run off the UI thread through {@link ViewLoadSupport}, every write re-reads the list
 * from the server. The rows carry labels and active state only - the credentials' secret payload is
 * never fetched into this dialog ({@code CredentialSummary} does not map it).
 */
public final class CredentialsDialog extends Dialog {

  private static final int RENAME = 1001;
  private static final int ACTIVATE = 1002;
  private static final int REMOVE = 1003;

  private final OpencodeClient client;
  private Table table;
  private Label feedback;

  /** The records behind the rows (the table shows label + integration + active state). */
  private List<CredentialSummary> current = List.of();

  /**
   * @param client the owning connection's client
   */
  public CredentialsDialog(Shell parent, OpencodeClient client) {
    super(parent);
    this.client = client;
  }

  @Override
  protected Control createDialogArea(Composite parent) {
    Composite area = (Composite) super.createDialogArea(parent);
    getShell().setText("Credentials");
    table = new Table(area, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION);
    table.setHeaderVisible(true);
    for (String title : new String[] {"Credential", "Integration", "State"}) {
      TableColumn column = new TableColumn(table, SWT.NONE);
      column.setText(title);
    }
    table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
    feedback = new Label(area, SWT.WRAP);
    feedback.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    reload();
    return area;
  }

  @Override
  protected void createButtonsForButtonBar(Composite parent) {
    createButton(parent, RENAME, "Rename\u2026", false);
    createButton(parent, ACTIVATE, "Activate", false);
    createButton(parent, REMOVE, "Remove", false);
    createButton(parent, Window.OK, "Close", true);
  }

  @Override
  protected void buttonPressed(int buttonId) {
    if (buttonId == Window.OK) {
      close();
      return;
    }
    TableItem[] selection = table.getSelection();
    CredentialSummary credential = selection.length == 0 ? null : selectedCredential(selection[0]);
    if (credential == null) {
      feedback.setText("select a credential first");
      return;
    }
    if (buttonId == RENAME) {
      rename(credential);
    } else if (buttonId == ACTIVATE) {
      activate(credential);
    } else if (buttonId == REMOVE) {
      confirmAndRemove(credential);
    }
  }

  /**
   * Loads the credential list off the UI thread; failures surface on the feedback line, never a
   * broken dialog.
   */
  private void reload() {
    ViewLoadSupport.load(
        "Loading credentials",
        client::listCredentials,
        this::showRows,
        error -> {
          if (!table.isDisposed()) {
            table.removeAll();
          }
          if (!feedback.isDisposed()) {
            feedback.setText("load failed: " + ViewLoadSupport.message(error));
          }
        });
  }

  /** Renders one row per credential (label + integration + state), or the empty-state sentence. */
  private void showRows(List<CredentialSummary> credentials) {
    if (table.isDisposed()) {
      return;
    }
    table.removeAll();
    current = CredentialRows.rows(credentials);
    for (CredentialSummary credential : current) {
      TableItem item = new TableItem(table, SWT.NONE);
      item.setText(0, CredentialRows.label(credential));
      item.setText(1, CredentialRows.integration(credential));
      item.setText(2, credential.active() ? "active" : "inactive");
    }
    for (TableColumn column : table.getColumns()) {
      column.pack();
    }
    feedback.setText(current.isEmpty() ? CredentialRows.EMPTY_TEXT : "");
  }

  /** The record behind a selected row (row order == {@link #current} order). */
  private CredentialSummary selectedCredential(TableItem item) {
    int index = table.indexOf(item);
    return index >= 0 && index < current.size() ? current.get(index) : null;
  }

  /** Relabels one credential off the UI thread (the entered label; cancel is never a write). */
  private void rename(CredentialSummary credential) {
    InputDialog dialog =
        new InputDialog(
            getShell(), "Rename credential", "New label:", CredentialRows.label(credential), null);
    if (dialog.open() != Window.OK) {
      return;
    }
    ViewLoadSupport.load(
        "Renaming credential",
        () -> {
          client.renameCredential(credential.id(), dialog.getValue());
          return client.listCredentials();
        },
        this::showRows,
        error -> {
          if (!feedback.isDisposed()) {
            feedback.setText("rename failed: " + ViewLoadSupport.message(error));
          }
        });
  }

  /** Makes one credential the active one off the UI thread, then refreshes from the server. */
  private void activate(CredentialSummary credential) {
    ViewLoadSupport.load(
        "Activating credential",
        () -> {
          client.activateCredential(credential.id());
          return client.listCredentials();
        },
        this::showRows,
        error -> {
          if (!feedback.isDisposed()) {
            feedback.setText("activate failed: " + ViewLoadSupport.message(error));
          }
        });
  }

  /** Confirms, then deletes one credential off the UI thread, then refreshes from the server. */
  private void confirmAndRemove(CredentialSummary credential) {
    if (!MessageDialog.openConfirm(
        getShell(),
        "Remove credential",
        "Remove the credential "
            + CredentialRows.label(credential)
            + "?\n"
            + "The integration it authenticates will need to reconnect before its next use.")) {
      return;
    }
    ViewLoadSupport.load(
        "Removing credential",
        () -> {
          client.removeCredential(credential.id());
          return client.listCredentials();
        },
        this::showRows,
        error -> {
          if (!feedback.isDisposed()) {
            feedback.setText("remove failed: " + ViewLoadSupport.message(error));
          }
        });
  }
}
