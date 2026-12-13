package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.API;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.DUAL;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.DUAL_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.GET;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.LEAF;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.LEAF_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.MERGED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.MERGED_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.PLAIN;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.PROJECTION;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_SERVED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 529 (FR-004, FR-005, US1 AS1–AS3) through the real {@code RetrievalService.impact}: a row reached over a
 * link whose type has accepted served fields carries exactly those fields, from the link that reached it; every other
 * row, and the row set and order, are what they were.
 */
class ImpactLinkFieldsTest {

    @TempDir
    Path root;

    private ImpactResult impact(LinkFieldProjection projection, String origin, int depth) {
        Path projectRoot = root.resolve(projection == LinkFieldProjection.NONE ? "none" : "declared");
        RetrievalService service = LinkFieldsWalkFixture.service(projectRoot, projection);
        RetrievalControls d = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(d.minScore(), 50, d.maxResponseSize(), d.maxHops(), depth,
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of(), DetailLevel.STANDARD);
        return service.impact(new ImpactQuery(origin, controls, null));
    }

    private static ImpactHop row(ImpactResult result, String artifactId) {
        return result.impacted().stream().filter(hop -> hop.artifactId().equals(artifactId)).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + artifactId + " in " + result.impacted()));
    }

    @Test
    void aRowOverADeclaredLinkCarriesExactlyItsDeclaredFieldsInDeclaredOrder() {
        ImpactResult result = impact(PROJECTION, GET, 1);

        ImpactHop feign = row(result, FEIGN_CLIENT);
        ImpactHop rest = row(result, REST_CLIENT);
        assertThat(feign.linkType()).isEqualTo(FEIGN);
        assertThat(feign.linkFields()).isEqualTo(FEIGN_SERVED);
        assertThat(new ArrayList<>(feign.linkFields().keySet())).containsExactly("verb", "clientPath",
                "matchedPattern");
        // The REST declaration omits verb, so the stored POST is not served; architecturalRole never is.
        assertThat(rest.linkType()).isEqualTo(REST);
        assertThat(rest.linkFields()).isEqualTo(REST_SERVED);
        assertThat(new ArrayList<>(rest.linkFields().keySet())).containsExactly("clientPath", "matchedPattern");
    }

    @Test
    void rowsOverUndeclaredLinksCarryNoFields() {
        ImpactResult result = impact(PROJECTION, GET, 2);

        assertThat(List.of(row(result, API), row(result, PLAIN), row(result, CALLER)))
                .extracting(ImpactHop::artifactId, ImpactHop::linkType, ImpactHop::linkFields)
                .containsExactly(tuple(API, "declares", null), tuple(PLAIN, "calls", null),
                        tuple(CALLER, "calls", null));
    }

    @Test
    void aRowReachedOverTwoLinksCarriesTheRecordedLinksFieldsOnly() {
        ImpactHop dual = row(impact(PROJECTION, GET, 1), DUAL);

        assertThat(dual.linkType()).isEqualTo(FEIGN);
        assertThat(dual.linkFields()).isEqualTo(DUAL_SERVED);
    }

    @Test
    void aMergedLinkServesTheSurvivingLinksFields() {
        ImpactHop merged = row(impact(PROJECTION, GET, 1), MERGED);

        assertThat(merged.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(merged.linkFields()).isEqualTo(MERGED_SERVED);
    }

    @Test
    void aLeafRowCarriesItsLinksFieldsButNeverTheReservedDefaultWalk() {
        ImpactHop leaf = row(impact(PROJECTION, GET, 1), LEAF);

        assertThat(leaf.hopDistance()).isEqualTo(1);
        assertThat(leaf.linkFields()).isEqualTo(LEAF_SERVED).doesNotContainKey("defaultWalk");
    }

    @Test
    void aMemberRollupRowKeepsItsFieldsBesideViaMember() {
        ImpactResult result = impact(PROJECTION, API, 1);

        assertThat(result.impacted())
                .extracting(ImpactHop::artifactId, ImpactHop::linkType, ImpactHop::viaMember, ImpactHop::linkFields)
                .containsExactly(
                        tuple(DUAL, FEIGN, GET, DUAL_SERVED),
                        tuple(LEAF, FEIGN, GET, LEAF_SERVED),
                        tuple(FEIGN_CLIENT, FEIGN, GET, FEIGN_SERVED),
                        tuple(MERGED, FEIGN, GET, MERGED_SERVED),
                        tuple(PLAIN, "calls", GET, null),
                        tuple(REST_CLIENT, REST, GET, REST_SERVED));
    }

    @Test
    void theProjectionChangesNoRowOrderOrOtherComponent() {
        ImpactResult none = impact(LinkFieldProjection.NONE, GET, 2);
        ImpactResult declared = impact(PROJECTION, GET, 2);

        assertThat(none.impacted()).extracting(ImpactHop::linkFields).containsOnlyNulls();
        assertThat(declared.impacted()).extracting(ImpactHop::artifactId).containsExactly(API, DUAL, LEAF,
                FEIGN_CLIENT, MERGED, PLAIN, REST_CLIENT, CALLER);
        List<ImpactHop> stripped = declared.impacted().stream().map(ImpactLinkFieldsTest::withoutFields).toList();
        assertThat(stripped).isEqualTo(none.impacted());
        assertThat(declared.impacted()).extracting(ImpactHop::linkFields).filteredOn(java.util.Objects::nonNull)
                .hasSize(5);
    }

    @Test
    void theEstimateChargesTheFieldsObjectsJsonBytesOnlyWhereARowHasThem() {
        ImpactHop plain = new ImpactHop(FEIGN_CLIENT, "java.method", "get", 1, FEIGN, null, Confidence.INFERRED);
        ImpactHop fielded = new ImpactHop(FEIGN_CLIENT, "java.method", "get", 1, FEIGN, null, Confidence.INFERRED,
                null, null, null, LinkFieldsWalkFixture.ordered("verb", "GET", "clientPath", "/x"));
        ImpactHop listed = new ImpactHop(FEIGN_CLIENT, "java.method", "get", 1, FEIGN, null, Confidence.INFERRED,
                null, null, null, LinkFieldsWalkFixture.ordered("verbs", List.of("GET", "HEAD"), "n", 2));

        assertThat(ResponseEstimator.impactBytes(List.of(fielded)) - ResponseEstimator.impactBytes(List.of(plain)))
                .isEqualTo(",\"linkFields\":{\"verb\":\"GET\",\"clientPath\":\"/x\"}".length());
        assertThat(ResponseEstimator.impactBytes(List.of(listed)) - ResponseEstimator.impactBytes(List.of(plain)))
                .isEqualTo(",\"linkFields\":{\"verbs\":[\"GET\",\"HEAD\"],\"n\":2}".length());
    }

    private static ImpactHop withoutFields(ImpactHop hop) {
        return new ImpactHop(hop.artifactId(), hop.artifactKind(), hop.name(), hop.hopDistance(), hop.linkType(),
                hop.sourceLocation(), hop.confidence(), hop.viaMember(), hop.linkSites(), hop.linkMembers());
    }
}
