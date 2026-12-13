package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.FEIGN_SERVED;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.GET;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.PLAIN;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.PROJECTION;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_CLIENT;
import static io.effective.retrieval.core.runtime.service.LinkFieldsWalkFixture.REST_SERVED;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 529 (FR-004, FR-005, US2 AS1–AS2) through the real {@code RetrievalService.traverse}: a path whose edges
 * cross a declared link carries {@code linkFields}, parallel to {@code linkTypes}, with an empty object for each edge
 * that projects nothing; a path with no such edge carries none; path mode ({@code toArtifactId} set) likewise.
 */
class TraverseLinkFieldsTest {

    @TempDir
    Path root;

    private RetrievalService.TraverseResult traverse(LinkFieldProjection projection, String from, String to,
            int depth, RetrievalService.TraverseDirection direction) {
        Path projectRoot = root.resolve(projection == LinkFieldProjection.NONE ? "none" : "declared");
        return LinkFieldsWalkFixture.service(projectRoot, projection).traverse(
                new RetrievalService.TraverseQuery(from, to, depth, 50, Set.of(), direction));
    }

    private static RetrievalService.TraversePath path(RetrievalService.TraverseResult result, String... ids) {
        return result.paths().stream().filter(p -> p.artifactIds().equals(List.of(ids))).findFirst()
                .orElseThrow(() -> new AssertionError("no path " + List.of(ids) + " in " + result.paths()));
    }

    @Test
    void aPathOverADeclaredEdgeCarriesAParallelListWithAnEmptySlotForTheOtherEdge() {
        RetrievalService.TraverseResult result = traverse(PROJECTION, CALLER, null, 2,
                RetrievalService.TraverseDirection.FORWARD);

        RetrievalService.TraversePath through = path(result, CALLER, FEIGN_CLIENT, GET);
        assertThat(through.linkTypes()).containsExactly("calls", FEIGN);
        assertThat(through.linkFields()).containsExactly(Map.of(), FEIGN_SERVED);
    }

    @Test
    void aPathWhoseEdgesProjectNothingCarriesNoList() {
        RetrievalService.TraverseResult result = traverse(PROJECTION, CALLER, null, 2,
                RetrievalService.TraverseDirection.FORWARD);

        assertThat(path(result, CALLER, FEIGN_CLIENT).linkFields()).isNull();
        // Anti-vacuity: the longer path of the same walk does carry one.
        assertThat(path(result, CALLER, FEIGN_CLIENT, GET).linkFields()).isNotNull();
    }

    @Test
    void aReverseWalkServesEachDependentsOwnLinksFields() {
        RetrievalService.TraverseResult result = traverse(PROJECTION, GET, null, 1,
                RetrievalService.TraverseDirection.REVERSE);

        assertThat(path(result, GET, FEIGN_CLIENT).linkFields()).containsExactly(FEIGN_SERVED);
        assertThat(path(result, GET, REST_CLIENT).linkTypes()).containsExactly(REST);
        assertThat(path(result, GET, REST_CLIENT).linkFields()).containsExactly(REST_SERVED);
        assertThat(path(result, GET, PLAIN).linkFields()).isNull();
    }

    @Test
    void pathModeCarriesTheListOnTheSinglePath() {
        RetrievalService.TraverseResult result = traverse(PROJECTION, CALLER, GET, 3,
                RetrievalService.TraverseDirection.FORWARD);

        assertThat(result.paths()).singleElement().satisfies(p -> {
            assertThat(p.artifactIds()).containsExactly(CALLER, FEIGN_CLIENT, GET);
            assertThat(p.linkFields()).containsExactly(Map.of(), FEIGN_SERVED);
        });
    }

    @Test
    void theProjectionChangesNoPathOrOtherComponent() {
        RetrievalService.TraverseResult none = traverse(LinkFieldProjection.NONE, GET, null, 1,
                RetrievalService.TraverseDirection.REVERSE);
        RetrievalService.TraverseResult declared = traverse(PROJECTION, GET, null, 1,
                RetrievalService.TraverseDirection.REVERSE);

        assertThat(none.paths()).extracting(RetrievalService.TraversePath::linkFields).containsOnlyNulls();
        assertThat(declared.paths()).extracting(RetrievalService.TraversePath::linkFields)
                .filteredOn(java.util.Objects::nonNull).isNotEmpty();
        assertThat(declared.paths().stream().map(TraverseLinkFieldsTest::withoutFields).toList())
                .isEqualTo(none.paths());
    }

    private static RetrievalService.TraversePath withoutFields(RetrievalService.TraversePath p) {
        return new RetrievalService.TraversePath(p.artifactIds(), p.linkTypes(), p.hopCount(), p.totalConfidence(),
                p.sourceLocations(), p.linkReasons(), p.linkSites(), null, p.crossedLinks());
    }
}
