package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Diagnostic;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.List;
import org.junit.jupiter.api.Test;

class ImpactRendererTest {

    @Test
    void markdownRendersImpactedHopsWithConfidenceBandsAndLinkTypes() {
        ImpactHop hop = new ImpactHop("java.class:Affected", "java.class", "Affected", 1,
                "calls", "src/Affected.java:L1-L10", Confidence.EXACT);
        ImpactResult result = new ImpactResult("java.class:Origin", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of(), ResponseConfidence.neutral());

        String md = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("# impact — origin=java.class:Origin — 1 hop(s) — freshness=CURRENT");
        assertThat(md).contains("## 🟢 java.class:Affected (d=1)");
        assertThat(md).contains("- kind: java.class");
        assertThat(md).contains("- via: [calls]");
        assertThat(md).contains("- confidence: EXACT");
        assertThat(md).contains("- source: src/Affected.java:L1-L10");
    }

    @Test
    void plainMapsConfidenceEnumToAsciiBands() {
        ImpactHop high = new ImpactHop("a:1", "a", "n1", 1, "lt", "loc", Confidence.EXACT);
        ImpactHop medium = new ImpactHop("a:2", "a", "n2", 2, "lt", "loc", Confidence.INFERRED);
        ImpactHop low = new ImpactHop("a:3", "a", "n3", 3, "lt", "loc", Confidence.HEURISTIC);
        ImpactResult result = new ImpactResult("origin", List.of(high, medium, low),
                GenerationFreshnessState.CURRENT, null, List.of(), ResponseConfidence.neutral());

        String plain = new ImpactRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(plain).contains("[HIGH] a:1");
        assertThat(plain).contains("[MEDIUM] a:2");
        assertThat(plain).contains("[LOW] a:3");
        assertThat(plain).doesNotContain("🟢").doesNotContain("🟡").doesNotContain("🟠");
    }

    @Test
    void markdownRendersKindBreakdownWhenHistogramPresentAndOmitsWhenNull() {
        // Feature 229 (FR-012): the "## Kind breakdown" section renders one "- kind: count" line per entry
        // when the histogram is present, and is omitted entirely when the model field is null.
        ImpactHop hop = new ImpactHop("java.method:Affected", "java.method", "Affected", 1,
                "calls", "src/Affected.java:L1-L10", Confidence.EXACT);
        ImpactResult withHistogram = new ImpactResult("java.class:Origin", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of(), ResponseConfidence.neutral())
                .withImpactedKindHistogram(List.of(
                        new io.effective.retrieval.core.api.model.KindCount("java.method", 2),
                        new io.effective.retrieval.core.api.model.KindCount("config.property", 1)));
        ImpactResult withoutHistogram = new ImpactResult("java.class:Origin", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of(), ResponseConfidence.neutral());

        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(withHistogram))
                .contains("## Kind breakdown\n- java.method: 2\n- config.property: 1\n");
        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(withoutHistogram))
                .doesNotContain("Kind breakdown");
    }

    @Test
    void emptyImpactedListEmitsNoHopsBanner() {
        ImpactResult result = new ImpactResult("origin", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of(), ResponseConfidence.neutral());

        String md = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("🔴 No impacted artifacts found");
    }

    @Test
    void emptyBudgetCutoffExplainsThePartialSearch() {
        Diagnostic budget = new Diagnostic("impact.search_budget_exhausted", DiagnosticSeverity.WARN,
                "Impact blast-radius truncated at the node-visit budget for origin", List.of(), null,
                List.of(), null, "g", "fixture");
        ImpactResult result = new ImpactResult("origin", List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(budget), ResponseConfidence.neutral());

        assertThat(new ImpactRenderer(ResponseFormat.PLAIN).render(result))
                .contains("No impacted artifacts were verified before the search budget was exhausted.")
                .contains("impact.search_budget_exhausted")
                .doesNotContain("No impacted artifacts found");
    }

    @Test
    void anEmptyAnswerNamesNoParameter() {
        // Feature 412 (FR-006): the old line advised "relaxing linkTypeFilter", a parameter MCP impact does
        // not have, and contradicted a rolled-up honest zero's search_source remedy.
        ImpactResult result = new ImpactResult("origin", List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(), ResponseConfidence.neutral());

        String md = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);
        String plain = new ImpactRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(md).contains("\n🔴 No impacted artifacts found.\n\n").doesNotContain("linkTypeFilter")
                .doesNotContain("maxDepth");
        assertThat(plain).contains("\n[NONE] No impacted artifacts found.\n\n").doesNotContain("linkTypeFilter")
                .doesNotContain("maxDepth");
    }

    @Test
    void aDiagnosticsRemedyRendersOnTheLineAfterIt() {
        // Feature 412 (FR-007): the text surface used to drop recommendedAction, so the honest zero's
        // search_source remedy reached JSON callers only.
        Diagnostic zero = new Diagnostic("impact.no_dependents", DiagnosticSeverity.INFO,
                "java.class:p.T and its 2 declared members have no recorded dependents.", List.of("java.class:p.T"),
                null, List.of(), "Use search_source to find references to the type that are not member calls.",
                "g", "core-runtime");
        Diagnostic plainOne = new Diagnostic("impact.member_rollup", DiagnosticSeverity.INFO,
                "java.class:p.T impact includes its 2 declared members (0 of them credited with a row).",
                List.of(), null, List.of(), null, "g", "core-runtime");
        ImpactResult result = new ImpactResult("java.class:p.T", List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(plainOne, zero), ResponseConfidence.neutral());

        for (ResponseFormat format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
            assertThat(new ImpactRenderer(format).render(result)).contains("## Diagnostics\n"
                    + "- impact.member_rollup: java.class:p.T impact includes its 2 declared members"
                    + " (0 of them credited with a row).\n"
                    + "- impact.no_dependents: java.class:p.T and its 2 declared members have no recorded"
                    + " dependents.\n"
                    + "  - remedy: Use search_source to find references to the type that are not member calls.\n\n");
        }
    }

    @Test
    void theGenericPlaceholderRemedyIsNotRendered() {
        // The runtime's generic factory stamps this on every diagnostic; under a method's honest zero it would
        // tell a caller with a healthy index to rebuild it.
        Diagnostic zero = new Diagnostic("impact.no_dependents", DiagnosticSeverity.INFO,
                "java.method:p.T#m() has no recorded dependents.", List.of(), null, List.of(),
                Diagnostic.GENERIC_RECOMMENDED_ACTION, "g", "core-runtime");
        ImpactResult result = new ImpactResult("java.method:p.T#m()", List.of(), GenerationFreshnessState.CURRENT,
                null, List.of(zero), ResponseConfidence.neutral());

        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(result))
                .contains("- impact.no_dependents: java.method:p.T#m() has no recorded dependents.\n\n")
                .doesNotContain("remedy").doesNotContain("rebuild the index");
    }

    @Test
    void aBlankRemedyRendersNoRemedyLine() {
        Diagnostic blank = new Diagnostic("impact.cycle_detected", DiagnosticSeverity.WARN, "cycle", List.of(), null,
                List.of(), "  ", "g", "core-runtime");
        ImpactResult result = new ImpactResult("origin", List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(blank), ResponseConfidence.neutral());

        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(result))
                .contains("- impact.cycle_detected: cycle\n\n").doesNotContain("remedy");
    }
}
