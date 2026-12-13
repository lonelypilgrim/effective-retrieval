package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T022/T023, FR-013/FR-014): the manifest-derived fast path
 * ({@link ManifestStatusReader#manifestDerived}) MUST compare the sidecar fingerprint it already loads and
 * return INCOMPATIBLE on mismatch (not unconditionally FRESH), and disambiguate corrupt (present-unparseable)
 * from absent.
 */
class ManifestStatusReaderFingerprintTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private final ManifestStatusReader reader = new ManifestStatusReader();

    @Test
    void incompatibleFingerprintYieldsIncompatibleNotFresh() throws Exception {
        stageFreshIndex();
        setFingerprint("1", "10.1", "effective-retrieval/1");

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().stream()
                .filter(x -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(x.code()))
                .findFirst().orElseThrow();
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_FOUND_LUCENE, "10.1");
    }

    @Test
    void compatibleFingerprintYieldsFreshWithNoCompatibilityDiagnostic() throws Exception {
        stageFreshIndex();

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
    }

    @Test
    void missingMetadataManifestYieldsIncompatible() throws Exception {
        stageFreshIndex();
        setFingerprint(null, null, null);

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().stream()
                .filter(x -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(x.code()))
                .findFirst().orElseThrow();
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_MISSING_METADATA);
    }

    @Test
    void presentButCorruptManifestYieldsIncompatibleNotMaskedAsNotIndexed() throws Exception {
        stageFreshIndex();
        Files.writeString(IndexingCoordinator.manifestPath(projectRoot), "{not-json broken");

        RetrievalStatus status = reader.manifestDerived(projectRoot, null, null).orElseThrow();

        assertThat(status.freshness()).isEqualTo("INCOMPATIBLE");
        Diagnostic d = status.diagnostics().stream()
                .filter(x -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(x.code()))
                .findFirst().orElseThrow();
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_COMPONENT,
                IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_MANIFEST);
    }

    @Test
    void absentManifestYieldsEmptyOptionalForNotIndexed() throws Exception {
        // No index staged → no manifest file → Optional.empty() (caller renders NOT_INDEXED). Corrupt ≠ absent.
        assertThat(reader.manifestDerived(projectRoot, null, null)).isEmpty();
    }

    private void stageFreshIndex() throws Exception {
        write(projectRoot.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>"
                + "<packaging>jar</packaging></project>");
        write(projectRoot.resolve("src/main/java/OrderQuery.java"), "class OrderQuery {}");
        RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(projectRoot).indexProject(projectRoot);
    }

    private void setFingerprint(String engine, String lucene, String producer) throws Exception {
        Path file = IndexingCoordinator.manifestPath(projectRoot);
        ObjectNode root = (ObjectNode) MAPPER.readTree(file.toFile());
        apply(root, "engineIndexSchemaVersion", engine);
        apply(root, "luceneMajorMinor", lucene);
        apply(root, "producerBuild", producer);
        Files.writeString(file, MAPPER.writeValueAsString(root));
    }

    private static void apply(ObjectNode root, String key, String value) {
        if (value == null) {
            root.remove(key);
        } else {
            root.put(key, value);
        }
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("msr-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:OrderQuery",
                    "java.class", "root", "OrderQuery", "OrderQuery", "OrderQuery", "OrderQuery",
                    "src/main/java/OrderQuery.java:L1-L1", Map.of(), "msr-fixture", "fixture-generation",
                    List.of(new Evidence("msr-fixture", "src/main/java/OrderQuery.java", 1, 1,
                            "class OrderQuery", "fixture", Confidence.EXACT)))));
        }
    }
}
