package fixtures;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import java.util.Map;

public final class ContractStabilityFixtures {
    public static final String GENERATION_ID = "generation-contract-022";

    private ContractStabilityFixtures() {
    }

    public static List<Artifact> representativeArtifacts() {
        return List.of(
                artifact("java.class:com.example.orders.OrderController", "java.class", "OrderController",
                        "com.example.orders.OrderController", "src/main/java/orders/OrderController.java", 12),
                artifact("spring.bean:orderService", "spring.bean", "orderService",
                        "com.example.orders.OrderService", "src/main/resources/applicationContext.xml", 21),
                artifact("jpa.entity:com.example.orders.OrderEntity", "jpa.entity", "OrderEntity",
                        "com.example.orders.OrderEntity", "src/main/java/orders/OrderEntity.java", 8),
                artifact("mybatis.statement:OrderMapper.selectOrder", "mybatis.statement", "selectOrder",
                        "OrderMapper.selectOrder", "src/main/resources/mappers/OrderMapper.xml", 17),
                artifact("sql.table:ORDERS", "sql.table", "ORDERS", "ORDERS", "src/main/resources/schema.sql", 3),
                artifact("db.table:ORDERS", "db.table", "ORDERS", "ORDERS", "src/main/resources/schema.sql", 3)
        );
    }

    public static List<Link> representativeLinks() {
        return List.of(
                link("java.class:com.example.orders.OrderController", "java.method:OrderService.find", "calls"),
                link("spring.bean:orderController", "spring.bean:orderService", "injects"),
                link("jpa.entity:com.example.orders.OrderEntity", "db.table:ORDERS", "maps_to"),
                link("mybatis.statement:OrderMapper.selectOrder", "db.table:ORDERS", "reads"),
                link("java.method:OrderController.get", "spring.bean:orderService", "flow.next"),
                link("spring.bean:orderService", "db.table:ORDERS", "impact.depends_on")
        );
    }

    public static List<Diagnostic> representativeDiagnostics() {
        return List.of(
                diagnostic("io.parse_failure", DiagnosticSeverity.ERROR),
                diagnostic("profile.source_root_missing", DiagnosticSeverity.WARN),
                diagnostic(SearchDiagnosticCodes.TOO_MANY_RESULTS, DiagnosticSeverity.INFO),
                diagnostic(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW, DiagnosticSeverity.INFO),
                diagnostic(DatabaseTableDiagnosticCodes.LEGACY_RESOLVED, DiagnosticSeverity.INFO),
                diagnostic("java.unresolved_project_reference", DiagnosticSeverity.WARN),
                diagnostic("spring.injection_ambiguous", DiagnosticSeverity.WARN),
                diagnostic("jpa.schema_qualified_table_deferred", DiagnosticSeverity.INFO),
                diagnostic("mybatis.dynamic_sql_unresolved", DiagnosticSeverity.WARN)
        );
    }

    public static AgentNavigationResponse<RankedResult> searchEnvelope() {
        RankedResult result = new RankedResult("java.class:com.example.orders.OrderController",
                "java.class:com.example.orders.OrderController", "OrderController",
                "com.example.orders.OrderController", MatchPhase.EXACT, 1, 1.0,
                List.of("id", "qualifiedName"), "src/main/java/orders/OrderController.java:L12-L44",
                true, "Exact artifact ID match", Confidence.EXACT);
        return new AgentNavigationResponse<>(GENERATION_ID, List.of(result), "1 artifact",
                List.of("get_artifact:java.class:com.example.orders.OrderController"), false, 512,
                null, List.of(), new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 1)),
                List.of(new RefinementHint(SearchDiagnosticCodes.TOO_MANY_RESULTS,
                        Map.of("kind", "java.class"), "Narrow to Java classes")));
    }

    public static AgentNavigationResponse<RankedResult> emptySearchEnvelope() {
        return new AgentNavigationResponse<>(GENERATION_ID, List.of(), "0 artifacts",
                List.of(), false, 128, null, List.of("search.no_results"), ResponseConfidence.neutral(),
                List.of());
    }

    public static ImpactResult emptyImpact() {
        return new ImpactResult("java.class:Missing", List.of(), GenerationFreshnessState.CURRENT,
                null, List.of(diagnostic("impact.no_impacted_artifacts", DiagnosticSeverity.INFO)),
                ResponseConfidence.neutral());
    }

    public static FlowExplanationResult emptyFlow() {
        return new FlowExplanationResult("java.class:Missing", GENERATION_ID, GenerationFreshnessState.CURRENT,
                "0 flow step(s)", List.of(), new ContinuationMetadata(null, 0, null, List.of(), false, List.of()),
                List.of(diagnostic(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW, DiagnosticSeverity.INFO)),
                ResponseConfidence.neutral());
    }

    public static RetrievalEnvelope<Map<String, Object>> sharedEnvelope() {
        return RetrievalEnvelope.success(GENERATION_ID, "graph-contract-022", "CURRENT",
                Map.of("items", List.of("java.class:com.example.orders.OrderController")),
                new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of("EXACT", 1)));
    }

    public static Evidence evidence(String sourcePath, int line) {
        return new Evidence("contract-fixture", sourcePath, line, line, "contract fixture",
                "stable contract evidence", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String kind, String name, String qualifiedName,
                                     String sourcePath, int line) {
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " " + qualifiedName, sourcePath + ":L" + line,
                Map.of("role", "contract", "schema", "public"), "contract-fixture", GENERATION_ID,
                List.of(evidence(sourcePath, line)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "contract fixture link", Map.of("public", true),
                "contract-fixture", GENERATION_ID, List.of(evidence("src/main/java/orders/OrderService.java", 30)));
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "Diagnostic " + code, List.of(), null,
                List.of(evidence("src/main/java/orders/OrderService.java", 30)),
                "Review " + code, GENERATION_ID, "contract-fixture");
    }
}
