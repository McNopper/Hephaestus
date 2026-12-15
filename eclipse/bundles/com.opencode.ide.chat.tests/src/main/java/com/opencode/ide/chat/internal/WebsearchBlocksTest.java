package com.opencode.ide.chat.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Unit tests for the web-search result block (T-284): the plain-text formatting of the adopted
 * {@code POST /api/websearch} answer into the transcript strip's text - the header naming the
 * provider the SERVER picked, numbered results with snippets, and the lenient degradation for the
 * wire's optional members (only {@code url} is required per result) and odd shapes. Pure logic, no
 * SWT anywhere.
 */
public class WebsearchBlocksTest {

  private static Map<String, Object> result(String url, String title, String content) {
    Map<String, Object> result = new HashMap<>();
    if (url != null) {
      result.put("url", url);
    }
    if (title != null) {
      result.put("title", title);
    }
    if (content != null) {
      result.put("content", content);
    }
    return result;
  }

  @Test
  public void formatsHeaderProviderCountAndNumberedResultsWithSnippets() {
    Map<String, Object> answer =
        Map.of(
            "providerID",
            "tinyfish",
            "results",
            List.of(
                result("https://example.com/a", "First result", "Snippet one."),
                result("https://example.com/b", "Second result", "Snippet two.")));

    String text = WebsearchBlocks.resultText(answer);

    assertEquals(
        "Web search via tinyfish - 2 results:"
            + "\n1. First result - https://example.com/a"
            + "\n   Snippet one."
            + "\n2. Second result - https://example.com/b"
            + "\n   Snippet two.",
        text);
  }

  /** The live answer's optional members: no title -> the url alone; no content -> no snippet. */
  @Test
  public void optionalMembersDegradeVisibly() {
    Map<String, Object> answer =
        Map.of(
            "providerID",
            "exa",
            "results",
            List.of(result("https://example.com/bare", null, null)));

    assertEquals(
        "Web search via exa - 1 result:\n1. https://example.com/bare",
        WebsearchBlocks.resultText(answer));
  }

  /** A result with a title but no url (url IS required on the wire) still renders its title. */
  @Test
  public void titleWithoutUrlRendersTheTitleAlone() {
    Map<String, Object> answer =
        Map.of("providerID", "exa", "results", List.of(result(null, "Title only", null)));

    assertEquals(
        "Web search via exa - 1 result:\n1. Title only", WebsearchBlocks.resultText(answer));
  }

  @Test
  public void snippetWhitespaceIsFlattenedToOneLine() {
    Map<String, Object> answer =
        Map.of(
            "providerID",
            "exa",
            "results",
            List.of(result("https://example.com/a", "T", "line one\n\nline   two\tthree")));

    assertTrue(
        "the snippet is one flat line: " + WebsearchBlocks.resultText(answer),
        WebsearchBlocks.resultText(answer).contains("\n   line one line two three"));
    assertFalse(WebsearchBlocks.resultText(answer).contains("\n\n"));
  }

  @Test
  public void longSnippetIsTruncatedWithAnEllipsis() {
    String longContent = "x".repeat(WebsearchBlocks.MAX_SNIPPET_CHARS + 50);
    Map<String, Object> answer =
        Map.of(
            "providerID",
            "exa",
            "results",
            List.of(result("https://example.com/a", "T", longContent)));

    String text = WebsearchBlocks.resultText(answer);
    assertTrue(
        "the snippet is capped with an ellipsis",
        text.contains("x".repeat(WebsearchBlocks.MAX_SNIPPET_CHARS) + "..."));
    assertFalse(text.contains("x".repeat(WebsearchBlocks.MAX_SNIPPET_CHARS + 1)));
  }

  @Test
  public void resultsBeyondTheCapAreCountedInATailLine() {
    List<Map<String, Object>> results = new ArrayList<>();
    for (int i = 0; i < WebsearchBlocks.MAX_RESULTS + 3; i++) {
      results.add(result("https://example.com/" + i, "R" + i, null));
    }
    Map<String, Object> answer = Map.of("providerID", "exa", "results", results);

    String text = WebsearchBlocks.resultText(answer);

    assertTrue(
        text.contains(
            "\n" + WebsearchBlocks.MAX_RESULTS + ". R" + (WebsearchBlocks.MAX_RESULTS - 1)));
    assertFalse(text.contains("R" + WebsearchBlocks.MAX_RESULTS + " -"));
    assertTrue(text.contains("(3 more results not shown)"));
  }

  @Test
  public void singularPluralFormsAreGrammatical() {
    Map<String, Object> one =
        Map.of("providerID", "exa", "results", List.of(result("https://e.com/1", "A", null)));
    assertTrue(WebsearchBlocks.resultText(one).contains(" - 1 result:"));

    List<Map<String, Object>> results = new ArrayList<>();
    for (int i = 0; i < WebsearchBlocks.MAX_RESULTS + 1; i++) {
      results.add(result("https://e.com/" + i, "R" + i, null));
    }
    Map<String, Object> capped = Map.of("providerID", "exa", "results", results);
    String text = WebsearchBlocks.resultText(capped);
    assertTrue(text.contains(" - 9 results:"));
    assertTrue(text.contains("(1 more result not shown)"));
  }

  @Test
  public void emptyAndUnreadableAnswersDegradeToReadableText() {
    assertEquals("The search returned no answer.", WebsearchBlocks.resultText(null));
    assertEquals("The search returned no answer.", WebsearchBlocks.resultText(Map.of()));
    assertEquals(
        "Web search via tinyfish - no results.",
        WebsearchBlocks.resultText(Map.of("providerID", "tinyfish", "results", List.of())));
    // 'results' that is not a list at all
    assertEquals(
        "Web search via tinyfish - no results.",
        WebsearchBlocks.resultText(Map.of("providerID", "tinyfish", "results", "junk")));
    // entries that cannot render degrade away, and the header says what remains
    assertEquals(
        "Web search via tinyfish - no readable results.",
        WebsearchBlocks.resultText(
            Map.of("providerID", "tinyfish", "results", List.of("junk", 42))));
    assertEquals(
        "Web search via tinyfish - no readable results.",
        WebsearchBlocks.resultText(Map.of("providerID", "tinyfish", "results", List.of("", ""))));
  }

  /** A missing providerID falls back to a readable name - never a bare 'null' in the header. */
  @Test
  public void missingProviderIdFallsBackToADefaultName() {
    assertEquals(
        "Web search via the server's default provider - no results.",
        WebsearchBlocks.resultText(Map.of("results", List.of())));
    assertEquals(
        "Web search via the server's default provider - no results.",
        WebsearchBlocks.resultText(Map.of("providerID", "  ", "results", List.of())));
  }

  @Test
  public void unreadableEntriesAmongReadableOnesDegradeAway() {
    List<Object> mixed = new ArrayList<>();
    mixed.add(result("https://example.com/good", "Good", null));
    mixed.add("not a map");
    mixed.add(null);
    mixed.add(new HashMap<>()); // a map with no url and no title
    Map<String, Object> answer = Map.of("providerID", "exa", "results", mixed);

    assertEquals(
        "Web search via exa - 1 result:\n1. Good - https://example.com/good",
        WebsearchBlocks.resultText(answer));
  }

  @Test
  public void wholeOutputIsCappedWithAVisibleMarker() {
    List<Map<String, Object>> results = new ArrayList<>();
    for (int i = 0; i < WebsearchBlocks.MAX_RESULTS; i++) {
      results.add(
          result(
              "https://example.com/" + i,
              "T" + i + "y".repeat(40),
              "z".repeat(WebsearchBlocks.MAX_SNIPPET_CHARS)));
    }
    Map<String, Object> answer = Map.of("providerID", "exa", "results", results);

    String text = WebsearchBlocks.resultText(answer);

    assertTrue(
        "the block is capped: " + text.length(),
        text.length() <= WebsearchBlocks.MAX_OUTPUT_CHARS + "\n... (output truncated)".length());
    assertTrue(text.endsWith("\n... (output truncated)"));
  }
}
