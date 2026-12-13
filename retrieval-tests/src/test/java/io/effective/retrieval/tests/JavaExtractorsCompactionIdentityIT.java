package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 486 (TQ-008, extractor clause; FR-005, SC-002): compacting cached trees changes no fact.
 *
 * <p>The compaction mode is fixed once per JVM, so the two arms are two CLI processes over the
 * fixture {@link ParseCacheStateIndependenceIT} seeds, which has a file for every Java extractor that
 * reads the parse service: one process by default (compacted), one with
 * {@code -Der.parse.astCompaction=off}. Artifacts, links and manifest diagnostics must be identical
 * with the parse-cache INFO masked, and that INFO must differ in exactly the mode, the ratio, the
 * budget that follows from the ratio, and the message, which proves the arms really differed.
 *
 * <p>The processes run on this test JVM's class path, so no packaged jar is needed (pre-impl gate r1).
 */
class JavaExtractorsCompactionIdentityIT {

    private static final String PARSE_CACHE = "java.parse.parse-cache";

    @Test
    void compactedAndUncompactedTreesProduceTheSameIndex(@TempDir Path compacted, @TempDir Path plain)
            throws Exception {
        ParseCacheStateIndependenceIT.seed(compacted, "parseCacheHeapShare: 0.9");
        ParseCacheStateIndependenceIT.seed(plain, "parseCacheHeapShare: 0.9");

        Run nodes = index(compacted, List.of());
        Run off = index(plain, List.of("-Der.parse.astCompaction=off"));

        assertThat(nodes.info().details()).containsEntry("astCompaction", "nodes");
        assertThat(off.info().details()).containsEntry("astCompaction", "off")
                .containsEntry("retainedBytesPerSourceByte", 24);
        Map<String, Object> differing = new TreeMap<>();
        for (Map.Entry<String, Object> entry : nodes.info().details().entrySet()) {
            if (!entry.getValue().equals(off.info().details().get(entry.getKey()))) {
                differing.put(entry.getKey(), entry.getValue());
            }
        }
        assertThat(differing.keySet()).as("the INFO records differ in exactly the mode and what follows from it")
                .containsExactlyInAnyOrder("astCompaction", "retainedBytesPerSourceByte", "budgetCeilingSourceBytes");
        assertThat(off.info().details().keySet()).isEqualTo(nodes.info().details().keySet());
        assertThat(nodes.info().message()).contains("parsed trees share empty node lists");
        assertThat(off.info().message()).contains("parsed trees are not compacted");

        assertThat(nodes.artifacts()).as("the fixture produced a graph").isNotEmpty();
        assertThat(off.artifacts()).as("artifacts, canonical bytes, generation and root masked")
                .containsExactlyElementsOf(nodes.artifacts());
        assertThat(off.links()).as("links, canonical bytes, generation and root masked")
                .containsExactlyElementsOf(nodes.links());
        assertThat(off.diagnostics()).as("manifest diagnostics with the parse-cache INFO masked")
                .containsExactlyElementsOf(nodes.diagnostics());
    }

    private record Run(Diagnostic info, List<String> artifacts, List<String> links, List<String> diagnostics) {
    }

    private static Run index(Path root, List<String> jvmArgs) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx2g");
        command.addAll(jvmArgs);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"),
                "io.effective.retrieval.cli.JavaRetrievalCli", "index", root.toString()));
        Path out = Files.createTempFile("er486-index", ".out");
        Path err = Files.createTempFile("er486-index", ".err");
        try {
            Process process = new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            boolean finished = process.waitFor(5, TimeUnit.MINUTES);
            if (!finished) {
                process.destroyForcibly();
            }
            assertThat(finished).as("the index process finished").isTrue();
            assertThat(process.exitValue()).as("index exit code; stderr=%s", Files.readString(err)).isZero();
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }

        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root))
                .orElseThrow();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        String rootText = root.toAbsolutePath().normalize().toString();
        List<String> artifacts = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .map(x -> ParseCacheStateIndependenceIT.mask(GraphSnapshotStore.canonicalArtifactBytes(
                        ParseCacheStateIndependenceIT.withoutGeneration(x)), rootText))
                .sorted().toList();
        List<String> links = StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .map(x -> ParseCacheStateIndependenceIT.mask(GraphSnapshotStore.canonicalLinkBytes(
                        ParseCacheStateIndependenceIT.withoutGeneration(x)), rootText))
                .sorted().toList();
        List<String> diagnostics = manifest.diagnostics().stream()
                .filter(d -> !PARSE_CACHE.equals(d.code()))
                .map(d -> String.join("|", d.code(), String.valueOf(d.severity()), d.message(),
                        String.valueOf(d.sourceLocation()), String.valueOf(d.affectedArtifactIds()),
                        String.valueOf(new TreeMap<>(d.details()))).replace(rootText, "<root>"))
                .sorted().toList();
        List<Diagnostic> infos = manifest.diagnostics().stream().filter(d -> PARSE_CACHE.equals(d.code())).toList();
        assertThat(infos).as("one parse-cache INFO per index").hasSize(1);
        return new Run(infos.getFirst(), artifacts, links, diagnostics);
    }
}
