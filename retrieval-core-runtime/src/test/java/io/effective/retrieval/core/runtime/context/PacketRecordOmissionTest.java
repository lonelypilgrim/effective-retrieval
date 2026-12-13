package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 US2 (FR-002, FR-006, ROADMAP #303) — a packet record component that is null or empty costs no
 * bytes, and a component that carries content keeps its key. Each can-carry-content component of the
 * data-model table is asserted BOTH ways (populated → key present; empty → key absent), so a test cannot
 * pass on a record that simply never emits the key. Primitives {@code 0} and {@code false} are kept.
 */
class PacketRecordOmissionTest {

    private static RankedResource resource(String qn, String module, String producer, String role,
            List<RankFeature> ev, List<String> refs, List<FollowUpHint> handles, Object surface) {
        return new RankedResource(1, "a:b", "java.method", "b", qn, module, producer, 0, "primary", role,
                List.of("why"), ev, refs, handles, surface);
    }

    @Test
    void rankedResourceCanCarryContentComponentsArePresentWhenPopulated() {
        FollowUpHint h = new FollowUpHint(1, "impact", Map.of("artifactId", "a:b"), "r", "v");
        Map<String, Object> wire = PacketWire.tree(resource("a.b", "m", "java-source", "service",
                List.of(new RankFeature("lexical", 1L)), List.of("ev-1"), List.of(h), Map.of("k", "v")));
        assertThat(wire).containsKeys("qualifiedName", "module", "producer", "role", "rankEvidence",
                "evidenceRefs", "followUpHandles", "changeSurface");
    }

    @Test
    void rankedResourceCanCarryContentComponentsAreAbsentWhenEmpty() {
        Map<String, Object> wire = PacketWire.tree(resource(null, "", null, null, null, List.of(), List.of(),
                null));
        assertThat(wire).doesNotContainKeys("qualifiedName", "module", "producer", "role", "rankEvidence",
                "evidenceRefs", "followUpHandles", "changeSurface");
        assertThat(List.copyOf(wire.keySet()))
                .as("the always-present components, in record order; score 0 is kept")
                .containsExactly("rank", "artifactId", "kind", "name", "score", "scoreBand", "whyRelated");
        assertThat(wire).containsEntry("score", 0);
    }

    @Test
    void summaryCarriesOnlyItsDeterministicTextBecauseLlmIsNeverProduced() {
        assertThat(List.copyOf(PacketWire.tree(Summary.ofDeterministic("3 related")).keySet()))
                .containsExactly("deterministic");
    }

    @Test
    void evidenceRecordLocationSnippetAndPrecisionAreWitnessedBothWays() {
        EvidenceRecord full = new EvidenceRecord("ev-1", "a:b", "src/A.java", 3, 9, "calls", "EXACT",
                "java-source", "int x = 1;", "line");
        assertThat(PacketWire.tree(full)).containsKeys("sourcePath", "lineStart", "lineEnd", "snippet",
                "precision");
        EvidenceRecord bare = new EvidenceRecord("ev-1", "a:b", null, null, null, "calls", "EXACT",
                "java-source", null, null);
        assertThat(List.copyOf(PacketWire.tree(bare).keySet()))
                .containsExactly("id", "artifactId", "reason", "confidence", "producer");
    }

    @Test
    void anEmptySnippetIsKeptBecauseRc002OmitsOnlyANullOne() {
        EvidenceRecord empty = new EvidenceRecord("ev-1", "a:b", "src/A.java", 1, 1, "calls", "EXACT",
                "java-source", "", null);
        assertThat(PacketWire.tree(empty)).containsEntry("snippet", "");
    }

    @Test
    void relationshipPathConfidenceMixAndHopRefsAreWitnessedBothWays() {
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 1);
        RelationshipPath full = new RelationshipPath("a", "b",
                List.of(new PathHop("a", "calls", "b", "EXACT", List.of("ev-1"))), "r", 1, mix);
        Map<String, Object> f = PacketWire.tree(full);
        assertThat(f).containsKey("confidenceMix");
        @SuppressWarnings("unchecked")
        Map<String, Object> hop = ((List<Map<String, Object>>) f.get("path")).getFirst();
        assertThat(hop).containsKey("evidenceRefs");

        RelationshipPath bare = new RelationshipPath("a", "b",
                List.of(new PathHop("a", "calls", "b", "EXACT", List.of())), "r", 0, Map.of());
        Map<String, Object> b = PacketWire.tree(bare);
        assertThat(b).doesNotContainKey("confidenceMix").containsEntry("pathLength", 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> bareHop = ((List<Map<String, Object>>) b.get("path")).getFirst();
        assertThat(List.copyOf(bareHop.keySet())).containsExactly("sourceId", "linkType", "targetId",
                "confidence");
    }

    @Test
    void uncertaintyDetailAndOmittedReasonAreWitnessedBothWays() {
        assertThat(PacketWire.tree(new UncertaintyNote("c", "m", "d"))).containsKey("detail");
        assertThat(PacketWire.tree(new UncertaintyNote("c", "m", null))).doesNotContainKey("detail");

        Map<String, Object> some = PacketWire.tree(new OmittedAccount(1, 0, 0, 0, "maxResponseSize",
                List.of("raise maxResponseSize")));
        assertThat(some).containsKeys("reason", "nextSteps");
        Map<String, Object> none = PacketWire.tree(OmittedAccount.none());
        assertThat(none).doesNotContainKeys("reason", "nextSteps")
                .containsEntry("resources", 0).containsEntry("links", 0)
                .containsEntry("evidence", 0).containsEntry("paths", 0);
    }

    @Test
    void diagnosticOmittedSurfacesKeepsItsNarrowerRule() {
        assertThat(PacketWire.tree(DiagnosticNote.info("c", "m", 0))).containsEntry("omittedSurfaces", 0);
        assertThat(PacketWire.tree(DiagnosticNote.info("c", "m"))).doesNotContainKey("omittedSurfaces");
    }

    @Test
    void anEmptyPacketOmitsEveryEmptyListButKeepsItsAlwaysPresentFields() {
        RelatedContextResponse empty = new RelatedContextResponse("p", "understand", "low", List.of(), null,
                "snap", "fresh", Summary.ofDeterministic("none"), List.of(), List.of(), List.of(), List.of(),
                List.of(), null, List.of());
        Map<String, Object> wire = PacketWire.tree(empty);
        assertThat(List.copyOf(wire.keySet())).containsExactly("prompt",
                "interpretedIntent", "intentConfidence", "generationId", "snapshotId", "freshness", "summary",
                "omitted");
        assertThat(wire.get("generationId")).as("feature 433: an explicit null, never omitted").isNull();
    }

    @Test
    void aKnownGenerationIsServedAsItsString() {
        RelatedContextResponse known = new RelatedContextResponse("p", "understand", "low", List.of(), "gen-1",
                "snap", "fresh", Summary.ofDeterministic("none"), List.of(), List.of(), List.of(), List.of(),
                List.of(), null, List.of());
        assertThat(PacketWire.tree(known)).containsEntry("generationId", "gen-1");
    }

    @Test
    void falseAndZeroInRecordPrimitivesAreKept() {
        // pins Jackson 2.17's NON_EMPTY semantics: a Jackson upgrade that started dropping 0 would red here.
        FollowUpHint zeroRank = new FollowUpHint(0, "t", Map.of(), "r", "v");
        assertThat(PacketWire.tree(zeroRank)).containsEntry("rank", 0).doesNotContainKey("arguments");
    }
}
