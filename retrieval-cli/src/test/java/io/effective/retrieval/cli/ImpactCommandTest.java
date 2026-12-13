package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactCommandTest {
    @Test
    void toQueryPreservesArtifactAndAppliesExplicitBoundsAndFilters() {
        ImpactCommand command = new ImpactCommand(
                " java:com.acme.OrderService ",
                "calls, reads",
                "java.class,spring.bean",
                4,
                0.7,
                6,
                4096);

        var query = command.toQuery();

        assertThat(query.artifactId()).isEqualTo("java:com.acme.OrderService");
        assertThat(query.cursor()).isNull();
        assertThat(query.controls().maxDepth()).isEqualTo(4);
        assertThat(query.controls().maxResults()).isEqualTo(6);
        assertThat(query.controls().maxResponseSize()).isEqualTo(4096);
        assertThat(query.controls().allowedLinkTypes()).containsExactlyInAnyOrder("calls", "reads");
        assertThat(query.controls().intermediateKinds()).containsExactlyInAnyOrder("java.class", "spring.bean");
    }

    @Test
    void givenValidArtifactIdCliOutputIncludesHopDistanceAndLinkType() {
        ImpactCommand command = new ImpactCommand("db.table:orders", null, null, 8, 0.25, 20, 32768);
        ImpactResult result = new ImpactResult("db.table:orders",
                List.of(
                        new ImpactHop("java:com.acme.OrderServiceImpl", "java.class",
                                "com.acme.OrderServiceImpl", 1, "reads", "src/main/java/com/acme/OrderServiceImpl.java:L42-L57"),
                        new ImpactHop("spring.bean:orderController", "spring.bean",
                                "orderController", 2, "configured_as", "src/main/webapp/WEB-INF/spring.xml:L18-L21")),
                GenerationFreshnessState.CURRENT,
                new ContinuationMetadata("next-cursor", 2, "impact db.table:orders --cursor next-cursor",
                        List.of("lower max_depth"), true, List.of()),
                List.of(new Diagnostic("impact.cycle_detected", DiagnosticSeverity.WARN,
                        "Cycle detected in reverse dependency graph for db.table:orders.",
                        List.of("db.table:orders"), null, List.of(), "Inspect graph cycle.",
                        "generation-1", "impact-test", Map.of("cycle", true))));

        String rendered = command.render(result);

        assertThat(rendered).contains("Impact analysis for: db.table:orders");
        assertThat(rendered).contains("Freshness: CURRENT");
        assertThat(rendered).contains("Dependents (2):");
        assertThat(rendered).contains("[1] java:com.acme.OrderServiceImpl  (reads, confidence=HEURISTIC)");
        assertThat(rendered).contains("src/main/java/com/acme/OrderServiceImpl.java:L42-L57");
        assertThat(rendered).contains("[2] spring.bean:orderController  (configured_as, confidence=HEURISTIC, via distance 2)");
        assertThat(rendered).contains("src/main/webapp/WEB-INF/spring.xml:L18-L21");
        assertThat(rendered).contains("impact.cycle_detected [WARN] Cycle detected");
        assertThat(rendered).contains("use --cursor next-cursor to see more");
    }

    @Test
    void givenEmptyImpactedListCliOutputReportsDependentsZero() {
        ImpactCommand command = new ImpactCommand("java:NoDependents", null, null, 8, 0.25, 20, 32768);
        ImpactResult result = new ImpactResult("java:NoDependents", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of());

        String rendered = command.render(result);

        assertThat(rendered).contains("Impact analysis for: java:NoDependents");
        assertThat(rendered).contains("Dependents (0):");
        assertThat(rendered).doesNotContain("use --cursor");
    }

    @Test
    void cliRendersKindBreakdownWhenHistogramPresentAndOmitsWhenNull() {
        // Feature 229 (FR-012): the "Kind breakdown:" section renders one "  kind: count" line per entry
        // when the histogram is present, and is omitted entirely when the model field is null.
        ImpactCommand command = new ImpactCommand("java:OrderService", null, null, 8, 0.25, 20, 32768);
        ImpactHop hop = new ImpactHop("java.method:Affected", "java.method", "Affected", 1, "calls",
                "src/Affected.java:L1-L10");
        ImpactResult withHistogram = new ImpactResult("java:OrderService", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of())
                .withImpactedKindHistogram(List.of(
                        new io.effective.retrieval.core.api.model.KindCount("java.method", 2),
                        new io.effective.retrieval.core.api.model.KindCount("config.property", 1)));
        ImpactResult withoutHistogram = new ImpactResult("java:OrderService", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of());

        assertThat(command.render(withHistogram))
                .contains("Kind breakdown:\n  java.method: 2\n  config.property: 1\n");
        assertThat(command.render(withoutHistogram)).doesNotContain("Kind breakdown");
    }

    @Test
    void cliOutputIncludesDiagnosticCandidatesAndDetailsForLegacyTableAmbiguity() {
        ImpactCommand command = new ImpactCommand("db.table:ORDERS", null, null, 8, 0.25, 20, 32768);
        String sales = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
        String archive = "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS";
        ImpactResult result = new ImpactResult("db.table:ORDERS", List.of(), GenerationFreshnessState.CURRENT,
                null, List.of(new Diagnostic("db.table.legacy_ambiguous", DiagnosticSeverity.WARN,
                "Legacy database table ID matches multiple qualified table artifacts.",
                List.of(archive, sales), null, List.of(),
                "Use the canonical qualified database table artifact ID.",
                "generation-017", "impact-test",
                Map.of("requestedId", "db.table:ORDERS", "candidates", List.of(archive, sales)))));

        String rendered = command.render(result);

        assertThat(rendered).contains("db.table.legacy_ambiguous [WARN]");
        assertThat(rendered).contains("Affected: " + archive + ", " + sales);
        assertThat(rendered).contains("requestedId=db.table:ORDERS");
        assertThat(rendered).contains("candidates=[" + archive + ", " + sales + "]");
        // Feature 188 (FR-006): the whole Details line is sorted by key (candidates < requestedId),
        // so the text is deterministic even though Diagnostic.details is an order-less Map.copyOf.
        assertThat(rendered).contains("Details: candidates=[" + archive + ", " + sales
                + "], requestedId=db.table:ORDERS");
    }

    @Test
    void cliDetailsLineIsSortedByKeyRegardlessOfInsertionOrder() {
        // Feature 188 (FR-006/D7): a multi-entry details map built in reverse-alphabetical insertion
        // order must render sorted — byte-deterministic text across JVM launches.
        ImpactCommand command = new ImpactCommand("db.table:orders", null, null, 8, 0.25, 20, 32768);
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("zMode", "strict");
        details.put("mCount", 3);
        details.put("aPlugin", "sql-schema");
        ImpactResult result = new ImpactResult("db.table:orders", List.of(), GenerationFreshnessState.CURRENT,
                null, List.of(new Diagnostic("impact.test_detail_order", DiagnosticSeverity.INFO,
                "detail order probe", List.of(), null, List.of(), null,
                "generation-017", "impact-test", details)));

        String rendered = command.render(result);

        assertThat(rendered).contains("Details: aPlugin=sql-schema, mCount=3, zMode=strict");
    }
}
