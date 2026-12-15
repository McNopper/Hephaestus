package com.opencode.ide.ui.model;

import com.opencode.ide.client.model.CredentialSummary;
import java.util.Comparator;
import java.util.List;

/**
 * Rows for the "Credentials" dialog (T-288): converts the client's {@code GET /api/credential} list
 * into sorted, null-tolerant display rows (label, integration, active badge) and the dialog's text
 * pieces. SWT-free so the mapping is unit-testable; the dialog only renders. A credential whose id
 * is unusable is skipped - a credential that cannot be addressed for rename/activate/ remove must
 * not be listed (the SavedPermissionRows rule). The secret payload is never part of a row - {@code
 * CredentialSummary} does not carry it.
 */
public final class CredentialRows {

  /** Empty-state sentence for the dialog when the server stores no credentials. */
  public static final String EMPTY_TEXT =
      "No credentials are stored on this server. Connect an integration to create one.";

  private CredentialRows() {}

  /**
   * @param credentials the client's list (may be {@code null}; entries without a usable id are
   *     skipped)
   * @return rows sorted by label, then integration, then id (all case-insensitive, through the
   *     degrading cells so absent labels never break the sort) - stable for the dialog
   */
  public static List<CredentialSummary> rows(List<CredentialSummary> credentials) {
    if (credentials == null) {
      return List.of();
    }
    return credentials.stream()
        .filter(
            credential ->
                credential != null && credential.id() != null && !credential.id().isBlank())
        .sorted(
            Comparator.comparing(CredentialRows::label, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CredentialRows::integration, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CredentialSummary::id, String.CASE_INSENSITIVE_ORDER))
        .toList();
  }

  /**
   * The row's label cell - null or blank degrades to {@code (unlabeled)} so a row always renders
   * recognisably (the rename dialog prefills it).
   */
  public static String label(CredentialSummary credential) {
    return credential.label() == null || credential.label().isBlank()
        ? "(unlabeled)"
        : credential.label();
  }

  /** The row's integration cell - null or blank degrades to {@code (unknown)}. */
  public static String integration(CredentialSummary credential) {
    return credential.integrationID() == null || credential.integrationID().isBlank()
        ? "(unknown)"
        : credential.integrationID();
  }

  /**
   * One table cell: {@code label · integrationID · active/inactive} - the composed form of {@link
   * #label} and {@link #integration} plus the active state.
   */
  public static String describe(CredentialSummary credential) {
    String state = credential.active() ? "active" : "inactive";
    return label(credential) + "  \u00b7  " + integration(credential) + "  \u00b7  " + state;
  }
}
