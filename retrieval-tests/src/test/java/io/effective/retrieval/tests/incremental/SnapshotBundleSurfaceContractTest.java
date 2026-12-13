package io.effective.retrieval.tests.incremental;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

class SnapshotBundleSurfaceContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE_FILE = "src/Alpha.java";
    private static final String PRODUCER = "snapshot-surface-fixture";
    private static final String ALPHA = "java.class:Alpha";
    private static final String BETA = "java.class:Beta";
    private static final String LINK = "fixture:alpha:beta";
    private static final String UNSAFE = "snapshot.unsafe_entry";
    private static final String LIMIT = "snapshot.bundle_limit_exceeded";

    @TempDir Path temporary;
    private final AtomicInteger extractions = new AtomicInteger();
    private final AtomicBoolean degrade = new AtomicBoolean();
    private final RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void snapshotAndBootstrapShareVerifiedOutcomes(boolean mcp) throws Exception {
        var exported = exportFixture(false, mcp);
        Path target = project("target", "localTarget");
        Path workspace = IndexingCoordinator.workspacePath(target);
        Path alias = appended(exported.bundle(), temporary.resolve("alias.bundle"), "./index-manifest.json", true);

        try (var bound = new BoundService(target)) {
            String prior = bound.service.indexProject(target).artifactGenerationId();
            int before = extractions.get();
            var exactPrior = inventory(workspace);
            Wire rejected = bound.snapshot(mcp, "import", alias);
            var afterAlias = inventory(workspace);
            Wire accepted = bound.snapshot(mcp, "import", exported.bundle());
            assertSnapshotEnvelope(accepted.body(), mcp, "import", exported.bundle(), "FRESH", exported.generation());
            assertThat(accepted.exit()).isZero();
            assertThat(codes(accepted.body())).contains("snapshot.imported");
            assertThat(extractions.get()).isEqualTo(before);
            assertFacts(target, exported.generation(), "incomingFact");

            assertSoftly(check -> {
                check.assertThat(rejected.exit()).isEqualTo(mcp ? 0 : 1);
                check.assertThat(rejected.body().path("ok").asBoolean()).as("wire: %s", rejected.body()).isFalse();
                check.assertThat(rejected.body().path("freshness").asText()).isEqualTo("FAILED");
                check.assertThat(codes(rejected.body())).containsExactly(UNSAFE);
                check.assertThat(rejected.body().path("generationId").asText(null)).isIn(null, prior);
                check.assertThat(afterAlias).isEqualTo(exactPrior);
            });
        }
    }

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void invalidDefaultBundleFallsBackToLocalExtractionAndInspectionDoesNotBootstrap(boolean mcp)
            throws Exception {
        var exported = exportFixture(false, false);
        Path target = project("bootstrap-target", "localBootstrap");
        Path defaultBundle = target.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(defaultBundle.getParent());
        appended(exported.bundle(), defaultBundle, "./index-manifest.json", true);
        Path workspace = IndexingCoordinator.workspacePath(target);
        int before = extractions.get();

        JsonNode status;
        if (mcp) {
            var facade = McpRetrievalFacade.withRuntimeFactory(factory);
            var gateway = gateway(facade);
            assertThat(mcpCall(gateway, "manage_project_index", Map.of(
                    "action", "inspect", "projectRoot", target.toString())).path("freshness").asText())
                    .isEqualTo("NOT_INDEXED");
            assertThat(workspace).doesNotExist();
            assertThat(extractions.get()).isEqualTo(before);
            mcpCall(gateway, "manage_project_index", Map.of("action", "reindex",
                    "projectRoot", target.toString(), "freshnessTtlSeconds", 0));
            status = awaitMcp(gateway, target);
        } else {
            try (var bound = new BoundService(target)) {
                assertThat(cliCall(bound.cli, "index", "status", "--format", "json").body()
                        .path("freshness").asText()).isEqualTo("NOT_INDEXED");
                assertThat(workspace).doesNotExist();
                assertThat(extractions.get()).isEqualTo(before);
                status = cliCall(bound.cli, "index", target.toString(), "--format", "json").body();
            }
        }
        String actual = GenerationPublication.inspect(target).generation();
        assertSoftly(check -> {
            check.assertThat(extractions.get()).as("invalid default must reach local extraction, status %s", status)
                    .isEqualTo(before + 1);
            check.assertThat(actual).isNotEqualTo(exported.generation());
        });
        assertFacts(target, actual, "localBootstrap");
    }

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void unreadableDefaultBundleStillLetsTheOwnedWriterIndexLocalSources(boolean mcp) throws Exception {
        Path target = project("unreadable-bootstrap", "localBootstrap");
        Path bundle = target.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        Files.createDirectories(bundle);
        Files.writeString(bundle.resolve("sentinel"), "this path is a directory");
        int before = extractions.get();

        reindexThroughSurface(target, mcp, false);

        assertThat(extractions.get()).isEqualTo(before + 1);
        String generation = GenerationPublication.inspect(target).generation();
        assertFacts(target, generation, "localBootstrap");
        assertThat(bundle.resolve("sentinel")).hasContent("this path is a directory");
    }

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void validBootstrapBorrowsTheOperatorWriterAndForceBypassesTheBundle(boolean mcp) throws Exception {
        var exported = exportFixture(false, false);
        Path target = project("valid-bootstrap", "localBootstrap");
        Path forcedTarget = project("forced-bootstrap", "forcedLocal");
        for (Path root : List.of(target, forcedTarget)) {
            Path defaultBundle = root.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
            Files.createDirectories(defaultBundle.getParent());
            Files.copy(exported.bundle(), defaultBundle);
        }

        int before = extractions.get();
        reindexThroughSurface(target, mcp, false);
        assertThat(extractions.get()).isEqualTo(before);
        assertThat(GenerationPublication.inspect(target).generation()).isEqualTo(exported.generation());
        assertFacts(target, exported.generation(), "incomingFact");

        reindexThroughSurface(forcedTarget, mcp, true);
        String generation = GenerationPublication.inspect(forcedTarget).generation();
        assertThat(extractions.get()).isEqualTo(before + 1);
        assertThat(generation).isNotEqualTo(exported.generation());
        assertFacts(forcedTarget, generation, "forcedLocal");
    }

    private void reindexThroughSurface(Path root, boolean mcp, boolean force) throws Exception {
        if (mcp) {
            var gateway = gateway(McpRetrievalFacade.withRuntimeFactory(factory));
            mcpCall(gateway, "manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString(),
                    "freshnessTtlSeconds", 0, "force", force));
            assertThat(awaitMcp(gateway, root).path("freshness").asText()).isEqualTo("FRESH");
            return;
        }
        try (var bound = new BoundService(root)) {
            var args = new ArrayList<>(List.of("index", root.toString(), "--format", "json"));
            if (force) {
                args.add("--force");
            }
            var wire = cliCall(bound.cli, args.toArray(String[]::new));
            assertThat(wire.exit()).isZero();
            assertThat(wire.body().path("freshness").asText()).isEqualTo("FRESH");
        }
    }

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void validDegradedBundleKeepsPartialAndReportsProfileAdvisory(boolean mcp) throws Exception {
        var exported = exportFixture(true, mcp);
        Path target = project("degraded-target", "localTarget");

        try (var bound = new BoundService(target)) {
            assertThat(bound.service.indexProject(target).freshness()).isEqualTo("FRESH");
            int before = extractions.get();
            Wire imported;
            if (mcp) {
                imported = bound.snapshot(true, "import", exported.bundle());
            } else {
                // Feature 533 (FR-001/FR-002): a degraded import exits 3 with one stderr line; --degraded-ok accepts it.
                String cause = "imported index is PARTIAL (index.artifact_extraction_incomplete); ";
                Wire refused = cliCallWithStderr(bound.cli, cause + "exit 3 — pass --degraded-ok to accept",
                        bound.snapshotArgs("import", exported.bundle()));
                assertThat(refused.exit()).isEqualTo(3);
                assertThat(refused.body().path("ok").asBoolean()).as("ok mirrors the exit code").isFalse();
                imported = cliCallWithStderr(bound.cli, cause + "accepted by --degraded-ok",
                        bound.snapshotArgs("import", exported.bundle(), "--degraded-ok"));
            }
            assertSnapshotEnvelope(imported.body(), mcp, "import", exported.bundle(), "PARTIAL", exported.generation());
            assertThat(imported.exit()).isZero();
            assertThat(codes(imported.body())).contains("snapshot.imported", "snapshot.profile_changed",
                    "index.artifact_extraction_incomplete");
            assertThat(extractions.get()).isEqualTo(before);
            assertFacts(target, exported.generation(), "incomingFact");
        }
    }

    @Test
    void limitRefusalUsesCurrentCliAndMcpEnvelopes() throws Exception {
        var exported = exportFixture(false, false);
        String name = "synthetic-private-name/".repeat(47) + "write.lock";
        Path overLimit = appended(exported.bundle(), temporary.resolve("over-limit.bundle"), name, false);
        Path target = project("limit-target", "localTarget");

        try (var bound = new BoundService(target)) {
            var cli = bound.snapshot(false, "import", overLimit);
            var mcp = bound.snapshot(true, "import", overLimit);
            assertSoftly(check -> {
                check.assertThat(cli.exit()).isEqualTo(1);
                for (var wire : List.of(cli, mcp)) {
                    check.assertThat(wire.body().path("ok").asBoolean()).isFalse();
                    check.assertThat(codes(wire.body())).containsExactly(LIMIT);
                }
            });
            assertSnapshotEnvelope(cli.body(), false, "import", overLimit, "FAILED", null);
            assertSnapshotEnvelope(mcp.body(), true, "import", overLimit, "FAILED", null);
            for (var wire : List.of(cli, mcp)) {
                var diagnostic = wire.body().path("diagnostics").get(0);
                assertThat(fieldNames(diagnostic)).containsExactlyInAnyOrder("code", "severity", "message");
                assertThat(diagnostic.path("severity").asText()).isEqualTo("ERROR");
                String message = diagnostic.path("message").asText();
                assertThat(message).containsIgnoringCase("name").contains("1024")
                        .doesNotContain("synthetic-private-name").hasSizeLessThanOrEqualTo(512);
            }
            assertThat(IndexingCoordinator.manifestPath(target)).doesNotExist();
        }
    }

    @ParameterizedTest(name = "MCP = {0}")
    @ValueSource(booleans = {false, true})
    void snapshotWriterOpenFailureKeepsTheNormalDiagnosticEnvelope(boolean mcp) throws Exception {
        var exported = exportFixture(false, false);
        Path target = project("lock-open-failure", "priorFact");
        Path output = Files.writeString(temporary.resolve("previous.bundle"), "previous destination");
        try (var bound = new BoundService(target)) {
            bound.service.indexProject(target);
            Path workspace = IndexingCoordinator.workspacePath(target);
            Path lock = workspace.resolve("index-writer.lock");
            Files.delete(lock);
            Files.createDirectory(lock);
            Files.writeString(lock.resolve("sentinel"), "keep");
            var before = inventory(workspace);

            for (String operation : List.of("import", "export")) {
                Path bundle = operation.equals("import") ? exported.bundle() : output;
                var wire = bound.snapshot(mcp, operation, bundle);
                assertThat(wire.exit()).isEqualTo(mcp ? 0 : 1);
                assertSnapshotEnvelope(wire.body(), mcp, operation, bundle, "FAILED", null);
                assertThat(codes(wire.body())).containsExactly("snapshot." + operation + "_error");
                assertThat(wire.body().path("diagnostics").get(0).path("message").asText())
                        .doesNotContain(workspace.toString());
            }
            assertThat(inventory(workspace)).isEqualTo(before);
            assertThat(output).hasContent("previous destination");
        }
    }

    @Test
    void mcpInspectionDoesNotTakeOwnershipOrRepairADeadJobDuringPendingPublication() throws Exception {
        Path root = project("pending", "priorFact");
        try (var bound = new BoundService(root)) {
            String prior = bound.service.indexProject(root).artifactGenerationId();
            var warm = McpRetrievalFacade.withRuntimeFactory(factory);
            assertThat(warm.switchProject(root).artifactGenerationId()).isEqualTo(prior);

            Path workspace = IndexingCoordinator.workspacePath(root);
            Path receipt = workspace.resolve("index-publication.json");
            var pending = (ObjectNode) JSON.readTree(receipt.toFile());
            pending.put("phase", "PENDING").put("attemptId", UUID.randomUUID().toString())
                    .put("targetGenerationId", "unverified-import").put("priorGenerationId", prior)
                    .putNull("cacheBytes").putNull("graphBytes").putNull("servingEpoch");
            JSON.writeValue(receipt.toFile(), pending);
            Files.createDirectory(workspace.resolve("snapshot-import"));
            Instant started = Instant.parse("2026-01-01T00:00:00Z");
            new AsyncIndexJobStore().save(root, new AsyncIndexJobState("index-job-" + UUID.randomUUID(),
                    root.toString(), AsyncIndexState.RUNNING, started, started, null,
                    prior, prior, null, 0, List.of(), null, "old-epoch"));
            Path lock = workspace.resolve("index-writer.lock");
            Files.deleteIfExists(lock);
            var before = inventory(workspace);

            var cold = gateway(McpRetrievalFacade.withRuntimeFactory(factory));
            var explicit = mcpCall(cold, "manage_project_index", Map.of("action", "inspect",
                    "projectRoot", root.toString(), "verbose", true));
            var implicit = mcpCall(gateway(warm), "manage_project_index", Map.of("action", "inspect", "verbose", true));

            assertSoftly(check -> {
                for (var response : List.of(explicit, implicit)) {
                    check.assertThat(response.path("artifactGenerationId").asText(null)).isNull();
                    check.assertThat(response.path("graphGenerationId").asText(null)).isNull();
                    check.assertThat(codes(response)).contains("index.publication_incomplete");
                }
                check.assertThat(lock).doesNotExist();
                check.assertThat(inventoryUnchecked(workspace)).isEqualTo(before);
            });
        }
    }

    private Exported exportFixture(boolean degraded, boolean mcp) throws Exception {
        Path root = project("source", "incomingFact");
        Path bundle = temporary.resolve("canonical.bundle");
        degrade.set(degraded);
        try (var bound = new BoundService(root)) {
            var indexed = bound.service.indexProject(root);
            var freshness = degraded ? "PARTIAL" : "FRESH";
            assertThat(indexed.freshness()).isEqualTo(freshness);
            Wire exported = bound.snapshot(mcp, "export", bundle);
            assertThat(exported.exit()).isZero();
            assertSnapshotEnvelope(exported.body(), mcp, "export", bundle, freshness, indexed.artifactGenerationId());
            return new Exported(bundle, indexed.artifactGenerationId());
        } finally {
            degrade.set(false);
        }
    }

    private Path project(String name, String marker) throws IOException {
        Path root = temporary.resolve(name);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project><artifactId>snapshot-fixture</artifactId></project>");
        Files.writeString(root.resolve(SOURCE_FILE), "class Alpha { int " + marker + "; }");
        return root;
    }

    private RetrievalPlugin plugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PRODUCER, "1", List.of(), List.of(), List.of("java.class"),
                        List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> {
                    extractions.incrementAndGet();
                    String body;
                    try {
                        body = Files.readString(root.resolve(SOURCE_FILE));
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                    return List.of(artifact(ALPHA, "Alpha", body), artifact(BETA, "Beta", "Beta"));
                }, (root, context) -> {
                    if (degrade.get()) {
                        throw new IllegalStateException("controlled incomplete extraction");
                    }
                    return List.of();
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> List.of(new Link(LINK, ALPHA, BETA, "calls", Confidence.EXACT,
                        "fixture", Map.of(), PRODUCER, "fixture", List.of(evidence()))));
            }
        };
    }

    private static Artifact artifact(String id, String name, String body) {
        return new Artifact(id, "java.class", "app", name, "app." + name, body, body,
                SOURCE_FILE + ":L1-L1", Map.of(), PRODUCER, "fixture", List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence(PRODUCER, SOURCE_FILE, 1, 1, "Alpha calls Beta", "fixture", Confidence.EXACT);
    }

    private static void assertFacts(Path root, String generation, String marker) throws Exception {
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        assertThat(graph.graphGenerationId()).isEqualTo(generation);
        assertThat(graph.artifactGenerationId()).isEqualTo(generation);
        assertThat(graph.artifacts()).extracting(Artifact::id).containsExactlyInAnyOrder(ALPHA, BETA);
        assertThat(graph.linksFrom(ALPHA)).singleElement().satisfies(link -> {
            assertThat(link.id()).isEqualTo(LINK);
            assertThat(link.evidence()).containsExactly(evidence());
        });
        var search = new LuceneArtifactSearch();
        try {
            search.load(IndexingCoordinator.workspacePath(root));
            assertThat(search.currentGenerationId()).contains(generation);
            assertThat(search.getById(ALPHA)).hasValueSatisfying(artifact -> {
                assertThat(artifact.summary()).isEqualTo("class Alpha { int " + marker + "; }");
                assertThat(artifact.evidence()).containsExactly(new Evidence(PRODUCER, SOURCE_FILE, 1, 1,
                        "Alpha", "Stored Lucene artifact lookup", Confidence.EXACT));
            });
        } finally {
            search.close();
        }
    }

    private static Path appended(Path source, Path target, String name, boolean alias) throws IOException {
        byte[] extra = new byte[0];
        try (var input = new ZipInputStream(Files.newInputStream(source));
                var output = new ZipOutputStream(Files.newOutputStream(target))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                byte[] payload = input.readAllBytes();
                output.putNextEntry(new ZipEntry(entry.getName()));
                output.write(payload);
                output.closeEntry();
                if (alias && entry.getName().equals("index-manifest.json")) {
                    extra = JSON.writeValueAsBytes(((ObjectNode) JSON.readTree(payload)).put("artifactCount", 74));
                }
            }
            output.putNextEntry(new ZipEntry(name));
            output.write(extra);
            output.closeEntry();
        }
        if (alias) {
            assertThat(extra).isNotEmpty();
        }
        return target;
    }

    private static List<String> codes(JsonNode wire) {
        var result = new ArrayList<String>();
        wire.path("diagnostics").forEach(diagnostic -> result.add(diagnostic.path("code").asText()));
        return result;
    }

    private static List<String> fieldNames(JsonNode node) {
        var result = new ArrayList<String>();
        node.fieldNames().forEachRemaining(result::add);
        return result;
    }

    private static void assertSnapshotEnvelope(JsonNode body, boolean mcp, String action, Path bundle,
            String freshness, String generation) throws IOException {
        assertThat(body.path("bundlePath").asText()).isEqualTo(bundle.toString());
        assertThat(body.path("ok").asBoolean()).isEqualTo(!"FAILED".equals(freshness));
        assertThat(body.path("freshness").asText()).isEqualTo(freshness);
        assertThat(body.path("generationId").asText(null)).isEqualTo(generation);
        boolean emptyDiagnostics = codes(body).isEmpty();
        if (mcp) {
            try (var input = SnapshotBundleSurfaceContractTest.class.getClassLoader()
                    .getResourceAsStream("mcp/tools/manage_snapshot.schema.json")) {
                var schema = JSON.readTree(input).path("outputSchema");
                var fields = fieldNames(schema.path("properties"));
                if (generation == null) {
                    fields.remove("generationId");
                }
                if (emptyDiagnostics) {
                    fields.removeAll(List.of("diagnostics", "diagnosticCodes"));
                }
                assertThat(fieldNames(body)).containsExactlyInAnyOrderElementsOf(fields);
                assertThat(schema.path("properties").path("freshness").path("enum")).anySatisfy(value ->
                        assertThat(value.asText()).isEqualTo(freshness));
            }
            var published = new ArrayList<String>();
            body.path("diagnosticCodes").forEach(code -> published.add(code.asText()));
            assertThat(published).containsExactlyElementsOf(codes(body));
        } else {
            var fields = new ArrayList<>(List.of("ok", "command", "bundlePath", "freshness",
                    "diagnosticCount"));
            if (generation != null) {
                fields.add("generationId");
            }
            if (!emptyDiagnostics) {
                fields.add("diagnostics");
            }
            // Feature 533 (FR-003): an import, the gated command, says why it is degraded; an export is not gated.
            if (action.equals("import") && List.of("PARTIAL", "INVALID").contains(freshness)) {
                fields.addAll(List.of("degraded", "degradedCauses"));
                assertThat(body.path("degradedCauses")).isNotEmpty();
            }
            assertThat(fieldNames(body)).containsExactlyInAnyOrderElementsOf(fields);
            assertThat(body.path("command").asText()).isEqualTo("snapshot " + action);
            assertThat(body.path("diagnosticCount").intValue()).isEqualTo(codes(body).size());
        }
    }

    private static Wire cliCall(RetrievalCliFacade facade, String... args) throws IOException {
        return cliCallWithStderr(facade, null, args);
    }

    /** {@code stderrLine} is the one line the call must print to stderr, or null for none. */
    private static Wire cliCallWithStderr(RetrievalCliFacade facade, String stderrLine, String... args)
            throws IOException {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade, new PrintStream(stdout), new PrintStream(stderr));
        assertThat(stderr.toString(StandardCharsets.UTF_8).lines().toList())
                .isEqualTo(stderrLine == null ? List.of() : List.of(stderrLine));
        return new Wire(exit, JSON.readTree(stdout.toByteArray()));
    }

    private static McpToolGateway gateway(McpRetrievalFacade facade) throws Exception {
        var method = McpServerMain.class.getDeclaredMethod("gateway", McpRetrievalFacade.class);
        method.setAccessible(true);
        return (McpToolGateway) method.invoke(null, facade);
    }

    private static JsonNode mcpCall(McpToolGateway gateway, String tool, Map<String, ?> args) throws IOException {
        byte[] message = JSON.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", "request",
                "method", "tools/call", "params", Map.of("name", tool, "arguments", args)));
        var frame = new ByteArrayOutputStream();
        frame.write(("Content-Length: " + message.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        frame.write(message);
        var stdout = new ByteArrayOutputStream();
        int exit = McpServerMain.serve(new ByteArrayInputStream(frame.toByteArray()), stdout,
                new PrintStream(new ByteArrayOutputStream()), gateway);
        assertThat(exit).isZero();
        byte[] bytes = stdout.toByteArray();
        int headerEnd = new String(bytes, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n") + 4;
        var envelope = JSON.readTree(bytes, headerEnd, bytes.length - headerEnd);
        assertThat(envelope.path("error").isMissingNode()).as("RPC reply: %s", envelope).isTrue();
        return JSON.readTree(envelope.path("result").path("content").path(0).path("text").asText());
    }

    private static JsonNode awaitMcp(McpToolGateway gateway, Path root) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            var status = mcpCall(gateway, "manage_project_index", Map.of("action", "inspect",
                    "projectRoot", root.toString()));
            String state = status.path("state").asText();
            if (state.equals("SUCCEEDED") || state.equals("FAILED") && status.hasNonNull("jobId")) {
                return status;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("MCP indexing did not reach a terminal state within 10 seconds");
    }

    private static Map<String, String> inventory(Path workspace) throws Exception {
        var result = new TreeMap<String, String>();
        if (Files.exists(workspace)) {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var files = Files.walk(workspace)) {
                for (Path path : files.toList()) {
                    result.put(workspace.relativize(path).toString(), Files.isDirectory(path) ? "<directory>"
                            : HexFormat.of().formatHex(digest.digest(Files.readAllBytes(path))));
                }
            }
        }
        return result;
    }

    private static Map<String, String> inventoryUnchecked(Path workspace) {
        try {
            return inventory(workspace);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private final class BoundService implements AutoCloseable {
        private final Path root;
        private final RetrievalService service;
        private final RetrievalCliFacade cli;

        private BoundService(Path root) {
            this.root = root;
            this.service = factory.create(root);
            this.cli = new RetrievalCliFacade(service);
        }

        Wire snapshot(boolean mcp, String action, Path bundle) throws Exception {
            if (mcp) {
                var args = action.equals("import")
                        ? Map.of("action", action, "snapshotPath", bundle.toString(), "overwrite", true)
                        : Map.of("action", action, "snapshotPath", bundle.toString());
                return new Wire(0, mcpCall(gateway(new McpRetrievalFacade(service)), "manage_snapshot", args));
            }
            return cliCall(cli, snapshotArgs(action, bundle));
        }

        String[] snapshotArgs(String action, Path bundle, String... cliFlags) {
            boolean importing = action.equals("import");
            var args = new ArrayList<>(List.of("snapshot", action, "--project-root", root.toString(),
                    importing ? "--in" : "--out", bundle.toString(), "--format", "json"));
            if (importing) {
                args.add("--overwrite");
            }
            args.addAll(List.of(cliFlags));
            return args.toArray(String[]::new);
        }

        @Override public void close() {
            service.release();
        }
    }

    private record Wire(int exit, JsonNode body) {}
    private record Exported(Path bundle, String generation) {}
}
