package com.opencode.ide.ui.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for the SWT-free {@link FilePreview} behind the Repo view's content preview (the
 * consumer of the client's {@code getFileContent}, v2 {@code GET /api/fs/read/<path>}): the
 * missing/empty/binary notes, the verbatim text passthrough, and the size cap + NUL-byte refusal
 * that keep megabytes and binary garbage out of the preview dialog. No SWT, no JFace, no Display.
 */
public class FilePreviewTest {

  // ---------- missing / empty ----------

  @Test
  public void nullContentIsTheMissingFileNote() {
    FilePreview.Preview preview = FilePreview.of("docs/readme.md", null);

    assertNull(preview.text());
    assertFalse(preview.binary());
    assertFalse(preview.truncated());
    assertEquals("The file does not exist on the opencode server.", preview.document());
  }

  @Test
  public void emptyContentIsTheEmptyFileNote() {
    FilePreview.Preview preview = FilePreview.of("docs/readme.md", "");

    assertFalse(preview.binary());
    assertFalse(preview.truncated());
    assertEquals("The file is empty.", preview.document());
  }

  @Test
  public void blankButNotEmptyContentIsRenderedAsText() {
    FilePreview.Preview preview = FilePreview.of("docs/readme.md", "   \n\t");

    assertFalse(preview.truncated());
    assertEquals("   \n\t", preview.document());
  }

  // ---------- text passthrough ----------

  @Test
  public void textContentPassesThroughVerbatim() {
    String content = "int main() {\n    return 0;\n}\n";

    FilePreview.Preview preview = FilePreview.of("src/main.cpp", content);

    assertEquals(content, preview.text());
    assertFalse(preview.binary());
    assertFalse(preview.truncated());
    assertEquals(content, preview.document());
  }

  // ---------- size cap ----------

  @Test
  public void longContentIsTruncatedAtTheCap() {
    StringBuilder big = new StringBuilder();
    for (int i = 0; i < FilePreview.MAX_CHARS + 100; i++) {
      big.append('a');
    }

    FilePreview.Preview preview = FilePreview.of("big.log", big.toString());

    assertEquals(FilePreview.MAX_CHARS, preview.text().length());
    assertTrue(preview.truncated());
    assertFalse(preview.binary());
    assertTrue(
        preview
            .document()
            .endsWith("[preview truncated after " + FilePreview.MAX_CHARS + " characters]"));
  }

  @Test
  public void contentExactlyAtTheCapIsNotTruncated() {
    StringBuilder exact = new StringBuilder();
    for (int i = 0; i < FilePreview.MAX_CHARS; i++) {
      exact.append('x');
    }

    FilePreview.Preview preview = FilePreview.of("exact.log", exact.toString());

    assertEquals(FilePreview.MAX_CHARS, preview.text().length());
    assertFalse(preview.truncated());
    assertEquals(exact.toString(), preview.document());
  }

  // ---------- binary refusal ----------

  @Test
  public void nulByteInTheHeadMarksTheFileBinary() {
    FilePreview.Preview preview = FilePreview.of("image.png", "abc\0def");

    assertTrue(preview.binary());
    assertNull(preview.text());
    assertEquals(
        "This file looks binary (NUL bytes within its first "
            + FilePreview.BINARY_SCAN_CHARS
            + " characters) - no content preview.",
        preview.document());
  }

  @Test
  public void binaryDocumentNeverCarriesTheRawBytes() {
    StringBuilder binary = new StringBuilder("PK\0\0"); // real NUL bytes, not octal escapes
    for (int i = 0; i < 500; i++) {
      binary.append("junk-junk-junk");
    }

    FilePreview.Preview preview = FilePreview.of("archive.zip", binary.toString());

    assertTrue(preview.binary());
    assertFalse(preview.document().contains("junk-junk-junk"));
  }

  @Test
  public void nulByteBeyondTheScanWindowStaysText() {
    StringBuilder late = new StringBuilder();
    for (int i = 0; i < FilePreview.BINARY_SCAN_CHARS; i++) {
      late.append('a');
    }
    late.append('\0');

    FilePreview.Preview preview = FilePreview.of("late-nul.log", late.toString());

    assertFalse(preview.binary()); // past the scan window the content is trusted as text
    assertTrue(preview.truncated()); // ...and then still size-capped
    assertEquals(FilePreview.MAX_CHARS, preview.text().length());
  }
}
