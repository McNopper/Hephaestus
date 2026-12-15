package com.opencode.ide.ui.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

/**
 * Component tests for {@link LocationReload} (the SWT-free location read and reload-action texts
 * behind the Server view's reload-configuration action, T-287): no SWT, no HTTP — the fixtures
 * mirror the wire shapes the client verb hands over (the flattened {@code Location.PublicInfo}).
 */
public class LocationReloadTest {

  /** The live server's shape (probed 2026-12-15, T-287): bare object, long hex project id. */
  private static Map<String, Object> liveLocation() {
    Map<String, Object> project = new HashMap<>();
    project.put("id", "245ad256e974f2cf1c1a37c8acba665b26d94836");
    project.put("directory", "C:\\Users\\demo");
    project.put("canonical", "C:\\Users\\demo\\repo");
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "C:\\Users\\demo");
    location.put("project", project);
    return location;
  }

  @Test
  public void ofReadsTheFlattenedPublicInfoFields() {
    LocationReload info = LocationReload.of(liveLocation());

    assertTrue(info.known());
    String text = info.dialogText();
    assertTrue("the directory renders: " + text, text.contains("C:\\Users\\demo"));
    assertTrue("the project id shortens: " + text, text.contains("245ad256e9\u2026"));
    assertTrue("the project directory renders: " + text, text.contains("C:\\Users\\demo"));
    assertTrue(
        "the differing canonical directory renders: " + text,
        text.contains("C:\\Users\\demo\\repo"));
    assertTrue("the outcome line leads: " + text, text.startsWith("Configuration reloaded."));
  }

  @Test
  public void ofDegradesToUnknownOnNullAndEmptyMaps() {
    assertFalse(LocationReload.of(null).known());
    assertFalse(LocationReload.of(Map.of()).known());
    assertEquals(
        "Configuration reloaded.\n\nThe server did not report its location.",
        LocationReload.of(Map.of()).dialogText());
  }

  @Test
  public void ofDoesNotUnwrapTheDataEnvelopeTheClientAlreadyFlattens() {
    // the client contract (OpencodeClient#getLocation) flattens {data:{...}} before the model
    // sees it; a handed-over envelope therefore has no readable PublicInfo fields at top level
    Map<String, Object> enveloped = Map.of("data", liveLocation());

    assertFalse(LocationReload.of(enveloped).known());
  }

  @Test
  public void ofSkipsAProjectThatIsNotAnObject() {
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "C:\\wt");
    location.put("project", "proj_1");

    LocationReload info = LocationReload.of(location);

    assertTrue(info.known());
    assertTrue(info.dialogText().contains("C:\\wt"));
    assertFalse(
        "the degraded project renders nothing: " + info.dialogText(),
        info.dialogText().contains("Project:"));
  }

  @Test
  public void ofDegradesBlankFields() {
    Map<String, Object> project = new HashMap<>();
    project.put("id", "   ");
    project.put("directory", "");
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "  ");
    location.put("project", project);

    assertFalse(LocationReload.of(location).known());
  }

  @Test
  public void equalProjectAndCanonicalDirectoriesRenderOnce() {
    Map<String, Object> project = new HashMap<>();
    project.put("id", "proj_1");
    project.put("directory", "C:\\wt");
    project.put("canonical", "C:\\wt");
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "C:\\wt");
    location.put("project", project);

    String text = LocationReload.of(location).dialogText();

    assertTrue(text.contains("Project directory: C:\\wt"));
    assertFalse(
        "the identical canonical directory adds no line: " + text,
        text.contains("Canonical directory:"));
  }

  @Test
  public void unreadableReportsTheReloadOutcomeAndTheReadFailure() {
    LocationReload info = LocationReload.unreadable("HTTP 503");

    assertFalse(info.known());
    String text = info.dialogText();
    assertTrue(
        "the reload still reports as done: " + text, text.startsWith("Configuration reloaded."));
    assertTrue("the read failure is named: " + text, text.contains("HTTP 503"));
  }

  @Test
  public void unreadableDegradesANullOrBlankReason() {
    assertTrue(LocationReload.unreadable(null).dialogText().contains("unknown reason"));
    assertTrue(LocationReload.unreadable("  ").dialogText().contains("unknown reason"));
  }

  @Test
  public void shortProjectIdsStayVerbatim() {
    Map<String, Object> project = new HashMap<>();
    project.put("id", "proj_1");
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "C:\\wt");
    location.put("project", project);

    assertTrue(LocationReload.of(location).dialogText().contains("Project: proj_1"));
  }

  @Test
  public void confirmTextDisclosesTheCancellationSemantics() {
    String text = LocationReload.confirmText();

    // the openapi disclosure the confirm dialog must carry: the destructive-adjacent parts
    assertTrue(text.contains("shuts down and rebuilds every loaded location"));
    assertTrue(text.contains("Pending permission requests and forms are cancelled"));
    assertTrue(text.contains("running sessions continue"));
  }

  @Test
  public void unknownInstanceRendersTheNoReportSentence() {
    assertEquals(
        "Configuration reloaded.\n\nThe server did not report its location.",
        LocationReload.UNKNOWN.dialogText());
    assertFalse(LocationReload.UNKNOWN.known());
  }

  @Test
  public void extraProjectKeysAreIgnored() {
    // the wire schema forbids extra properties, the lenient read tolerates them
    Map<String, Object> project = new HashMap<>();
    project.put("id", "proj_1");
    project.put("directory", "C:\\wt");
    project.put("canonical", "C:\\wt");
    project.put("icon", "rocket");
    project.put("commands", Map.of("test", "mvn verify"));
    Map<String, Object> location = new HashMap<>();
    location.put("directory", "C:\\wt");
    location.put("project", project);

    String text = LocationReload.of(location).dialogText();

    assertTrue(text.contains("Project: proj_1"));
    assertFalse(text.contains("rocket"));
  }
}
