package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ResolutionQuery;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingCoordinatorEdgeTest {
    @TempDir
    Path projectRoot;

    @Test
    void contextDiagnosticsFromArtifactAndLinkExtractorsArePreserved() {
        Artifact artifact = artifact("java.class:OrderService", "java.class", "OrderService");
        Artifact dbTable = artifact("db.table:orders", "db.table", "orders");
        Diagnostic artifactDiagnostic = diagnostic("index.artifact_note", DiagnosticSeverity.INFO, "artifact note");
        Diagnostic linkDiagnostic = diagnostic("index.link_note", DiagnosticSeverity.WARN, "link note");
        Link link = link(artifact.id(), "db.table:orders", "reads");
        RetrievalPlugin plugin = plugin("diagnostic-plugin",
                List.of((root, context) -> {
                    context.emit(artifactDiagnostic);
                    return List.of(artifact, dbTable);
                }),
                List.of(context -> {
                    context.emit(linkDiagnostic);
                    return List.of(link);
                }));
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .contains("index.artifact_note", "index.link_note", "role.classification_unknown");
        assertThat(manifest.pluginStatuses().getFirst().diagnostics()).extracting(Diagnostic::code)
                .containsExactly("index.artifact_note", "index.link_note");
        assertThat(manifest.pluginStatuses().getFirst().linkCount()).isEqualTo(1);
    }

    @Test
    void contextDiagnosticSummariesAreMergedIntoManifestAndPluginStatus() {
        Artifact artifact = artifact("java.class:NoisyCaller", "java.class", "NoisyCaller");
        List<Diagnostic> sampledFallbackDiagnostics = java.util.stream.IntStream.range(0, 10)
                .mapToObj(index -> diagnostic("java.call_resolution_fallback", DiagnosticSeverity.INFO,
                        "fallback " + index))
                .toList();
        Diagnostic parseDiagnostic = diagnostic("io.parse_failure", DiagnosticSeverity.WARN, "parse");
        RetrievalPlugin plugin = plugin("java-source",
                List.of((root, context) -> List.of(artifact)),
                List.of(context -> {
                    sampledFallbackDiagnostics.forEach(context::emit);
                    context.emit(parseDiagnostic);
                    context.summarize(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100));
                    context.summarize(new DiagnosticSummary("java.call_resolution_fallback", 0, 5, 5));
                    return List.of();
                }));
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("java.call_resolution_fallback", 10, 95, 105));
        assertThat(manifest.pluginStatuses().getFirst().diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("java.call_resolution_fallback", 10, 95, 105));
        assertThat(manifest.pluginStatuses().getFirst().diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("java.call_resolution_fallback"))
                .hasSize(10);
        assertThat(manifest.pluginStatuses().getFirst().diagnostics()).contains(parseDiagnostic);
    }

    @Test
    void artifactAndLinkContextDiagnosticSummariesAreMergedDeterministically() {
        Artifact artifact = artifact("java.class:SummaryCarrier", "java.class", "SummaryCarrier");
        RetrievalPlugin plugin = plugin("summary-plugin",
                List.of((root, context) -> {
                    context.summarize(new DiagnosticSummary("summary.alpha", 1, 2, 3));
                    context.summarize(new DiagnosticSummary("summary.beta", 4, 0, 4));
                    return List.of(artifact);
                }),
                List.of(context -> {
                    context.summarize(new DiagnosticSummary("summary.alpha", 2, 5, 7));
                    return List.of();
                }));
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("summary.alpha", 3, 7, 10),
                new DiagnosticSummary("summary.beta", 4, 0, 4));
        assertThat(manifest.pluginStatuses().getFirst().diagnosticSummaries()).containsExactly(
                new DiagnosticSummary("summary.alpha", 3, 7, 10),
                new DiagnosticSummary("summary.beta", 4, 0, 4));
        assertThat(manifest.pluginStatuses().getFirst().diagnostics()).isEmpty();
    }

    @Test
    void linkExtractorFailureMarksPluginPartialWhenArtifactsWereProduced() {
        Artifact artifact = artifact("java.class:OrderService", "java.class", "OrderService");
        RetrievalPlugin plugin = plugin("partial-link-plugin",
                List.of((root, context) -> List.of(artifact)),
                List.of(failingLinkExtractor()));
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.PARTIAL);
        // Feature 333 (ROADMAP #152): the LINK catch reports at ERROR. A link extractor that throws
        // used to destroy that producer's cached links permanently on the bounded lane, announced once
        // at WARN and silent on every run afterwards. The ARTIFACT catch stays at WARN — see
        // IndexingCoordinatorTest.pluginFailuresAreIsolatedAndStillWriteManifest, which is the
        // executable gate on that scope limit: a blanket severity replace turns it red.
        assertThat(manifest.pluginStatuses().getFirst().diagnostics())
                .extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.severity())
                .containsExactly("index.extractor_failed:ERROR");
    }

    @Test
    void linkContextLookupSeesArtifactsFromTheArtifactPass() {
        Artifact service = artifact("java.class:OrderService", "java.class", "OrderService");
        Artifact dao = artifact("java.class:OrderDao", "java.class", "OrderDao");
        Link link = link(service.id(), dao.id(), "calls");
        RetrievalPlugin plugin = plugin("lookup-plugin",
                List.of((root, context) -> List.of(service, dao)),
                List.of(context -> {
                    ArtifactLookupResult result = context.artifactLookup().resolve(new ResolutionQuery(
                            java.util.Set.of("java.class"), "com.example.OrderDao", "OrderDao",
                            "orders", null, Map.of(), null, 5));
                    assertThat(result.state()).isEqualTo(ResolutionState.UNIQUE);
                    assertThat(result.candidates()).containsExactly(dao.id());
                    return List.of(link);
                }));
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.pluginStatuses().getFirst().linkCount()).isEqualTo(1);
        Link storedLink = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot))
                .linksFrom(link.sourceId()).iterator().next();
        assertThat(storedLink.sourceId()).isEqualTo(link.sourceId());
        assertThat(storedLink.targetId()).isEqualTo(link.targetId());
        assertThat(storedLink.type()).isEqualTo(link.type());
        assertThat(storedLink.fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
    }

    @Test
    void pluginWithNoExtractorsCompletesWithZeroCountsAndNoDiagnostics() {
        RetrievalPlugin plugin = plugin("empty-plugin", List.of(), List.of());
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(0);
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::pluginId)
                .containsExactly("empty-plugin");
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.COMPLETED);
        assertThat(manifest.pluginStatuses().getFirst().diagnostics()).isEmpty();
    }

    @Test
    void failedPluginDoesNotBlockLaterPluginFromPublishingArtifacts() {
        Artifact survivor = artifact("java.class:Survivor", "java.class", "Survivor");
        RetrievalPlugin failed = plugin("failed-first", List.of(failingArtifactExtractor()), List.of());
        RetrievalPlugin successful = plugin("successful-second",
                List.of((root, context) -> List.of(survivor)), List.of());
        IndexingCoordinator coordinator = coordinator(failed, successful);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.pluginStatuses()).extracting(PluginStatus::runStatus)
                .containsExactly(PluginRunStatus.FAILED, PluginRunStatus.COMPLETED);
        assertThat(new LuceneArtifactSearchAfterLoad(projectRoot).getById(survivor.id()).orElseThrow().name())
                .isEqualTo("Survivor");
    }

    @Test
    void duplicateArtifactIdsAcrossModulesAreMergedInsteadOfAbortingTheIndex() {
        // Same fully-qualified id emitted from two modules (e.g. a test-support class
        // copied per module). Before the fix the CSR snapshot builder threw fatally.
        Artifact first = artifactAt("java.class:com.example.Helper", "java.class", "Helper", "module-a",
                "module-a/src/test/java/com/example/Helper.java:L1-L2");
        Artifact second = artifactAt("java.class:com.example.Helper", "java.class", "Helper", "module-b",
                "module-b/src/test/java/com/example/Helper.java:L1-L2");
        RetrievalPlugin plugin = plugin("dup-plugin",
                List.of((root, context) -> List.of(first, second)), List.of());
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        // No abort; exactly one artifact retained for the colliding id.
        assertThat(manifest.artifactCount()).isEqualTo(1);
        // The merge diagnostic names the id, the kept location, and the merged location.
        assertThat(manifest.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("index.duplicate_artifact_merged"))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(diagnostic.message())
                            .contains("java.class:com.example.Helper")
                            .contains("module-a/src/test/java/com/example/Helper.java:L1-L2")
                            .contains("module-b/src/test/java/com/example/Helper.java:L1-L2");
                });
        assertThat(manifest.diagnosticSummaries())
                .contains(new DiagnosticSummary("index.duplicate_artifact_merged", 1, 0, 1));
        // First occurrence wins for identity; evidence is unioned and the occurrence
        // count is recorded. Asserted on the persisted snapshot (round-trips fields + evidence).
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("java.class:com.example.Helper"))
                .singleElement()
                .satisfies(artifact -> {
                    assertThat(artifact.module()).isEqualTo("module-a");
                    assertThat(artifact.fields().get("duplicateOccurrenceCount")).hasToString("2");
                    assertThat(artifact.evidence()).extracting(Evidence::sourcePath)
                            .containsExactly("module-a/src/test/java/com/example/Helper.java",
                                    "module-b/src/test/java/com/example/Helper.java");
                });
        // Lucene also received the deduplicated set: the id resolves to the retained artifact.
        assertThat(new LuceneArtifactSearchAfterLoad(projectRoot).getById("java.class:com.example.Helper")
                .orElseThrow().module()).isEqualTo("module-a");
    }

    @Test
    void duplicateArtifactIdsAreMergedRegardlessOfArtifactKind() {
        // FR-001a: dedup/merge is keyed on id alone and kind-agnostic. Here a NON-java
        // kind collides from two different paths (not Maven modules).
        Artifact first = artifactAt("spring.bean:orderService", "spring.bean", "orderService", "web",
                "web/src/main/resources/applicationContext.xml:L1-L2");
        Artifact second = artifactAt("spring.bean:orderService", "spring.bean", "orderService", "batch",
                "batch/src/main/resources/applicationContext.xml:L1-L2");
        RetrievalPlugin plugin = plugin("dup-bean-plugin",
                List.of((root, context) -> List.of(first, second)), List.of());
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("index.duplicate_artifact_merged"))
                .singleElement()
                .satisfies(diagnostic -> assertThat(diagnostic.message()).contains("spring.bean:orderService"));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("spring.bean:orderService"))
                .singleElement()
                .satisfies(artifact -> {
                    // Feature 157 (D5/FR-005): the canonical survivor is the MIN sourceLocation
                    // (order-independent), so "batch/..." wins over "web/..."; merged evidence is
                    // deterministically SORTED by sourcePath (batch before web).
                    assertThat(artifact.module()).isEqualTo("batch");
                    assertThat(artifact.fields().get("duplicateOccurrenceCount")).hasToString("2");
                    assertThat(artifact.evidence()).extracting(Evidence::sourcePath)
                            .containsExactly("batch/src/main/resources/applicationContext.xml",
                                    "web/src/main/resources/applicationContext.xml");
                });
    }

    @Test
    void collidingIdFoundThreeTimesRecordsOccurrenceCountThreeAndAccumulatesEvidence() {
        // FR-006 / US2 scenario 2: N>2 collisions record the true total and union all evidence.
        Artifact a = artifactAt("java.class:com.example.Tri", "java.class", "Tri", "module-a",
                "module-a/src/test/java/com/example/Tri.java:L1-L2");
        Artifact b = artifactAt("java.class:com.example.Tri", "java.class", "Tri", "module-b",
                "module-b/src/test/java/com/example/Tri.java:L1-L2");
        Artifact c = artifactAt("java.class:com.example.Tri", "java.class", "Tri", "module-c",
                "module-c/src/test/java/com/example/Tri.java:L1-L2");
        RetrievalPlugin plugin = plugin("tri-plugin", List.of((root, context) -> List.of(a, b, c)), List.of());

        IndexingManifest manifest = coordinator(plugin).index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        // Two merge events (b and c).
        assertThat(manifest.diagnosticSummaries())
                .contains(new DiagnosticSummary("index.duplicate_artifact_merged", 2, 0, 2));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("java.class:com.example.Tri"))
                .singleElement()
                .satisfies(artifact -> {
                    assertThat(artifact.fields().get("duplicateOccurrenceCount")).hasToString("3");
                    assertThat(artifact.evidence()).extracting(Evidence::sourcePath)
                            .containsExactly("module-a/src/test/java/com/example/Tri.java",
                                    "module-b/src/test/java/com/example/Tri.java",
                                    "module-c/src/test/java/com/example/Tri.java");
                });
    }

    @Test
    void mergedEvidenceIsCappedWhileOccurrenceCountReflectsTheTrueTotal() {
        // FR-005 edge case: retained's 6 evidence entries + duplicates exceed the cap of 8;
        // evidence is truncated at 8 but the occurrence count is not capped.
        Artifact retained = artifactWithEvidence("java.class:com.example.Big", "java.class", "module-a", "Big", 6, "module-a");
        Artifact dup1 = artifactWithEvidence("java.class:com.example.Big", "java.class", "module-b", "Big", 3, "module-b");
        Artifact dup2 = artifactWithEvidence("java.class:com.example.Big", "java.class", "module-c", "Big", 3, "module-c");
        RetrievalPlugin plugin = plugin("big-plugin",
                List.of((root, context) -> List.of(retained, dup1, dup2)), List.of());

        IndexingManifest manifest = coordinator(plugin).index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("java.class:com.example.Big"))
                .singleElement()
                .satisfies(artifact -> {
                    // Cap = 8 total: retained's 6 + 2 from the first duplicate; the rest are dropped.
                    assertThat(artifact.evidence()).hasSize(8);
                    // Count is NOT capped — all three occurrences are reflected.
                    assertThat(artifact.fields().get("duplicateOccurrenceCount")).hasToString("3");
                });
    }

    @Test
    void mergeDiagnosticsAreSampledWithOmittedCountWhenCollisionsExceedTheBudget() {
        // FR-008 / US2 scenario 3: 27 occurrences → 26 merge events; budget limit 25 →
        // 25 sampled, 1 omitted, total 26.
        List<Artifact> flood = java.util.stream.IntStream.range(0, 27)
                .mapToObj(i -> artifactAt("java.class:com.example.Flood", "java.class", "Flood", "module-" + i,
                        "module-" + i + "/src/test/java/com/example/Flood.java:L1-L2"))
                .toList();
        RetrievalPlugin plugin = plugin("flood-plugin", List.of((root, context) -> flood), List.of());

        IndexingManifest manifest = coordinator(plugin).index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals("index.duplicate_artifact_merged"))
                .hasSize(25);
        assertThat(manifest.diagnosticSummaries())
                .contains(new DiagnosticSummary("index.duplicate_artifact_merged", 25, 1, 26));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("java.class:com.example.Flood"))
                .singleElement()
                .satisfies(artifact -> assertThat(artifact.fields().get("duplicateOccurrenceCount")).hasToString("27"));
    }

    @Test
    void cleanProjectWithNoDuplicatesEmitsNoMergeDiagnosticAndIsUnchanged() {
        // FR-009: the no-collision path is a no-op — no diagnostic, no occurrence field.
        Artifact only = artifactAt("java.class:com.example.OnlyOne", "java.class", "OnlyOne", "module-a",
                "module-a/src/main/java/com/example/OnlyOne.java:L1-L2");
        RetrievalPlugin plugin = plugin("clean-plugin",
                List.of((root, context) -> List.of(only)), List.of());
        IndexingCoordinator coordinator = coordinator(plugin);

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(1);
        assertThat(manifest.diagnostics())
                .noneMatch(diagnostic -> diagnostic.code().equals("index.duplicate_artifact_merged"));
        assertThat(manifest.diagnosticSummaries())
                .noneMatch(summary -> summary.code().equals("index.duplicate_artifact_merged"));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .filteredOn(artifact -> artifact.id().equals("java.class:com.example.OnlyOne"))
                .singleElement()
                .satisfies(artifact -> assertThat(artifact.fields()).doesNotContainKey("duplicateOccurrenceCount"));
    }

    private IndexingCoordinator coordinator(RetrievalPlugin... plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugins));
    }

    private RetrievalPlugin plugin(String id, List<ArtifactExtractor> artifactExtractors, List<LinkExtractor> linkExtractors) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return artifactExtractors;
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return linkExtractors;
            }
        };
    }

    private ArtifactExtractor failingArtifactExtractor() {
        return (root, context) -> {
            throw new IllegalStateException("artifact boom");
        };
    }

    private LinkExtractor failingLinkExtractor() {
        return context -> {
            throw new IllegalStateException("link boom");
        };
    }

    private Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("edge-test", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                name + " search", evidence.sourcePath() + ":L1-L2", Map.of(), "edge-test",
                "fixture-generation", List.of(evidence));
    }

    private Artifact artifactAt(String id, String kind, String name, String module, String sourceLocation) {
        Evidence evidence = new Evidence("edge-test", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 2, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, module, name, "com.example." + name, "summary " + name,
                name + " search", sourceLocation, Map.of(), "edge-test", "fixture-generation", List.of(evidence));
    }

    private Artifact artifactWithEvidence(String id, String kind, String module, String name, int evidenceCount,
            String pathPrefix) {
        List<Evidence> evidence = java.util.stream.IntStream.range(0, evidenceCount)
                .mapToObj(i -> new Evidence("edge-test", pathPrefix + "/E" + i + ".java", 1, 2, name + i,
                        "fixture", Confidence.EXACT))
                .collect(java.util.stream.Collectors.toUnmodifiableList());
        return new Artifact(id, kind, module, name, "com.example." + name, "summary " + name,
                name + " search", pathPrefix + "/E0.java:L1-L2", Map.of(), "edge-test", "fixture-generation", evidence);
    }

    private Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("edge-test", "src/link.xml", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                type, Map.of(), "edge-test", "fixture-generation", List.of(evidence));
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "inspect fixture", "fixture-generation", "edge-test");
    }

    private static final class LuceneArtifactSearchAfterLoad extends LuceneArtifactSearch {
        private LuceneArtifactSearchAfterLoad(Path projectRoot) {
            load(IndexingCoordinator.workspacePath(projectRoot));
        }
    }
}
