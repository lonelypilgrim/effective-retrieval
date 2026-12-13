package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchGetContractTest {
    @Test
    void searchAndGetShareStableIdsScoresThresholdsAndNoResultBehavior() {
        RetrievalService service = new RetrievalService();
        Evidence evidence = new Evidence("test", "fixture", 1, 1, "OrderService", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                "OrderService", "com.example.orders.OrderService", "summary", "order service", "fixture",
                Map.of(), "test", "artifacts-1", List.of(evidence));
        service.addArtifacts(List.of(artifact));

        var results = service.searchArtifacts("java.class:com.example.orders.orderservice", null, "orders",
                new RetrievalControls(0.25, 5, 32768, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().score()).isEqualTo(1.0);
        assertThat(service.getArtifact("java.class:com.example.orders.OrderService")).contains(artifact);
        assertThat(service.getArtifact("missing")).isEmpty();
    }

    @Test
    void agentSearchResponseCarriesDisplayEvidenceGenerationAndFreshnessDiagnostics() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("sample-project"));
        service.withFreshness("STALE_GRAPH");
        Evidence evidence = new Evidence("test", "src/main/java/OrderService.java", 12, 48,
                "OrderService", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.orders.OrderService", "java.class", "orders",
                "OrderService", "com.example.orders.OrderService", "summary", "order service",
                "src/main/java/OrderService.java:L12-L48", Map.of(), "test", "artifacts-1", List.of(evidence));
        service.addArtifacts(List.of(artifact));

        var response = service.searchArtifactsForAgent("java.class:com.example.orders.orderservice",
                "java.class", "orders", new RetrievalControls(0.25, 5, 32768, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(response.generationId()).isEqualTo("artifacts-1");
        assertThat(response.diagnostics()).containsExactly("retrieval.stale_generation");
        // Feature 516 (FR-005): this stub service has no Lucene identifier index, so 507's grounding check marks
        // the page (pre-existing since 507); 516 only makes that marker visible in the summary.
        assertThat(response.queryGrounding()).isNotNull();
        assertThat(response.summary()).isEqualTo("1 ranked result(s); none is named by the request (noExactMatch)");
        assertThat(response.followupHandles()).containsExactly("java.class:com.example.orders.OrderService");
        assertThat(response.truncated()).isFalse();
        assertThat(response.data()).hasSize(1);
        assertThat(response.data().getFirst().name()).isEqualTo("OrderService");
        assertThat(response.data().getFirst().qualifiedName()).isEqualTo("com.example.orders.OrderService");
        assertThat(response.data().getFirst().sourceLocation()).isEqualTo("src/main/java/OrderService.java:L12-L48");
        assertThat(response.data().getFirst().evidenceAvailable()).isTrue();
        assertThat(response.data().getFirst().score()).isEqualTo(1.0);
    }

    @Test
    void tableSearchAndGetExposeCanonicalIdMetadataAndSafeLegacyCompatibility() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("sample-project"));
        Artifact table = table("SALES", "ORDERS");
        service.addArtifacts(List.of(table));

        var response = service.searchArtifactsForAgent("db.table:ORDERS", "db.table", "orders",
                RetrievalControls.defaults());
        Artifact resolved = service.getArtifact("db.table:ORDERS").orElseThrow();

        assertThat(response.data()).extracting(result -> result.artifactId()).containsExactly(table.id());
        assertThat(response.diagnostics()).containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
        assertThat(resolved.id()).isEqualTo(table.id());
        assertThat(resolved.fields()).containsEntry("legacyId", "db.table:ORDERS")
                .containsEntry("schemaOriginal", "SALES")
                .containsEntry("schemaMissing", false)
                .containsEntry("catalogMissing", true);
    }

    @Test
    void ambiguousLegacyTableSearchReturnsBoundedCandidateDiagnosticsOnly() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("sample-project"));
        Artifact sales = table("SALES", "ORDERS");
        Artifact archive = table("ARCHIVE", "ORDERS");
        service.addArtifacts(List.of(sales, archive));

        var response = service.searchArtifactsForAgent("db.table:ORDERS", "db.table", "orders",
                RetrievalControls.defaults());

        assertThat(response.data()).isEmpty();
        assertThat(response.followupHandles()).containsExactly(archive.id(), sales.id());
        assertThat(response.diagnostics()).containsExactly(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
    }

    @Test
    void searchGetAndDiagnosticsPreserveSqlAndMyBatisEvidenceHardeningSignals() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("sample-project"));
        Artifact table = table("SALES", "ORDER_LINES",
                new Evidence("sql-schema", "db/schema.sql", 7, 11,
                        "CREATE TABLE SALES.ORDER_LINES", "DDL table declaration", Confidence.EXACT));
        Artifact statement = myBatisStatement();
        service.addArtifacts(List.of(table, statement));
        service.addDiagnostic(new Diagnostic("sql.reduced_precision", DiagnosticSeverity.WARN,
                "SQL declaration required reduced-precision evidence.", List.of(table.id()), null, List.of(),
                "Inspect the DDL statement and add a semicolon if needed.", "artifacts-1", "sql-schema",
                Map.of("sourcePath", "db/schema.sql", "lineStart", 7, "lineEnd", 11)));
        service.addDiagnostic(new Diagnostic("mybatis.dynamic_sql_unresolved", DiagnosticSeverity.WARN,
                "Dynamic MyBatis SQL target was not resolved.", List.of(statement.id()), null, List.of(),
                "Add a manual link or profile hint.", "artifacts-1", "mybatis",
                Map.of("reason", "dynamic_table_substitution", "targetEmitted", false)));

        var response = service.searchArtifactsForAgent("OrderMapper.selectOrder", "mybatis.statement", "orders",
                RetrievalControls.defaults());
        Artifact resolved = service.getArtifact(table.id()).orElseThrow();

        assertThat(response.data()).singleElement().satisfies(result -> {
            assertThat(result.artifactId()).isEqualTo(statement.id());
            assertThat(result.sourceLocation()).isEqualTo("src/main/resources/mappers/OrderMapper.xml:L3-L8");
            assertThat(result.evidenceAvailable()).isTrue();
        });
        assertThat(resolved.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("db/schema.sql");
            assertThat(evidence.lineStart()).isEqualTo(7);
            assertThat(evidence.lineEnd()).isEqualTo(11);
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
        List<Diagnostic> diagnostics = service.diagnostics(DiagnosticSeverity.WARN);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .containsExactly("mybatis.dynamic_sql_unresolved", "sql.reduced_precision");
        assertThat(diagnostics.stream()
                .filter(diagnostic -> diagnostic.code().equals("mybatis.dynamic_sql_unresolved"))
                .findFirst()
                .orElseThrow()
                .details())
                .containsEntry("reason", "dynamic_table_substitution")
                .containsEntry("targetEmitted", false);
    }

    private Artifact table(String schema, String tableName) {
        return table(schema, tableName, new Evidence("contract", "db/schema.sql", 1, 1, tableName, "fixture",
                Confidence.EXACT));
    }

    private Artifact table(String schema, String tableName, Evidence evidence) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "contract");
        return new Artifact(identity.id(), "db.table", "orders", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                evidence.sourcePath() + ":L" + evidence.lineStart() + "-L" + evidence.lineEnd(),
                identity.fields(), "contract", "artifacts-1", List.of(evidence));
    }

    private Artifact myBatisStatement() {
        Evidence evidence = new Evidence("mybatis", "src/main/resources/mappers/OrderMapper.xml", 3, 8,
                "selectOrder", "MyBatis select statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:com.example.orders.OrderMapper.selectOrder",
                "mybatis.statement", "orders", "selectOrder", "com.example.orders.OrderMapper.selectOrder",
                "MyBatis select statement selectOrder",
                "OrderMapper selectOrder SELECT * FROM SALES.ORDER_LINES WHERE ORDER_ID = #{id}",
                "src/main/resources/mappers/OrderMapper.xml:L3-L8",
                Map.of("statementKind", "select", "sql", "SELECT * FROM SALES.ORDER_LINES WHERE ORDER_ID = #{id}"),
                "mybatis", "artifacts-1", List.of(evidence));
    }
}
