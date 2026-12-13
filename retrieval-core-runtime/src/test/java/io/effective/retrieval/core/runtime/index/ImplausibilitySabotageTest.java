package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T031, FR-009) — the Mandate F sabotage cell for the implausibility verdict.
 *
 * <p>A guard that has never been observed to fire is not evidence of anything. This reconstructs the
 * measured {@code alfresco-community-repo} wipe — 119,176 links surviving with ZERO {@code calls} while
 * the method count stayed in the tens of thousands — and asserts the verdict fires on it.
 *
 * <p><strong>The sabotage is the INPUT, not the source.</strong> Reverting a production line and
 * observing red is not reproducible in CI and is indistinguishable from a broken build; it also cannot
 * run as part of the suite it is supposed to protect. A sabotaged generation can.
 *
 * <p>This is the cell that would have caught the real incident. The index sat in that state for a day,
 * a feature's baselines were captured against it, and nothing in the system noticed — the loss was
 * found by a hand-written census.
 */
class ImplausibilitySabotageTest {

    private static final StructuralPlausibilityRegistry REGISTRY =
            StructuralPlausibilityRegistry.build(List.of(new JavaLikePlugin()));

    /**
     * The measured shape of the incident: 119,176 links of which none are {@code calls}, over a corpus
     * whose method count is unambiguously large.
     */
    private static IndexingManifest alfrescoWipeShape() {
        return new IndexingManifest("gen-wiped", 47_312,
                Map.of("java.method", 47_312, "java.class", 8_004), List.of(), List.of(), List.of(),
                "2026-08-14T00:00:00Z", Map.of(), Map.of(), 119_176,
                Map.of("declares", 55_000, "extends", 8_004, "implements", 12_000, "references", 44_172),
                List.of(), 0L);
    }

    /** The same corpus with its call graph intact — one edge is enough to make it plausible. */
    private static IndexingManifest healthyShape() {
        return new IndexingManifest("gen-healthy", 47_312,
                Map.of("java.method", 47_312, "java.class", 8_004), List.of(), List.of(), List.of(),
                "2026-08-14T00:00:00Z", Map.of(), Map.of(), 169_649,
                Map.of("declares", 55_000, "extends", 8_004, "implements", 12_000, "references", 44_172,
                        "calls", 50_473),
                List.of(), 0L);
    }

    @Test
    void theVerdictFiresOnTheMeasuredWipeShape() {
        StructuralPlausibilityRegistry.Verdict verdict = REGISTRY.evaluate(alfrescoWipeShape());

        assertThat(verdict.implausible())
                .as("the guard must fire on the exact shape it was built for, or it is decoration")
                .isTrue();
        assertThat(verdict.observedKindCount()).isEqualTo(47_312);
        assertThat(verdict.firedRule().requiredLinkType()).isEqualTo("calls");
    }

    @Test
    void theDiagnosticNamesTheRealCountsAndCallsItselfAHeuristic() {
        Diagnostic diagnostic = REGISTRY.implausibilityDiagnostic(alfrescoWipeShape()).orElseThrow();

        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
        assertThat(diagnostic.details())
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND, "java.method")
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND_COUNT, 47_312)
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_TYPE, "calls")
                .containsEntry(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_COUNT, 0);
        // It must not claim proof of loss; the honest register is "implausible", not "broken".
        assertThat(diagnostic.recommendedAction()).contains("heuristic");
    }

    @Test
    void theSameCorpusWithItsCallGraphIntactIsClean() {
        // Without this control the sabotage cell proves only that SOMETHING fires. Every other count in
        // the two manifests is identical; only the calls edges differ, so this isolates the one variable.
        assertThat(REGISTRY.evaluate(healthyShape()).implausible()).isFalse();
        assertThat(REGISTRY.implausibilityDiagnostic(healthyShape())).isEmpty();
    }

    @Test
    void anEmptyRegistryWouldMissTheWipeEntirely() {
        // The cost of having no core-seeded default, stated rather than hidden: if the owning plugin
        // stops declaring its rule, this incident becomes invisible again and every other test in the
        // feature still passes. StructuralPlausibilityDeclarationTest is what prevents that.
        assertThat(StructuralPlausibilityRegistry.empty().evaluate(alfrescoWipeShape()).implausible())
                .isFalse();
    }

    private record JavaLikePlugin() implements RetrievalPlugin {

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("java-like", "1.0.0", List.of(), List.of(),
                    List.of("java.method"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return List.of(new StructuralPlausibilityRule("java.method", 1000, "calls"));
        }
    }
}
