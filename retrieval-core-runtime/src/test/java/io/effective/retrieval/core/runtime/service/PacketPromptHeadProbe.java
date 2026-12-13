package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 395 — the committed, re-runnable form of the measurements in
 * {@code specs/395-packet-prompt-ceiling/measurement/head-probe.md}.
 *
 * <p><b>A probe, not a guard.</b> It asserts nothing and cannot fail on a number; it prints, so the
 * spec's tables can be re-derived rather than trusted. The quantities it reports are shape quantities —
 * what scales with the prompt — and the corpus-dependent ones are re-measured on real corpora by the
 * benchmark arm. Keeping it in the suite rather than in a scratch file is what makes the spec's
 * "measured at HEAD" claims checkable by someone who was not there.
 */
class PacketPromptHeadProbe {

    @TempDir
    Path projectRoot;

    /** The MADD effective threshold for {@code assemble_related_context}, read as a fact (research D10). */
    private static final int MADD_THRESHOLD = 32_768;

    @Test
    void printThePacketCostByPromptLength() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        for (int len : new int[] {50, 1_000, 1_001, 2_000, 8_192, 8_193, 25_000, 25_001, 208_007,
                300_000, 1_000_000}) {
            String prompt = PacketPromptFixtures.prompt(len);
            long t0 = System.nanoTime();
            RelatedContextResponse r =
                    svc.assembleRelatedContext(RelatedContextRequest.builder(prompt).build());
            long ms = (System.nanoTime() - t0) / 1_000_000;
            int bytes = ResponseJson.toJson(r).getBytes(StandardCharsets.UTF_8).length;
            System.out.println("PROBE len=" + len
                    + " bytes=" + bytes
                    + " promptEchoLen=" + (r.prompt() == null ? -1 : r.prompt().length())
                    + " promptEchoEqualsInput=" + prompt.equals(r.prompt())
                    + " echoShare=" + String.format("%.3f", (double) prompt.length() / bytes)
                    + " resources=" + r.rankedResources().size()
                    + " diags=" + r.diagnostics().stream().map(d -> d.code()).toList()
                    + " ms=" + ms);
        }
    }

    /**
     * The measurement that refutes the row's proposed site: with a supplied seed the port is never
     * called ({@code RelatedContextAssembler:205}), and the packet is the same size anyway.
     */
    @Test
    void printTheSeedBypass() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        String huge = PacketPromptFixtures.prompt(208_007);
        RelatedContextResponse r = svc.assembleRelatedContext(
                RelatedContextRequest.builder(huge)
                        .seedArtifactIds(List.of("java.method:com.x.Alpha7#handlePayload()")).build());
        System.out.println("SEEDBYPASS bytes="
                + ResponseJson.toJson(r).getBytes(StandardCharsets.UTF_8).length
                + " promptEchoLen=" + r.prompt().length()
                + " resources=" + r.rankedResources().size());
    }

    /**
     * The smallest prompt whose packet crosses MADD's effective threshold on THIS fixture — the length
     * above which a caller receives a cache handle instead of a packet. Fixture-dependent by
     * construction: a larger base packet moves it down, which is why it is printed with its base.
     *
     * <p><b>Searched only at or below the ceiling, and this feature is why.</b> A binary search needs
     * the predicate to be monotone in prompt length, and it was — until this feature made every prompt
     * above {@link PacketPromptBounds#CEILING} produce a ~1 KB refusal. Searching past the ceiling on
     * the post-feature tree returns the search's own upper bound, which is not a measurement and
     * reads like one. So the range stops at the ceiling and the absence of a crossover is printed as
     * an absence.
     *
     * <p>The 27,879 figure the spec publishes was measured at the pre-feature head, where no ceiling
     * existed; on this tree the honest reading is that no packet defers at or below 25,000 on this
     * fixture, because the fixture's base packet is small. A real corpus's base packet is 13,798 bytes
     * at the median ({@code measurement/decision.md}), and that is the number the spec's conclusion
     * actually rests on.
     */
    @Test
    void printTheMaddDeferralCrossover() {
        RetrievalService svc = PacketPromptFixtures.wiredService(
                projectRoot, PacketPromptFixtures.corpus());
        int base = bytesFor(svc, 50);
        int ceiling = PacketPromptBounds.CEILING;
        if (bytesFor(svc, ceiling) <= MADD_THRESHOLD) {
            System.out.println("MADDCROSSOVER none at or below the ceiling"
                    + " ceiling=" + ceiling + " bytesAtCeiling=" + bytesFor(svc, ceiling)
                    + " basePacketBytes=" + base + " threshold=" + MADD_THRESHOLD);
            return;
        }
        int lo = 1;
        int hi = ceiling;
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (bytesFor(svc, mid) > MADD_THRESHOLD) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        System.out.println("MADDCROSSOVER firstDeferringPromptCodePoints=" + lo
                + " basePacketBytes=" + base + " threshold=" + MADD_THRESHOLD);
    }

    private static int bytesFor(RetrievalService svc, int codePoints) {
        RelatedContextResponse r = svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(codePoints)).build());
        return ResponseJson.toJson(r).getBytes(StandardCharsets.UTF_8).length;
    }
}
