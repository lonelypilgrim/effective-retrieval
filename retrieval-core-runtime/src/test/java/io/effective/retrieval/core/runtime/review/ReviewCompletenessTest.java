package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — completeness on {@code assemble_review_context} (SC-008 a/g/h + silence).
 *
 * <p>The adjacency cell runs on a <strong>packet-only</strong> response, where {@code fragments},
 * {@code fragmentManifest} and {@code advisory} are all absent. That is precisely the case an adjacency
 * rule anchored on {@code fragments} would have failed, and it is why FR-017 anchors on
 * {@code deterministic} — the only unconditionally-present row-bearing key.
 *
 * <p>There is deliberately <strong>no empty-and-capped cell</strong>: {@code enforceTotalBudget} returns
 * unchanged when the total fits and an empty target set totals zero, so the sink is never flipped on an
 * empty packet. Empty and capped are disjoint here, and writing that cell would have been an
 * unsatisfiable criterion.
 */
class ReviewCompletenessTest {

    @Test
    void anEmptyPacketSaysEmptyImmediatelyBeforeDeterministic() {
        Map<String, Object> payload = ReviewPacketWire.toWire(packet(List.of(), false), registry());

        assertThat(payload)
                .as("packet-only: the conditional provenance keys are absent entirely, which is the case "
                        + "that makes 'fragments' unusable as an adjacency anchor")
                .doesNotContainKey("fragments")
                .doesNotContainKey("advisory");

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "empty").containsEntry("posture", "open");

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.indexOf("completeness")).isEqualTo(keys.indexOf("deterministic") - 1);
    }

    @Test
    void aNonEmptyUncutPacketCarriesNoCompletenessKey() {
        assertThat(ReviewPacketWire.toWire(packet(List.of("java.method:bar"), false), registry()))
                .doesNotContainKey("completeness");
    }

    @Test
    void aTruncatedPacketNamesMaxContextItems() {
        Map<String, Object> payload =
                ReviewPacketWire.toWire(packet(List.of("java.method:bar"), true), registry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "truncated");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        assertThat(bounds.get(0)).containsEntry("name", "maxContextItems")
                .containsEntry("relaxable", true);
    }

    @Test
    void thePostureFoldsOverTheTypesTheReviewWalkActuallyUses() {
        List<EdgeTypeDeclaration> list = List.of(
                new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false, NegativeClaimPosture.CLOSED),
                new EdgeTypeDeclaration("declares", "declares", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED));
        Map<String, Object> payload = ReviewPacketWire.toWire(packet(List.of(), false), registry(list));

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("the scope is ReviewContextAssembler.WALKED_LINK_TYPES — the same constant the walk "
                        + "filters on. A second, independently-maintained list would drift and the block "
                        + "would describe a walk that never happened. (In production both types are OPEN, "
                        + "so this cell declares them CLOSED to prove the fold is wired rather than "
                        + "hardcoded.)")
                .containsEntry("posture", "closed");
    }

    private static ReviewPacket packet(List<String> targetIds, boolean truncated) {
        ReviewMeta meta = new ReviewMeta(ReviewMeta.TOOL, "code-reviewer",
                new GenerationInfo("agen", "ggen", "CURRENT", null, null),
                GenerationFreshnessState.CURRENT, List.of(), List.of(),
                new ReviewBounds(50, 25, 32768, 0), truncated, null, Confidence.EXACT, List.of());
        DeterministicZone zone = new DeterministicZone("deterministic", "generation-ggen",
                targetIds.stream().map(ReviewCompletenessTest::stubTarget).toList(), List.of());
        return new ReviewPacket(meta, zone);
    }

    private static io.effective.retrieval.core.api.model.review.TargetReview stubTarget(String id) {
        return new io.effective.retrieval.core.api.model.review.TargetReview(id, null, null, null, null,
                io.effective.retrieval.core.api.model.review.SmellsSection.unavailable());
    }

    private static EdgeTypeRegistry registry() {
        return registry(List.of(
                new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false, NegativeClaimPosture.OPEN),
                new EdgeTypeDeclaration("declares", "declares", "EXACT", 1, false,
                        NegativeClaimPosture.OPEN)));
    }

    private static EdgeTypeRegistry registry(List<EdgeTypeDeclaration> list) {
        List<String> linkTypes = list.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), linkTypes, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), list)), null);
    }
}
