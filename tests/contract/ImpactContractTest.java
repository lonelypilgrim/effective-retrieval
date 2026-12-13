package contract;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactContractTest {
    @Test
    void mcpAndCliFacadesReturnIdenticalTopHopArtifactIdAndDistance() {
        ImpactResult expected = new ImpactResult("db.table:orders",
                List.of(new ImpactHop("java:com.example.orders.OrderServiceImpl", "java.class",
                        "com.example.orders.OrderServiceImpl", 1, "reads",
                        "src/main/java/com/example/orders/OrderServiceImpl.java:L42-L57")),
                GenerationFreshnessState.CURRENT, null, List.of());
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        ImpactResult mcpResult = new McpRetrievalFacade(service).impact(new ImpactQuery("db.table:orders", null, null));
        ImpactResult cliResult = new RetrievalCliFacade(service).impact(new ImpactQuery("db.table:orders", null, null));

        assertThat(mcpResult.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java:com.example.orders.OrderServiceImpl");
        assertThat(cliResult.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java:com.example.orders.OrderServiceImpl");
        assertThat(cliResult.impacted().getFirst().hopDistance()).isEqualTo(mcpResult.impacted().getFirst().hopDistance());
    }

    @Test
    void mcpAndCliFacadesReturnSameUnknownArtifactDiagnosticCode() {
        ImpactResult expected = new ImpactResult("java:missing", List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(new Diagnostic("impact.artifact_not_found", DiagnosticSeverity.WARN,
                        "Artifact not found: java:missing", List.of("java:missing"), null, List.of(),
                        "Check artifact ID.", "generation-1", "impact-contract-test")));
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        ImpactResult mcpResult = new McpRetrievalFacade(service).impact(new ImpactQuery("java:missing", null, null));
        ImpactResult cliResult = new RetrievalCliFacade(service).impact(new ImpactQuery("java:missing", null, null));

        assertThat(mcpResult.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.artifact_not_found");
        assertThat(cliResult.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.artifact_not_found");
    }

    @Test
    void mcpAndCliFacadesPreserveQualifiedTableOriginsAndLegacyDiagnostics() {
        String canonical = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
        Diagnostic diagnostic = new Diagnostic(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED,
                DiagnosticSeverity.INFO, "Legacy table ID resolved.", List.of(canonical), null, List.of(),
                "Use the canonical qualified database table artifact ID.", "generation-017", "contract",
                java.util.Map.of("requestedId", "db.table:ORDERS", "resolvedId", canonical));
        ImpactResult expected = new ImpactResult(canonical, List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(diagnostic));
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        ImpactResult mcpResult = new McpRetrievalFacade(service).impact(new ImpactQuery("db.table:ORDERS", null, null));
        ImpactResult cliResult = new RetrievalCliFacade(service).impact(new ImpactQuery("db.table:ORDERS", null, null));

        assertThat(mcpResult.originArtifactId()).isEqualTo(canonical);
        assertThat(cliResult.originArtifactId()).isEqualTo(canonical);
        assertThat(mcpResult.diagnostics().getFirst().details()).containsEntry("requestedId", "db.table:ORDERS");
        assertThat(cliResult.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void dynamicMyBatisStatementImpactStaysDiagnosticOnlyWithoutFabricatedTablePath() {
        String statementId = "mybatis.statement:com.example.orders.DynamicOrderMapper.selectDynamic";
        Diagnostic diagnostic = new Diagnostic("mybatis.dynamic_sql_unresolved", DiagnosticSeverity.WARN,
                "Dynamic MyBatis SQL target was not resolved.", List.of(statementId), null, List.of(),
                "Add a manual link or profile hint.", "generation-018", "mybatis",
                Map.of("reason", "dynamic_table_substitution", "targetEmitted", false));
        ImpactResult expected = new ImpactResult(statementId, List.of(), GenerationFreshnessState.CURRENT,
                null, List.of(diagnostic));
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        ImpactResult mcpResult = new McpRetrievalFacade(service).impact(new ImpactQuery(statementId, null, null));
        ImpactResult cliResult = new RetrievalCliFacade(service).impact(new ImpactQuery(statementId, null, null));

        assertThat(mcpResult.impacted()).isEmpty();
        assertThat(cliResult.impacted()).isEmpty();
        assertThat(mcpResult.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("mybatis.dynamic_sql_unresolved");
        assertThat(cliResult.diagnostics().getFirst().details())
                .containsEntry("reason", "dynamic_table_substitution")
                .containsEntry("targetEmitted", false);
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final ImpactResult result;

        private CapturingRetrievalService(ImpactResult result) {
            this.result = result;
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            return result;
        }
    }
}
