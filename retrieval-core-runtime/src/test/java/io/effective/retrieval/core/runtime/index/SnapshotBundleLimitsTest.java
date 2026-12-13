package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipInputStream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class SnapshotBundleLimitsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GRAPH = "graph-snapshot.json";
    private static final String INDEX = "index-manifest.json";
    private static final String MANIFEST = BundleManifest.ENTRY_NAME;
    private static final String FOREIGN_LOCK = "lucene/artifacts/write.lock";
    private static final String LIMIT = SnapshotDiagnosticCodes.BUNDLE_LIMIT_EXCEEDED;

    @TempDir Path temporary;
    private Path source;
    private Path candidate;
    private Path target;
    private Map<String, byte[]> members;
    private byte[] decodedGraph;

    @BeforeEach
    void prepareStampedFixture() throws Exception {
        Path sourceRoot = temporary.resolve("source");
        SnapshotBundleTestFixtures.build(sourceRoot, "snapshotSource");
        source = IndexingCoordinator.workspacePath(sourceRoot);
        Path canonical = temporary.resolve("canonical.bundle");
        SnapshotBundleTestFixtures.export(sourceRoot, canonical, "limits-profile");
        members = SnapshotBundleTestFixtures.readZip(canonical);
        candidate = temporary.resolve("descriptor.bundle");

        // Padded decoded JSON exercises bytes that are read only after the valid graph IDs/body.
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(members.get(GRAPH)))) {
            var padded = new ByteArrayOutputStream();
            gzip.transferTo(padded);
            padded.write(" ".repeat(8192).getBytes(StandardCharsets.UTF_8));
            decodedGraph = padded.toByteArray();
        }
        var encodedGraph = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(encodedGraph)) {
            gzip.write(decodedGraph);
        }
        members.put(GRAPH, encodedGraph.toByteArray());
        BundleManifest manifest = JSON.readValue(members.get(MANIFEST), BundleManifest.class);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String name : manifest.members()) {
            digest.update(members.get(name));
        }
        members.put(MANIFEST, JSON.writeValueAsBytes(new BundleManifest(manifest.envelopeVersion(),
                manifest.generationId(), manifest.profileHash(), HexFormat.of().formatHex(digest.digest()),
                manifest.members())));
        members.put(FOREIGN_LOCK, new byte[32768]);
        SnapshotBundleTestFixtures.writeZip(candidate, members);

        Path targetRoot = temporary.resolve("target");
        SnapshotBundleTestFixtures.build(targetRoot, "snapshotTarget");
        target = IndexingCoordinator.workspacePath(targetRoot);
    }

    @ParameterizedTest
    @EnumSource(Budget.class)
    void consumedBytesAndEntryCountEnforceCeilings(Budget budget) throws Exception {
        long actual = measure(budget);
        assertThat(store(budget, actual).verify(candidate)).as("%s inclusive boundary", budget).isEmpty();
        var before = SnapshotBundleTestFixtures.inventory(target);
        SnapshotBundleStore tooSmall = store(budget, actual - 1);
        List<Diagnostic> verification = tooSmall.verify(candidate);
        List<Diagnostic> importing = tooSmall.importInto(candidate, target, true);
        var after = SnapshotBundleTestFixtures.inventory(target);
        SoftAssertions.assertSoftly(softly -> {
            assertLimit(softly, verification, budget, actual);
            assertLimit(softly, importing, budget, actual);
            softly.assertThat(after).as("refusal preserves G1").isEqualTo(before);
        });
    }

    @Test
    void descriptorSizesMayBeUnknownButIgnoredLockNeverReachesLivePayload() throws Exception {
        try (var zip = new ZipInputStream(Files.newInputStream(candidate))) {
            var first = zip.getNextEntry();
            assertThat(first.getSize()).isEqualTo(-1);
        }
        assertThat(new SnapshotBundleStore().verify(candidate)).isEmpty();

        // A foreign lock is counted but never staged. Lucene's existing empty lock is unrelated.
        Path blank = IndexingCoordinator.workspacePath(Files.createDirectory(temporary.resolve("blank")));
        assertThat(new SnapshotBundleStore().importInto(candidate, blank, false)).isEmpty();
        assertThat(blank.resolve(FOREIGN_LOCK)).doesNotExist();
        assertThat(Files.readAllBytes(blank.resolve(GRAPH))).isEqualTo(members.get(GRAPH));
        assertThat(Files.readAllBytes(blank.resolve(INDEX))).isEqualTo(members.get(INDEX));
    }

    @Test
    void canonicalDirectoryMarkersCountWithoutBecomingPayload() throws Exception {
        members.put("lucene/", new byte[0]);
        members.put("lucene/artifacts/", new byte[0]);
        SnapshotBundleTestFixtures.writeZip(candidate, members);
        var atLimit = store(Budget.ENTRIES, members.size());
        assertThat(atLimit.verify(candidate)).isEmpty();
        Path blank = IndexingCoordinator.workspacePath(Files.createDirectory(temporary.resolve("blank")));
        var failure = catchThrowable(() -> assertThat(atLimit.importInto(candidate, blank, false)).isEmpty());
        var refused = store(Budget.ENTRIES, members.size() - 1).verify(candidate);
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(failure).as("empty parent markers must be ignored during staging").isNull();
            assertLimit(softly, refused, Budget.ENTRIES, members.size());
        });
    }

    @Test
    void rejectsMisleadingCentralSizeDespiteValidLocalDescriptor() throws Exception {
        byte[] changed = Files.readAllBytes(candidate);
        var directory = littleEndian(changed);
        int centralStart = directory.getInt(changed.length - 6);
        assertThat(directory.getInt(centralStart)).isEqualTo(0x02014b50);
        directory.putInt(centralStart + 24, directory.getInt(centralStart + 24) - 1);
        Path inconsistent = temporary.resolve("central-lies.bundle");
        Files.write(inconsistent, changed);
        var before = SnapshotBundleTestFixtures.inventory(target);

        var verify = new SnapshotBundleStore().verify(inconsistent);
        var install = new SnapshotBundleStore().importInto(inconsistent, target, true);
        var after = SnapshotBundleTestFixtures.inventory(target);
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(verify).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE);
            softly.assertThat(install).extracting(Diagnostic::code)
                    .containsExactly(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE);
            softly.assertThat(after).isEqualTo(before);
        });
    }

    @Test
    void validZip64DirectoryHonorsSmallLimits() throws Exception {
        byte[] ordinary = Files.readAllBytes(candidate);
        var footer = littleEndian(ordinary);
        int footerOffset = ordinary.length - 22;
        assertThat(footer.getInt(footerOffset)).isEqualTo(0x06054b50);
        int entries = Short.toUnsignedInt(footer.getShort(footerOffset + 10));
        int centralSize = footer.getInt(footerOffset + 12);
        int centralStart = footer.getInt(footerOffset + 16);
        ByteBuffer zip64 = littleEndian(new byte[ordinary.length + 76]);
        zip64.put(ordinary, 0, footerOffset);
        zip64.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45);
        zip64.putInt(0).putInt(0).putLong(entries).putLong(entries).putLong(centralSize).putLong(centralStart);
        zip64.putInt(0x07064b50).putInt(0).putLong(footerOffset).putInt(1);
        zip64.putInt(0x06054b50).putInt(0).putShort((short) -1).putShort((short) -1)
                .putInt(-1).putInt(-1).putShort((short) 0);
        Path input = temporary.resolve("zip64.bundle");
        Files.write(input, zip64.array());

        assertThat(store(Budget.CENTRAL, centralSize).verify(input)).isEmpty();
        SoftAssertions.assertSoftly(softly -> assertLimit(softly,
                store(Budget.CENTRAL, centralSize - 1).verify(input), Budget.CENTRAL, centralSize));
    }

    @Test
    void failedExportKeepsPreviousDestinationAndNoTemporaryOutput() throws Exception {
        Path directory = Files.createDirectory(temporary.resolve("output"));
        Path output = directory.resolve("retained.bundle");
        Files.writeString(output, "previous bundle");
        byte[] previous = Files.readAllBytes(output);
        var failure = catchThrowable(() -> store(Budget.RAW, 1).export(source, output, "limits-profile"));
        byte[] current = Files.readAllBytes(output);
        List<Path> files;
        try (var remaining = Files.list(directory)) {
            files = remaining.toList();
        }
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(failure).isInstanceOf(IOException.class);
            softly.assertThat(current).isEqualTo(previous);
            softly.assertThat(files).containsExactly(output);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {GRAPH, INDEX, "index-writer.lock", "import-tmp-reserved/output.bundle",
            "cluster-snapshot.json", "cluster-lineage.json", "cluster-state", "cluster-state/control.json",
            "cluster-state/slot-0.json", "cluster-state/slot-1.json", "cluster-state/slot-2.json",
            "cluster-state/control.tmp", "cluster-state/slot.tmp", "cluster-state/snapshot-view.tmp",
            "cluster-state/lineage-view.tmp", "cluster-state/new/nested.bundle"})
    void exportCannotOverwriteReservedWorkspacePaths(String relative) throws Exception {
        SnapshotBundleTestFixtures.writeClusterState(source, "export-owned-history", "ACTIVE");
        Path direct = source.resolve(relative);
        Path symlink = temporary.resolve("workspace-alias");
        Files.createSymbolicLink(symlink, source);
        var before = SnapshotBundleTestFixtures.treeBytes(source);
        byte[] previous = Files.isRegularFile(direct) ? Files.readAllBytes(direct) : null;

        for (Path destination : List.of(direct, symlink.resolve(relative))) {
            var attempt = catchThrowable(() -> new SnapshotBundleStore().export(source,
                    destination, "limits-profile"));
            var after = SnapshotBundleTestFixtures.treeBytes(source);
            byte[] current = Files.isRegularFile(direct) ? Files.readAllBytes(direct) : null;
            SoftAssertions.assertSoftly(softly -> {
                softly.assertThat(attempt).as("reserved destination %s", destination).isInstanceOf(IOException.class);
                softly.assertThat(after).as("reserved target leaves every source file and directory intact")
                        .isEqualTo(before);
                softly.assertThat(current).as("reserved destination bytes").isEqualTo(previous);
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cluster-state", "cluster-state/control.json", "cluster-state/new/nested.bundle"})
    void exportCannotCreateAnAbsentClusterStateDestination(String relative) throws Exception {
        Path destination = source.resolve(relative);
        var before = SnapshotBundleTestFixtures.treeBytes(source);

        var attempt = catchThrowable(() -> new SnapshotBundleStore().export(source, destination, "limits-profile"));
        var after = SnapshotBundleTestFixtures.treeBytes(source);

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(attempt).isInstanceOf(IOException.class);
            softly.assertThat(destination).doesNotExist();
            softly.assertThat(after).isEqualTo(before);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"cluster-state", "cluster-state/control.json", "cluster-state/slot-1.json",
            "cluster-snapshot.json", "cluster-lineage.json"})
    void exportCannotReplaceADestinationAliasOfClusterHistory(String relative) throws Exception {
        SnapshotBundleTestFixtures.writeClusterState(source, "aliased-history", "INVALIDATING");
        Path reserved = source.resolve(relative);
        Path alias = Files.createSymbolicLink(temporary.resolve("aliased.bundle"), reserved);
        var before = SnapshotBundleTestFixtures.treeBytes(source);

        var attempt = catchThrowable(() -> new SnapshotBundleStore().export(source, alias, "limits-profile"));
        var after = SnapshotBundleTestFixtures.treeBytes(source);

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(attempt).isInstanceOf(IOException.class);
            softly.assertThat(Files.isSymbolicLink(alias)).isTrue();
            softly.assertThat(after).isEqualTo(before);
        });
        assertThat(Files.readSymbolicLink(alias)).isEqualTo(reserved);
        try (var paths = Files.list(temporary)) {
            assertThat(paths.map(Path::getFileName).map(Path::toString))
                    .noneMatch(name -> name.startsWith(".snapshot-export-"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {INDEX, "cluster-state/control.json", "cluster-state/new.bundle",
            "cluster-snapshot.json", "cluster-lineage.json"})
    void exportCannotOverwriteAnotherProjectsLiveState(String relative) throws Exception {
        SnapshotBundleTestFixtures.writeClusterState(target, "another-project-history", "INVALIDATING");
        var beforeTarget = SnapshotBundleTestFixtures.treeBytes(target);
        var beforeSource = SnapshotBundleTestFixtures.treeBytes(source);

        var attempt = catchThrowable(() -> new SnapshotBundleStore().export(source,
                target.resolve(relative), "limits-profile"));
        var afterTarget = SnapshotBundleTestFixtures.treeBytes(target);
        var afterSource = SnapshotBundleTestFixtures.treeBytes(source);

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(attempt).isInstanceOf(IOException.class);
            softly.assertThat(afterTarget).isEqualTo(beforeTarget);
            softly.assertThat(afterSource).isEqualTo(beforeSource);
        });
    }

    @Test
    void validExportOmitsEveryClusterStateComponentAndLeavesItsBytesUntouched() throws Exception {
        SnapshotBundleTestFixtures.writeClusterState(source, "private-cluster-history", "ACTIVE");
        var before = SnapshotBundleTestFixtures.treeBytes(source);
        Path output = temporary.resolve("without-clusters.bundle");

        new SnapshotBundleStore().export(source, output, "limits-profile");

        assertThat(new SnapshotBundleStore().verify(output)).isEmpty();
        assertThat(SnapshotBundleTestFixtures.readZip(output).keySet()).noneMatch(name ->
                name.equals("cluster-snapshot.json") || name.equals("cluster-lineage.json")
                        || name.equals("cluster-state") || name.startsWith("cluster-state/"));
        assertThat(SnapshotBundleTestFixtures.treeBytes(source)).isEqualTo(before);
    }

    private long measure(Budget budget) throws IOException {
        return switch (budget) {
            case RAW -> Files.size(candidate);
            case ENTRIES -> members.size();
            case CENTRAL -> {
                byte[] bytes = Files.readAllBytes(candidate);
                yield littleEndian(bytes).getInt(bytes.length - 10);
            }
            case NAME -> members.keySet().stream().mapToInt(name -> name.getBytes(StandardCharsets.UTF_8).length)
                    .max().orElseThrow();
            case MEMBER -> members.values().stream().mapToInt(bytes -> bytes.length).max().orElseThrow();
            case TOTAL -> members.values().stream().mapToLong(bytes -> bytes.length).sum();
            case BUNDLE_MANIFEST -> members.get(MANIFEST).length;
            case INDEX_MANIFEST -> members.get(INDEX).length;
            case GRAPH -> decodedGraph.length;
        };
    }

    private static void assertLimit(SoftAssertions softly, List<Diagnostic> diagnostics, Budget budget, long actual) {
        softly.assertThat(diagnostics).as("%s refusal with %d > %d", budget, actual, actual - 1)
                .extracting(Diagnostic::code).containsExactly(LIMIT);
        if (diagnostics.size() == 1) {
            Diagnostic diagnostic = diagnostics.getFirst();
            softly.assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
            softly.assertThat(diagnostic.message()).contains(Long.toString(actual), Long.toString(actual - 1));
            softly.assertThat(diagnostic.recommendedAction()).containsIgnoringCase("bundle");
        }
    }

    private static SnapshotBundleStore store(Budget budget, long maximum) {
        BundleLimits defaults = BundleLimits.DEFAULT;
        BundleLimits constrained = new BundleLimits(
                budget == Budget.RAW ? maximum : defaults.rawBytes(),
                budget == Budget.ENTRIES ? Math.toIntExact(maximum) : defaults.entries(),
                budget == Budget.CENTRAL ? maximum : defaults.centralBytes(),
                budget == Budget.NAME ? Math.toIntExact(maximum) : defaults.nameBytes(),
                budget == Budget.MEMBER ? maximum : defaults.memberBytes(),
                budget == Budget.TOTAL ? maximum : defaults.totalBytes(),
                budget == Budget.BUNDLE_MANIFEST ? maximum : defaults.bundleManifestBytes(),
                budget == Budget.INDEX_MANIFEST ? maximum : defaults.indexManifestBytes(),
                budget == Budget.GRAPH ? maximum : defaults.graphBytes());
        return new SnapshotBundleStore(Files::newInputStream, point -> {}, constrained);
    }

    private static ByteBuffer littleEndian(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private enum Budget { RAW, ENTRIES, CENTRAL, NAME, MEMBER, TOTAL, BUNDLE_MANIFEST, INDEX_MANIFEST, GRAPH }
}
