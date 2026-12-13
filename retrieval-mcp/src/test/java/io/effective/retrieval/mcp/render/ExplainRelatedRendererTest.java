package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 — text/markdown render of the proof trace: proof shows per-hop evidence refs + the evidence
 * section; summary omits them; a why-not renders its reason + actionable message and ZERO hops.
 */
class ExplainRelatedRendererTest {

    private static ProofTrace twoHopTrace(String style) {
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 1);
        mix.put("INFERRED", 1);
        ProofHop h1 = new ProofHop("action:A", "calls", "java.method:S#m()", "EXACT", "invokes", "EXACT",
                false, List.of("ev-1"));
        ProofHop h2 = new ProofHop("java.method:S#m()", "writes", "db.table:T", "INFERRED", null, null,
                true, List.of("ev-2"));
        ProofPath path = new ProofPath(List.of(h1, h2), 2, "INFERRED", mix, 0.8);
        EvidenceRecord e1 = new EvidenceRecord("ev-1", "action:A", "src/A.java", 12, 12, "calls", "EXACT",
                "java-source", null, null);
        EvidenceRecord e2 = new EvidenceRecord("ev-2", "java.method:S#m()", "src/S.java", 40, 42, "writes",
                "INFERRED", "mybatis", null, null);
        return new ProofTrace("action:A", "db.table:T", "gen-1", "FRESH", style,
                List.of(path), null, List.of(e1, e2), false, List.of());
    }

    @Test
    void proofRendersHopsEvidenceRefsAndEvidenceSection() {
        String md = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(twoHopTrace("proof"));
        assertThat(md).contains("# explain_related — action:A");
        assertThat(md).contains("[calls/EXACT]").contains("[writes/INFERRED]");
        assertThat(md).contains("(registry-miss)"); // h2 has registryMiss=true
        assertThat(md).contains("[ev-1]").contains("[ev-2]");
        assertThat(md).contains("## Evidence (2)");
        assertThat(md).contains("src/A.java:12").contains("src/S.java:40-42");
    }

    /**
     * Feature 338 (FR-013, TQ-007c) — the text surface carries the same distinction the JSON does.
     *
     * <p>This renderer is shared by MCP and the CLI ({@code JavaRetrievalCli} constructs it too), so
     * Principle V parity here is structural rather than a second implementation kept in step. What
     * was NOT covered before this cell is the distinction itself: the feature added a conditional to
     * {@code ExplainRelatedRenderer} and the only test touching this file was updated mechanically
     * for the new record arity, asserting nothing about what it renders.
     *
     * <p>The two records below are identical on {@code (sourcePath, lineStart, lineEnd, producer,
     * confidence)} and differ only in the declared member — the discriminating pair, on text. An
     * agent reading the rendered line must be able to tell them apart, which is the entire point of
     * the feature; before it, both printed exactly {@code src/X.java:1 [p, EXACT]}.
     */
    @Test
    void textRendersTheDeclaredMemberAndOmitsItWhenUnstated() {
        EvidenceRecord fabricated = new EvidenceRecord("ev-f", "a:1", "src/X.java", 1, 1, "declares",
                "EXACT", "p", null, "FILE_LEVEL");
        EvidenceRecord genuine = new EvidenceRecord("ev-g", "a:1", "src/X.java", 1, 1, "declares",
                "EXACT", "p", null, "EXACT_RANGE");
        EvidenceRecord silent = new EvidenceRecord("ev-s", "a:1", "src/X.java", 1, 1, "declares",
                "EXACT", "p", null, null);
        ProofHop hop = new ProofHop("a:1", "declares", "a:2", "EXACT", null, null, false,
                List.of("ev-f", "ev-g", "ev-s"));
        ProofTrace trace = new ProofTrace("a:1", "a:2", "gen-1", "FRESH", "proof",
                List.of(new ProofPath(List.of(hop), 1, "EXACT", Map.of("EXACT", 1), 1.0)), null,
                List.of(fabricated, genuine, silent), false, List.of());

        String md = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace);

        assertThat(md)
                .as("a fabricated whole-file placeholder and a genuine one-line span print the same "
                        + "coordinates; only the declared member separates them")
                .contains("- ev-f: src/X.java:1 [p, EXACT, FILE_LEVEL]")
                .contains("- ev-g: src/X.java:1 [p, EXACT, EXACT_RANGE]");
        assertThat(md)
                .as("a silent producer must render no extra token: 'I have not said' and 'this is "
                        + "file-level' are different statements, and a default would invent one")
                .contains("- ev-s: src/X.java:1 [p, EXACT]\n");
    }

    @Test
    void summaryOmitsEvidenceRefsAndEvidenceSection() {
        String md = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(twoHopTrace("summary"));
        assertThat(md).contains("[calls/EXACT]");
        assertThat(md).doesNotContain("[ev-1]");
        assertThat(md).doesNotContain("## Evidence");
    }

    @Test
    void whyNotRendersReasonMessageAndNoHops() {
        WhyNot whyNot = new WhyNot("no_path_within_bounds", "No path connects from and to.", "a:1", "a:2",
                20, null);
        ProofTrace trace = new ProofTrace("a:1", "a:2", "gen-1", "FRESH", "proof",
                List.of(), whyNot, List.of(), false, List.of());
        String md = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace);
        assertThat(md).contains("why-not: no_path_within_bounds");
        assertThat(md).contains("No path connects from and to.");
        assertThat(md).contains("searchedDepth=20");
        assertThat(md).doesNotContain("## Path");
    }

    @Test
    void plainFormatUsesAsciiArrow() {
        String plain = new ExplainRelatedRenderer(ResponseFormat.PLAIN).render(twoHopTrace("proof"));
        assertThat(plain).contains("->");
        assertThat(plain).doesNotContain("→");
    }
}
