package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-h, C2 proof / FR-012(b)) — the JPA reverse section is a bounded FIXED depth-2 reverse
 * walk that follows ONLY {@code maps_to} (entity, depth 1) and {@code repository_for_entity} (repository,
 * depth 2). An unrelated reverse neighbor of the entity (a {@code calls} edge) and a node reachable only
 * PAST depth 2 (reverse of the repository) must BOTH be excluded — proving {@code findImpacted} is not
 * over-reaching the frontier.
 */
class JpaSectionDepthBoundTest {

    @TempDir
    Path projectRoot;

    @Test
    void jpaReverseWalkIncludesOnlyTheDepth1EntityAndDepth2RepositoryNeverDeeperOrUnrelatedNodes() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.jpaDepthBound());

        TableTraceResult result = service.traceFromTable("orders", RetrievalControls.defaults(), null);

        List<EntityRepositoryMapper> mappers = result.entityRepositoryMappers();
        assertThat(mappers).hasSize(1);
        EntityRepositoryMapper row = mappers.get(0);
        // Depth 1: exactly the entity via maps_to.
        assertThat(row.entity().artifactId()).isEqualTo("jpa.entity:Order");
        // Depth 2: exactly the repository via repository_for_entity.
        assertThat(row.repository()).isNotNull();
        assertThat(row.repository().artifactId()).isEqualTo("springdata.repository:OrderRepository");

        // Neither the unrelated depth-1 listener nor the past-depth-2 config node appears anywhere.
        List<String> reachedIds = result.entityRepositoryMappers().stream()
                .flatMap(m -> java.util.stream.Stream.of(m.entity().artifactId(),
                        m.repository() == null ? null : m.repository().artifactId()))
                .filter(java.util.Objects::nonNull)
                .toList();
        assertThat(reachedIds).doesNotContain("java.class:OrderEventListener",
                "java.class:OrderRepositoryConfig");
    }
}
