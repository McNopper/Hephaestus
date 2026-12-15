package com.opencode.ide.ui.model;

/**
 * Pure (SWT-free) guardrails for the Repo view's file-content preview — the consumer of the
 * client's {@code getFileContent} (v2 {@code GET /api/fs/read/<path>?location[directory]=…}, the
 * raw file bytes, {@code null} on 404). The raw answer is turned into the document a read-only
 * dialog can show: verbatim text up to a hard character cap (a preview never pulls megabytes into
 * the UI), a "not found" note for the client's {@code null}, an empty-file note, and a binary
 * refusal so a NUL-bearing file never renders as garbage. The scan window is the file's head — the
 * usual binary heuristic. The dialog only renders; every rule here is unit-tested.
 */
public final class FilePreview {

  /** The preview is capped: longer files render truncated (the dialog never takes megabytes). */
  public static final int MAX_CHARS = 8000;

  /**
   * Binary scan window: a NUL within the first {@code BINARY_SCAN_CHARS} characters marks the file
   * binary. Past the window the content is trusted as text (and then still size-capped).
   */
  public static final int BINARY_SCAN_CHARS = 8000;

  private FilePreview() {}

  /**
   * Builds the preview of one file from its raw content.
   *
   * @param path the workspace-relative path (for labels)
   * @param content the raw file content; {@code null} = the client's 404 answer (file missing)
   * @return the preview; {@link Preview#document()} renders the dialog text
   */
  public static Preview of(String path, String content) {
    if (content == null) {
      return new Preview(path, null, false, false);
    }
    int scan = Math.min(content.length(), BINARY_SCAN_CHARS);
    for (int i = 0; i < scan; i++) {
      if (content.charAt(i) == '\0') {
        return new Preview(path, null, true, false);
      }
    }
    boolean truncated = content.length() > MAX_CHARS;
    String text = truncated ? content.substring(0, MAX_CHARS) : content;
    return new Preview(path, text, false, truncated);
  }

  /**
   * One preview: the (possibly truncated) text, or the flags that replace it — {@code binary}
   * refuses the content outright, {@code text == null} without {@code binary} is the missing file.
   *
   * @param path the workspace-relative path
   * @param text the content to render ({@code null} when missing or binary)
   * @param binary whether the content was refused as binary (NUL bytes in the scan window)
   * @param truncated whether {@code text} was cut at {@link #MAX_CHARS}
   */
  public record Preview(String path, String text, boolean binary, boolean truncated) {

    /**
     * @return the dialog document: the content itself, or the human-readable note for the missing /
     *     empty / binary cases (plus the truncation marker when cut)
     */
    public String document() {
      if (binary) {
        return "This file looks binary (NUL bytes within its first "
            + BINARY_SCAN_CHARS
            + " characters) - no content preview.";
      }
      if (text == null) {
        return "The file does not exist on the opencode server.";
      }
      if (text.isEmpty()) {
        return "The file is empty.";
      }
      if (truncated) {
        return text + "\n\n[preview truncated after " + MAX_CHARS + " characters]";
      }
      return text;
    }
  }
}
