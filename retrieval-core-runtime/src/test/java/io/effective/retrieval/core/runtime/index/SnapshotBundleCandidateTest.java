package io.effective.retrieval.core.runtime.index;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.core.runtime.index.SnapshotBundleTestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

class SnapshotBundleCandidateTest {
    @TempDir Path root;
    private Path bundle;
    private Path targetRoot;
    private String g2;

    @BeforeEach
    void setUp() throws Exception {
        Path source = root.resolve("source");
        targetRoot = root.resolve("target");
        build(targetRoot, "priorAlpha");
        g2 = build(source, "candidateAlpha");
        bundle = root.resolve("candidate.zip");
        export(source, bundle, "acquired-profile");
    }

    @Test
    void sourceSwapCannotChangeBytesOrAdvisory() throws Exception {
        Path third = root.resolve("third");
        String g3 = build(third, "replacementAlpha");
        Path replacement = root.resolve("replacement.zip");
        export(third, replacement, "unchecked-profile");
        var entries = readZip(replacement);
        var metadata = bundleManifest(entries);
        entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(metadata.envelopeVersion(),
                g3, metadata.profileHash(), "0".repeat(64), metadata.members())));
        writeZip(replacement, entries);
        assertThat(codes(new SnapshotBundleStore().verify(replacement))).containsExactly("snapshot.integrity_failed");
        var opens = new AtomicInteger();
        var store = new SnapshotBundleStore(path -> {
            int number = opens.incrementAndGet();
            return new FilterInputStream(Files.newInputStream(path)) {
                @Override public void close() throws IOException {
                    super.close();
                    if (number == 1) {
                        Files.move(replacement, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            };
        }, point -> {}, BundleLimits.DEFAULT);
        try (var fixture = new GenerationFixture(targetRoot)) {
            fixture.coordinator.useBundleStore(store);
            var status = fixture.coordinator.importSnapshot(bundle, fixture.workspace(), true, "local-profile");
            assertThat(Files.exists(replacement)).isFalse();
            assertThat(bundleManifest(readZip(bundle)).generationId()).isEqualTo(g3);
            assertAll(
                    () -> assertThat(opens.get()).isEqualTo(1),
                    () -> assertThat(status.artifactGenerationId()).isEqualTo(g2),
                    () -> assertThat(GenerationPublication.inspect(targetRoot).generation()).isEqualTo(g2),
                    () -> assertThat(status.diagnostics()).anySatisfy(diagnostic -> {
                        assertThat(diagnostic.code()).isEqualTo("snapshot.profile_changed");
                        assertThat(diagnostic.message()).contains("acquired-profile").doesNotContain("unchecked-profile");
                    }));
        }
    }

    @Test
    void profileAdvisoryIsFromAcquisitionEvenIfSourceChangesAfterPromotion() throws Exception {
        var entries = readZip(bundle);
        var metadata = bundleManifest(entries);
        entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(metadata.envelopeVersion(), g2,
                "unchecked-profile", metadata.sha256(), metadata.members())));
        Path replacement = root.resolve("profile.zip");
        writeZip(replacement, entries);
        try (var fixture = new GenerationFixture(targetRoot)) {
            var status = fixture.coordinator.importSnapshot(bundle, fixture.workspace(), true, "local-profile",
                    () -> {
                        try {
                            Files.move(replacement, bundle, StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    });
            assertThat(Files.exists(replacement)).isFalse();
            assertThat(status.artifactGenerationId()).isEqualTo(g2);
            assertThat(status.diagnostics()).anySatisfy(diagnostic -> {
                assertThat(diagnostic.code()).isEqualTo("snapshot.profile_changed");
                assertThat(diagnostic.message()).contains("acquired-profile").doesNotContain("unchecked-profile");
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"digest", "bundle generation", "index generation", "graph generation",
            "graph artifact generation", "graph schema", "graph body shape", "missing committed file",
            "missing Lucene stamp", "different Lucene stamp"})
    void stagedDigestAndAllGenerationStampsMustAgree(String mismatch) throws Exception {
        var entries = readZip(bundle);
        switch (mismatch) {
            case "digest" -> entries.put(GRAPH, new byte[]{1, 2, 3});
            case "bundle generation" -> {
                var bm = bundleManifest(entries);
                entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(bm.envelopeVersion(),
                        "wrong-bundle-gen", bm.profileHash(), bm.sha256(), bm.members())));
            }
            case "index generation" -> {
                var json = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(entries.get(MANIFEST));
                json.put("generationId", "wrong-manifest-gen");
                entries.put(MANIFEST, JSON.writeValueAsBytes(json));
            }
            case "graph generation" -> changeGraph(entries, "graphGenerationId", "wrong-graph-gen");
            case "graph artifact generation" -> changeGraph(entries, "artifactGenerationId", "wrong-graph-artifact-gen");
            case "graph schema" -> changeGraph(entries, "schemaVersion", "unsupported-schema");
            case "graph body shape" -> changeGraph(entries, "artifacts", "not-an-array");
            case "missing committed file" -> {
                String file = entries.keySet().stream().filter(name -> name.endsWith(".cfs")).findFirst().orElseThrow();
                entries.remove(file);
                var bm = bundleManifest(entries);
                entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(bm.envelopeVersion(),
                        bm.generationId(), bm.profileHash(), bm.sha256(),
                        bm.members().stream().filter(name -> !name.equals(file)).toList())));
            }
            case "missing Lucene stamp", "different Lucene stamp" -> {
                Path tmp = root.resolve("lucene-stamp");
                Files.createDirectories(tmp);
                for (var entry : entries.entrySet()) {
                    if (entry.getKey().startsWith("lucene/artifacts/")) {
                        Files.write(tmp.resolve(Path.of(entry.getKey()).getFileName()), entry.getValue());
                    }
                }
                try (var dir = org.apache.lucene.store.FSDirectory.open(tmp);
                     var writer = new org.apache.lucene.index.IndexWriter(dir, new org.apache.lucene.index.IndexWriterConfig())) {
                    var commits = mismatch.startsWith("missing") ? java.util.Map.<String, String>of()
                            : java.util.Map.of("generationId", "different-lucene-gen");
                    writer.setLiveCommitData(commits.entrySet());
                    writer.commit();
                }
                entries.keySet().removeIf(name -> name.startsWith("lucene/artifacts/"));
                try (var paths = Files.list(tmp)) {
                    for (Path file : paths.filter(path -> !path.getFileName().toString().equals("write.lock")).toList()) {
                        entries.put("lucene/artifacts/" + file.getFileName(), Files.readAllBytes(file));
                    }
                }
                var bm = bundleManifest(entries);
                entries.put(BUNDLE, JSON.writeValueAsBytes(new BundleManifest(bm.envelopeVersion(),
                        bm.generationId(), bm.profileHash(), bm.sha256(),
                        entries.keySet().stream().filter(name -> !name.equals(BUNDLE)).toList())));
            }
            default -> throw new AssertionError(mismatch);
        }
        if (!mismatch.equals("digest")) {
            redigest(entries);
        }
        Path malformed = root.resolve("malformed.zip");
        writeZip(malformed, entries);
        var store = new SnapshotBundleStore();
        Path existing = IndexingCoordinator.workspacePath(targetRoot);
        Path blank = IndexingCoordinator.workspacePath(Files.createDirectory(root.resolve("blank")));
        var before = inventory(existing);
        var verified = codes(store.verify(malformed));
        var refusedExisting = codes(store.importInto(malformed, existing, true));
        var refusedBlank = codes(store.importInto(malformed, blank, false));
        String expected = mismatch.equals("digest") ? "snapshot.integrity_failed" : "snapshot.generation_incoherent";
        assertAll(
                () -> assertThat(verified).containsExactly(expected),
                () -> assertThat(refusedExisting).containsExactly(expected),
                () -> assertThat(refusedBlank).containsExactly(expected),
                () -> assertThat(inventory(existing)).isEqualTo(before),
                () -> assertThat(inventory(blank)).isEmpty());
    }

    private static void changeGraph(java.util.Map<String, byte[]> entries, String field, String value) throws IOException {
        byte[] graph = entries.get(GRAPH);
        try (var gz = new GZIPInputStream(new ByteArrayInputStream(graph))) {
            var json = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(gz);
            json.put(field, value);
            var encoded = new ByteArrayOutputStream();
            try (var gzip = new GZIPOutputStream(encoded)) {
                gzip.write(JSON.writeValueAsBytes(json));
            }
            entries.put(GRAPH, encoded.toByteArray());
        }
    }
}
