package com.opencode.ide.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.google.gson.Gson;
import com.opencode.ide.client.model.ContextUsage;
import com.opencode.ide.client.model.SessionContextUsage;
import org.junit.Test;

/**
 * Unit tests for {@link ContextUsage} - the shared context-usage seam (T-151): the numbers both
 * Eclipse surfaces render (chat status strip footer dialect, Session Details sidebar dialect) and
 * their formatters. Since T-292 the numbers are SERVER truth: the payloads below parse through the
 * SAME Gson the production wire path uses ({@link SessionContextUsage}, consume-only record), from
 * the LIVE route shape probed 2026-12-15 at 2.5.1 - the unmapped inspector members
 * (buckets/steps/cache/media/prompt) must be tolerated by the real parse path.
 */
public class ContextUsageTest {

  private static final Gson GSON = new Gson();

  /**
   * The probed envelope TRIMMED to the consumed members plus unmapped ones ({@code throughSeq},
   * {@code compacted}, {@code compactionCount}, {@code steps}) - exactly what {@code {data:...}}
   * carries under the v2 envelope (the verb unwraps it).
   */
  private static final String PROBED_USAGE =
      """
      {"sessionID":"ses_1","throughSeq":133349,"compacted":true,"compactionCount":34,
       "estimatedTotal":783626,
       "window":{"measured":779175,"limit":1000000,"compactionTrigger":850000,
                 "reserve":150000,"lastOutput":357,"lastReasoning":388,
                 "model":{"id":"<model>","providerID":"<provider>","variant":"max"}},
       "buckets":[{"id":"shell","tokens":240518,"count":9,"items":[]}],
       "steps":[{"seq":5,"messageID":"msg_1","prompt":18396,"input":17628,"output":148,
                 "reasoning":277,"cacheRead":768,"cacheWrite":0,"delta":18396,"label":"x"}]}
      """;

  private static SessionContextUsage usage(String json) {
    return GSON.fromJson(json, SessionContextUsage.class);
  }

  // ---------- compute (the numbers, from the server payload) ----------

  @Test
  public void computeMapsTheProbedPayloadMeasuredOverWindowLimit() {
    ContextUsage.Usage usage = ContextUsage.compute(usage(PROBED_USAGE));

    assertEquals(
        "tokens = window.measured (the probed session's real number)", 779_175L, usage.tokens());
    assertEquals("percent = round(measured / limit * 100)", Long.valueOf(78L), usage.percent());
  }

  @Test
  public void computeOmitsThePercentWhenTheServerResolvedNoLimit() {
    ContextUsage.Usage usage =
        ContextUsage.compute(
            usage(
                """
                {"sessionID":"ses_1","estimatedTotal":600000,
                 "window":{"measured":600000}}
                """));

    assertEquals(600_000L, usage.tokens());
    assertNull(
        "no resolved limit -> value without percent (the TUI unknown-model shape)",
        usage.percent());
  }

  @Test
  public void computeHidesOnUnusablePayloadsAndZeroMeasured() {
    assertNull(ContextUsage.compute(null));
    assertNull("no window member", ContextUsage.compute(usage("{\"sessionID\":\"ses_1\"}")));
    assertNull(
        "measured 0 - nothing counted yet - hides the segment",
        ContextUsage.compute(
            usage(
                """
                {"sessionID":"ses_1","estimatedTotal":0,"window":{"measured":0,"limit":1000000}}
                """)));
  }

  // ---------- the footer dialect (chat status strip / TUI prompt footer) ----------

  @Test
  public void footerLabelRendersCompactWithPercentInParentheses() {
    assertEquals("600.0K (60%)", ContextUsage.footerLabel(new ContextUsage.Usage(600_000, 60L)));
    assertEquals("600.0K", ContextUsage.footerLabel(new ContextUsage.Usage(600_000, null)));
    assertNull(ContextUsage.footerLabel(null));
  }

  @Test
  public void compactNumberMatchesTheTuiLocaleNumber() {
    assertEquals("999", ContextUsage.compactNumber(999));
    assertEquals("1.2K", ContextUsage.compactNumber(1234));
    assertEquals("1.0M", ContextUsage.compactNumber(999950));
  }

  // ---------- the sidebar dialect (Session Details Context block, T-151) ----------

  @Test
  public void sidebarLinesUseTheTuiWordingVerbatim() {
    ContextUsage.Usage usage = ContextUsage.compute(usage(PROBED_USAGE));

    assertEquals(
        "grouped plain numbers, not the compact footer",
        "779,175 tokens",
        ContextUsage.tokensLine(usage));
    assertEquals("78% used", ContextUsage.percentLine(usage));
    assertEquals("$9.96 spent", ContextUsage.spentLine(9.96));
  }

  @Test
  public void sidebarLinesHideIndividuallyLikeTheTuiShows() {
    ContextUsage.Usage noPercent =
        ContextUsage.compute(
            usage(
                """
                {"sessionID":"ses_1","estimatedTotal":600000,"window":{"measured":600000}}
                """));

    assertNull("no percent -> no percent line", ContextUsage.percentLine(noPercent));
    assertNull(ContextUsage.tokensLine(null));
    assertNull(ContextUsage.percentLine(null));
    assertNull("free sessions show no spent line", ContextUsage.spentLine(null));
    assertNull(ContextUsage.spentLine(0.0));
    assertNull(ContextUsage.costLabel(-1.0));
  }

  @Test
  public void costLabelFormatsUsdLikeTheTuiMoney() {
    assertEquals("$9.96", ContextUsage.costLabel(9.96));
    assertEquals("$1,234.50", ContextUsage.costLabel(1234.5));
  }
}
