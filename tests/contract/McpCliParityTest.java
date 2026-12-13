package contract;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.SnapshotBundleStore;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.mcp.tools.GetCodeFragmentTool;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpCliParityTest {
    @TempDir
    Path projectRoot;

    /**
     * Feature 194: the project-root guard refuses EMPTY roots at the two facade seams these parity
     * tests exercise; the fixtures here index synthetic in-memory artifacts from a bare {@code @TempDir}.
     * Seeding a {@code .git} marker directory makes the root pass the emptiness rule AND suppresses the
     * markerless WARN, keeping the exact-diagnostics parity pins byte-identical (migration per the 194
     * D-FIXTURES rule: seed one entry, never weaken a guard rule).
     */
    @BeforeEach
    void seedProjectMarker() throws Exception {
        Files.createDirectories(projectRoot.resolve(".git"));
    }

    @Test
    void cliAndMcpFacadesRejectMissingRetrievalService() {
        assertThatThrownBy(() -> new RetrievalCliFacade(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("service");
        assertThatThrownBy(() -> new McpRetrievalFacade(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("service");
    }

    @Test
    void cliAndMcpStatusParityHoldsBeforeIndexing() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        RetrievalStatus cliStatus = cli.status();
        RetrievalStatus mcpStatus = mcp.indexStatus();

        assertThat(cliStatus.artifactGenerationId()).isNull();
        assertThat(mcpStatus.artifactGenerationId()).isNull();
        assertThat(cliStatus.graphGenerationId()).isNull();
        assertThat(mcpStatus.graphGenerationId()).isNull();
        assertThat(cliStatus.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(mcpStatus.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(cliStatus.diagnostics()).isEmpty();
        assertThat(mcpStatus.diagnostics()).isEmpty();
    }

    @Test
    void cliAndMcpIndexStatusSearchAndTraceUseTheSameRetrievalServiceResults() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        RetrievalStatus cliIndex = cli.index(projectRoot);
        RetrievalStatus mcpStatus = mcp.indexStatus();
        List<RankedResult> cliSearch = cli.search("OrderController", null, null, controls());
        List<RankedResult> mcpSearch = mcp.searchArtifacts("OrderController", null, null, controls());
        RetrievalService.TracePathResult cliTrace = cli.trace("spring.bean:orderService", "db.table:orders");
        RetrievalService.TracePathResult mcpTrace = mcp.tracePath("spring.bean:orderService", "db.table:orders");

        assertThat(cliIndex.artifactGenerationId()).isEqualTo(mcpStatus.artifactGenerationId());
        assertThat(cliIndex.freshness()).isEqualTo("FRESH");
        assertThat(mcpStatus.freshness()).isEqualTo("FRESH");
        assertThat(cliSearch).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(mcpSearch.stream().map(RankedResult::artifactId).toList());
        assertThat(cliSearch.getFirst().artifactId()).isEqualTo("java.class:com.example.orders.OrderController");
        assertThat(cliTrace.paths()).containsExactlyElementsOf(mcpTrace.paths());
        assertThat(cliTrace.paths()).containsExactly(List.of(
                "spring.bean:orderService",
                "java.class:com.example.orders.OrderServiceImpl",
                "db.table:orders"));
        assertThat(cliTrace.hops()).extracting(RetrievalService.TraceHop::linkType)
                .containsExactly("", "configured_as", "reads");
        assertThat(mcpTrace.hops()).extracting(RetrievalService.TraceHop::artifactId)
                .containsExactly("spring.bean:orderService",
                        "java.class:com.example.orders.OrderServiceImpl",
                        "db.table:orders");
    }

    @Test
    void cliAndMcpTypeMemberSearchOrderingParity() {
        // Feature 119: both surfaces share LuceneArtifactSearch, so a type+member query must return
        // byte-identical ordering and rank the matching declaration first on each surface.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                javaMethod("java.method:org.openmrs.api.PatientService#savePatient(Patient)",
                        "org.openmrs.api.PatientService#savePatient(Patient)"),
                javaMethod("java.method:org.openmrs.api.db.PatientDAO#savePatient(Patient)",
                        "org.openmrs.api.db.PatientDAO#savePatient(Patient)"),
                javaMethod("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)")),
                "generation-119");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        List<RankedResult> cliSearch = cli.search("PatientServiceImpl savePatient", "java.method", null, controls());
        List<RankedResult> mcpSearch =
                mcp.searchArtifacts("PatientServiceImpl savePatient", "java.method", null, controls());

        assertThat(cliSearch).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(mcpSearch.stream().map(RankedResult::artifactId).toList());
        assertThat(cliSearch.getFirst().artifactId())
                .isEqualTo("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)");
        assertThat(cliSearch.getFirst().score()).isEqualTo(mcpSearch.getFirst().score());
    }

    private static Artifact javaMethod(String id, String qualifiedName) {
        Evidence evidence = new Evidence("test-fixture", "src/main/java/Example.java", 1, 1,
                "savePatient", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "api", "savePatient", qualifiedName,
                "summary", "savePatient patient persistence", "src/main/java/Example.java",
                Map.of(), "test-fixture", "generation-119", List.of(evidence));
    }

    @Test
    void cliAndMcpTestCoverageParityViaSiblingJoin() throws java.io.IOException {
        // Feature 118: a populated test-coverage view (sibling-mediated call evidence) is byte-identical
        // across the CLI test-coverage command and the MCP get_test_coverage tool (shared service).
        String test = "test.junit.method:com.example.FooTest#shouldDoThing";
        String sib = "java.method:com.example.FooTest#shouldDoThing()";
        String impl = "java.method:com.example.FooServiceImpl#doThing()";
        String implClass = "java.class:com.example.FooServiceImpl";
        java.util.List<io.effective.retrieval.core.api.model.Evidence> ev = List.of(
                new io.effective.retrieval.core.api.model.Evidence("test", "F.java", 1, 1, "s", "f",
                        Confidence.EXACT));
        java.util.List<Artifact> artifacts = List.of(
                new Artifact(test, "test.junit.method", "root", "shouldDoThing", test, "s", "s", "F.java",
                        Map.of(), "test", "gen", ev),
                new Artifact(sib, "java.method", "root", "shouldDoThing", sib, "s", "s", "F.java",
                        Map.of(), "test", "gen", ev),
                new Artifact(impl, "java.method", "root", "doThing", impl, "s", "s", "F.java",
                        Map.of(), "test", "gen", ev),
                new Artifact(implClass, "java.class", "root", "FooServiceImpl", implClass, "s", "s", "F.java",
                        Map.of(), "test", "gen", ev));
        java.util.List<Link> links = List.of(
                new Link("a", test, sib, "same_method_as", Confidence.EXACT, "r", Map.of(), "test", "gen", ev),
                new Link("c", sib, impl, "calls", Confidence.EXACT, "r", Map.of(), "test", "gen", ev),
                new Link("d", implClass, impl, "declares", Confidence.EXACT, "r", Map.of(), "test", "gen", ev));

        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        Path root = projectRoot.toAbsolutePath().normalize();
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        java.nio.file.Files.createDirectories(snapshotPath.getParent());
        graphStore.save(snapshotPath, graphStore.build("gen", "gen", artifacts, links));

        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), graphStore, new IndexingManifestStore(), root);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        TestCoverageView cliView = cli.getTestCoverage(test);
        TestCoverageView mcpView = mcp.getTestCoverage(test);

        assertThat(cliView).isEqualTo(mcpView);
        assertThat(cliView.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(cliView.entries()).extracting(TestCoverageView.CoverageEntry::targetId)
                .containsExactly(impl);
        assertThat(cliView.entries()).singleElement()
                .satisfies(e -> assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL));
    }

    @Test
    void cliAndMcpSwitchProjectAndStatusReportTheSameManifestDerivedFields() {
        // Index a project to disk via a runtime service (the on-disk manifest is the single source of truth).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalStatus indexed = factory.create(root).indexProject(root);
        assertThat(indexed.freshness()).isEqualTo("FRESH");

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);

        RetrievalStatus cliSwitch = cli.switchProject(root);
        RetrievalStatus mcpSwitch = mcp.switchProject(root);

        // switch_project / switch-project parity: same generation, freshness, and diagnostic-code set.
        assertThat(cliSwitch.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(mcpSwitch.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(cliSwitch.graphGenerationId()).isEqualTo(mcpSwitch.graphGenerationId());
        assertThat(cliSwitch.freshness()).isEqualTo("FRESH");
        assertThat(mcpSwitch.freshness()).isEqualTo("FRESH");
        assertThat(diagnosticCodes(cliSwitch)).isEqualTo(diagnosticCodes(mcpSwitch));
        // Feature 112: MCP and CLI must agree on all three link totals.
        assertThat(cliSwitch.validationSummary().generatedLinkCount())
                .isEqualTo(mcpSwitch.validationSummary().generatedLinkCount());
        assertThat(cliSwitch.validationSummary().graphLinkCount())
                .isEqualTo(mcpSwitch.validationSummary().graphLinkCount());
        assertThat(cliSwitch.validationSummary().droppedLinkCount())
                .isEqualTo(mcpSwitch.validationSummary().droppedLinkCount());
        assertThat(cliSwitch.validationSummary().artifactKindCounts())
                .isEqualTo(mcpSwitch.validationSummary().artifactKindCounts());

        // index_status (MCP) ≡ status (CLI) for the same on-disk manifest, after both bound the project.
        RetrievalStatus cliStatus = cli.status();
        RetrievalStatus mcpStatus = mcp.indexStatus();
        assertThat(cliStatus.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(mcpStatus.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(cliStatus.freshness()).isEqualTo(mcpStatus.freshness());
        assertThat(mcpStatus.validationSummary().artifactKindCounts())
                .isEqualTo(cliStatus.validationSummary().artifactKindCounts());
    }

    @Test
    void cliAndMcpSwitchProjectToNonIndexedRootReturnTheSameBoundedFailure(@TempDir Path other) {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);

        RetrievalStatus cliFail = cli.switchProject(other);
        RetrievalStatus mcpFail = mcp.switchProject(other);

        assertThat(cliFail.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(mcpFail.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(diagnosticCodes(cliFail)).containsExactly("index.switch_failed");
        assertThat(diagnosticCodes(mcpFail)).containsExactly("index.switch_failed");
        assertThat(cliFail.validationSummary()).isNull();
        assertThat(mcpFail.validationSummary()).isNull();
    }

    @Test
    void cliAndMcpGetArchitectureReturnTheSamePayloadThroughTheSharedService() {
        // Feature 111 (SC-005): both surfaces route get_architecture / architecture through the ONE shared
        // ArchitectureOverviewService inside the SAME RetrievalService → byte-identical overview content.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        cli.index(projectRoot);

        ArchitectureOverview cliOverview = cli.getArchitecture();
        ArchitectureOverview mcpOverview = mcp.getArchitecture();

        // The two surfaces produce an equal read-model value (one service, one path).
        assertThat(mcpOverview).isEqualTo(cliOverview);
        assertThat(cliOverview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);

        // And the MCP JSON payload reflects that same value.
        Map<String, Object> mcpPayload = GetArchitectureTool.toPayload(mcpOverview);
        Map<String, Object> cliPayload = GetArchitectureTool.toPayload(cliOverview);
        assertThat(mcpPayload).isEqualTo(cliPayload);
        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) mcpPayload.get("totals");
        assertThat(totals.get("artifactCount")).isEqualTo(cliOverview.totals().artifactCount());
        // The fixture's db.table appears as a persistence anchor in both surfaces.
        assertThat(cliOverview.persistence().anchors()).extracting(a -> a.id())
                .contains("db.table:orders");
    }

    @Test
    void cliAndMcpGetArchitectureScheduledEntrypointsSectionMatchesAcrossSurfaces() {
        // Feature 158 (SC-003): the new "Scheduled Entrypoints" section is populated generically from the
        // scheduling.* kind STRINGS and rendered identically by MCP (JSON) and CLI (text) through the ONE
        // shared service path.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(schedulingPlugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        cli.index(projectRoot);

        ArchitectureOverview cliOverview = cli.getArchitecture();
        ArchitectureOverview mcpOverview = mcp.getArchitecture();
        assertThat(mcpOverview).isEqualTo(cliOverview);

        // The section lists the @Scheduled method with its schedule + target.
        assertThat(cliOverview.scheduledEntrypoints().entries())
                .extracting(ArchitectureOverview.ScheduledEntry::id)
                .contains("scheduling.scheduled_method:com.acme.Jobs#nightly()");
        ArchitectureOverview.ScheduledEntry nightly = cliOverview.scheduledEntrypoints().entries().stream()
                .filter(e -> e.id().equals("scheduling.scheduled_method:com.acme.Jobs#nightly()"))
                .findFirst().orElseThrow();
        assertThat(nightly.schedule()).isEqualTo("0 0 2 * * *");
        assertThat(nightly.target()).isEqualTo("com.acme.Jobs#nightly");

        // MCP JSON payload == CLI payload (same value, same field-by-field serialization).
        Map<String, Object> mcpPayload = GetArchitectureTool.toPayload(mcpOverview);
        Map<String, Object> cliPayload = GetArchitectureTool.toPayload(cliOverview);
        assertThat(mcpPayload).isEqualTo(cliPayload);
        assertThat(mcpPayload).containsKey("scheduledEntrypoints");

        // The CLI TEXT render also surfaces the section (the same data the MCP JSON carries).
        String rendered = new io.effective.retrieval.cli.commands.ArchitectureCommand().render(cliOverview);
        assertThat(rendered).contains("scheduledEntrypoints",
                "scheduling.scheduled_method:com.acme.Jobs#nightly()", "0 0 2 * * *");
    }

    private RetrievalPlugin schedulingPlugin() {
        java.util.Map<String, Object> nightlyFields = new java.util.LinkedHashMap<>();
        nightlyFields.put("scheduleKind", "cron");
        nightlyFields.put("cronExpression", "0 0 2 * * *");
        nightlyFields.put("fixedRate", "");
        nightlyFields.put("fixedDelay", "");
        nightlyFields.put("targetType", "com.acme.Jobs");
        nightlyFields.put("targetMethod", "nightly");
        nightlyFields.put("architecturalRole", "role.entry");
        Evidence ev = new Evidence("scheduling", "src/main/java/com/acme/Jobs.java", 7, 9, "n", "f",
                Confidence.EXACT);
        Artifact nightly = new Artifact("scheduling.scheduled_method:com.acme.Jobs#nightly()",
                "scheduling.scheduled_method", "root", "com.acme.Jobs#nightly", "com.acme.Jobs#nightly()",
                "Scheduled cron 0 0 2 * * * → com.acme.Jobs#nightly", "scheduled nightly cron",
                "src/main/java/com/acme/Jobs.java", java.util.Map.copyOf(nightlyFields), "scheduling",
                "fixture-generation", List.of(ev));
        List<Artifact> artifacts = List.of(nightly);
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("scheduling-parity-fixture", "0.1.0", List.of(), List.of(),
                        List.of("scheduling.scheduled_method"), List.of(), List.of(), List.of(), List.of(),
                        List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> List.of());
            }
        };
    }

    @Test
    void cliAndMcpGetArchitectureForAnExplicitRootBindAndReturnTheSameOverview() {
        // Feature 111 (FR-013): the explicit-project-root path (MCP get_architecture {projectRoot} /
        // CLI architecture --project-root) resolves+loads the same on-disk index in both surfaces.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        Path root = projectRoot.toAbsolutePath().normalize();
        factory.create(root).indexProject(root);

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);

        ArchitectureOverview cliOverview = cli.getArchitecture(root);
        ArchitectureOverview mcpOverview = mcp.getArchitecture(root);

        assertThat(cliOverview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(mcpOverview).isEqualTo(cliOverview);
        assertThat(cliOverview.totals().artifactCount()).isEqualTo(mcpOverview.totals().artifactCount());
        assertThat(cliOverview.persistence().anchors()).extracting(a -> a.id())
                .contains("db.table:orders");
    }

    @Test
    void getArchitectureForAnUnindexedExplicitRootReturnsNotIndexed(@TempDir Path other) {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);

        assertThat(mcp.getArchitecture(other.toAbsolutePath().normalize()).status())
                .isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
        assertThat(cli.getArchitecture(other.toAbsolutePath().normalize()).status())
                .isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
    }

    @Test
    void cliAndMcpGetTestCoverageReturnTheSamePayloadThroughTheSharedService() {
        // Feature 113 (SC-005): both surfaces route get_test_coverage / test-coverage through the ONE shared
        // TestCoverageService inside the SAME RetrievalService → byte-identical coverage content.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        cli.index(projectRoot);

        String subject = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        TestCoverageView cliView = cli.getTestCoverage(subject);
        TestCoverageView mcpView = mcp.getTestCoverage(subject);

        assertThat(mcpView).isEqualTo(cliView);
        assertThat(cliView.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(cliView.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
        assertThat(cliView.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo("java.method:com.example.orders.OrderServiceImpl#save()");
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        });

        Map<String, Object> mcpPayload = GetTestCoverageTool.toPayload(mcpView);
        Map<String, Object> cliPayload = GetTestCoverageTool.toPayload(cliView);
        assertThat(mcpPayload).isEqualTo(cliPayload);
    }

    @Test
    void cliAndMcpEmitIdenticalHonestEmptyCoverageDiagnostics() {
        // Feature 200 (SC-005): both surfaces route through the SAME service → byte-identical honest-empty
        // diagnostics. A coverable class with no covering tests carries test_coverage.no_entries; a db.table
        // (no coverage direction) carries test_coverage.subject_not_coverable; both views match across MCP/CLI.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(plugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        cli.index(projectRoot);

        String uncoveredClass = "java.class:com.example.orders.OrderController";
        TestCoverageView cliEmpty = cli.getTestCoverage(uncoveredClass);
        TestCoverageView mcpEmpty = mcp.getTestCoverage(uncoveredClass);
        assertThat(mcpEmpty).isEqualTo(cliEmpty);
        assertThat(cliEmpty.entries()).isEmpty();
        assertThat(cliEmpty.diagnostics())
                .extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(
                        io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes.NO_ENTRIES);
        assertThat(GetTestCoverageTool.toPayload(mcpEmpty))
                .isEqualTo(GetTestCoverageTool.toPayload(cliEmpty));

        String table = "db.table:orders";
        TestCoverageView cliTable = cli.getTestCoverage(table);
        TestCoverageView mcpTable = mcp.getTestCoverage(table);
        assertThat(mcpTable).isEqualTo(cliTable);
        assertThat(cliTable.diagnostics())
                .extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(
                        io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE);
    }

    @Test
    void cliAndMcpGetTestCoverageForAnExplicitRootBindAndReturnTheSameView() {
        // Feature 113: the explicit-project-root path (MCP get_test_coverage {projectRoot} /
        // CLI test-coverage --project-root) resolves+loads the same on-disk index in both surfaces.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        Path root = projectRoot.toAbsolutePath().normalize();
        factory.create(root).indexProject(root);

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);

        String subject = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        TestCoverageView cliView = cli.getTestCoverage(subject, root);
        TestCoverageView mcpView = mcp.getTestCoverage(subject, root);

        assertThat(cliView.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(mcpView).isEqualTo(cliView);
        assertThat(cliView.entries()).extracting(e -> e.targetId())
                .containsExactly("java.method:com.example.orders.OrderServiceImpl#save()");
    }

    @Test
    void getTestCoverageForAnUnindexedExplicitRootReturnsNotIndexed(@TempDir Path other) {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);

        Path root = other.toAbsolutePath().normalize();
        assertThat(mcp.getTestCoverage("test.junit.method:x#y", root).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(cli.getTestCoverage("test.junit.method:x#y", root).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    // -----------------------------------------------------------------------
    // Feature 149: get_code_fragment (MCP) ≡ get-fragment (CLI) parity
    // -----------------------------------------------------------------------

    @Test
    void cliAndMcpGetCodeFragmentReturnTheSameFragmentResultThroughTheSharedService() {
        // Both surfaces delegate to the SAME SourceFragmentService via RetrievalService → equal
        // FragmentResult (including diagnostics, code, and message).
        RetrievalService service = new RetrievalService();
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);
        Path root = projectRoot.toAbsolutePath().normalize();

        FragmentResult cliResult = cli.getCodeFragment(root, "java.class:NotIndexed", null, 0);
        FragmentResult mcpResult = mcp.getCodeFragment("java.class:NotIndexed", null, 0, root);

        // Both surfaces produce the same FragmentResult (one service, one path).
        assertThat(mcpResult.artifactId()).isEqualTo(cliResult.artifactId());
        assertThat(mcpResult.diagnostics().stream()
                .map(io.effective.retrieval.core.api.model.Diagnostic::code).toList())
                .isEqualTo(cliResult.diagnostics().stream()
                        .map(io.effective.retrieval.core.api.model.Diagnostic::code).toList());
        // toPayload must be identical on both surfaces.
        assertThat(GetCodeFragmentTool.toPayload(mcpResult))
                .isEqualTo(GetCodeFragmentTool.toPayload(cliResult));
    }

    // -----------------------------------------------------------------------
    // Feature 094 (T041): snapshot export/import parity — CLI ≡ MCP
    // Constitution V: both surfaces share ONE service path; same generationId/freshness/diagnostics.
    // -----------------------------------------------------------------------

    @Test
    void cliAndMcpExportSnapshotReturnTheSameStatusFromSharedService(@TempDir Path root,
                                                                      @TempDir Path bundleDir) {
        // Both CLI and MCP facades delegate to the SAME service → equal RetrievalStatus.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        Path absRoot = root.toAbsolutePath().normalize();
        factory.create(absRoot).indexProject(absRoot);

        RetrievalService sharedService = factory.create(absRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(sharedService);
        McpRetrievalFacade mcp = new McpRetrievalFacade(sharedService);

        Path cliBundle = bundleDir.resolve("cli-export.bundle");
        Path mcpBundle = bundleDir.resolve("mcp-export.bundle");

        RetrievalStatus cliStatus = cli.exportSnapshot(cliBundle);
        RetrievalStatus mcpStatus = mcp.exportSnapshot(mcpBundle);

        // Same shared service → same generationId, freshness, and diagnostic-code set.
        assertThat(cliStatus.freshness()).isEqualTo(mcpStatus.freshness());
        assertThat(cliStatus.artifactGenerationId()).isEqualTo(mcpStatus.artifactGenerationId());
        assertThat(diagnosticCodes(cliStatus)).isEqualTo(diagnosticCodes(mcpStatus));
        assertThat(cliStatus.freshness()).isEqualTo("FRESH");
    }

    @Test
    void cliAndMcpImportSnapshotReturnTheSameStatusFromSharedService(@TempDir Path sourceRoot,
                                                                      @TempDir Path targetRoot,
                                                                      @TempDir Path bundleDir) throws Exception {
        // Export a bundle, then import it into two separate fresh workspaces via CLI and MCP.
        // The imported generationId must match the exported one on both surfaces.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin()));
        Path absSource = sourceRoot.toAbsolutePath().normalize();
        factory.create(absSource).indexProject(absSource);

        Path bundlePath = bundleDir.resolve("import-parity.bundle");
        new SnapshotBundleStore().export(
                IndexingCoordinator.workspacePath(absSource), bundlePath, "parity-profile");

        Path absTarget = targetRoot.toAbsolutePath().normalize();

        // CLI import
        RetrievalService cliService = factory.create(absTarget);
        RetrievalCliFacade cli = new RetrievalCliFacade(cliService);
        RetrievalStatus cliStatus = cli.importSnapshot(bundlePath, true);

        // Reset: create a new service on a clean target subdirectory
        Path mcpTarget = bundleDir.resolve("mcp-target");
        Files.createDirectories(mcpTarget);
        RetrievalService mcpService = factory.create(mcpTarget);
        McpRetrievalFacade mcp = new McpRetrievalFacade(mcpService);
        RetrievalStatus mcpStatus = mcp.importSnapshot(bundlePath, true);

        // Both imports must produce the same generationId and FRESH freshness.
        assertThat(cliStatus.freshness()).isEqualTo("FRESH");
        assertThat(mcpStatus.freshness()).isEqualTo("FRESH");
        assertThat(cliStatus.artifactGenerationId()).isEqualTo(mcpStatus.artifactGenerationId());
        // Both must carry snapshot.imported diagnostic.
        assertThat(diagnosticCodes(cliStatus)).contains("snapshot.imported");
        assertThat(diagnosticCodes(mcpStatus)).contains("snapshot.imported");
        assertThat(diagnosticCodes(cliStatus)).isEqualTo(diagnosticCodes(mcpStatus));
    }

    private static List<String> diagnosticCodes(RetrievalStatus status) {
        return status.diagnostics().stream()
                .map(io.effective.retrieval.core.api.model.Diagnostic::code)
                .sorted()
                .toList();
    }

    private RetrievalPlugin plugin() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:com.example.orders.OrderController", "java.class", "OrderController",
                        "com.example.orders.OrderController"),
                artifact("java.class:com.example.orders.OrderServiceImpl", "java.class", "OrderServiceImpl",
                        "com.example.orders.OrderServiceImpl"),
                artifact("spring.bean:orderService", "spring.bean", "orderService",
                        "com.example.orders.OrderServiceImpl"),
                artifact("java.method:com.example.orders.OrderServiceImpl#save()", "java.method", "save",
                        "com.example.orders.OrderServiceImpl#save()"),
                artifact("test.junit.method:com.example.orders.OrderServiceTest#shouldSave",
                        "test.junit.method", "shouldSave",
                        "com.example.orders.OrderServiceTest#shouldSave"),
                artifact("db.table:orders", "db.table", "ORDERS", "ORDERS"));
        List<Link> links = List.of(
                link("spring.bean:orderService", "java.class:com.example.orders.OrderServiceImpl", "configured_as"),
                link("java.class:com.example.orders.OrderServiceImpl", "db.table:orders", "reads"),
                link("java.class:com.example.orders.OrderServiceImpl",
                        "java.method:com.example.orders.OrderServiceImpl#save()", "declares"),
                link("test.junit.method:com.example.orders.OrderServiceTest#shouldSave",
                        "java.method:com.example.orders.OrderServiceImpl#save()", "calls"));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("parity-fixture", "0.1.0", List.of(), List.of(), List.of(),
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
        Evidence evidence = new Evidence("parity-test", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " order controller service table", evidence.sourcePath() + ":L1-L2",
                Map.of(), "parity-test", "fixture-generation", List.of(evidence));
    }

    private Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("parity-test", "src/link.xml", 1, 1, type,
                "fixture", Confidence.EXACT);
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                type, Map.of(), "parity-test", "fixture-generation", List.of(evidence));
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of());
    }
}
