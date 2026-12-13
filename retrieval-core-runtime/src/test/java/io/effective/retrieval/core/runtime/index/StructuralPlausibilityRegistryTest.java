package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T004) — the evaluation truth table for {@link StructuralPlausibilityRegistry}.
 *
 * <p>Fixtures are constructed manifests, never a thousand-method source tree: the predicate reads
 * persisted counts, so indexing real methods would test the indexer, not the predicate, and would take
 * minutes to prove arithmetic.
 */
class StructuralPlausibilityRegistryTest {

    private static final StructuralPlausibilityRule JAVA_RULE =
            new StructuralPlausibilityRule("java.method", 1000, "calls");

    private static StructuralPlausibilityRegistry registryWith(StructuralPlausibilityRule... rules) {
        RetrievalPlugin plugin = new StubPlugin(List.of(rules));
        return StructuralPlausibilityRegistry.build(List.of(plugin));
    }

    private static IndexingManifest manifest(Map<String, Integer> kindCounts,
            Map<String, Integer> linkTypeCounts) {
        int artifactCount = kindCounts.values().stream().mapToInt(Integer::intValue).sum();
        int linkCount = linkTypeCounts.values().stream().mapToInt(Integer::intValue).sum();
        return new IndexingManifest("gen-1", artifactCount, kindCounts, List.of(), List.of(), List.of(),
                "2026-08-14T00:00:00Z", Map.of(), Map.of(), linkCount, linkTypeCounts, List.of(), 0L);
    }

    @Test
    void firesWhenKindIsAtThresholdAndLinkTypeIsZero() {
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("java.method", 1000), Map.of("declares", 5000)));

        assertThat(verdict.implausible()).isTrue();
        assertThat(verdict.firedRule()).isEqualTo(JAVA_RULE);
        // The OBSERVED count, not the rule's threshold — the diagnostic must name a real number.
        assertThat(verdict.observedKindCount()).isEqualTo(1000);
    }

    @Test
    void reportsTheObservedCountNotTheThreshold() {
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("java.method", 47_312), Map.of("declares", 119_176)));

        assertThat(verdict.implausible()).isTrue();
        assertThat(verdict.observedKindCount()).isEqualTo(47_312);
    }

    @Test
    void isCleanWhenTheRequiredLinkTypeHasEvenOneEdge() {
        // SC-004 first half. A single surviving edge is enough: this predicate detects a TOTAL wipe, and
        // partial loss is explicitly out of its reach (spec SC-006).
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("java.method", 1000), Map.of("calls", 1)));

        assertThat(verdict.implausible()).isFalse();
        assertThat(verdict.firedRule()).isNull();
        assertThat(verdict.observedKindCount()).isZero();
    }

    @Test
    void isCleanOneBelowTheThreshold() {
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("java.method", 999), Map.of()));

        assertThat(verdict.implausible()).isFalse();
    }

    @Test
    void treatsAnAbsentLinkTypeKeyAsZero() {
        // A manifest written before a link type existed carries no key for it. Absent and explicitly
        // zero are the same claim: this generation holds none of those edges.
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("java.method", 5000), Map.of()));

        assertThat(verdict.implausible()).isTrue();
        assertThat(verdict.observedKindCount()).isEqualTo(5000);
    }

    @Test
    void isCleanWhenTheKindIsAbsentEntirely() {
        // A non-Java corpus. Accepted miss, stated in SC-006.
        StructuralPlausibilityRegistry.Verdict verdict = registryWith(JAVA_RULE)
                .evaluate(manifest(Map.of("db.table", 4000), Map.of()));

        assertThat(verdict.implausible()).isFalse();
    }

    @Test
    void anEmptyRegistryReportsEveryGenerationClean() {
        // The false-green this design accepts by refusing a core-seeded default. It is safe ONLY because
        // StructuralPlausibilityDeclarationTest asserts the owning plugin actually declares its rule.
        StructuralPlausibilityRegistry.Verdict verdict = StructuralPlausibilityRegistry.empty()
                .evaluate(manifest(Map.of("java.method", 50_000), Map.of()));

        assertThat(verdict.implausible()).isFalse();
        assertThat(StructuralPlausibilityRegistry.empty().rules()).isEmpty();
    }

    @Test
    void buildFromPluginsThatDeclareNothingHoldsNoRule() {
        StructuralPlausibilityRegistry registry =
                StructuralPlausibilityRegistry.build(List.of(new StubPlugin(List.of())));

        assertThat(registry.rules()).isEmpty();
    }

    @Test
    void deduplicatesIdenticalDeclarationsFromDifferentPlugins() {
        StructuralPlausibilityRegistry registry = StructuralPlausibilityRegistry.build(
                List.of(new StubPlugin(List.of(JAVA_RULE)), new StubPlugin(List.of(JAVA_RULE))));

        assertThat(registry.rules()).containsExactly(JAVA_RULE);
    }

    @Test
    void ordersRulesDeterministicallyRegardlessOfPluginOrder() {
        StructuralPlausibilityRule other = new StructuralPlausibilityRule("db.table", 10, "writes");

        StructuralPlausibilityRegistry forward = StructuralPlausibilityRegistry.build(
                List.of(new StubPlugin(List.of(JAVA_RULE)), new StubPlugin(List.of(other))));
        StructuralPlausibilityRegistry reversed = StructuralPlausibilityRegistry.build(
                List.of(new StubPlugin(List.of(other)), new StubPlugin(List.of(JAVA_RULE))));

        // Which rule is named in a user-visible diagnostic must not depend on plugin load order.
        assertThat(forward.rules()).containsExactly(other, JAVA_RULE);
        assertThat(reversed.rules()).isEqualTo(forward.rules());
    }

    @Test
    void aNullManifestIsClean() {
        assertThat(registryWith(JAVA_RULE).evaluate(null).implausible()).isFalse();
    }

    @Test
    void rejectsANonPositiveThresholdRatherThanNormalizingIt() {
        // A threshold of 0 is satisfied by EVERY generation including an empty one, so such a rule would
        // report every project implausible the moment its link type happened to be absent. Clamping to 1
        // would hide the authoring mistake instead of surfacing it.
        assertThatThrownBy(() -> new StructuralPlausibilityRule("java.method", 0, "calls"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("minKindCount must be > 0");

        assertThatThrownBy(() -> new StructuralPlausibilityRule("java.method", -1, "calls"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankNames() {
        assertThatThrownBy(() -> new StructuralPlausibilityRule("  ", 1000, "calls"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StructuralPlausibilityRule("java.method", 1000, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private record StubPlugin(List<StructuralPlausibilityRule> declared) implements RetrievalPlugin {

        @Override
        public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
            return new io.effective.retrieval.core.api.model.PluginDescriptor(
                    "stub", "1.0.0", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return declared;
        }
    }
}
