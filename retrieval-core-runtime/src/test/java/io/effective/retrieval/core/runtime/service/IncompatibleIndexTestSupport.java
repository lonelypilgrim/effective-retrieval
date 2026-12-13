package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Feature 174: shared staging for the incompatible-index test matrix. Indexes a tiny real project (so the
 * Lucene dir + graph snapshot + manifest all exist and are loadable), then exposes helpers to tamper the
 * manifest's fingerprint or corrupt the manifest/Lucene dir, and to build a fresh {@link RetrievalService}
 * over the staged workspace.
 */
final class IncompatibleIndexTestSupport {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private IncompatibleIndexTestSupport() {
    }

    /** Index a tiny real project so the on-disk workspace is FRESH and loadable. */
    static void stageFreshIndex(Path projectRoot) throws Exception {
        write(projectRoot.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>"
                + "<packaging>jar</packaging></project>");
        write(projectRoot.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot).indexProject(projectRoot);
    }

    /** The shared fixture plugin (one java.class artifact) — reused by recovery/rebuild tests. */
    static RetrievalPlugin fixturePlugin() {
        return new FixturePlugin();
    }

    /** Build a fresh, unloaded RetrievalService over the staged workspace (a fresh load path each call). */
    static RetrievalService freshService(Path projectRoot) {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    /** Overwrite the persisted manifest's three fingerprint fields with the supplied values (null ⇒ remove). */
    static void setManifestFingerprint(Path projectRoot, String engine, String lucene, String producer)
            throws Exception {
        Path file = IndexingCoordinator.manifestPath(projectRoot);
        ObjectNode root = (ObjectNode) MAPPER.readTree(file.toFile());
        applyField(root, "engineIndexSchemaVersion", engine);
        applyField(root, "luceneMajorMinor", lucene);
        applyField(root, "producerBuild", producer);
        Files.writeString(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    /** Remove all three fingerprint keys, simulating a pre-feature manifest. */
    static void removeManifestFingerprint(Path projectRoot) throws Exception {
        setManifestFingerprint(projectRoot, null, null, null);
    }

    /** Overwrite the manifest file with garbage JSON (present-but-unparseable). */
    static void corruptManifest(Path projectRoot) throws Exception {
        Files.writeString(IndexingCoordinator.manifestPath(projectRoot), "{not-json broken");
    }

    /** Delete the manifest file entirely (absent ≠ corrupt). */
    static void deleteManifest(Path projectRoot) throws Exception {
        Files.deleteIfExists(IndexingCoordinator.manifestPath(projectRoot));
    }

    static JsonNode readManifest(Path projectRoot) throws Exception {
        return MAPPER.readTree(IndexingCoordinator.manifestPath(projectRoot).toFile());
    }

    static Path luceneArtifactsDir(Path projectRoot) {
        return IndexingCoordinator.workspacePath(projectRoot).resolve("lucene").resolve("artifacts");
    }

    private static void applyField(ObjectNode root, String key, String value) {
        if (value == null) {
            root.remove(key);
        } else {
            root.put(key, value);
        }
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("incompat-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "incompat-fixture", "fixture-generation",
                    List.of(new Evidence("incompat-fixture", "src/main/java/OrderQuery.java", 1, 1,
                            "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
