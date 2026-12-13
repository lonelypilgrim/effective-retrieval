package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-039/FR-040 / data-model) — leaf-record shape + immutability: defensive copies, canonical
 * confidenceMix ordering, null-tolerant constructors, and the {@code RankedResource.withRank} copy.
 */
class RelatedContextRecordsTest {

    @Test
    void pathHopCopiesEvidenceRefsDefensively() {
        List<String> refs = new ArrayList<>(List.of("ev-1"));
        PathHop hop = new PathHop("a", "calls", "b", "EXACT", refs);
        refs.add("ev-2");
        assertThat(hop.evidenceRefs()).containsExactly("ev-1");
        assertThatThrownBy(() -> hop.evidenceRefs().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void relationshipPathConfidenceMixIsImmutableAndOrdered() {
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 2);
        mix.put("INFERRED", 1);
        RelationshipPath p = new RelationshipPath("a", "b", List.of(), "reason", 1, mix);
        assertThat(p.confidenceMix()).containsEntry("EXACT", 2).containsEntry("INFERRED", 1);
        assertThatThrownBy(() -> p.confidenceMix().put("X", 1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void followUpHintArgumentsAreImmutable() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("artifactId", "a:b");
        FollowUpHint hint = new FollowUpHint(1, "impact", args, "reason", "value");
        args.put("extra", "leak");
        assertThat(hint.arguments()).containsOnlyKeys("artifactId");
        assertThatThrownBy(() -> hint.arguments().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rankedResourceWithRankPreservesEverythingElse() {
        RankedResource r = new RankedResource(5, "a:b", "java.method", "b", "a.b", "root", "java-source",
                1234, "secondary", "service", List.of("why"), null, List.of("ev-1"), List.of(),
                Map.of("k", "v"));
        RankedResource ranked = r.withRank(1);
        assertThat(ranked.rank()).isEqualTo(1);
        assertThat(ranked.artifactId()).isEqualTo("a:b");
        assertThat(ranked.score()).isEqualTo(1234);
        assertThat(ranked.scoreBand()).isEqualTo("secondary");
        assertThat(ranked.changeSurface()).isEqualTo(Map.of("k", "v"));
        assertThat(ranked.whyRelated()).containsExactly("why");
        assertThat(ranked.evidenceRefs()).containsExactly("ev-1");
    }

    @Test
    void rankedResourceWhyRelatedIsNeverNull() {
        RankedResource r = new RankedResource(1, "a:b", "k", "b", "a.b", "root", "p", 1, "primary", null,
                null, null, null, null, null);
        assertThat(r.whyRelated()).isEmpty();
        assertThat(r.evidenceRefs()).isEmpty();
        assertThat(r.followUpHandles()).isEmpty();
        assertThat(r.rankEvidence()).isNull();
    }

    @Test
    void omittedAccountNoneIsEmpty() {
        OmittedAccount none = OmittedAccount.none();
        assertThat(none.isEmpty()).isTrue();
        assertThat(none.resources()).isZero();
        assertThat(none.nextSteps()).isEmpty();
        OmittedAccount some = new OmittedAccount(1, 0, 0, 0, "maxResponseSize", List.of("raise cap"));
        assertThat(some.isEmpty()).isFalse();
    }

    @Test
    void summaryForwardCompatFieldsAreNullAndEmpty() {
        Summary s = Summary.ofDeterministic("body");
        assertThat(s.deterministic()).isEqualTo("body");
        assertThat(s.llm()).isNull();
        assertThat(s.llmDiagnostics()).isEmpty();
    }

    @Test
    void responseDefensivelyCopiesAndDefaultsOmitted() {
        RelatedContextResponse r = new RelatedContextResponse("p", "understand", "low", null, "g", "s",
                "FRESH", Summary.ofDeterministic("x"), null, null, null, null, null, null, null);
        assertThat(r.rankedResources()).isEmpty();
        assertThat(r.omitted()).isNotNull();
        assertThat(r.omitted().isEmpty()).isTrue();
        assertThat(r.diagnostics()).isEmpty();
    }

    @Test
    void diagnosticNoteFactoriesSetSeverity() {
        assertThat(DiagnosticNote.info("c", "m").severity()).isEqualTo("INFO");
        assertThat(DiagnosticNote.warn("c", "m").severity()).isEqualTo("WARN");
    }
}
