package io.effective.retrieval.core.runtime.explain;

import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.GET;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.PROJECTION;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_SERVED;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 529 (FR-004, US2 AS3): {@code explain_related} with {@code to} echoes a proof hop's served fields from the
 * hop's own link, through the projection of the service it explains with; every other hop, and the evidence packet,
 * are unchanged.
 */
class ExplainRelatedLinkFieldsTest {

    @TempDir
    Path root;

    private ProofTrace explain(LinkFieldProjection projection, String from, String to) {
        Path projectRoot = root.resolve(projection == LinkFieldProjection.NONE ? "none" : "declared");
        return new ExplainRelatedFormatter(LinkFieldsWalkFixture.service(projectRoot, projection), null)
                .formatTargetMode(ExplainRelatedRequest.of(from, to));
    }

    @Test
    void theHopOverADeclaredLinkCarriesItsExactFieldsAndTheCallsHopNone() {
        ProofTrace trace = explain(PROJECTION, CALLER, GET);

        assertThat(trace.paths()).singleElement().satisfies(path -> {
            List<ProofHop> hops = path.hops();
            assertThat(hops).extracting(ProofHop::linkType).containsExactly("calls", FEIGN);
            assertThat(hops.get(0).linkFields()).isNull();
            assertThat(hops.get(1).linkFields()).isEqualTo(FEIGN_SERVED);
        });
    }

    @Test
    void aSingleHopProofCarriesItsTypesDeclaredKeysOnly() {
        ProofTrace trace = explain(PROJECTION, REST_CLIENT, GET);

        assertThat(trace.paths()).singleElement().satisfies(path -> assertThat(path.hops()).singleElement()
                .satisfies(hop -> assertThat(hop.linkFields()).isEqualTo(REST_SERVED)));
    }

    @Test
    void theProjectionChangesNoOtherHopComponentAndNoEvidence() {
        ProofTrace none = explain(LinkFieldProjection.NONE, CALLER, GET);
        ProofTrace declared = explain(PROJECTION, CALLER, GET);

        assertThat(none.paths()).singleElement().satisfies(path -> assertThat(path.hops())
                .extracting(ProofHop::linkFields).containsOnlyNulls());
        assertThat(declared.paths()).singleElement().satisfies(path -> assertThat(path.hops())
                .extracting(ProofHop::linkFields).filteredOn(java.util.Objects::nonNull).hasSize(1));
        assertThat(declared.paths().getFirst().hops().stream().map(ExplainRelatedLinkFieldsTest::withoutFields)
                .toList()).isEqualTo(none.paths().getFirst().hops());
        assertThat(declared.evidencePacket()).isEqualTo(none.evidencePacket());
        assertThat(declared.paths().getFirst().hops().get(0).targetId()).isEqualTo(FEIGN_CLIENT);
    }

    private static ProofHop withoutFields(ProofHop hop) {
        return new ProofHop(hop.sourceId(), hop.linkType(), hop.targetId(), hop.confidence(),
                hop.edgeTypeDescription(), hop.edgeConfidenceClass(), hop.registryMiss(), hop.evidenceRefs(),
                hop.invocationForm(), hop.targetResolution(), hop.linkSites());
    }
}
