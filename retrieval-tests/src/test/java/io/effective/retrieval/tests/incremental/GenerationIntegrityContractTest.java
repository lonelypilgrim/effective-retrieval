package io.effective.retrieval.tests.incremental;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationIntegrityContractTest {
    private static final String SOURCE = "src/Alpha.java";
    private static final String PRODUCER = "fixture";
    private static final String INCOMPLETE = "index.publication_incomplete";

    @TempDir Path root;
    private final java.util.concurrent.atomic.AtomicBoolean failExtraction = new java.util.concurrent.atomic.AtomicBoolean();

    @Test
    void cliAndMcpInspectRejectGraphDriftOnTheSameWorkspace() throws Exception {
        var factory = fixture();
        var cli = RetrievalCliFacade.withRuntimeFactory(factory);
        var mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        var initial = cli.index(root);
        assertThat(initial.freshness()).isEqualTo("FRESH");
        Path snapshot = IndexingCoordinator.graphSnapshotPath(root);
        byte[] priorGraph = Files.readAllBytes(snapshot);
        edit("differentBody");
        assertThat(cli.index(root).artifactGenerationId()).isNotEqualTo(initial.artifactGenerationId());
        assertThat(mcp.switchProject(root).freshness()).isEqualTo("FRESH");
        Files.write(snapshot, priorGraph);

        var out = new ByteArrayOutputStream();
        JavaRetrievalCli.execute(new String[]{"index", "status", "--format", "json"},
                cli, new PrintStream(out), new PrintStream(new ByteArrayOutputStream()));
        var status = new ObjectMapper().readTree(out.toByteArray());
        assertThat(status.path("freshness").asText()).isNotEqualTo("FRESH");
        assertThat(status.path("diagnostics")).anySatisfy(node ->
                assertThat(node.path("code").asText()).isEqualTo(INCOMPLETE));
        assertThat(mcp.indexStatus(root).diagnostics()).anySatisfy(d -> assertThat(d.code()).isEqualTo(INCOMPLETE));
        assertThat(mcp.indexStatus().freshness()).isNotEqualTo("FRESH");
    }

    @Test
    void cliRefusalInvalidatesBothMcpTtlPathsAndOrdinaryRetryPublishesEdit() throws Exception {
        var factory = fixture();
        var cli = RetrievalCliFacade.withRuntimeFactory(factory);
        var mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        assertThat(mcp.indexProject(root, false, 0).state()).isIn("RUNNING", "SUCCEEDED");
        var initial = awaitTerminal(mcp);
        assertThat(initial.state()).isEqualTo("SUCCEEDED");
        edit("recoveredBody");
        failExtraction.set(true);
        var refused = cli.index(root);
        assertThat(refused.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("index.artifact_extraction_refused"));
        assertThat(mcp.indexStatus(root).artifactGenerationId()).isEqualTo(initial.artifactGenerationId());
        assertThat(mcp.indexProject(root, false, -1).state()).isNotEqualTo("REUSED");
        failExtraction.set(false);

        assertThat(mcp.indexProject(root, false, 3600).state()).isNotEqualTo("REUSED");
        var recovered = awaitTerminal(mcp);
        assertThat(recovered.state()).isEqualTo("SUCCEEDED");
        assertThat(recovered.artifactGenerationId()).isNotEqualTo(initial.artifactGenerationId());
        var snapshotSearch = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        try {
            snapshotSearch.load(IndexingCoordinator.workspacePath(root));
            assertThat(snapshotSearch.getById("java.class:Alpha").orElseThrow().summary())
                    .contains("recoveredBody");
        } finally {
            snapshotSearch.close();
        }
    }

    @Test
    void failedAsyncRefreshCannotBecomeSuccessfulWithThePriorGeneration() throws Exception {
        var factory = fixture();
        var cli = RetrievalCliFacade.withRuntimeFactory(factory);
        var mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        cli.index(root);
        mcp.indexProject(root, false, 0);
        var initial = awaitTerminal(mcp);
        assertThat(initial.state()).isEqualTo("SUCCEEDED");
        edit("rejectedBody");
        failExtraction.set(true);
        mcp.indexProject(root, true, 0);

        var terminal = awaitTerminal(mcp);
        assertThat(terminal.state()).isEqualTo("FAILED");
        assertThat(terminal.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("index.artifact_extraction_refused"));
        assertThat(cli.status().artifactGenerationId()).isEqualTo(initial.artifactGenerationId());
        var bound = mcp.indexStatus();
        assertThat(bound.state()).isEqualTo("FAILED");
        assertThat(bound.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo("index.artifact_extraction_refused"));

        failExtraction.set(false);
        var cliRepair = cli.index(root);
        assertThat(cliRepair.freshness()).isEqualTo("FRESH");
        assertThat(cliRepair.artifactGenerationId()).isNotEqualTo(initial.artifactGenerationId());
        for (var status : List.of(mcp.indexStatus(root), mcp.indexStatus())) {
            assertThat(status.state()).isEqualTo("FAILED"); // outcome of the earlier job
            assertThat(status.freshness()).isEqualTo("FRESH"); // serving verdict for the newer CLI generation
            assertThat(status.artifactGenerationId()).isEqualTo(cliRepair.artifactGenerationId());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void getEnvelopeCannotCombineEarlierStatusWithLaterArtifact(boolean mcp) throws Exception {
        var factory = fixture();
        var writer = factory.create(root);
        var first = writer.indexProject(root);
        var arm = new java.util.concurrent.atomic.AtomicBoolean();
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        var reader = new io.effective.retrieval.core.runtime.service.RetrievalService(null, search,
                new io.effective.retrieval.graph.snapshot.GraphTraversalService(),
                new io.effective.retrieval.graph.snapshot.GraphSnapshotStore(),
                new io.effective.retrieval.core.runtime.index.IndexingManifestStore(), root) {
            @Override
            public io.effective.retrieval.core.api.model.RetrievalStatus status() {
                var prior = super.status();
                if (arm.getAndSet(false)) {
                    assertThat(prior.artifactGenerationId()).isEqualTo(first.artifactGenerationId());
                    assertThat(writer.indexProject(root).artifactGenerationId())
                            .isNotEqualTo(first.artifactGenerationId());
                }
                return prior;
            }
        };
        try {
            assertThat(reader.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
            edit("newGenerationBody");
            arm.set(true);
            try {
                var packet = mcp ? new McpRetrievalFacade(reader).getArtifact("java.class:Alpha")
                        : new RetrievalCliFacade(reader).get("java.class:Alpha");
                assertThat(packet.generation().artifactGenerationId()).isEqualTo(first.artifactGenerationId());
                assertThat(packet.result().summary()).contains("newGenerationBody");
                throw new AssertionError("returned later facts labeled with the earlier generation");
            } catch (io.effective.retrieval.core.runtime.index.IndexAttemptFailure failure) {
                assertThat(failure.diagnostic().details()).containsEntry("reason", "generation_changed");
            }
        } finally {
            reader.release();
            writer.release();
        }
    }

    private io.effective.retrieval.core.api.model.RetrievalStatus awaitTerminal(McpRetrievalFacade mcp)
            throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        var status = mcp.indexStatus(root);
        while (List.of("RUNNING", "ACCEPTED").contains(status.state()) && System.nanoTime() < deadline) {
            Thread.sleep(20);
            status = mcp.indexStatus(root);
        }
        assertThat(status.state()).isNotIn("RUNNING", "ACCEPTED");
        return status;
    }

    private RetrievalRuntimeFactory fixture() throws IOException {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project><artifactId>fixture</artifactId></project>");
        edit("originalBody");
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PRODUCER, "1", List.of(), List.of(), List.of("java.class"),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((project, context) -> {
                    if (!context.accepts(SOURCE)) {
                        return List.of();
                    }
                    if (failExtraction.get()) {
                        throw new IllegalStateException("controlled extractor failure");
                    }
                    try {
                        String body = Files.readString(project.resolve(SOURCE));
                        return List.of(new Artifact("java.class:Alpha", "java.class", "app", "Alpha", "app.Alpha",
                                body, body, SOURCE + ":L1-L1", Map.of(), PRODUCER, "fixture",
                                List.of(new Evidence(PRODUCER, SOURCE, 1, 1, "Alpha", "fixture", Confidence.EXACT))));
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
            }
        };
        return RetrievalRuntimeFactory.withPlugins(List.of(plugin));
    }

    private void edit(String field) throws IOException {
        Files.writeString(root.resolve(SOURCE), "class Alpha { int " + field + "; }");
    }
}
