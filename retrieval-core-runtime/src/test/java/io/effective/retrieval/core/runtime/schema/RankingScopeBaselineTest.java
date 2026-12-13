package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, T-012 — the frozen ranking baseline is the whole reason SC-007 can hold, so its contents
 * and its ORDER are pinned here rather than being trusted because the goldens happen to pass.
 *
 * <p>The goldens prove the served bytes are unchanged; they cannot tell you <i>why</i>. If the resource
 * silently lost an entry and a golden still passed — because no golden query exercised that edge type —
 * the loss would ship. This test is the direct pin.
 */
class RankingScopeBaselineTest {

    @Test
    @DisplayName("the appendix scope is exactly the pre-371 eight, in file order")
    void appendixScopeIsTheFrozenEight() {
        assertThat(RankingScopeBaseline.frozen().appendixScope())
                .containsExactly(
                        "injects",
                        "calls",
                        "tests",
                        "entrypoint.annotated.handled_by",
                        "web.handled_by",
                        "spring.endpoint.handled_by",
                        "entrypoint.profile.service_route.invokes_service",
                        "bean.backs_action");
    }

    @Test
    @DisplayName("the UNDERSTAND table is the pre-371 26, with 'calls' first and its exact weights")
    void understandTableIsFrozen() {
        Map<String, Integer> table = RankingScopeBaseline.frozen().packetUnderstand();

        assertThat(table).hasSize(26);
        assertThat(table.keySet().iterator().next())
                .as("iteration order is load-bearing: RelatedExpansionPolicyTest pins this, and the "
                        + "173 hash-seed lesson is why the loader must preserve file order")
                .isEqualTo("calls");
        assertThat(table)
                .containsEntry("calls", 9000)
                .containsEntry("declares", 8000)
                .containsEntry("table.read_by", 7000)
                .containsEntry("doc.references", 4000)
                .containsEntry("bean.backs_action", 6000);
    }

    @Test
    @DisplayName("the MODIFY table is the pre-371 13, with its exact weights")
    void modifyTableIsFrozen() {
        Map<String, Integer> table = RankingScopeBaseline.frozen().packetModify();

        assertThat(table).hasSize(13);
        assertThat(table.keySet().iterator().next()).isEqualTo("calls");
        assertThat(table)
                .containsEntry("calls", 9000)
                .containsEntry("tests", 8000)
                .containsEntry("security.protects", 7000)
                .doesNotContainKey("documents");
    }

    @Test
    @DisplayName("the two tables union to 29 distinct types — the corrected packet count")
    void packetUnionIsTwentyNine() {
        // Published as 15 in the first revision of this feature's spec, from a regex that matched
        // put("[a-z_]*" and therefore silently dropped every DOTTED key. Pinned here so the corrected
        // number cannot quietly drift back.
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        assertThat(java.util.stream.Stream
                .concat(baseline.packetUnderstand().keySet().stream(),
                        baseline.packetModify().keySet().stream())
                .distinct()
                .count())
                .isEqualTo(29);
    }

    @Test
    @DisplayName("exactly 14 of the packet's types are namespaced — the Principle II debt, quantified")
    void fourteenPacketTypesAreNamespaced() {
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        List<String> namespaced = java.util.stream.Stream
                .concat(baseline.packetUnderstand().keySet().stream(),
                        baseline.packetModify().keySet().stream())
                .distinct()
                .filter(t -> t.contains("."))
                .sorted()
                .toList();

        assertThat(namespaced)
                .as("these are the plugin-defined names core used to hold; the audit test asserts they "
                        + "are no longer in production Java, this asserts the record of them is complete")
                .containsExactly(
                        "bean.backs_action",
                        "changeset.creates_table",
                        "class.implements_statement",
                        "doc.contains",
                        "doc.references",
                        "javadoc.references",
                        "scheduling.runs",
                        "security.protects",
                        "spring.endpoint.handled_by",
                        "table.read_by",
                        "table.written_by",
                        "template.referenced_by",
                        "web.handled_by",
                        "web.routes_to");
    }

    @Test
    @DisplayName("returned tables are copies — a caller cannot mutate the frozen baseline")
    void tablesAreDefensivelyCopied() {
        Map<String, Integer> first = RankingScopeBaseline.frozen().packetUnderstand();
        first.put("injected_by_a_caller", 1);

        assertThat(RankingScopeBaseline.frozen().packetUnderstand())
                .as("the baseline is process-wide state; a caller mutating it would change ranking for "
                        + "every subsequent request in the JVM")
                .doesNotContainKey("injected_by_a_caller");
    }

    @Test
    @DisplayName("LinkTypeTier weights survived the promotion from WeightTier unchanged")
    void tierWeightsAreUnchangedFromWeightTier() {
        // SC-013's other half. The clustering projection multiplies by tier.weight(), so a changed
        // value here is a silent behavioural change to clustering rather than a refactor — and the
        // parity test would NOT catch it, because it compares tier NAMES between the baseline and the
        // registry, not the numbers behind them.
        assertThat(LinkTypeTier.STRUCTURAL_STRONG.weight()).isEqualTo(1.00);
        assertThat(LinkTypeTier.CROSS_STACK.weight()).isEqualTo(0.80);
        assertThat(LinkTypeTier.DATA_ACCESS.weight()).isEqualTo(0.70);
        assertThat(LinkTypeTier.STRUCTURAL_MEDIUM.weight()).isEqualTo(0.65);
        assertThat(LinkTypeTier.TEST.weight()).isEqualTo(0.55);
        assertThat(LinkTypeTier.CONFIG.weight()).isEqualTo(0.40);
        assertThat(LinkTypeTier.WEAK.weight()).isEqualTo(0.15);
    }

    @Test
    @DisplayName("weightBp rounds to the basis-point scale RelatedExpansionPolicy already uses")
    void weightBpMatchesTheBasisPointScale() {
        assertThat(LinkTypeTier.STRUCTURAL_STRONG.weightBp()).isEqualTo(10_000);
        assertThat(LinkTypeTier.CROSS_STACK.weightBp()).isEqualTo(8_000);
        assertThat(LinkTypeTier.STRUCTURAL_MEDIUM.weightBp())
                .as("0.65 * 10000 must land on 6500 exactly, not 6499 — the frozen table's weights are "
                        + "whole hundreds and a tier-derived weight sitting one bp below one would be "
                        + "an invisible ordering difference")
                .isEqualTo(6_500);
        assertThat(LinkTypeTier.WEAK.weightBp()).isEqualTo(1_500);
    }
}
