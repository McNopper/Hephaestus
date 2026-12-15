package com.opencode.ide.chat.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The plain-text block for one in-chat web search (the adopted {@code POST /api/websearch} verb,
 * T-284) - pure formatting over the client's answer map, SWT-free so it is unit-testable on its
 * own.
 *
 * <p>The live answer (probed 2026-12-15, v2.5.1) is {@code {providerID, results:[{url, title?,
 * content?, time?}]}} - only {@code url} is required per result, so every optional member is
 * rendered leniently: a missing title falls back to the url alone, a missing snippet renders no
 * snippet line, an odd shape (a result that is not a map, {@code results} that is not a list)
 * degrades instead of throwing. The output stays a readable strip: a result cap, a snippet cap and
 * a whole-output cap, all with visible markers.
 */
public final class WebsearchBlocks {

  /** Results rendered in full; the rest are counted in a visible tail line. */
  static final int MAX_RESULTS = 8;

  /** Characters of snippet text rendered per result; longer snippets end with an ellipsis. */
  static final int MAX_SNIPPET_CHARS = 200;

  /** Hard cap for the whole block; a longer block ends with a visible truncation line. */
  static final int MAX_OUTPUT_CHARS = 2000;

  private WebsearchBlocks() {}

  /**
   * Formats the adopted websearch answer into the strip's plain text: a header naming the provider
   * the SERVER picked (the answer's own {@code providerID} - the consumer sends no {@code
   * providerID}), then one numbered line per result with its snippet below. Never throws - an
   * unreadable answer degrades to a one-line block saying so, an unreadable result entry degrades
   * away while the rest render.
   */
  public static String resultText(Map<String, Object> answer) {
    if (answer == null || answer.isEmpty()) {
      return "The search returned no answer.";
    }
    String via = via(answer);
    List<Map<String, Object>> results = readableResults(answer);
    if (results.isEmpty()) {
      return rawResults(answer).isEmpty()
          ? "Web search via " + via + " - no results."
          : "Web search via " + via + " - no readable results.";
    }
    StringBuilder text =
        new StringBuilder("Web search via ").append(via).append(" - ").append(results.size());
    text.append(results.size() == 1 ? " result:" : " results:");
    int shown = Math.min(results.size(), MAX_RESULTS);
    for (int i = 0; i < shown; i++) {
      Map<String, Object> result = results.get(i);
      text.append("\n").append(i + 1).append(". ").append(resultLine(result));
      String snippet = snippet(result);
      if (!snippet.isEmpty()) {
        text.append("\n   ").append(snippet);
      }
    }
    int hidden = results.size() - shown;
    if (hidden > 0) {
      text.append("\n(").append(hidden);
      text.append(hidden == 1 ? " more result not shown" : " more results not shown");
      text.append(")");
    }
    return cap(text.toString());
  }

  /** The header's provider name - the answer's {@code providerID}, or a fixed fallback. */
  private static String via(Map<String, Object> answer) {
    Object provider = answer.get("providerID");
    return (provider instanceof String s && !s.isBlank()) ? s : "the server's default provider";
  }

  /** The answer's result list; anything but a list degrades to empty. */
  private static List<?> rawResults(Map<String, Object> answer) {
    Object raw = answer.get("results");
    return (raw instanceof List<?> list) ? list : List.of();
  }

  /** The result entries that can render (maps carrying at least an url or a title). */
  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> readableResults(Map<String, Object> answer) {
    List<Map<String, Object>> readable = new ArrayList<>();
    for (Object entry : rawResults(answer)) {
      if (entry instanceof Map<?, ?> map && resultLine((Map<String, Object>) map) != null) {
        readable.add((Map<String, Object>) map);
      }
    }
    return readable;
  }

  /**
   * One result's headline line: {@code <title> - <url>}, url alone when the title is missing (title
   * is optional on the wire), {@code null} when even the url is unreadable.
   */
  private static String resultLine(Map<String, Object> result) {
    if (result == null) {
      return null;
    }
    Object url = result.get("url");
    String urlText = url instanceof String s && !s.isBlank() ? s : null;
    Object title = result.get("title");
    String titleText = title instanceof String t && !t.isBlank() ? t : null;
    if (titleText != null && urlText != null) {
      return titleText + " - " + urlText;
    }
    if (titleText != null) {
      return titleText;
    }
    return urlText;
  }

  /** One result's snippet line (the optional {@code content}), capped with an ellipsis. */
  private static String snippet(Map<String, Object> result) {
    Object content = result.get("content");
    if (!(content instanceof String s) || s.isBlank()) {
      return "";
    }
    String flat = s.replaceAll("\\s+", " ").trim();
    if (flat.length() > MAX_SNIPPET_CHARS) {
      return flat.substring(0, MAX_SNIPPET_CHARS) + "...";
    }
    return flat;
  }

  /** The whole-output cap with a visible marker - a longer block is cut, never silently. */
  private static String cap(String text) {
    if (text.length() <= MAX_OUTPUT_CHARS) {
      return text;
    }
    return text.substring(0, MAX_OUTPUT_CHARS) + "\n... (output truncated)";
  }
}
