package contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.mcp.tools.ExportSnapshotTool;
import io.effective.retrieval.mcp.tools.GetCodeFragmentTool;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.ImportSnapshotTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 083 (T019 / FR-011, SC-001): for EACH of the four v1 tools the MCP and CLI surfaces emit equal
 * {@link PageInfo} and equal concise/full field sets for equivalent requests (they share ONE service).
 * Also: an invalid projection VALUE is rejected with the SAME stable error on both surfaces (FR-010).
 */
class BoundedResponseSurfaceParityTest {
    @TempDir
    Path projectRoot;

    // ---------- search_artifacts ----------

    @Test
    void searchPageInfoAndPayloadAreEqualAcrossMcpAndCliForFullAndConcise() {
        RetrievalService service = searchService(25);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        for (DetailLevel projection : DetailLevel.values()) {
            RetrievalControls controls = new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true,
                    Set.of(), Set.of(), projection);
            AgentNavigationResponse<RankedResult> cliResp =
                    cli.searchForAgent("Order", null, null, controls);
            AgentNavigationResponse<RankedResult> mcpResp =
                    mcp.searchArtifactsForAgent("Order", null, null, controls);

            assertThat(mcpResp.pageInfo()).isEqualTo(cliResp.pageInfo());
            // the ONE shared payload builder produces byte-identical field sets on both surfaces.
            assertThat(SearchArtifactsTool.toPayload(mcpResp, projection))
                    .isEqualTo(SearchArtifactsTool.toPayload(cliResp, projection));
        }
    }

    // ---------- impact ----------

    @Test
    void impactPageInfoIsEqualAcrossMcpAndCli() {
        RetrievalService service = impactService(7);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        RetrievalControls controls = new RetrievalControls(0.25, 3, 32768, 8, 8, 200, true, Set.of(), Set.of());

        ImpactResult cliImpact = cli.impact(new ImpactQuery("db.table:orders", controls, null));
        ImpactResult mcpImpact = mcp.impact(new ImpactQuery("db.table:orders", controls, null));

        assertThat(mcpImpact.pageInfo()).isEqualTo(cliImpact.pageInfo());
        assertThat(mcpImpact).isEqualTo(cliImpact);
    }

    // ---------- get_test_coverage ----------

    @Test
    void coveragePageInfoAndPayloadAreEqualAcrossMcpAndCli() {
        RetrievalService service = coverageService();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        String subject = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";

        TestCoverageView cliView = cli.getTestCoverage(subject);
        TestCoverageView mcpView = mcp.getTestCoverage(subject);

        assertThat(mcpView.pageInfo()).isEqualTo(cliView.pageInfo());
        assertThat(GetTestCoverageTool.toPayload(mcpView)).isEqualTo(GetTestCoverageTool.toPayload(cliView));
    }

    // ---------- search_source ----------

    @Test
    void sourceSearchPageInfoAndPayloadAreEqualAcrossMcpAndCli() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        write("src/B.java", "class B { void widget() {} }");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult cliResult = service.search(projectRoot, new SourceSearchRequest("widget"));
        Map<String, Object> mcpPayload = new SearchSourceTool(service)
                .handle(Map.of("query", "widget", "projectRoot", projectRoot.toString()));

        assertThat(SearchSourceTool.toPayload(cliResult)).isEqualTo(mcpPayload);
        assertThat(mcpPayload.get("pageInfo")).isNotNull();
    }

    // ---------- export_snapshot / import_snapshot (Feature 094, D-3) ----------

    @Test
    void exportSnapshotMcpToolMaxResponseSizeIs262144() {
        McpRetrievalFacade mcp = new McpRetrievalFacade(new RetrievalService());
        ExportSnapshotTool tool = new ExportSnapshotTool(mcp);
        assertThat(tool.descriptor().maxResponseSize())
                .as("export_snapshot maxResponseSize must be 262144 (D-3)")
                .isEqualTo(262_144);
    }

    @Test
    void importSnapshotMcpToolMaxResponseSizeIs262144() {
        McpRetrievalFacade mcp = new McpRetrievalFacade(new RetrievalService());
        ImportSnapshotTool tool = new ImportSnapshotTool(mcp);
        assertThat(tool.descriptor().maxResponseSize())
                .as("import_snapshot maxResponseSize must be 262144 (D-3)")
                .isEqualTo(262_144);
    }

    @Test
    void exportSnapshotMcpAndCliFacadeReturnEqualFreshnessAndGenerationId(
            @TempDir Path sourceRoot, @TempDir Path bundleDir) {
        // Both surfaces share the same service → equal RetrievalStatus fields (constitution V).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        Path root = sourceRoot.toAbsolutePath().normalize();
        factory.create(root).indexProject(root);

        RetrievalService service = factory.create(root);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        RetrievalStatus cliStatus = cli.exportSnapshot(bundleDir.resolve("cli.bundle"));
        RetrievalStatus mcpStatus = mcp.exportSnapshot(bundleDir.resolve("mcp.bundle"));

        assertThat(cliStatus.freshness()).isEqualTo(mcpStatus.freshness()).isEqualTo("FRESH");
        assertThat(cliStatus.artifactGenerationId()).isEqualTo(mcpStatus.artifactGenerationId());
        assertThat(cliStatus.diagnostics().stream().map(Diagnostic::code).sorted().toList())
                .isEqualTo(mcpStatus.diagnostics().stream().map(Diagnostic::code).sorted().toList());
    }

    @Test
    void importSnapshotMcpAndCliFacadeReturnEqualFreshnessAndGenerationId(
            @TempDir Path sourceRoot, @TempDir Path importRoot1, @TempDir Path importRoot2,
            @TempDir Path bundleDir) throws Exception {
        // Prepare a valid bundle from a fresh index.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(minimalPlugin()));
        Path src = sourceRoot.toAbsolutePath().normalize();
        factory.create(src).indexProject(src);

        Path bundle = bundleDir.resolve("parity.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(src), bundle, "ph");

        Path dst1 = importRoot1.toAbsolutePath().normalize();
        RetrievalService cliSvc = factory.create(dst1);
        RetrievalCliFacade cli = new RetrievalCliFacade(cliSvc);
        RetrievalStatus cliStatus = cli.importSnapshot(bundle, true);

        Path dst2 = importRoot2.toAbsolutePath().normalize();
        RetrievalService mcpSvc = factory.create(dst2);
        McpRetrievalFacade mcp = new McpRetrievalFacade(mcpSvc);
        RetrievalStatus mcpStatus = mcp.importSnapshot(bundle, true);

        assertThat(cliStatus.freshness()).isEqualTo("FRESH");
        assertThat(mcpStatus.freshness()).isEqualTo("FRESH");
        assertThat(cliStatus.artifactGenerationId()).isEqualTo(mcpStatus.artifactGenerationId());
        assertThat(cliStatus.diagnostics().stream().map(Diagnostic::code).sorted().toList())
                .isEqualTo(mcpStatus.diagnostics().stream().map(Diagnostic::code).sorted().toList());
    }

    // ---------- get_code_fragment (Feature 149) ----------

    @Test
    void getCodeFragmentMcpToolMaxResponseSizeIs262144() {
        McpRetrievalFacade mcp = new McpRetrievalFacade(new RetrievalService());
        GetCodeFragmentTool tool = new GetCodeFragmentTool(mcp);
        assertThat(tool.descriptor().maxResponseSize())
                .as("get_code_fragment maxResponseSize must be 262144")
                .isEqualTo(262_144);
    }

    @Test
    void getCodeFragmentMcpAndCliPayloadsAreEqualForArtifactNotFound() {
        // Both surfaces share the same service → equal FragmentResult and equal toPayload output.
        RetrievalService service = new RetrievalService();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        Path root = projectRoot.toAbsolutePath().normalize();

        FragmentResult cliResult = cli.getCodeFragment(root, "java.class:Missing", null, 0);
        FragmentResult mcpResult = mcp.getCodeFragment("java.class:Missing", null, 0, root);

        assertThat(GetCodeFragmentTool.toPayload(mcpResult))
                .isEqualTo(GetCodeFragmentTool.toPayload(cliResult));
    }

    // ---------- invalid projection (FR-010), both surfaces ----------

    @Test
    void invalidProjectionIsRejectedWithTheSameStableErrorOnBothSurfaces() {
        RetrievalService service = searchService(3);
        SearchArtifactsTool mcpTool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        assertThatThrownBy(() -> mcpTool.handle(Map.of("query", "Order", "detailLevel", "brief")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
        // CLI parses the same DetailLevel.parse path → same stable IllegalArgumentException message.
        assertThatThrownBy(() -> DetailLevel.parse("brief"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
    }

    // ---------- fixtures ----------

    private RetrievalService searchService(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            String id = String.format("java.class:Order%03d", i);
            String name = id.substring(id.indexOf(':') + 1);
            Evidence ev = new Evidence("t", "src/" + name + ".java", 1, 1, name, "f", Confidence.EXACT);
            artifacts.add(new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                    "src/" + name + ".java", Map.of(), "t", "artifacts-1", List.of(ev)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    private RetrievalService impactService(int dependents) {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        List<Artifact> artifacts = new ArrayList<>(List.of(table));
        List<Link> links = new ArrayList<>();
        for (int i = 1; i <= dependents; i++) {
            String suffix = "%02d".formatted(i);
            Artifact d = artifact("java.class:Dependent" + suffix, "java.class", "Dependent" + suffix,
                    "com.example.Dependent" + suffix, "src/Dependent" + suffix + ".java:L1-L3");
            artifacts.add(d);
            links.add(link(d.id(), table.id(), "reads"));
        }
        return buildService(artifacts, links);
    }

    private RetrievalService coverageService() {
        String impl = "java.method:com.example.orders.OrderServiceImpl#save()";
        String implClass = "java.class:com.example.orders.OrderServiceImpl";
        String test = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        String testSib = "java.method:com.example.orders.OrderServiceTest#shouldSave()";
        List<Artifact> artifacts = List.of(
                artifact(impl, "java.method", "save", impl, "src/Impl.java:L1-L2"),
                artifact(implClass, "java.class", "OrderServiceImpl", implClass, "src/Impl.java:L1-L9"),
                artifact(test, "test.junit.method", "shouldSave", test, "src/Test.java:L1-L2"),
                artifact(testSib, "java.method", "shouldSave", testSib, "src/Test.java:L1-L2"));
        List<Link> links = List.of(
                link(implClass, impl, "declares"),
                link(test, testSib, "same_method_as"),
                link(testSib, impl, "calls"));
        return buildService(artifacts, links);
    }

    private RetrievalService buildService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence ev = new Evidence("parity", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "f", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "parity",
                "fixture-generation", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("parity", "src/link.xml", 1, 1, type, "f", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "f", Map.of(), "parity", "fixture-generation", List.of(ev));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static RetrievalPlugin minimalPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("minimal-bp", "0.1.0", List.of(), List.of(),
                        List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, ctx) -> {
                    Evidence ev = new Evidence("minimal-bp", "src/App.java", 1, 1,
                            "class App", "minimal-bp", Confidence.EXACT);
                    return List.of(new Artifact("java.class:com.example.App", "java.class",
                            "orders", "App", "com.example.App", "App", "App class",
                            "src/App.java:L1-L1", Map.of(), "minimal-bp",
                            "bounded-gen", List.of(ev)));
                });
            }
        };
    }
}
