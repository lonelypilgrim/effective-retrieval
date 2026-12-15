package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceipt;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 579. Facts are per-file safe, but a diagnostic may require two accepted files. */
class StrictIncrementalDiagnosticsTest {
    private static final String LEFT = "src/Left.java";
    private static final String RIGHT = "src/Right.java";
    private static final List<String> BOTH = List.of(LEFT, RIGHT);
    private static final String CONFLICT = "fixture.ambiguous_handler";
    private static final String UNRESOLVED = "fixture.unresolved";
    private static final String PLUGIN = "handlers";

    @TempDir Path root;
    private final LuceneArtifactSearch search = new LuceneArtifactSearch();
    private final List<List<String>> extracted = new ArrayList<>();
    private final List<List<String>> linked = new ArrayList<>();

    @BeforeEach
    void sources() throws IOException {
        Files.createDirectories(root.resolve("src"));
        write(LEFT, "send");
        write(RIGHT, "save");
    }

    @AfterEach
    void close() {
        search.close();
    }

    @Test
    void previouslySilentExtractorFindsConflictAndClearsBothReceiptsOnResolution() throws IOException {
        IndexingCoordinator coordinator = coordinator(true);
        IndexingManifest baseline = coordinator.index(root, true);
        assertThat(status(baseline).diagnostics()).extracting(Diagnostic::code).containsExactly("role.classification_unknown");
        assertThat(status(baseline).diagnosticSummaries()).isEmpty();
        assertThat(receipts(baseline)).isEmpty();

        write(RIGHT, "send");
        IndexingManifest conflict = coordinator.index(root);
        assertDelta(conflict);
        assertThat(extracted).containsExactly(BOTH, BOTH);
        assertThat(linked).containsExactly(BOTH, BOTH);
        assertThat(status(conflict).artifactCount()).isEqualTo(2);
        assertThat(conflict.diagnostics()).extracting(Diagnostic::message)
                .noneMatch(message -> message.contains("unchanged file(s) reloaded from cache"));
        assertConflict(conflict);
        assertThat(receipts(conflict)).extracting(SkipReceipt::path).containsExactly(LEFT, RIGHT);
        assertThat(conflict.coverageCensus().receiptSummary().rowsByPlugin()).isEqualTo(Map.of(PLUGIN, 2));
        assertThat(cache().entries().get(LEFT).materializedArtifacts()).extracting(Artifact::id)
                .containsExactly("java.method:Left#send()");

        // The old receipt on the unchanged file would survive ordinary incremental carry.
        write(RIGHT, "post");
        IndexingManifest resolved = coordinator.index(root);
        assertDelta(resolved);
        assertThat(status(resolved).diagnostics()).extracting(Diagnostic::code).containsExactly("role.classification_unknown");
        assertThat(status(resolved).diagnosticSummaries()).isEmpty();
        assertThat(resolved.diagnosticSummaries()).extracting(DiagnosticSummary::code).doesNotContain(CONFLICT);
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code).doesNotContain(CONFLICT);
        assertThat(receipts(resolved)).isEmpty();
    }

    @Test
    void signatureEditRewritesOnlyChangedDocumentAndEvictsPriorSignature() throws IOException {
        IndexingCoordinator coordinator = coordinator(true);
        IndexingManifest first = coordinator.index(root, true);
        write(RIGHT, "submit");
        IndexingManifest edited = coordinator.index(root);
        assertDelta(edited);
        assertThat(edited.generationId()).isNotEqualTo(first.generationId());
        LuceneArtifactSearch reopened = new LuceneArtifactSearch();
        try {
            reopened.loadLive(IndexingCoordinator.workspacePath(root));
            assertThat(reopened.currentGenerationId()).contains(edited.generationId());
            assertThat(reopened.getById("java.method:Right#save()")).isEmpty();
            assertThat(reopened.getById("java.method:Right#submit()").orElseThrow().generationId())
                    .isEqualTo(edited.generationId());
            assertThat(reopened.getById("java.method:Left#send()").orElseThrow().generationId())
                    .isEqualTo(first.generationId());
        } finally {
            reopened.close();
        }
    }

    @Test
    void boundedCapableLinkerResamplesUnchangedInputAndReplacesConsultedKeys() throws IOException {
        write(LEFT, "missingA");
        IndexingCoordinator coordinator = coordinator(true);
        IndexingManifest first = coordinator.index(root, true);
        assertThat(status(first).diagnosticSummaries()).containsExactly(new DiagnosticSummary(UNRESOLVED, 1, 0, 1));
        write(RIGHT, "missingB");
        IndexingManifest edited = coordinator.index(root);
        assertDelta(edited);
        assertThat(linked).containsExactly(BOTH, BOTH);
        assertThat(status(edited).diagnostics()).filteredOn(d -> d.code().equals(UNRESOLVED))
                .extracting(Diagnostic::sourceLocation).containsExactly(LEFT);
        assertThat(status(edited).diagnosticSummaries()).containsExactly(new DiagnosticSummary(UNRESOLVED, 1, 1, 2));
        assertThat(cache().resolutionKeyIndex()).isEqualTo(Map.of(
                "handler:Left#missingA()", List.of(LEFT), "handler:Right#missingB()", List.of(RIGHT)));
        assertThat(edited.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.bounded_relink_closure");

        IndexingManifest clean = coordinator.index(root, true);
        assertThat(status(edited).diagnostics()).usingRecursiveComparison()
                .ignoringFieldsMatchingRegexes(".*generationId").isEqualTo(status(clean).diagnostics());
        assertThat(status(edited).diagnosticSummaries()).isEqualTo(status(clean).diagnosticSummaries());
        assertThat(edited.diagnosticSummaries()).isEqualTo(clean.diagnosticSummaries());
    }

    @Test
    void disabledControlNarrowsBothPassesAndMissesTheConflictFoundByAForcedRebuild() throws IOException {
        IndexingCoordinator coordinator = coordinator(false);
        coordinator.index(root, true);
        write(RIGHT, "send");
        IndexingManifest ordinary = coordinator.index(root);
        assertDelta(ordinary);
        assertThat(extracted).containsExactly(BOTH, List.of(RIGHT));
        assertThat(linked).containsExactly(BOTH, List.of(RIGHT));
        assertThat(ordinary.diagnostics()).extracting(Diagnostic::code).contains("index.bounded_relink_closure");
        assertThat(status(ordinary).diagnostics()).extracting(Diagnostic::code).containsExactly("role.classification_unknown");
        assertThat(receipts(ordinary)).isEmpty();
        assertConflict(coordinator.index(root, true));
    }

    @Test
    void unchangedPluginDomainStillRecomputesTheSummaryAbsentFromItsSnapshot() throws IOException {
        String code = "fixture.no_registration";
        List<String> inspected = new ArrayList<>();
        RetrievalPlugin registry = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                var patterns = new PluginConfigKey("filePatterns", "list", List.of("Left.java"), "Registry inputs");
                return new PluginDescriptor("registry", "1", List.of(), List.of(), List.of(), List.of(),
                        List.of(code), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(patterns));
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((project, context) -> {
                    if (context.accepts(LEFT)) {
                        inspected.add(LEFT);
                        context.budgetDiagnostics(code, 1);
                        context.emitBudgeted(new Diagnostic(code, DiagnosticSeverity.WARN, "No registration",
                                List.of(), LEFT, List.of(), "Register handler.", "fixture", "registry"));
                        context.flushDiagnosticBudgets();
                    }
                    return List.of();
                });
            }
        };
        var coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(new Handlers(), registry), true);
        coordinator.index(root, true);
        assertThat(cache().unsafePluginSnapshots()).containsKey("registry");
        write(RIGHT, "submit");
        IndexingManifest edited = coordinator.index(root);
        assertDelta(edited);
        assertThat(inspected).containsExactly(LEFT, LEFT);
        assertThat(edited.diagnostics()).extracting(Diagnostic::code).containsOnlyOnce(code)
                .doesNotContain(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED);
        assertThat(edited.pluginStatuses()).filteredOn(row -> row.pluginId().equals("registry"))
                .singleElement().satisfies(row -> assertThat(row.diagnosticSummaries())
                        .containsExactly(new DiagnosticSummary(code, 1, 0, 1)));
    }

    @Test
    void missingPriorSidecarDoesNotPreventFreshReceiptsAndOlderCacheForcesRecovery() throws IOException {
        IndexingCoordinator coordinator = coordinator(true);
        IndexingManifest first = coordinator.index(root, true);
        Path workspace = IndexingCoordinator.workspacePath(root);
        Path cachePath = FileFactCache.cachePath(workspace);
        byte[] oldCache = Files.readAllBytes(cachePath);
        Files.delete(SkipReceiptSidecar.path(workspace));
        write(RIGHT, "send");
        IndexingManifest edited = coordinator.index(root);
        assertDelta(edited);
        assertThat(receipts(edited)).extracting(SkipReceipt::path).containsExactly(LEFT, RIGHT);

        Files.write(cachePath, oldCache);
        IndexingManifest recovered = coordinator.index(root);
        assertThat(recovered.generationId()).isNotIn(first.generationId(), edited.generationId());
        assertThat(recovered.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.INCREMENTAL_FALLBACK)
                .doesNotContain(IndexDiagnosticCodes.INCREMENTAL_NOOP, IndexDiagnosticCodes.INCREMENTAL_REINDEX);
        assertThat(cache().header().ownerGenerationId()).isEqualTo(recovered.generationId());
        assertConflict(recovered);
        IndexingManifest noop = coordinator.index(root);
        assertThat(noop.generationId()).isEqualTo(recovered.generationId());
        assertThat(noop.diagnostics()).extracting(Diagnostic::code).contains(IndexDiagnosticCodes.INCREMENTAL_NOOP);
        assertThat(extracted).containsExactly(BOTH, BOTH, BOTH);
        assertThat(status(noop)).isEqualTo(status(recovered));
    }

    private static void assertDelta(IndexingManifest manifest) {
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.INCREMENTAL_FALLBACK, IndexDiagnosticCodes.INCREMENTAL_NOOP);
        assertThat(manifest.diagnostics()).filteredOn(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX)
                        && d.details().containsKey("written"))
                .extracting(Diagnostic::details).containsExactly(Map.of("written", 1, "evicted", 1, "corpus", 2));
    }

    private static void assertConflict(IndexingManifest manifest) {
        DiagnosticSummary summary = new DiagnosticSummary(CONFLICT, 1, 1, 2);
        assertThat(status(manifest).diagnosticSummaries()).containsExactly(summary);
        assertThat(manifest.diagnosticSummaries()).contains(summary);
        assertThat(status(manifest).diagnostics()).filteredOn(d -> d.code().equals(CONFLICT)).singleElement().satisfies(sample -> {
            assertThat(sample.code()).isEqualTo(CONFLICT);
            assertThat(sample.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(sample.sourceLocation()).isEqualTo(LEFT);
            assertThat(sample.details()).containsEntry("handler", "send");
            assertThat(manifest.diagnostics()).filteredOn(d -> d.code().equals(CONFLICT)).containsExactly(sample);
        });
    }

    private static PluginStatus status(IndexingManifest manifest) {
        return manifest.pluginStatuses().stream().filter(row -> row.pluginId().equals(PLUGIN)).findFirst().orElseThrow();
    }

    private FileFactCache.CacheContents cache() {
        return FileFactCache.load(IndexingCoordinator.workspacePath(root)).orElseThrow();
    }

    private List<SkipReceipt> receipts(IndexingManifest manifest) {
        var summary = manifest.coverageCensus().receiptSummary();
        assertThat(summary.available()).isTrue();
        return SkipReceiptSidecar.read(IndexingCoordinator.workspacePath(root), summary.sidecarSha256())
                .orElseThrow().receipts();
    }

    private void write(String file, String name) throws IOException {
        Files.writeString(root.resolve(file), "class " + owner(file) + " { void " + name + "() {} }\n");
    }

    private static String owner(String file) {
        return Path.of(file).getFileName().toString().replace(".java", "");
    }

    private IndexingCoordinator coordinator(boolean strict) {
        return new IndexingCoordinator(search, new GraphSnapshotStore(), new IndexingManifestStore(),
                List.of(new Handlers()), strict);
    }

    /** Each method is indexed independently. Ambiguous short names skip handler binding for both files. */
    private final class Handlers implements RetrievalPlugin, LinkExtractor {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(PLUGIN, "1", List.of(), List.of(), List.of("java.method"), List.of("calls"),
                    List.of(CONFLICT, UNRESOLVED), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of(this::methods);
        }

        private List<Artifact> methods(Path project, ExtractionContext context) {
            List<String> files = BOTH.stream().filter(context::accepts).toList();
            extracted.add(files);
            List<Artifact> methods = files.stream().map(file -> method(project, file)).toList();
            if (methods.size() == 2 && methods.getFirst().name().equals(methods.getLast().name())) {
                context.budgetDiagnostics(CONFLICT, 1);
                methods.forEach(method -> context.emitBudgeted(warning(method, CONFLICT,
                        Map.of("skipReason", "ambiguous", "handler", method.name()))));
                context.flushDiagnosticBudgets();
            }
            return methods;
        }

        private Artifact method(Path project, String file) {
            try {
                String source = Files.readString(project.resolve(file));
                String name = source.substring(source.indexOf("void ") + 5, source.indexOf('('));
                String signature = owner(file) + "#" + name + "()";
                return new Artifact("java.method:" + signature, "java.method", "app", name, signature, signature,
                        source, file, Map.of(), PLUGIN, "fixture",
                        List.of(new Evidence(PLUGIN, file, 1, 1, source, "declaration", Confidence.EXACT)));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(this);
        }

        @Override
        public Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
            return Optional.of(method -> Set.of("handler:" + method.qualifiedName()));
        }

        @Override
        public boolean boundedRelinkSafe(LinkContext context) {
            return true;
        }

        @Override
        public Set<String> boundedOwnedLinkTypes(LinkContext context) {
            return Set.of("calls");
        }

        @Override
        public List<Link> extract(LinkContext context) {
            List<String> files = BOTH.stream().filter(context::accepts).toList();
            linked.add(files);
            context.budgetDiagnostics(UNRESOLVED, 1);
            for (String path : files) {
                Artifact method = context.artifacts().stream().filter(a -> path.equals(a.sourceLocation()))
                        .findFirst().orElseThrow();
                context.recordResolutionKeys(path, Set.of("handler:" + method.qualifiedName()));
                if (method.name().startsWith("missing")) {
                    context.emitBudgeted(warning(method, UNRESOLVED, Map.of("handler", method.name())));
                }
            }
            context.flushDiagnosticBudgets();
            return List.of();
        }

        private Diagnostic warning(Artifact method, String code, Map<String, Object> details) {
            return new Diagnostic(code, DiagnosticSeverity.WARN, "Cannot bind " + method.name(), List.of(method.id()),
                    method.sourceLocation(), method.evidence(), "Check handler names.", "fixture", PLUGIN, details);
        }
    }
}
