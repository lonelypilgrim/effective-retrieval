package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.A;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.USE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T032, W5, R6): unscoped {@code traverse} skips an import-only link and a scope naming its type admits
 * it; a path carries {@code linkSites}, parallel to {@code linkTypes}, only when an edge has sites.
 */
class TraverseImportOnlyTest {

    @TempDir
    Path projectRoot;

    private List<org.assertj.core.groups.Tuple> paths(String from, Set<String> scope,
            RetrievalService.TraverseDirection direction) {
        return ImportOnlyWalkFixture.service(projectRoot)
                .traverse(new RetrievalService.TraverseQuery(from, null, 1, 50, scope, direction)).paths().stream()
                .map(path -> tuple(path.artifactIds(), path.linkTypes(), path.linkSites())).toList();
    }

    @Test
    void theUnscopedWalkSkipsTheImportOnlyDependent() {
        assertThat(paths(T, Set.of(), RetrievalService.TraverseDirection.REVERSE))
                .containsExactly(tuple(List.of(T, U), List.of(TYPE), List.of(List.of("field"))));
    }

    @Test
    void aScopeNamingTheTypeAdmitsIt() {
        assertThat(paths(T, Set.of(TYPE), RetrievalService.TraverseDirection.REVERSE)).containsExactlyInAnyOrder(
                tuple(List.of(T, U), List.of(TYPE), List.of(List.of("field"))),
                tuple(List.of(T, V), List.of(TYPE), List.of(List.of("import-unused"))));
    }

    @Test
    void aPathWithoutSitedEdgesCarriesNoLinkSites() {
        assertThat(paths(USE, Set.of(), RetrievalService.TraverseDirection.FORWARD))
                .containsExactly(tuple(List.of(USE, A), List.of("calls"), null));
    }
}
