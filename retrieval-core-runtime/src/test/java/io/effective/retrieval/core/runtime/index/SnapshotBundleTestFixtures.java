package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Diagnostic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

final class SnapshotBundleTestFixtures {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String MANIFEST = "index-manifest.json";
    static final String GRAPH = "graph-snapshot.json";
    static final String BUNDLE = BundleManifest.ENTRY_NAME;

    private SnapshotBundleTestFixtures() {}

    static String build(Path root, String marker) throws IOException {
        try (var fixture = new GenerationFixture(root)) {
            fixture.editAlpha(marker);
            var status = fixture.service.indexProject(root);
            assertThat(status.freshness()).isEqualTo("FRESH");
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(GenerationFixture.A, GenerationFixture.B);
            return status.artifactGenerationId();
        }
    }

    static void export(Path root, Path bundle, String profile) throws IOException {
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(root), bundle, profile);
    }

    static Map<String, String> inventory(Path workspace) throws IOException {
        Map<String, String> result = new TreeMap<>();
        if (Files.isDirectory(workspace)) {
            try (var files = Files.walk(workspace)) {
                for (Path path : files.filter(Files::isRegularFile).toList()) {
                    String name = workspace.relativize(path).toString();
                    if (name.equals("index-writer.lock") || name.equals("lucene/artifacts/write.lock")) {
                        continue;
                    }
                    try (var input = Files.newInputStream(path)) {
                        result.put(name, BundleDigest.sha256Hex(input));
                    }
                }
            }
        }
        return result;
    }

    /** Opaque import-owned bytes, not evidence of a run through the cluster producer. */
    static void writeClusterState(Path workspace, String generation, String mode) throws IOException {
        writeLegacyCluster(workspace, generation);
        Path state = Files.createDirectories(workspace.resolve("cluster-state"));
        for (int slot = 0; slot < 3; slot++) {
            String stateGeneration = slot == 0 ? generation : generation + "-retained-" + slot;
            JSON.writeValue(state.resolve("slot-" + slot + ".json").toFile(), Map.of(
                    "version", "cluster-state.v1", "publicationId", publicationId(slot),
                    "snapshot", emptySnapshot(stateGeneration),
                    "lineage", Map.of("generationId", stateGeneration, "entries", List.of()),
                    "projectionSignature", "fixture-projection-" + slot));
        }
        var control = new LinkedHashMap<String, Object>();
        control.put("version", "cluster-control.v1");
        control.put("mode", mode);
        control.put("current", mode.equals("ACTIVE")
                ? Map.of("slot", 0, "publicationId", publicationId(0)) : null);
        control.put("previous", mode.equals("ACTIVE")
                ? Map.of("slot", 1, "publicationId", publicationId(1)) : null);
        JSON.writeValue(state.resolve("control.json").toFile(), control);
        for (String temporary : List.of("control.tmp", "slot.tmp", "snapshot-view.tmp", "lineage-view.tmp")) {
            Files.writeString(state.resolve(temporary), "interrupted " + mode + " " + temporary + "\n");
        }
    }

    static void writeLegacyCluster(Path workspace, String generation) throws IOException {
        JSON.writeValue(workspace.resolve("cluster-snapshot.json").toFile(), emptySnapshot(generation));
        JSON.writeValue(workspace.resolve("cluster-lineage.json").toFile(),
                Map.of("generationId", generation, "entries", List.of()));
    }

    private static Map<String, Object> emptySnapshot(String generation) {
        return Map.of("version", "cluster-snapshot.v1", "generationId", generation, "clusterCount", 0,
                "artifactCount", 0, "clusters", List.of(), "memberships", Map.of());
    }

    private static String publicationId(int slot) {
        return "00000000-0000-0000-0000-00000000000" + (slot + 1);
    }

    /** Exact, reversible byte inventory plus directories and link targets; never follow links. */
    static Map<String, String> treeBytes(Path directory) throws IOException {
        var result = new TreeMap<String, String>();
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return result;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.toList()) {
                String name = directory.relativize(path).toString();
                if (Files.isSymbolicLink(path)) {
                    result.put(name, "link:" + Files.readSymbolicLink(path));
                } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    result.put(name, "<directory>");
                } else {
                    result.put(name, Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
                }
            }
        }
        return result;
    }

    static LinkedHashMap<String, byte[]> readZip(Path path) throws IOException {
        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        try (var zip = new ZipInputStream(Files.newInputStream(path))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    static void writeZip(Path path, Map<String, byte[]> entries) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    static BundleManifest bundleManifest(Map<String, byte[]> entries) throws IOException {
        return JSON.readValue(entries.get(BUNDLE), BundleManifest.class);
    }

    static void redigest(Map<String, byte[]> entries) throws IOException {
        BundleManifest old = bundleManifest(entries);
        var lucene = old.members().stream().filter(name -> name.startsWith("lucene/")).toList();
        entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(old.envelopeVersion(), old.generationId(),
                old.profileHash(), BundleDigest.digestEntries(entries, lucene), old.members())));
    }

    static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
