package contract;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 123: the {@code trace_path} bounded-search contract. A hard/unreachable trace must return a
 * bounded, diagnosable result (never hang), distinguish budget-exhaustion from a genuine no-path, leave the
 * shared service usable for the next call, and behave identically across the MCP and CLI surfaces.
 * The connected fixture pair is {@code spring.bean:orderService -> db.table:orders}
 * (path {@code [orderService, OrderServiceImpl, orders]}).
 */
class TracePathBudgetContractTest {
    @TempDir
    Path projectRoot;

    private static final String FROM = "spring.bean:orderService";
    private static final String TO = "db.table:orders";
    private static final String IMPL = "java.class:com.example.orders.OrderServiceImpl";
    private static final String BUDGET = "trace.search_budget_exhausted";
    private static final String NO_PATH = "retrieval.no_path_found";

    // T009 — found under the default budget, and the service stays usable afterwards (transport survival).
    @Test
    void tracePathFindsConnectedPairUnderDefaultBudgetAndLeavesServiceUsable() {
        RetrievalService service = indexedService();

        RetrievalService.TracePathResult found = service.tracePath(FROM, TO);
        assertThat(found.freshness()).isEqualTo("FRESH");
        assertThat(found.paths()).containsExactly(List.of(FROM, IMPL, TO));
        assertThat(found.diagnostics()).doesNotContain(BUDGET, NO_PATH);

        // Survival: a second trace and a status read on the SAME service still succeed (no hang/closed state).
        RetrievalService.TracePathResult again = service.tracePath(FROM, TO);
        assertThat(again.paths()).containsExactly(List.of(FROM, IMPL, TO));
        assertThat(service.status().freshness()).isEqualTo("FRESH");
    }

    // T011 + T012 — budget exhaustion emits the distinct code, byte-identically across CLI and MCP.
    @Test
    void budgetExhaustedTraceEmitsDistinctDiagnosticIdenticallyAcrossCliAndMcp() {
        RetrievalService service = indexedService().withTraceNodeBudget(1);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        RetrievalService.TracePathResult cliTrace = cli.trace(FROM, TO);
        RetrievalService.TracePathResult mcpTrace = mcp.tracePath(FROM, TO);

        assertThat(cliTrace.paths()).isEmpty();
        assertThat(cliTrace.diagnostics()).contains(BUDGET).doesNotContain(NO_PATH);
        // MCP/CLI parity: same paths, hops, and diagnostics through the one shared service.
        assertThat(cliTrace.paths()).containsExactlyElementsOf(mcpTrace.paths());
        assertThat(cliTrace.hops()).containsExactlyElementsOf(mcpTrace.hops());
        assertThat(cliTrace.diagnostics()).containsExactlyElementsOf(mcpTrace.diagnostics());

        // Survival after a capped trace: the next call on the same service still returns a bounded envelope.
        assertThat(service.tracePath(FROM, TO).diagnostics()).contains(BUDGET);
    }

    // T011 — a genuine no-path keeps the existing code and never co-occurs with the budget code.
    @Test
    void genuineNoPathEmitsNoPathFoundAndNeverTheBudgetCode() {
        RetrievalService service = indexedService();

        RetrievalService.TracePathResult result = service.tracePath(FROM, "db.table:NONEXISTENT");

        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics()).contains(NO_PATH).doesNotContain(BUDGET);
    }

    @Test
    void traceDoesNotInferAbsenceOrBudgetExhaustionFromAConflictingGeneration() throws IOException {
        indexedService();
        mutateGraphGenerationToForcedDrift(projectRoot);
        RetrievalService drifted = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot)
                .withTraceNodeBudget(1);
        drifted.loadStoredIndex(projectRoot);

        var failure = org.junit.jupiter.api.Assertions.assertThrows(
                io.effective.retrieval.core.runtime.index.IndexAttemptFailure.class,
                () -> drifted.tracePath(FROM, TO));
        assertThat(failure.diagnostic().code()).isEqualTo("index.publication_incomplete");
    }

    private static void mutateGraphGenerationToForcedDrift(Path projectRoot) throws IOException {
        Path snapshot = IndexingCoordinator.graphSnapshotPath(projectRoot);
        // Feature 138: the snapshot is gzip-framed on disk — decompress, rewrite the graphGenerationId,
        // and recompress so the production loader (gzip auto-detect) still reads it.
        String content;
        try (java.util.zip.GZIPInputStream gz =
                new java.util.zip.GZIPInputStream(Files.newInputStream(snapshot))) {
            content = new String(gz.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String mutated = content.replaceFirst(
                "\"graphGenerationId\"\\s*:\\s*\"[^\"]+\"",
                "\"graphGenerationId\":\"forced-drift\"");
        if (mutated.equals(content)) {
            throw new IllegalStateException("Could not mutate graphGenerationId in snapshot at " + snapshot);
        }
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(
                Files.newOutputStream(snapshot, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))) {
            gz.write(mutated.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private RetrievalService indexedService() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        RetrievalStatus indexed = service.indexProject(projectRoot);
        assertThat(indexed.freshness()).isEqualTo("FRESH");
        return service;
    }

    private RetrievalPlugin plugin() {
        List<Artifact> artifacts = List.of(
                artifact(IMPL, "java.class", "OrderServiceImpl", "com.example.orders.OrderServiceImpl"),
                artifact(FROM, "spring.bean", "orderService", "com.example.orders.OrderServiceImpl"),
                artifact(TO, "db.table", "ORDERS", "ORDERS"));
        List<Link> links = List.of(
                link(FROM, IMPL, "configured_as"),
                link(IMPL, TO, "reads"));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("trace-budget-fixture", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> links);
            }
        };
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName) {
        Evidence evidence = new Evidence("trace-budget-test", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " order service table", evidence.sourcePath() + ":L1-L2",
                Map.of(), "trace-budget-test", "fixture-generation", List.of(evidence));
    }

    private Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("trace-budget-test", "src/link.xml", 1, 1, type,
                "fixture", Confidence.EXACT);
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                type, Map.of(), "trace-budget-test", "fixture-generation", List.of(evidence));
    }
}
