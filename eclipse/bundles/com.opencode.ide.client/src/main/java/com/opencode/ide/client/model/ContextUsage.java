package com.opencode.ide.client.model;

import java.util.Locale;

/**
 * The context-usage NUMBERS the two Eclipse surfaces render and the two wording dialects over them
 * (T-151's shared seam, so the chat status strip and the Session Details Context block can never
 * drift apart).
 *
 * <p>The numbers are SERVER truth since T-292: {@link #compute(SessionContextUsage)} maps the
 * {@code experimental.session.contextUsage} route ({@code GET /api/experimental/session/{id}/
 * context/usage}, live-probed 2026-12-15 at 2.5.1) - {@code tokens} = {@code window.measured} (the
 * last step's provider prompt: what the context actually holds), {@code percent} = {@code
 * round(measured / window.limit * 100)}. Until then this class PORTED the TUI's {@code
 * util/session.ts contextUsage} (last assistant step after the newest completed compaction, five
 * token fields summed, percent of the matched model's {@code limit.context}); the TUI still derives
 * that way client-side, but upstream's companion consumer (the Rune side-panel, PR #2521) already
 * reads the same server route - the strict policy (adopt the server capability, never reinvent)
 * decided. On the probed session the sources differ by -745 tokens (-0.1%: exactly {@code
 * lastOutput + lastReasoning}, which the five-field sum adds but the prompt does not contain) with
 * the SAME rounded percent (78%). Measured {@code <= 0} or an unusable payload returns {@code null}
 * - both surfaces then HIDE (the footer drops the segment, the sidebar block only shows when the
 * session cost &gt; 0, {@code context.tsx:21}).
 *
 * <p>Two dialects render the same {@link Usage}, exactly as the TUI does:
 *
 * <ul>
 *   <li><b>footer</b> ({@code prompt/footer.tsx} + the chat status strip): {@code 596.1K (7%)} -
 *       compact numbers, percent in parentheses;
 *   <li><b>sidebar</b> ({@code sidebar/context.tsx} + Session Details Context block): {@code 1,234
 *       tokens} / {@code 57% used} / {@code $9.96 spent} - grouped plain numbers, separate lines.
 * </ul>
 *
 * <p>Grouping/format use {@link Locale#ROOT} so the rendered wording matches the TUI's documented
 * examples on every machine (deterministic for tests too).
 */
public final class ContextUsage {

  private ContextUsage() {}

  /** The raw numbers both dialects render: summed tokens + rounded percent ({@code null} = n/a). */
  public record Usage(long tokens, Long percent) {}

  /**
   * The SERVER's context numbers as the seam's {@link Usage} (T-292): {@code tokens} = {@code
   * window.measured}, {@code percent} = {@code round(measured / window.limit * 100)}. {@code null}
   * when the payload is unusable or {@code measured <= 0} (nothing counted yet - the TUI hides);
   * the percent is omitted when the server resolved no limit ({@code window.limit <= 0} - the TUI's
   * unknown-model shape: value without percent).
   */
  public static Usage compute(SessionContextUsage usage) {
    if (usage == null || usage.window() == null) {
      return null;
    }
    long measured = usage.window().measured();
    if (measured <= 0) {
      return null;
    }
    long limit = usage.window().limit();
    if (limit <= 0) {
      return new Usage(measured, null);
    }
    return new Usage(measured, Math.round(measured / (double) limit * 100));
  }

  /**
   * TUI {@code Locale.number}: 999950+ renders "X.XM", 1000+ renders "X.XK", else the plain number.
   */
  public static String compactNumber(long value) {
    if (value >= 999950) {
      return String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0);
    }
    if (value >= 1000) {
      return String.format(Locale.ROOT, "%.1fK", value / 1000.0);
    }
    return Long.toString(value);
  }

  /** The footer dialect ({@code formatContextUsage}): {@code 596.1K (7%)}; {@code null} hides. */
  public static String footerLabel(Usage usage) {
    if (usage == null) {
      return null;
    }
    String value = compactNumber(usage.tokens());
    return usage.percent() == null ? value : value + " (" + usage.percent() + "%)";
  }

  /** The sidebar dialect line 1: {@code 1,234 tokens}; {@code null} hides. */
  public static String tokensLine(Usage usage) {
    return usage == null ? null : tokensLabel(usage.tokens());
  }

  /** The tokens wording shared by every surface: {@code 1,234 tokens} (T-153 reuses it). */
  public static String tokensLabel(long tokens) {
    return String.format(Locale.ROOT, "%,d tokens", tokens);
  }

  /** The sidebar dialect line 2: {@code 57% used}; {@code null} hides. */
  public static String percentLine(Usage usage) {
    return usage == null || usage.percent() == null ? null : usage.percent() + "% used";
  }

  /** The footer cost ({@code Intl.NumberFormat} USD): {@code $9.96}; {@code null} hides. */
  public static String costLabel(Double cost) {
    if (cost == null || cost <= 0) {
      return null;
    }
    return usdLabel(cost);
  }

  /** The one USD formatter every surface formats through ({@code $9.96}, {@code $0.00}). */
  public static String usdLabel(double value) {
    return String.format(Locale.ROOT, "$%,.2f", value);
  }

  /** The sidebar dialect line 3: {@code $9.96 spent}; {@code null} hides. */
  public static String spentLine(Double cost) {
    String label = costLabel(cost);
    return label == null ? null : label + " spent";
  }
}
