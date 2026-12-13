package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.ArtifactSearchIndexFixture;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SnapshotBundleLowHeapTest {
    private static final long MIB = 1L << 20;
    private static final long CHILD_HEAP = 64 * MIB;
    private static final String GRAPH = "graph-snapshot.json";
    private static final String INDEX = "index-manifest.json";
    private static final String KIND = "java.class";
    private static final String PRODUCER = "snapshot-heap";
    private static final String PROFILE = "snapshot-heap-profile";
    private static final Evidence EVIDENCE = new Evidence(PRODUCER, "src/Fixture.java",
            1, 1, "fixture", PRODUCER, Confidence.EXACT);

    private Path temporary;
    private Fixture small;
    private Fixture large;

    @BeforeAll
    void prepareIndependentArchives(@TempDir Path directory) throws Exception {
        temporary = directory;
        small = fixture("small", 2, 64);
        large = fixture("large", 272, 512 * 1024);

        try (ZipFile archive = new ZipFile(large.archive().toFile())) {
            var lucene = archive.stream().filter(e -> e.getName().startsWith("lucene/artifacts/")).toList();
            long total = lucene.stream().mapToLong(ZipEntry::getSize).sum();
            long largest = lucene.stream().mapToLong(ZipEntry::getSize).max().orElseThrow();
            assertThat(total).as("actual expanded Lucene payload").isGreaterThan(128 * MIB);
            assertThat(largest).as("largest Lucene member").isLessThan(CHILD_HEAP);
            assertThat(archive.getEntry(GRAPH).getSize()).isLessThan(MIB);
            System.out.printf("RT-007 fixture: Lucene total=%d, max member=%d, graph=%d%n",
                    total, largest, archive.getEntry(GRAPH).getSize());
        }
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void largeValidBundleUsesBoundedArchiveHeap(Operation operation) throws Exception {
        exercise(operation, small);
        exercise(operation, large);
    }

    private void exercise(Operation operation, Fixture input) throws Exception {
        Path output = switch (operation) {
            case EXPORT -> temporary.resolve(input.generation() + "-export.bundle");
            case VERIFY -> temporary.resolve("unused");
            case IMPORT -> IndexingCoordinator.workspacePath(
                    Files.createDirectory(temporary.resolve(input.generation() + "-import")));
        };
        Path source = operation == Operation.EXPORT ? input.workspace() : input.archive();
        Path log = temporary.resolve(input.generation() + "-" + operation + ".log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx64m", "-cp", classpath, ArchiveChild.class.getName(), operation.name(),
                source.toString(), output.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertThat(child.waitFor(90, TimeUnit.SECONDS)).as("%s %s child completed", input.generation(), operation)
                    .isTrue();
            String transcript = Files.readString(log);
            assertThat(transcript).contains("maxHeap=" + CHILD_HEAP, "operation=" + operation);
            assertThat(child.exitValue()).as("%s %s child output:%n%s", input.generation(), operation, transcript)
                    .isZero();
            assertThat(transcript).contains("completed=" + operation);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(10, TimeUnit.SECONDS);
            }
        }

        if (operation == Operation.EXPORT) {
            assertArchive(input, output);
        }
        if (operation == Operation.IMPORT) {
            assertImportedFacts(input, output);
        }
    }

    private static void assertArchive(Fixture input, Path path) throws Exception {
        try (ZipFile archive = new ZipFile(path.toFile())) {
            List<String> expectedOrder = new ArrayList<>(input.members());
            expectedOrder.add(BundleManifest.ENTRY_NAME);
            assertThat(archive.stream().map(ZipEntry::getName).toList()).containsExactlyElementsOf(expectedOrder);
            BundleManifest manifest;
            try (var stream = archive.getInputStream(archive.getEntry(BundleManifest.ENTRY_NAME))) {
                manifest = new ObjectMapper().readValue(stream, BundleManifest.class);
            }
            assertThat(manifest).isEqualTo(new BundleManifest(BundleManifest.ENVELOPE_VERSION,
                    input.generation(), PROFILE, input.digest(), input.members()));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String name : input.members()) {
                try (var stream = new DigestInputStream(archive.getInputStream(archive.getEntry(name)), digest)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                }
            }
            assertThat(HexFormat.of().formatHex(digest.digest())).isEqualTo(input.digest());
        }
    }

    private static void assertImportedFacts(Fixture input, Path workspace) throws IOException {
        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).contains(input.generation());
        var snapshot = new GraphSnapshotStore().load(workspace.resolve(GRAPH));
        assertThat(snapshot.artifactGenerationId()).isEqualTo(input.generation());
        assertThat(snapshot.graphGenerationId()).isEqualTo(input.generation());
        assertThat(snapshot.artifacts()).extracting(Artifact::id).containsExactlyInAnyOrderElementsOf(
                input.artifacts().stream().map(Artifact::id).toList());
        assertThat(snapshot.linksUnboundedScan()).containsExactly(input.link());
        Artifact sentinel = input.artifacts().getLast();
        assertThat(snapshot.artifact(sentinel.id()).orElseThrow().evidence()).containsExactly(EVIDENCE);
        assertThat(searchFact(workspace, sentinel.id())).isEqualTo(searchFact(input.workspace(), sentinel.id()));
    }

    private static Artifact searchFact(Path workspace, String id) {
        var search = new LuceneArtifactSearch();
        try {
            search.load(workspace);
            return search.getById(id).orElseThrow();
        } finally {
            search.close();
        }
    }

    private Fixture fixture(String generation, int count, int bytesPerArtifact) throws Exception {
        Path workspace = IndexingCoordinator.workspacePath(Files.createDirectory(temporary.resolve(generation)));
        Path lucene = Files.createDirectories(workspace.resolve("lucene/artifacts"));
        List<Artifact> artifacts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = "Fixture" + i;
            artifacts.add(new Artifact(KIND + ":" + name, KIND, "fixture", name, name, name,
                    "Snapshot heap fixture " + i, "src/Fixture.java:L1-L1", Map.of(), PRODUCER,
                    generation, List.of(EVIDENCE)));
        }
        Link link = new Link("snapshot:heap:link", artifacts.getFirst().id(), artifacts.getLast().id(), "calls",
                Confidence.EXACT, "heap fixture", Map.of(), PRODUCER, generation, List.of(EVIDENCE));
        ArtifactSearchIndexFixture.writeWithStoredPayload(lucene, generation, artifacts, bytesPerArtifact);
        var graphStore = new GraphSnapshotStore();
        var graph = graphStore.build(generation, generation, artifacts, List.of(link));
        graphStore.save(workspace.resolve(GRAPH), graph);
        var fingerprint = CompatibilityFingerprint.current();
        new IndexingManifestStore().save(workspace.resolve(INDEX), new IndexingManifest(generation, count,
                Map.of(KIND, count), List.of(), List.of(), List.of(), Instant.EPOCH.toString(), Map.of(), Map.of(),
                1, Map.of("calls", 1), List.of(PRODUCER), 0, 1, Map.of(), fingerprint.engineIndexSchemaVersion(),
                fingerprint.luceneMajorMinor(), fingerprint.producerBuild()));

        List<String> members = new ArrayList<>();
        try (var files = Files.list(lucene)) {
            files.filter(f -> !f.getFileName().toString().equals("write.lock"))
                    .sorted(Comparator.naturalOrder())
                    .forEach(file -> members.add("lucene/artifacts/" + file.getFileName()));
        }
        members.add(GRAPH);
        members.add(INDEX);

        // Input for verify and import is written without the production exporter or unbounded arrays.
        Path archive = temporary.resolve(generation + ".bundle");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        String hash;
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.setLevel(Deflater.NO_COMPRESSION);
            for (String member : members) {
                zip.putNextEntry(new ZipEntry(member));
                try (var stream = new DigestInputStream(Files.newInputStream(workspace.resolve(member)), digest)) {
                    stream.transferTo(zip);
                }
                zip.closeEntry();
            }
            hash = HexFormat.of().formatHex(digest.digest());
            zip.putNextEntry(new ZipEntry(BundleManifest.ENTRY_NAME));
            zip.write(new ObjectMapper().writeValueAsBytes(new BundleManifest(BundleManifest.ENVELOPE_VERSION,
                    generation, PROFILE, hash, members)));
            zip.closeEntry();
        }
        return new Fixture(generation, workspace, archive, List.copyOf(members), hash, artifacts, link);
    }

    private enum Operation { EXPORT, VERIFY, IMPORT }

    private record Fixture(String generation, Path workspace, Path archive, List<String> members, String digest,
                           List<Artifact> artifacts, Link link) {}

    public static final class ArchiveChild {
        public static void main(String[] args) throws IOException {
            Operation operation = Operation.valueOf(args[0]);
            Path source = Path.of(args[1]);
            Path output = Path.of(args[2]);
            System.out.printf("maxHeap=%d operation=%s%n", Runtime.getRuntime().maxMemory(), operation);
            SnapshotBundleStore store = new SnapshotBundleStore();
            switch (operation) {
                case EXPORT -> store.export(source, output, PROFILE);
                case VERIFY -> requireAccepted(store.verify(source));
                case IMPORT -> requireAccepted(store.importInto(source, output, false));
            }
            System.out.println("completed=" + operation);
        }

        private static void requireAccepted(List<?> diagnostics) {
            if (!diagnostics.isEmpty()) {
                throw new AssertionError(diagnostics);
            }
        }
    }
}
