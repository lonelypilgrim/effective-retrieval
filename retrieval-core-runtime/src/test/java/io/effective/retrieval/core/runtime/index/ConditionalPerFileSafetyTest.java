package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #4 (FR-011): per-file safety is decided per generation. A per-file-safe plugin whose
 * last generation read another project file (an annotation constant folded from it, or a name no file bound)
 * is re-extracted over every file until a generation of it reads none; a plugin that never does keeps the
 * changed-files-only fast path. The same record keeps a cross-file plugin out of feature 164's type-domain
 * snapshot reuse, whose domain cannot see the file the value came from.
 */
class ConditionalPerFileSafetyTest {
    private static final String SITE = "src/Site.java";
    private static final String CONSTANTS = "src/Constants.java";
    private static final String READER = "constant-reader";
    private static final String PLAIN = "plain-files";
    private static final String UNSAFE = "unsafe-reader";
    private static final String READER_ID = "java.class:Site";
    private static final String UNSAFE_ID = "java.class:UnsafeSite";

    @TempDir
    Path root;

    private boolean readerCrossFile;
    private boolean unsafeCrossFile;
    private final AtomicInteger readerSiteExtractions = new AtomicInteger();

    // ---- the headline: a stale cross-file value is not reloaded from the cache ----

    @Test
    void aCrossFileValueIsRecomputedWhenOnlyTheFileItReadChanged() throws IOException {
        readerCrossFile = true;
        IndexingCoordinator coordinator = coordinator(false);
        write(CONSTANTS, "v1");
        write(SITE, "site");
        coordinator.index(root);
        assertThat(header().crossFileProducerIds()).containsExactly(READER);
        assertThat(servedName(READER_ID)).isEqualTo("v1");

        write(CONSTANTS, "v2");
        IndexingManifest second = coordinator.index(root);
        assertThat(servedName(READER_ID)).as("re-extracted, not reloaded from the cache").isEqualTo("v2");
        assertThat(readerSiteExtractions).hasValue(2);
        assertThat(codes(second)).as("narrowing keeps the incremental path").contains(IndexDiagnosticCodes.INCREMENTAL_REINDEX)
                .doesNotContain(IndexDiagnosticCodes.INCREMENTAL_FALLBACK);
        assertThat(second.diagnostics()).filteredOn(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS))
                .singleElement().satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
                    assertThat(d.details()).containsEntry("pluginIds", List.of(READER));
                });
        assertThat(rawCacheJson()).contains("\"crossFileProducerIds\"");
    }

    @Test
    void aPluginThatReadsNoOtherFileKeepsTheChangedFilesOnlyPath() throws IOException {
        IndexingCoordinator coordinator = coordinator(false);
        write(CONSTANTS, "v1");
        write(SITE, "site");
        coordinator.index(root);
        assertThat(header().crossFileProducerIds()).isEmpty();
        assertThat(rawCacheJson()).as("an empty set is not written; absent reads as empty")
                .doesNotContain("crossFileProducerIds");

        write(CONSTANTS, "v2");
        IndexingManifest second = coordinator.index(root);
        assertThat(readerSiteExtractions).as("Site unchanged: reloaded from the cache").hasValue(1);
        assertThat(codes(second)).contains(IndexDiagnosticCodes.INCREMENTAL_REINDEX)
                .doesNotContain(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS);
    }

    @Test
    void aGenerationThatReadsNoOtherFileReturnsThePluginToSafety() throws IOException {
        readerCrossFile = true;
        IndexingCoordinator coordinator = coordinator(false);
        write(CONSTANTS, "v1");
        write(SITE, "site");
        coordinator.index(root);

        readerCrossFile = false;  // the edit below removes the constant reference
        write(SITE, "site literal");
        IndexingManifest narrowed = coordinator.index(root);
        assertThat(codes(narrowed)).contains(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS);
        assertThat(header().crossFileProducerIds()).as("recomputed over every file, none cross-file").isEmpty();

        int before = readerSiteExtractions.get();
        write(CONSTANTS, "v2");
        IndexingManifest restored = coordinator.index(root);
        assertThat(codes(restored)).doesNotContain(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS);
        assertThat(readerSiteExtractions).as("back on the changed-files-only path").hasValue(before);
    }

    @Test
    void anUnchangedTreeIsNoNoOpWhileAPluginIsCrossFile() throws IOException {
        write(CONSTANTS, "v1");
        write(SITE, "site");
        IndexingCoordinator control = coordinator(false);
        control.index(root);
        assertThat(codes(control.index(root))).as("control: every producer safe").contains(IndexDiagnosticCodes.INCREMENTAL_NOOP);

        readerCrossFile = true;
        control.index(root, true);  // a generation that reads Constants
        IndexingManifest unchanged = control.index(root);
        assertThat(codes(unchanged)).doesNotContain(IndexDiagnosticCodes.INCREMENTAL_NOOP);
        assertThat(fallbackReason(unchanged)).isEqualTo("unchanged_tree_cross_file_producer");
    }

    @Test
    void aCrossFileUnsafePluginIsNeverReusedFromItsTypeDomainSnapshot() throws IOException {
        unsafeCrossFile = true;
        IndexingCoordinator coordinator = coordinator(true);
        write(CONSTANTS, "v1");
        write(SITE, "site");
        coordinator.index(root);
        assertThat(header().crossFileProducerIds()).containsExactly(UNSAFE);

        write(CONSTANTS, "v2");  // outside the unsafe plugin's declared domain (Site.java only)
        IndexingManifest second = coordinator.index(root);
        assertThat(servedName(UNSAFE_ID)).isEqualTo("v2");
        assertThat(codes(second)).doesNotContain(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED)
                .contains(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTED);
    }

    @Test
    void anUnsafePluginThatReadsNoOtherFileStillReusesItsSnapshot() throws IOException {
        IndexingCoordinator coordinator = coordinator(true);
        write(CONSTANTS, "v1");
        write(SITE, "site");
        coordinator.index(root);

        write(CONSTANTS, "v2");
        assertThat(codes(coordinator.index(root))).contains(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED);
    }

    @Test
    void theHeaderDefaultsToNoCrossFileProducers() {
        assertThat(new FileFactCache.CacheHeader("s", "i", List.of(READER), "h").crossFileProducerIds()).isEmpty();
        assertThat(new FileFactCache.CacheHeader("s", "i", List.of(READER), "h", "g", null).crossFileProducerIds())
                .isEmpty();
    }

    // ---- fixture ----

    private IndexingCoordinator coordinator(boolean withUnsafe) {
        List<RetrievalPlugin> plugins = new ArrayList<>(List.of(plain(), reader()));
        if (withUnsafe) {
            plugins.add(unsafe());
        }
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore(),
                plugins);
    }

    private RetrievalPlugin plain() {
        return plugin(PLAIN, List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of(), (project, context) -> {
            List<Artifact> out = new ArrayList<>();
            for (String file : List.of(SITE, CONSTANTS)) {
                if (context.accepts(file) && Files.exists(root.resolve(file))) {
                    out.add(fact("java.class:" + file, file, file, PLAIN));
                }
            }
            return out;
        });
    }

    private RetrievalPlugin reader() {
        return plugin(READER, List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of(), (project, context) -> {
            if (!context.accepts(SITE) || !Files.exists(root.resolve(SITE))) {
                return List.of();
            }
            readerSiteExtractions.incrementAndGet();
            return List.of(fact(READER_ID, value(context, readerCrossFile), SITE, READER));
        });
    }

    private RetrievalPlugin unsafe() {
        PluginConfigKey domain = new PluginConfigKey("filePatterns", "list", List.of(SITE), "Site only");
        return plugin(UNSAFE, List.of(), List.of(domain), (project, context) -> {
            if (!context.accepts(SITE) || !Files.exists(root.resolve(SITE))) {
                return List.of();
            }
            return List.of(fact(UNSAFE_ID, value(context, unsafeCrossFile), SITE, UNSAFE));
        });
    }

    /** The site's value: Constants.java's text when the site refers to it (recording the dependence). */
    private String value(ExtractionContext context, boolean crossFile) {
        if (!crossFile) {
            return read(SITE);
        }
        Path constants = root.resolve(CONSTANTS);
        assertThat(context.acceptsProjectInput(root, constants)).isTrue();
        context.recordProjectInputDependence();
        return read(CONSTANTS);
    }

    private RetrievalPlugin plugin(String id, List<String> capabilities, List<PluginConfigKey> schema,
            ArtifactExtractor extractor) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1", List.of(), List.of(), List.of("java.class"), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), capabilities, schema);
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private static Artifact fact(String id, String name, String file, String producer) {
        return new Artifact(id, "java.class", "app", name, "app." + id, name, name, file + ":L1-L1", Map.of(),
                producer, "fixture", List.of(new Evidence(producer, file, 1, 1, file, "fixture", Confidence.EXACT,
                        null)));
    }

    private void write(String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private String read(String file) {
        try {
            return Files.readString(root.resolve(file));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private FileFactCache.CacheHeader header() {
        return FileFactCache.load(IndexingCoordinator.workspacePath(root)).orElseThrow().header();
    }

    private String rawCacheJson() throws IOException {
        try (var files = Files.list(IndexingCoordinator.workspacePath(root))) {
            Path cache = files.filter(path -> path.getFileName().toString().startsWith("fact-cache")).findFirst()
                    .orElseThrow();
            byte[] bytes = Files.readAllBytes(cache);
            if (bytes.length > 1 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b) {
                try (var in = new GZIPInputStream(new java.io.ByteArrayInputStream(bytes))) {
                    bytes = in.readAllBytes();
                }
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private String servedName(String id) {
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(artifact -> artifact.id().equals(id)).map(Artifact::name).findFirst().orElseThrow();
    }

    private static List<String> codes(IndexingManifest manifest) {
        return manifest.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static String fallbackReason(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK))
                .map(d -> String.valueOf(d.details().get("reason"))).findFirst().orElse("<no fallback>");
    }
}
