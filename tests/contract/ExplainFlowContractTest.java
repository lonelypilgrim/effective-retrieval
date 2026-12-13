package contract;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExplainFlowContractTest {
    @Test
    void explainFlowReturnsEmptyStepsAndDiagnosticInsteadOfErrorsForNoResult() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("samples/sample-enterprise-app"));

        var result = service.explainFlow("spring.route:missing");

        assertThat(result.steps()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(FlowDiagnosticCodes.NOT_INDEXED);
    }

    @Test
    void mcpAndCliFacadesPreserveQualifiedTableEntryAndLegacyDiagnosticDetails() {
        String canonical = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
        Diagnostic diagnostic = new Diagnostic(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED,
                DiagnosticSeverity.INFO, "Legacy table ID resolved.", List.of(canonical), null, List.of(),
                "Use the canonical qualified database table artifact ID.", "generation-017", "contract",
                Map.of("requestedId", "db.table:ORDERS", "resolvedId", canonical));
        FlowExplanationResult expected = new FlowExplanationResult(canonical, "generation-017",
                GenerationFreshnessState.CURRENT, "0 flow step(s)", List.of(), null, List.of(diagnostic));
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        FlowExplanationResult mcp = new McpRetrievalFacade(service).explainFlow(new FlowExplanationQuery("db.table:ORDERS"));
        FlowExplanationResult cli = new RetrievalCliFacade(service).explainFlow(new FlowExplanationQuery("db.table:ORDERS"));

        assertThat(mcp.entryArtifactId()).isEqualTo(canonical);
        assertThat(cli.entryArtifactId()).isEqualTo(canonical);
        assertThat(mcp.diagnostics().getFirst().details()).containsEntry("resolvedId", canonical);
        assertThat(cli.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED);
    }

    @Test
    void dynamicMyBatisStatementFlowStaysDiagnosticOnlyWithoutFabricatedTableStep() {
        String statementId = "mybatis.statement:com.example.orders.DynamicOrderMapper.selectDynamic";
        Diagnostic diagnostic = new Diagnostic("mybatis.dynamic_sql_unresolved", DiagnosticSeverity.WARN,
                "Dynamic MyBatis SQL target was not resolved.", List.of(statementId), null, List.of(),
                "Add a manual link or profile hint.", "generation-018", "mybatis",
                Map.of("reason", "dynamic_table_substitution", "targetEmitted", false));
        FlowExplanationResult expected = new FlowExplanationResult(statementId, "generation-018",
                GenerationFreshnessState.CURRENT, "0 flow step(s)", List.of(), null, List.of(diagnostic));
        CapturingRetrievalService service = new CapturingRetrievalService(expected);

        FlowExplanationResult mcp = new McpRetrievalFacade(service).explainFlow(new FlowExplanationQuery(statementId));
        FlowExplanationResult cli = new RetrievalCliFacade(service).explainFlow(new FlowExplanationQuery(statementId));

        assertThat(mcp.steps()).isEmpty();
        assertThat(cli.steps()).isEmpty();
        assertThat(mcp.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("mybatis.dynamic_sql_unresolved");
        assertThat(cli.diagnostics().getFirst().details())
                .containsEntry("targetEmitted", false);
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final FlowExplanationResult result;

        private CapturingRetrievalService(FlowExplanationResult result) {
            this.result = result;
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            return result;
        }
    }
}
