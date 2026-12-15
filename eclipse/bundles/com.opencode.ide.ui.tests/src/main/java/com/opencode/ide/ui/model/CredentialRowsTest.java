package com.opencode.ide.ui.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.opencode.ide.client.model.CredentialSummary;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * Unit tests for {@link CredentialRows} (the SWT-free row building behind the Credentials dialog,
 * T-288): no SWT, no HTTP - and no secret material anywhere (the fixtures carry placeholder
 * integration ids and labels only, per D-004).
 */
public class CredentialRowsTest {

  @Test
  public void rowsSortByLabelThenIdAndSkipUnusableEntries() {
    List<CredentialSummary> rows =
        CredentialRows.rows(
            Arrays.asList(
                null,
                new CredentialSummary(null, "integration-one", "B", true),
                new CredentialSummary("   ", "integration-one", "B", true),
                new CredentialSummary("cred_9", "integration-two", "spare", false),
                new CredentialSummary("cred_2", "integration-one", "Alpha", true),
                new CredentialSummary("cred_1", "integration-one", "alpha", false)));

    assertEquals(3, rows.size());
    // case-insensitive label sort first (alpha, Alpha), then id (cred_1 < cred_2)
    assertEquals("cred_1", rows.get(0).id());
    assertEquals("cred_2", rows.get(1).id());
    assertEquals("cred_9", rows.get(2).id());
  }

  @Test
  public void nullListYieldsEmptyRows() {
    assertTrue(CredentialRows.rows(null).isEmpty());
  }

  @Test
  public void describeComposesLabelIntegrationAndState() {
    assertEquals(
        "Primary  \u00b7  integration-one  \u00b7  active",
        CredentialRows.describe(
            new CredentialSummary("cred_1", "integration-one", "Primary", true)));
    assertEquals(
        "Spare  \u00b7  integration-two  \u00b7  inactive",
        CredentialRows.describe(
            new CredentialSummary("cred_2", "integration-two", "Spare", false)));
  }

  @Test
  public void describeDegradesBlankLabelAndUnknownIntegration() {
    assertEquals(
        "(unlabeled)  \u00b7  (unknown)  \u00b7  active",
        CredentialRows.describe(new CredentialSummary("cred_3", null, "  ", true)));
  }

  @Test
  public void emptyStateSentencePointsAtTheIntegrationsConnectSurface() {
    assertTrue(CredentialRows.EMPTY_TEXT.contains("Connect an integration"));
  }
}
