package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Feature 345 (US1) — the shared test doubles the coverage tests index with.
 *
 * <h2>Why a test-double plugin and not a shipped one</h2>
 *
 * <p>FR-028 / SC-011 allow ZERO production lines under {@code retrieval-plugin-*} on this branch, and
 * T074 checks that with {@code git diff}. A recorded-failure fixture built by making a shipped plugin
 * throw would be a production edit caught only after the fact, so every failing extractor here is a
 * double registered by the test.
 *
 * <p>Two properties of these doubles are load-bearing rather than convenient:
 *
 * <ol>
 *   <li>The descriptor declares {@code filePatterns} as a {@code List}. Two shipped plugins
 *       ({@code java-source}, {@code properties}) declare it as a BARE STRING, which
 *       {@link io.effective.retrieval.core.api.plugin.sdk.PluginTypeDomain#resolve} reads as
 *       "undeterminable" — an FR-013 domain, not a {@code *.java} one. A double copying that shape
 *       would silently land in the domain-unknown roster and never reach the demotion rules at all.</li>
 *   <li>The extractor reads a NAMED SUBDIRECTORY of the project root rather than the whole tree. That
 *       is the measured Liferay shape this feature exists for: the declared type domain matches files
 *       the extractor's effective read scope never reaches, so the domain matches {@code n > 0} files
 *       and the run publishes zero artifacts.</li>
 * </ol>
 */
public final class CoverageFixtures {

    /**
     * Where the Phase-1 fixture trees live. Two candidates because surefire runs with the MODULE
     * directory as cwd and the MCP / CLI modules consume this class from the core-runtime test-jar; a
     * single module-relative path would silently resolve to nothing there.
     */
    private static final List<Path> FIXTURE_ROOTS = List.of(
            Path.of("src/test/resources/index-completeness-honesty"),
            Path.of("../retrieval-core-runtime/src/test/resources/index-completeness-honesty"));

    private CoverageFixtures() {
    }

    /** Copies one Phase-1 fixture tree into a writable temp root (indexing writes a workspace into it). */
    public static void copyFixture(String name, Path destination) {
        Path source = FIXTURE_ROOTS.stream().map(root -> root.resolve(name))
                .filter(Files::isDirectory).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "fixture tree '" + name + "' not found from " + Path.of("").toAbsolutePath()));
        try (Stream<Path> tree = Files.walk(source)) {
            for (Path path : tree.sorted(Comparator.naturalOrder()).toList()) {
                Path target = destination.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(path, target);
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Feature 345 (FR-037) — rewrites the persisted manifest of {@code projectRoot} so that it keeps its
     * census-schema MARKER and loses its census: the exact "a run under this feature dropped its own
     * census" shape.
     *
     * <p>Written as a manifest rewrite rather than a hand-built record so the generation under test is a
     * REAL indexed generation — same generation id, same artifact count, same plugin roster — with
     * exactly one variable changed. A fixture that fabricated the whole manifest could satisfy FR-037's
     * predicate while proving nothing about what a real run publishes.
     *
     * <p>Asserts the marker is present before rewriting: on a generation that never carried one this
     * would silently produce the FR-021 legacy shape instead, and every assertion downstream would be
     * measuring the wrong rule.
     */
    public static void dropCensusKeepingMarker(Path projectRoot) {
        Path manifestPath = IndexingCoordinator.manifestPath(projectRoot);
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingManifest manifest = store.load(manifestPath).orElseThrow(
                () -> new IllegalStateException("no manifest at " + manifestPath + " to strip"));
        if (manifest.censusSchemaVersion() == null) {
            throw new IllegalStateException("manifest at " + manifestPath + " carries no census-schema "
                    + "marker, so stripping its census produces the FR-021 legacy shape, not FR-037");
        }
        store.save(manifestPath, new IndexingManifest(manifest.generationId(), manifest.artifactCount(),
                manifest.kindCounts(), manifest.pluginStatuses(), manifest.diagnostics(),
                manifest.diagnosticSummaries(), manifest.completedAt(), manifest.rootOriginCounts(),
                manifest.profileRoots(), manifest.linkCount(), manifest.linkTypeCounts(),
                manifest.activePlugins(), manifest.elapsedMillis(), manifest.graphLinkCount(),
                manifest.frameworkSelections(), manifest.engineIndexSchemaVersion(),
                manifest.luceneMajorMinor(), manifest.producerBuild(), manifest.censusSchemaVersion(),
                null));
    }

    /** Writes a compilable-looking Java file at a project-relative path, creating parents. */
    public static void writeJava(Path root, String relativePath) {
        try {
            Path file = root.resolve(relativePath);
            Files.createDirectories(file.getParent());
            String simpleName = file.getFileName().toString().replace(".java", "");
            Files.writeString(file, "package app; public class " + simpleName + " {}");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** A coordinator over exactly the supplied plugins, with real Lucene / snapshot / manifest stores. */
    public static IndexingCoordinator coordinator(RetrievalPlugin... plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugins));
    }

    /**
     * A plugin whose declared type domain is {@code filePatterns} and whose extractor emits one artifact
     * per {@code .java} file found under {@code readSubdirectory}.
     *
     * <p>Point {@code readSubdirectory} at a directory holding none of the matched files and the run
     * reproduces FR-015 exactly: domain matched, nothing produced.
     */
    public static RetrievalPlugin readingFrom(String pluginId, List<String> filePatterns, String readSubdirectory) {
        return plugin(pluginId, filePatterns, List.of(),
                (root, ctx) -> emitFrom(pluginId, root, readSubdirectory));
    }

    /**
     * {@link #readingFrom} that also declares {@code PER_FILE_SAFE}.
     *
     * <p>Needed by the no-op tests and nowhere else: {@code IncrementalIndexingPlan.decide} reaches
     * {@code Decision.NOOP} only when EVERY active producer declares that capability
     * ({@code anySafePlugin} plus {@code allProducersPerFileSafe}), so a second index of an unchanged
     * tree takes a FULL rebuild otherwise and the NOOP branch is never entered. Kept as its own factory
     * rather than folded into {@link #readingFrom} because these doubles read a whole subdirectory and
     * are not in fact per-file safe — the declaration is true only of the incremental router's view.
     */
    public static RetrievalPlugin perFileSafeReadingFrom(String pluginId, List<String> filePatterns,
            String readSubdirectory) {
        return plugin(pluginId, filePatterns,
                List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
                (root, ctx) -> emitFrom(pluginId, root, readSubdirectory));
    }

    /**
     * A plugin whose artifact extractor THROWS.
     *
     * <p>The throw is taken at artifact extraction ({@code IndexingCoordinator.java:736-742}), never at
     * the link-extraction catch: the link catch reinstates the plugin's cached links first, so a link
     * throw leaves {@code linkCount > 0} and {@code PluginStatusBuilder.build()} reports PARTIAL, not
     * FAILED. FR-014 needs the FAILED status, so the throw has to be here.
     */
    public static RetrievalPlugin throwing(String pluginId, List<String> filePatterns) {
        return plugin(pluginId, filePatterns, List.of(), (root, ctx) -> {
            throw new IllegalStateException("fixture: artifact extraction failed for " + pluginId);
        });
    }

    /** A plugin declaring NO {@code filePatterns} at all — the FR-013 undeterminable-domain shape. */
    public static RetrievalPlugin withoutDeclaredDomain(String pluginId, String readSubdirectory) {
        return plugin(pluginId, null, List.of(), (root, ctx) -> emitFrom(pluginId, root, readSubdirectory));
    }

    private static RetrievalPlugin plugin(String pluginId, List<String> filePatterns,
            List<String> capabilities, ArtifactExtractor extractor) {
        PluginDescriptor descriptor = new PluginDescriptor(pluginId, "0.1.0", List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), capabilities,
                filePatterns == null ? List.of()
                        : List.of(new PluginConfigKey("filePatterns", "list<string>", filePatterns,
                                "File NAME globs this fixture plugin declares as its type domain.")));
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }
        };
    }

    private static List<Artifact> emitFrom(String pluginId, Path root, String readSubdirectory) {
        Path scope = root.resolve(readSubdirectory);
        if (!Files.isDirectory(scope)) {
            return List.of();
        }
        List<Artifact> artifacts = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(scope)) {
            for (Path file : tree.filter(Files::isRegularFile).sorted(Comparator.naturalOrder()).toList()) {
                if (!file.getFileName().toString().endsWith(".java")) {
                    continue;
                }
                String relative = root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                artifacts.add(artifact(pluginId, relative));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return artifacts;
    }

    private static Artifact artifact(String pluginId, String relativePath) {
        String simpleName = relativePath.substring(relativePath.lastIndexOf('/') + 1)
                .replace(".java", "");
        // The evidence sourcePath is the project-relative walked path, so IndexingCoordinator.fileOf
        // resolves it and the file counts toward the completeness NUMERATOR.
        Evidence evidence = new Evidence(pluginId, relativePath, 1, 2, simpleName, "fixture",
                Confidence.EXACT);
        return new Artifact("java.class:" + pluginId + "." + simpleName, "java.class", "app", simpleName,
                pluginId + "." + simpleName, "summary " + simpleName, simpleName + " search",
                relativePath + ":L1-L2", Map.of(), pluginId, "fixture-generation", List.of(evidence));
    }
}
