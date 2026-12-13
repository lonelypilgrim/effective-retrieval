package fixtures;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class SampleEnterpriseSmokeFixtures {
    public static final String SAMPLE_ROOT = "samples/sample-enterprise-app";
    public static final String RUN_ID = "sample-enterprise-app:workflow-smoke:v1";
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32768;

    public static final String PASSED = "passed";
    public static final String DEGRADED = "degraded";
    public static final String MISSING_SAMPLE_COVERAGE = "missing_sample_coverage";
    public static final String WEAK_EVIDENCE = "weak_evidence";
    public static final String TRUNCATED = "truncated";
    public static final String FAILED = "failed";

    private SampleEnterpriseSmokeFixtures() {
    }

    public record SampleSmokeRun(
            String runId,
            String sampleRoot,
            String generationId,
            String freshnessState,
            SampleSmokeBounds bounds,
            List<SampleWorkflowCheck> checks,
            List<SampleGap> gaps,
            SampleSmokeSummary summary,
            List<String> diagnostics
    ) {
        public SampleSmokeRun {
            checks = List.copyOf(checks);
            gaps = List.copyOf(gaps);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public record SampleSmokeBounds(
            int maxResults,
            int maxResponseSize,
            double minScore,
            int maxDepth,
            int maxHops,
            List<String> artifactKinds,
            List<String> linkTypes,
            List<String> pathFilters,
            List<String> intentionalMissingSurfaces
    ) {
        public SampleSmokeBounds {
            artifactKinds = List.copyOf(artifactKinds);
            linkTypes = List.copyOf(linkTypes);
            pathFilters = List.copyOf(pathFilters);
            intentionalMissingSurfaces = List.copyOf(intentionalMissingSurfaces);
        }
    }

    public record SampleWorkflowCheck(
            String checkId,
            String workflowId,
            String surface,
            String status,
            Map<String, Object> expected,
            Map<String, Object> observed,
            List<SampleEvidenceRef> evidence,
            List<String> graphPath,
            List<String> diagnostics,
            int responseSizeBytes,
            boolean truncated
    ) {
        public SampleWorkflowCheck {
            expected = Map.copyOf(expected);
            observed = Map.copyOf(observed);
            evidence = List.copyOf(evidence);
            graphPath = List.copyOf(graphPath);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public record SampleEvidenceRef(
            String producer,
            String sourcePath,
            int startLine,
            Integer endLine,
            String confidence,
            String reason,
            boolean approximate
    ) {
    }

    public record SampleGap(
            String gapId,
            String code,
            String severity,
            String workflowId,
            String surface,
            Object expected,
            Object observed,
            SampleEvidenceRef evidence,
            String recommendedNextAction
    ) {
    }

    public record SampleSmokeSummary(
            int totalChecks,
            int passed,
            int degraded,
            int missingSampleCoverage,
            int weakEvidence,
            int truncated,
            int failed,
            List<String> nextActions
    ) {
        public SampleSmokeSummary {
            nextActions = List.copyOf(nextActions);
        }
    }

    public static SampleSmokeRun sampleRun() {
        List<SampleWorkflowCheck> checks = List.of(routeToTableCheck(), dynamicSqlCheck(), ambiguousDaoCheck(),
                uiMissingCheck(), propertiesCheck(), testSourceCheck());
        List<SampleGap> gaps = List.of(dynamicSqlGap(), ambiguousDaoGap(), uiMissingGap());
        return new SampleSmokeRun(RUN_ID, SAMPLE_ROOT, "workflow-sample-smoke-001", "LOCAL_SAMPLE_FIXED",
                defaultBounds(DEFAULT_MAX_RESPONSE_SIZE), checks, gaps, summary(checks, gaps),
                List.of("sample.offline_only", "sample.source_only_paths"));
    }

    public static SampleSmokeRun truncatedRun(int maxResponseSize) {
        SampleWorkflowCheck check = new SampleWorkflowCheck("check.response_bound.order", "workflow.route_to_table",
                "route-to-table", TRUNCATED, Map.of("maxResponseSize", maxResponseSize),
                Map.of("responseSizeBytes", maxResponseSize, "continuation", "fh_sample_response_bound"),
                routeToTableEvidence().subList(0, 2), routeToTableGraphPath(),
                List.of("sample.response_truncated"), maxResponseSize, true);
        SampleGap gap = new SampleGap("gap.response_bound.order", "sample.response_truncated", "WARNING",
                "workflow.route_to_table", "route-to-table", maxResponseSize, "response omitted after byte limit",
                check.evidence().getLast(), "Rerun with narrower path filters or higher max_response_size.");
        return new SampleSmokeRun(RUN_ID + ":truncated", SAMPLE_ROOT, "workflow-sample-smoke-001",
                "LOCAL_SAMPLE_FIXED", defaultBounds(maxResponseSize), List.of(check), List.of(gap),
                summary(List.of(check), List.of(gap)), List.of("sample.offline_only", "sample.source_only_paths"));
    }

    public static SampleWorkflowCheck routeToTableCheck() {
        return new SampleWorkflowCheck("check.route_to_table.order", "workflow.route_to_table", "route-to-table",
                PASSED, Map.of("route", "/orders/{id}", "table", "ORDERS", "maxGuidedSteps", 3),
                Map.of("route", "/orders/{id}", "table", "ORDERS", "rank", 1, "score", 1.0),
                routeToTableEvidence(), routeToTableGraphPath(), List.of("sample.route_to_table.complete"),
                2140, false);
    }

    public static SampleWorkflowCheck dynamicSqlCheck() {
        SampleEvidenceRef evidence = evidence(
                "samples/sample-enterprise-app/src/main/resources/mappers/DynamicOrderMapper.xml",
                4, 4, "HEURISTIC", "dynamic SQL table name uses ${dynamicTable}", false);
        return new SampleWorkflowCheck("check.dynamic_sql.order", "workflow.route_to_table", "persistence",
                WEAK_EVIDENCE, Map.of("table", "ORDERS"), Map.of("resolvedTable", "UNKNOWN_DYNAMIC_TABLE",
                "artifactKind", "mybatis.statement", "score", 0.56, "targetEmitted", false), List.of(evidence),
                List.of("mybatis.statement:com.example.orders.DynamicOrderMapper.selectDynamic"),
                List.of("sample.dynamic_sql_weak_evidence"), 740, false);
    }

    public static SampleWorkflowCheck ambiguousDaoCheck() {
        List<SampleEvidenceRef> evidence = List.of(
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/ambiguous/PrimaryOrderDao.java",
                        3, 4, "EXACT", "first DAO bean declaration", false),
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/ambiguous/SecondaryOrderDao.java",
                        3, 4, "EXACT", "second DAO bean declaration", false));
        return new SampleWorkflowCheck("check.ambiguous_dao.order", "workflow.route_to_table", "java-dao",
                DEGRADED, Map.of("beanName", "orderDao", "candidateCount", 1),
                Map.of("beanName", "orderDao", "candidateCount", 2, "score", 0.72), evidence,
                List.of("java.class:com.example.orders.ambiguous.PrimaryOrderDao",
                        "java.class:com.example.orders.ambiguous.SecondaryOrderDao"),
                List.of("sample.ambiguous_dao_evidence"), 960, false);
    }

    public static SampleWorkflowCheck uiMissingCheck() {
        return new SampleWorkflowCheck("check.ui_template.order", "workflow.ui_entrypoint", "ui.template",
                MISSING_SAMPLE_COVERAGE, Map.of("surface", "ui.template"),
                Map.of("declaredIntentionalMissing", true, "score", 1.0), List.of(), List.of(),
                List.of("sample.ui_surface_missing"), 410, false);
    }

    public static SampleWorkflowCheck propertiesCheck() {
        return new SampleWorkflowCheck("check.properties.order", "workflow.configuration_lookup", "properties",
                PASSED, Map.of("property", "orders.feature.enabled"),
                Map.of("property", "orders.feature.enabled", "score", 1.0),
                List.of(evidence("samples/sample-enterprise-app/src/main/resources/application.properties",
                        1, 2, "EXACT", "sample configuration property", false)),
                List.of("config.property:orders.feature.enabled"), List.of("sample.properties.complete"),
                520, false);
    }

    public static SampleWorkflowCheck testSourceCheck() {
        return new SampleWorkflowCheck("check.test_source.order", "workflow.test_coverage", "java-test",
                PASSED, Map.of("class", "OrderServiceTest"),
                Map.of("class", "OrderServiceTest", "score", 1.0),
                List.of(evidence("samples/sample-enterprise-app/src/test/java/com/example/orders/OrderServiceTest.java",
                        3, 6, "EXACT", "sample test coverage", false)),
                List.of("java.test:com.example.orders.OrderServiceTest"), List.of("sample.test_source.complete"),
                500, false);
    }

    public static SampleWorkflowCheck failedRequiredEvidenceCheck() {
        return new SampleWorkflowCheck("check.required_evidence.order", "workflow.route_to_table", "db.table",
                FAILED, Map.of("requiredSurface", "db.table"), Map.of("found", false, "score", 0.0),
                List.of(), List.of(), List.of("sample.required_evidence_missing"), 390, false);
    }

    public static SampleGap dynamicSqlGap() {
        return new SampleGap("gap.dynamic_sql.order", "sample.dynamic_sql_weak_evidence", "WARNING",
                "workflow.route_to_table", "persistence", "ORDERS", "UNKNOWN_DYNAMIC_TABLE",
                dynamicSqlCheck().evidence().getFirst(), "Add explicit mapper/table metadata for dynamic SQL.");
    }

    public static SampleGap ambiguousDaoGap() {
        return new SampleGap("gap.ambiguous_dao.order", "sample.ambiguous_dao_evidence", "WARNING",
                "workflow.route_to_table", "java-dao", "one orderDao bean", "two orderDao candidates",
                ambiguousDaoCheck().evidence().getFirst(), "Disambiguate duplicate DAO bean names in sample metadata.");
    }

    public static SampleGap uiMissingGap() {
        return new SampleGap("gap.ui_template.order", "sample.ui_surface_missing", "INFO",
                "workflow.ui_entrypoint", "ui.template", "ui.template", "declared intentionally missing",
                null, "UI template is intentionally absent from the sample; keep it declared as missing coverage.");
    }

    public static SampleGap failedRequiredEvidenceGap() {
        return new SampleGap("gap.required_evidence.order", "sample.required_evidence_missing", "ERROR",
                "workflow.route_to_table", "db.table", "db.table evidence", "no evidence",
                null, "Fail the smoke pass until required route-to-table evidence is present.");
    }

    public static List<SampleEvidenceRef> routeToTableEvidence() {
        return List.of(
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java",
                        3, 8, "EXACT", "route handler declaration and service call", false),
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/OrderService.java",
                        3, 12, "EXACT", "service bean and DAO call", false),
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/OrderDao.java",
                        3, 5, "EXACT", "DAO mapper invocation", false),
                evidence("samples/sample-enterprise-app/src/main/resources/mappers/OrderMapper.xml",
                        3, 4, "EXACT", "mapper select statement", false),
                evidence("samples/sample-enterprise-app/src/main/java/com/example/orders/OrderEntity.java",
                        3, 4, "EXACT", "entity table declaration", false),
                evidence("samples/sample-enterprise-app/db/schema.sql", 1, 4, "EXACT", "ORDERS table DDL", false));
    }

    public static List<String> routeToTableGraphPath() {
        return List.of("java.method:com.example.orders.OrderRoute#getOrder",
                "java.class:com.example.orders.OrderService",
                "java.class:com.example.orders.OrderDao",
                "mybatis.statement:com.example.orders.OrderMapper.selectOrder",
                "java.class:com.example.orders.OrderEntity",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
    }

    public static List<String> routeToTableGuidedSteps() {
        return List.of("route.find_handler", "java.follow_service_dao", "persistence.resolve_table");
    }

    public static List<String> allowedStatuses() {
        return List.of(PASSED, DEGRADED, MISSING_SAMPLE_COVERAGE, WEAK_EVIDENCE, TRUNCATED, FAILED);
    }

    public static List<String> allowedGapCodes() {
        return List.of("sample.ui_surface_missing", "sample.dynamic_sql_weak_evidence",
                "sample.ambiguous_dao_evidence", "sample.response_truncated",
                "sample.path_isolation_violation", "sample.generated_output_evidence",
                "sample.mcp_cli_parity_mismatch", "sample.required_evidence_missing");
    }

    public static List<String> externalProjectRoots(SampleSmokeRun run) {
        return run.checks().stream()
                .flatMap(check -> check.evidence().stream())
                .map(SampleEvidenceRef::sourcePath)
                .filter(path -> !path.startsWith(SAMPLE_ROOT + "/"))
                .toList();
    }

    public static List<String> remoteFixtureUris(SampleSmokeRun run) {
        return run.checks().stream()
                .flatMap(check -> check.evidence().stream())
                .map(SampleEvidenceRef::sourcePath)
                .filter(path -> path.startsWith("http://") || path.startsWith("https://") || path.startsWith("ssh://"))
                .toList();
    }

    public static String toJson(SampleSmokeRun run) {
        StringBuilder builder = new StringBuilder();
        builder.append('{')
                .append("\"runId\":").append(quote(run.runId())).append(',')
                .append("\"sampleRoot\":").append(quote(run.sampleRoot())).append(',')
                .append("\"generationId\":").append(quote(run.generationId())).append(',')
                .append("\"freshnessState\":").append(quote(run.freshnessState())).append(',')
                .append("\"bounds\":{\"maxResults\":").append(run.bounds().maxResults())
                .append(",\"maxResponseSize\":").append(run.bounds().maxResponseSize())
                .append(",\"minScore\":").append(run.bounds().minScore())
                .append(",\"maxDepth\":").append(run.bounds().maxDepth())
                .append(",\"maxHops\":").append(run.bounds().maxHops())
                .append(",\"artifactKinds\":").append(stringArray(run.bounds().artifactKinds()))
                .append(",\"linkTypes\":").append(stringArray(run.bounds().linkTypes()))
                .append(",\"pathFilters\":").append(stringArray(run.bounds().pathFilters()))
                .append(",\"intentionalMissingSurfaces\":").append(stringArray(run.bounds().intentionalMissingSurfaces()))
                .append("},")
                .append("\"checks\":[");
        for (int i = 0; i < run.checks().size(); i++) {
            SampleWorkflowCheck check = run.checks().get(i);
            if (i > 0) {
                builder.append(',');
            }
            builder.append('{')
                    .append("\"checkId\":").append(quote(check.checkId())).append(',')
                    .append("\"workflowId\":").append(quote(check.workflowId())).append(',')
                    .append("\"surface\":").append(quote(check.surface())).append(',')
                    .append("\"status\":").append(quote(check.status())).append(',')
                    .append("\"expected\":").append(object(check.expected())).append(',')
                    .append("\"observed\":").append(object(check.observed())).append(',')
                    .append("\"evidence\":").append(evidenceArray(check.evidence())).append(',')
                    .append("\"graphPath\":").append(stringArray(check.graphPath())).append(',')
                    .append("\"diagnostics\":").append(stringArray(check.diagnostics())).append(',')
                    .append("\"responseSizeBytes\":").append(check.responseSizeBytes()).append(',')
                    .append("\"truncated\":").append(check.truncated()).append('}');
        }
        builder.append("],\"gaps\":[");
        for (int i = 0; i < run.gaps().size(); i++) {
            SampleGap gap = run.gaps().get(i);
            if (i > 0) {
                builder.append(',');
            }
            builder.append('{')
                    .append("\"gapId\":").append(quote(gap.gapId())).append(',')
                    .append("\"code\":").append(quote(gap.code())).append(',')
                    .append("\"severity\":").append(quote(gap.severity())).append(',')
                    .append("\"workflowId\":").append(quote(gap.workflowId())).append(',')
                    .append("\"surface\":").append(quote(gap.surface())).append(',')
                    .append("\"expected\":").append(value(gap.expected())).append(',')
                    .append("\"observed\":").append(value(gap.observed())).append(',')
                    .append("\"evidence\":").append(evidence(gap.evidence())).append(',')
                    .append("\"recommendedNextAction\":").append(quote(gap.recommendedNextAction())).append('}');
        }
        builder.append("],\"summary\":").append(summary(run.summary())).append(',')
                .append("\"diagnostics\":").append(stringArray(run.diagnostics())).append('}');
        return builder.toString();
    }

    public static int serializedSize(SampleSmokeRun run) {
        return toJson(run).getBytes(StandardCharsets.UTF_8).length;
    }

    public static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }

    private static SampleSmokeBounds defaultBounds(int maxResponseSize) {
        return new SampleSmokeBounds(10, maxResponseSize, 0.25, 3, 4,
                List.of("java.method", "java.class", "mybatis.statement", "db.table", "config.property",
                        "java.test"),
                List.of("invokes", "maps_to", "reads"), List.of("samples/sample-enterprise-app/**"),
                List.of("ui.template"));
    }

    private static SampleEvidenceRef evidence(
            String sourcePath,
            int startLine,
            int endLine,
            String confidence,
            String reason,
            boolean approximate
    ) {
        return new SampleEvidenceRef("sample-enterprise-smoke", sourcePath, startLine, endLine, confidence, reason,
                approximate);
    }

    private static SampleSmokeSummary summary(List<SampleWorkflowCheck> checks, List<SampleGap> gaps) {
        return new SampleSmokeSummary(checks.size(), count(checks, PASSED), count(checks, DEGRADED),
                count(checks, MISSING_SAMPLE_COVERAGE), count(checks, WEAK_EVIDENCE), count(checks, TRUNCATED),
                count(checks, FAILED), gaps.stream().map(SampleGap::recommendedNextAction).toList());
    }

    private static int count(List<SampleWorkflowCheck> checks, String status) {
        return (int) checks.stream().filter(check -> check.status().equals(status)).count();
    }

    private static String summary(SampleSmokeSummary summary) {
        return "{"
                + "\"totalChecks\":" + summary.totalChecks()
                + ",\"passed\":" + summary.passed()
                + ",\"degraded\":" + summary.degraded()
                + ",\"missingSampleCoverage\":" + summary.missingSampleCoverage()
                + ",\"weakEvidence\":" + summary.weakEvidence()
                + ",\"truncated\":" + summary.truncated()
                + ",\"failed\":" + summary.failed()
                + ",\"nextActions\":" + stringArray(summary.nextActions())
                + "}";
    }

    private static String evidenceArray(List<SampleEvidenceRef> evidence) {
        return "[" + evidence.stream().map(SampleEnterpriseSmokeFixtures::evidence)
                .reduce((left, right) -> left + "," + right).orElse("") + "]";
    }

    private static String evidence(SampleEvidenceRef evidence) {
        if (evidence == null) {
            return "null";
        }
        return "{"
                + "\"producer\":" + quote(evidence.producer())
                + ",\"sourcePath\":" + quote(evidence.sourcePath())
                + ",\"startLine\":" + evidence.startLine()
                + ",\"endLine\":" + evidence.endLine()
                + ",\"confidence\":" + quote(evidence.confidence())
                + ",\"reason\":" + quote(evidence.reason())
                + ",\"approximate\":" + evidence.approximate()
                + "}";
    }

    private static String object(Map<String, Object> values) {
        return "{" + values.entrySet().stream()
                .sorted(Comparator.comparing(Map.Entry::getKey))
                .map(entry -> quote(entry.getKey()) + ":" + value(entry.getValue()))
                .reduce((left, right) -> left + "," + right).orElse("") + "}";
    }

    private static String stringArray(List<String> values) {
        return "[" + values.stream().map(SampleEnterpriseSmokeFixtures::quote)
                .reduce((left, right) -> left + "," + right).orElse("") + "]";
    }

    private static String value(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> list) {
            return "[" + list.stream().map(SampleEnterpriseSmokeFixtures::value)
                    .reduce((left, right) -> left + "," + right).orElse("") + "]";
        }
        return quote(String.valueOf(value));
    }

    private static String quote(String value) {
        String escaped = value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
        return "\"" + escaped + "\"";
    }
}
