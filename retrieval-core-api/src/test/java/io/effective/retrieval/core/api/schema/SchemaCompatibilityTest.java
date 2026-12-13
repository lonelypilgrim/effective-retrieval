package io.effective.retrieval.core.api.schema;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 055 migration (T025): The {@code graphSnapshotRejectsUnknownMajorVersion} test
 * has been moved to {@code GraphSnapshotStoreSchemaVersionRejectionTest} in
 * {@code retrieval-graph-snapshot} where {@code GraphSnapshotStore} and
 * {@code GraphSnapshotLoadException} are available. After 055, there is no record
 * constructor to test here — schema-version rejection moved to the load path.
 */
class SchemaCompatibilityTest {
    private final Evidence evidence = new Evidence(
            "test.extractor", "src/OrderService.java", 12, 14, "class OrderService", "fixture", Confidence.EXACT);

    @Test
    void rejectsArtifactsWithoutEvidence() {
        assertThatThrownBy(() -> new Artifact(
                "java.class:com.acme.OrderService", "java.class", "root", "OrderService",
                "com.acme.OrderService", "Order service", "OrderService save order",
                "src/OrderService.java", Map.of(), "java-source", "artifacts-1", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
    }

    @Test
    void acceptsANamespacedLinkTypeAndRejectsHyphens() {
        Evidence evidence = new Evidence(
                "test.extractor", "src/OrderService.java", 12, 14, "class OrderService", "fixture", Confidence.EXACT);
        Link ok = new Link("calls:a->b", "java.class:A", "java.class:B", "calls", Confidence.EXACT, "calls",
                Map.of(), "java-source", "graph-1", List.of(evidence));
        assertThat(ok.type()).isEqualTo("calls");
        assertThatThrownBy(() -> new Link(
                "bad", "java.class:A", "java.class:B", "reads-table", Confidence.EXACT, "invalid type",
                Map.of(), "sql", "graph-1", List.of(evidence)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("without hyphens");
    }

    @Test
    void rejectsUnregisteredNamespacedLinkTypeShape() {
        Artifact source = artifact("java.class:com.acme.OrderService");
        Artifact target = artifact("db.table:ORDERS");

        assertThatThrownBy(() -> new Link(
                "bad", source.id(), target.id(), "reads-table", Confidence.EXACT, "invalid type",
                Map.of(), "sql", "graph-1", List.of(evidence)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("namespaced");
    }

    @Test
    void duplicateDiagnosticCodesAreDetected() {
        Diagnostic first = diagnostic("schema.artifact_id_collision");
        Diagnostic duplicate = diagnostic("schema.artifact_id_collision");

        assertThat(Diagnostic.duplicateCodes(List.of(first, duplicate)))
                .containsExactly("schema.artifact_id_collision");
    }

    private Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "root", id.substring(id.indexOf(':') + 1),
                id.substring(id.indexOf(':') + 1), "summary", "searchable", "src/Fixture.java",
                Map.of(), "test", "artifacts-1", List.of(evidence));
    }

    private Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "message", List.of(), null,
                List.of(evidence), "fix it", "generation-1", "test");
    }
}
