package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.artifact;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.indexedService;
import static io.effective.retrieval.core.runtime.service.FlowExplanationTestSupport.link;
import static org.assertj.core.api.Assertions.assertThat;

class FlowExplanationEngineTraversalTest {
    @TempDir
    Path projectRoot;

    @Test
    void explainsForwardFlowInDeterministicOrderWithRoleEvidenceAndLinkMetadata() {
        var controller = artifact("spring.bean:orderController", "spring.bean", "orderController",
                "com.example.OrderController", "role.entry");
        var service = artifact("java.class:OrderService", "java.class", "OrderService",
                "com.example.OrderService", "role.service");
        var table = artifact("db.table:ORDERS", "db.table", "ORDERS", "ORDERS", "role.data");
        RetrievalService retrieval = indexedService(projectRoot, "generation-1", List.of(controller, service, table),
                List.of(link(controller.id(), table.id(), "writes"), link(controller.id(), service.id(), "calls"),
                        link(service.id(), table.id(), "reads")));

        FlowExplanationResult result = retrieval.explainFlow(controller.id());

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly("db.table:ORDERS", "java.class:OrderService", "db.table:ORDERS");
        assertThat(result.steps()).extracting(FlowStep::distance).containsExactly(1, 1, 2);
        assertThat(result.steps()).extracting(FlowStep::architecturalRole)
                .containsExactly("role.data", "role.service", "role.data");
        assertThat(result.steps()).extracting(FlowStep::linkType).containsExactly("writes", "calls", "reads");
        assertThat(result.steps().getFirst().evidence()).hasSize(1);
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void legacyDatabaseTableFlowResolvesWhenUnambiguous() {
        var table = table("SALES", "ORDERS");
        var repository = artifact("java.class:OrderRepository", "java.class", "OrderRepository",
                "com.example.OrderRepository", "role.service");
        RetrievalService retrieval = indexedService(projectRoot, "generation-017", List.of(table, repository),
                List.of(link(table.id(), repository.id(), "read_by")));

        FlowExplanationResult result = retrieval.explainFlow("db.table:ORDERS");

        assertThat(result.entryArtifactId()).isEqualTo(table.id());
        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .containsExactly("java.class:OrderRepository");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void legacyDatabaseTableFlowRefusesAmbiguousCandidates() {
        var sales = table("SALES", "ORDERS");
        var archive = table("ARCHIVE", "ORDERS");
        RetrievalService retrieval = indexedService(projectRoot, "generation-017", List.of(sales, archive),
                List.of());

        FlowExplanationResult result = retrieval.explainFlow("db.table:ORDERS");

        assertThat(result.entryArtifactId()).isEqualTo("db.table:ORDERS");
        assertThat(result.steps()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
        assertThat(result.diagnostics().getFirst().affectedArtifactIds()).containsExactly(archive.id(), sales.id());
    }

    private Artifact table(String schema, String tableName) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "test");
        Evidence evidence = new Evidence("flow-table-test", "db/schema.sql", 1, 1, tableName, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                "db/schema.sql:L1-L1", identity.fields(), "flow-table-test", "fixture-generation",
                List.of(evidence));
    }
}
