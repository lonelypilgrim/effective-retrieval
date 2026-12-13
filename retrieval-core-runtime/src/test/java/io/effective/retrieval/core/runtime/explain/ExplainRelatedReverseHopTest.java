package io.effective.retrieval.core.runtime.explain;

import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLEE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CLIENT;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.ENDPOINT;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.FEIGN_SERVED;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.LINK_FILE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P4;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.PROJECTION;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.R1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.R2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.R4;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.USER;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.VIRTUAL;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.explain.ReverseHopProofs.Cited;
import io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 530 (FR-001, FR-005, FR-006; US1): a hop crossed against its link's direction serves that link's own band,
 * labels, site kinds, served fields and evidence, exactly as the forward proof over the same link serves them.
 */
class ExplainRelatedReverseHopTest {

    @TempDir
    Path root;

    private ReverseHopProofs proofs() {
        return new ReverseHopProofs(root.resolve("none"), LinkFieldProjection.NONE);
    }

    @Test
    void anExactCallsLinkCrossedBackwardsServesItsBandLabelsAndEvidence() {
        ReverseHopProofs proofs = proofs();
        ProofTrace reverse = proofs.explain(CALLEE, CALLER, "reverse", 1, 3);
        ProofTrace forward = proofs.explain(CALLER, CALLEE, "forward", 1, 3);
        ProofHop hop = proofs.onlyHop(reverse);

        assertThat(hop.sourceId()).isEqualTo(CALLEE);
        assertThat(hop.targetId()).isEqualTo(CALLER);
        assertThat(hop.confidence()).isEqualTo("EXACT");
        assertThat(hop.invocationForm()).isEqualTo("direct");
        assertThat(hop.targetResolution()).isEqualTo("must");
        assertThat(ReverseHopProofs.cited(reverse, hop)).containsExactly(
                new Cited(CALLER, LINK_FILE, 11, 11, "fixture", "EXACT", "fixture"));
        assertThat(ReverseHopProofs.facts(reverse, hop))
                .isEqualTo(ReverseHopProofs.facts(forward, proofs.onlyHop(forward)));
    }

    @Test
    void anInferredLinkCrossedBackwardsKeepsInferredAndItsEvidence() {
        ReverseHopProofs proofs = proofs();
        ProofTrace reverse = proofs.explain(CALLEE, VIRTUAL, "reverse", 1, 3);
        ProofHop hop = proofs.onlyHop(reverse);

        assertThat(hop.confidence()).isEqualTo("INFERRED");
        assertThat(hop.invocationForm()).isEqualTo("virtual");
        assertThat(hop.targetResolution()).isEqualTo("may");
        assertThat(ReverseHopProofs.cited(reverse, hop)).containsExactly(
                new Cited(VIRTUAL, LINK_FILE, 12, 12, "fixture", "INFERRED", "fixture"));
        assertThat(reverse.paths().getFirst().aggregateBand()).isEqualTo("INFERRED");
    }

    @Test
    void aReferencesTypeLinkCrossedBackwardsServesItsSiteKinds() {
        ReverseHopProofs proofs = proofs();
        ProofTrace reverse = proofs.explain(TYPE, USER, "reverse", 1, 3);
        ProofTrace forward = proofs.explain(USER, TYPE, "forward", 1, 3);

        assertThat(proofs.onlyHop(reverse).linkSites()).containsExactly("field", "parameter");
        assertThat(ReverseHopProofs.facts(reverse, proofs.onlyHop(reverse)))
                .isEqualTo(ReverseHopProofs.facts(forward, proofs.onlyHop(forward)));
    }

    @Test
    void aDeclaredLinkCrossedBackwardsServesTheSameFieldsInDeclaredOrder() {
        ReverseHopProofs proofs = new ReverseHopProofs(root.resolve("declared"), PROJECTION);
        ProofTrace reverse = proofs.explain(ENDPOINT, CLIENT, "reverse", 1, 3);
        ProofTrace forward = proofs.explain(CLIENT, ENDPOINT, "forward", 1, 3);
        ProofHop hop = proofs.onlyHop(reverse);

        assertThat(String.valueOf(hop.linkFields())).isEqualTo(String.valueOf(FEIGN_SERVED))
                .isEqualTo("{verb=GET, clientPath=/loans/{id}, matchedPattern=/loans/{id}}");
        assertThat(ReverseHopProofs.facts(reverse, hop))
                .isEqualTo(ReverseHopProofs.facts(forward, proofs.onlyHop(forward)));
    }

    @Test
    void aThreeHopReverseProofAggregatesTheRealBandsAndKeepsTheWalksWeight() {
        ReverseHopProofs proofs = proofs();
        ProofTrace reverse = proofs.explain(P4, P1, "reverse", 3, 3);
        double walkWeight = ReverseHopWalkFixture.service(root.resolve("walk"), LinkFieldProjection.NONE)
                .traverse(new RetrievalService.TraverseQuery(P4, P1, 3, 3, Set.of(),
                        RetrievalService.TraverseDirection.REVERSE))
                .paths().getFirst().totalConfidence();

        assertThat(reverse.paths()).singleElement().satisfies(path -> {
            assertThat(path.hops()).extracting(ProofHop::confidence)
                    .containsExactly("INFERRED", "INFERRED", "EXACT");
            assertThat(path.aggregateBand()).isEqualTo("INFERRED");
            assertThat(path.confidenceMix()).isEqualTo(Map.of("EXACT", 1, "INFERRED", 2, "HEURISTIC", 0, "MANUAL", 0));
            assertThat(path.confidenceWeight()).isEqualTo(walkWeight);
            assertThat(path.hops()).extracting(hop -> ReverseHopProofs.cited(reverse, hop).getFirst().lineStart())
                    .containsExactly(23, 22, 21);
        });
    }

    @Test
    void theSameReversedLinkInTwoPathsCitesOneEvidenceRecord() {
        ReverseHopProofs proofs = proofs();
        ProofTrace trace = proofs.explain(R1, R4, "both", 3, 5);

        assertThat(trace.paths()).hasSize(2);
        List<ProofHop> firstHops = trace.paths().stream().map(path -> path.hops().getFirst()).toList();
        assertThat(firstHops).extracting(ProofHop::targetId).containsOnly(R2);
        assertThat(firstHops).extracting(ProofHop::evidenceRefs).allSatisfy(refs -> assertThat(refs).hasSize(1));
        assertThat(firstHops.get(0).evidenceRefs()).isEqualTo(firstHops.get(1).evidenceRefs());
        assertThat(trace.evidencePacket()).filteredOn(record -> record.lineStart() == 61)
                .singleElement().satisfies(record -> assertThat(record.artifactId()).isEqualTo(R2));
    }
}
