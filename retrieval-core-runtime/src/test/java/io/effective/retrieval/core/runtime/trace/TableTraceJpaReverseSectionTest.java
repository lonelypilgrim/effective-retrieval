package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T026, FR-012(b)) — the JPA section is reached REVERSE via findImpacted: jpa.entity via
 * {@code maps_to} reversed (EXACT as emitted), springdata.repository via {@code repository_for_entity}
 * reversed (EXACT); the MyBatis section is present-and-honestly-empty for a JPA-only table. Kept separate
 * from the MyBatis direction test so neither direction is silently emptied.
 */
class TableTraceJpaReverseSectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void jpaSectionReachedReverseWithEntityAndRepositoryAndMyBatisEmpty() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.jpaOnly());

        TableTraceResult result = service.traceFromTable("patient", RetrievalControls.defaults(), null);

        assertThat(result.entityRepositoryMappers()).hasSize(1);
        EntityRepositoryMapper row = result.entityRepositoryMappers().get(0);

        // Entity reached via maps_to reversed (EXACT as the producer emitted).
        assertThat(row.entity().artifactId()).isEqualTo("jpa.entity:Patient");
        assertThat(row.entity().linkType()).isEqualTo("maps_to");
        assertThat(row.entity().confidence()).isEqualTo(Confidence.EXACT);

        // Repository reached via repository_for_entity reversed (EXACT).
        assertThat(row.repository()).isNotNull();
        assertThat(row.repository().artifactId()).isEqualTo("springdata.repository:PatientRepository");
        assertThat(row.repository().linkType()).isEqualTo("repository_for_entity");
        assertThat(row.repository().confidence()).isEqualTo(Confidence.EXACT);

        // The MyBatis section is present-and-honestly-empty for a JPA-only table.
        assertThat(result.statementReadersWriters()).isEmpty();
    }

    @Test
    void entityWithoutRepositoryYieldsANullRepository() {
        TraceFixtures.Fixture fixture = new TraceFixtures.Fixture(java.util.List.of(
                TraceFixtures.art("db.table:public.audit", "db.table", "audit", "public.audit",
                        "src/main/resources/schema.sql", 1, java.util.Map.of()),
                TraceFixtures.art("jpa.entity:Audit", "jpa.entity", "Audit", "com.x.Audit",
                        "src/main/java/com/x/Audit.java", 10, java.util.Map.of())),
                java.util.List.of(TraceFixtures.link("jpa.entity:Audit", "db.table:public.audit",
                        "maps_to", Confidence.EXACT, "jpa-hibernate")));
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);

        TableTraceResult result = service.traceFromTable("audit", RetrievalControls.defaults(), null);

        assertThat(result.entityRepositoryMappers()).hasSize(1);
        assertThat(result.entityRepositoryMappers().get(0).repository()).isNull();
    }
}
