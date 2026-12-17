package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentInventoryTest {
    @TempDir Path temp;
    Path root, file, workspace, cache;
    String generation;
    AgentProject project;

    @BeforeEach void publish() throws Exception {
        root = temp.toRealPath();
        workspace = root.resolve(".effective-retrieval");
        cache = FileFactCache.cachePath(workspace);
        file = root.resolve("src/main/java/Example.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class Example {}");
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        var service = RetrievalRuntimeFactory.withPlugins(List.of()).create(root);
        try {
            service.indexProject(root);
        } finally {
            service.release();
        }
        generation = GenerationPublication.inspect(root).generation();
        project = new AgentProject(root, p -> new RetrievalStatus(generation, generation,
                "FRESH", List.of(), "SUCCEEDED", p.toString(), null, null, null, null, null, null, null),
                Map.of(), List.of("er_project"), s -> s.endsWith(".java"), s -> s.endsWith(".xml"));
    }

    @Test void inventedStreamNamesCannotProduceCurrentHealth() throws Exception {
        assertThat(health().get("status")).isEqualTo("current");
        var bad=Files.writeString(root.resolve("File:stream.java"),"class Bad {}");
        assertThat(health().get("status")).isEqualTo("incomplete");
        assertThat(health().containsKey("observation")).isFalse();
        Files.delete(bad);
        assertThat(health().get("status")).isEqualTo("current");
    }

    private Map<?,?> health() {
        var page = project.project(Map.of("health", true));
        assertThat(page).containsEntry("freshness", "FRESH");
        assertThat(page).containsEntry("generation", generation);
        return (Map<?,?>) page.get("health");
    }

    private Map<String,Object> prior() {
        var observation = (Map<?,?>) health().get("observation");
        assertThat(observation.get("generation")).isEqualTo(generation);
        assertThat(observation.get("root").toString()).matches("[a-f0-9]{64}");
        assertThat(observation.get("config").toString()).matches("[a-f0-9]{64}");
        return new java.util.HashMap<>(Map.of("root", observation.get("root"),
                "config", observation.get("config"), "generation", generation));
    }

    private Map<String,Object> compare(Object prior) {
        return project.project(Map.of("baseline", prior, "health", true));
    }

    @Test void sameLengthEditAndConfigChangeAreIndependent() throws Exception {
        var before = prior();
        assertThat(health().get("status")).isEqualTo("current");
        var oldTime = Files.getLastModifiedTime(file);
        Files.writeString(file, "class Updated {}");
        Files.setLastModifiedTime(file, oldTime);
        var edit = (Map<?,?>) compare(before).get("health");
        assertThat(edit.get("status")).isEqualTo("changed");
        assertThat(edit.get("changed")).isEqualTo(1);
        assertThat(edit.get("configChanged")).isEqualTo(false);
        assertThat(edit.toString()).doesNotContain("Updated");
        Files.writeString(root.resolve("pom.xml"), "<private>secret</private>");
        var config = (Map<?,?>) compare(before).get("health");
        assertThat(config.get("configChanged")).isEqualTo(true);
        assertThat(config.get("changed")).isEqualTo(1);
        assertThat(config.toString()).doesNotContain("secret");
    }

    @Test void pathChangeAppearsAsRemovalAndAddition() throws Exception {
        var dest = root.resolve("billing/src/main/java/Renamed.java");
        Files.createDirectories(dest.getParent());
        Files.move(file, dest);
        var result = health();
        assertThat(result.get("added")).isEqualTo(1);
        assertThat(result.get("removed")).isEqualTo(1);
        assertThat(result.get("changed")).isEqualTo(0);
        assertThat(result.get("modules")).isEqualTo(Map.of("billing", 1));
    }

    @Test void excludedDirectoriesAndUnknownExtensionsDoNotChangeObservation() throws Exception {
        var before = prior();
        for (String name : List.of("build", "target", "out", "node_modules", ".cache")) {
            var folder = Files.createDirectory(file.getParent().resolve(name));
            Files.writeString(folder.resolve("NotIndexed.java"), "new");
            Files.writeString(folder.resolve("config.xml"), "new");
        }
        Files.writeString(root.resolve("notes.txt"), "out of scope");
        var same = (Map<?,?>) compare(before).get("health");
        assertThat(same.get("status")).isEqualTo("current");
        assertThat(same.get("configChanged")).isEqualTo(false);
        assertThat(same.get("observation")).isEqualTo(before);
    }

    @Test void malformedAndStaleObservationsHaveSeparateOutcomes() {
        var baseline = prior();
        assertThat(project.project(Map.of("baseline", baseline))).isEqualTo(Map.of("error", "invalid_request"));
        assertThat(compare("not an object")).isEqualTo(Map.of("error", "invalid_request"));
        baseline.put("generation", "previous");
        assertThat(compare(baseline)).isEqualTo(Map.of("error", "invalid_baseline"));
        baseline.put("generation", generation);
        baseline.put("root", "0".repeat(64));
        assertThat(compare(baseline)).isEqualTo(Map.of("error", "invalid_baseline"));
        baseline.put("config", "f".repeat(63));
        assertThat(compare(baseline)).isEqualTo(Map.of("error", "invalid_request"));
        baseline.put("extra", "ignored?");
        assertThat(compare(baseline)).isEqualTo(Map.of("error", "invalid_request"));
    }

    @Test void tooManyModulesGivesNoEqualityOrPartialSnapshot() throws Exception {
        var baseline = prior();
        for (int i=0; i<64; i++) {
            var directory = Files.createDirectory(root.resolve("m"+i));
            Files.writeString(directory.resolve("Input.java"), "class Input {}");
        }
        assertThat(health().get("status")).isEqualTo("incomplete");
        assertThat(health().get("observation")).isNull();
        assertThat(compare(baseline)).isEqualTo(Map.of("error", "baseline_unavailable"));
    }

    @Test void unindexedSymlinkCannotIntroduceAnExternalRead() throws Exception {
        var before = prior();
        Files.createSymbolicLink(root.resolve("Next.java"), file);
        assertThat(health().get("status")).isEqualTo("incomplete");
        assertThat(compare(before)).isEqualTo(Map.of("error", "baseline_unavailable"));
    }

    @Test void hardLinkedInputsFailClosed() throws Exception {
        Files.createLink(root.resolve("duplicate.java"), file);
        assertThat(health().get("status")).isEqualTo("incomplete");
    }

    @Test void specialFileIsNeverOpened() throws Exception {
        var address = java.net.UnixDomainSocketAddress.of(root.resolve("Socket.java"));
        try (var channel = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
            channel.bind(address);
            assertThat(health().get("status")).isEqualTo("incomplete");
        }
    }

    @Test void oversizedFilesAreNotADeletion() throws Exception {
        Files.write(file, new byte[2 * 1024 * 1024 + 1]);
        assertThat(health().get("status")).isEqualTo("incomplete");
        assertThat(health().get("removed")).isNull();
    }

    @Test void replacementWithTheSameBytesBetweenSamplesCannotClaimCurrent() throws Exception {
        String old=Files.readString(file);
        var calls=new AtomicInteger();
        var changing = new AgentProject(root, p -> new RetrievalStatus(generation, generation, "FRESH",
                List.of(), "SUCCEEDED", p.toString(), null, null, null, null, null, null, null),
                Map.of(), List.of("er_project"), name->{
                    if (name.equals("Example.java") && calls.incrementAndGet()==2) {
                        try {
                            Files.move(file,root.resolve(".original"));
                            Files.writeString(file,old);
                        } catch(IOException e) { throw new AssertionError(e); }
                    }
                    return name.endsWith(".java");
                }, name->name.endsWith(".xml"));
        assertThat(changing.project(Map.of("health",true)).get("health")).isEqualTo(Map.of("status","incomplete"));
        assertThat(calls.get()).isGreaterThanOrEqualTo(2);
        assertThat(Files.readString(file)).isEqualTo(old);
        assertThat(Files.isSameFile(file,root.resolve(".original"))).isFalse();
        assertThat(health().get("status")).isEqualTo("current");
    }

    @Test void treeSamplesMustMatch() {
        var count = new AtomicInteger();
        var changing = new AgentProject(root, p -> new RetrievalStatus(generation, generation, "FRESH",
                List.of(), "SUCCEEDED", p.toString(), null, null, null, null, null, null, null),
                Map.of(), List.of("er_project"), s -> s.endsWith(".java"), s -> {
                    if (s.equals("pom.xml") && count.incrementAndGet() == 2) {
                        try {
                            Files.writeString(root.resolve("pom.xml"), "replacement");
                        } catch (IOException e) {
                            throw new AssertionError(e);
                        }
                    }
                    return s.endsWith(".xml");
                });
        var result = changing.project(Map.of("health", true));
        assertThat(count.get()).isGreaterThanOrEqualTo(2);
        assertThat(result.get("health")).isEqualTo(Map.of("status","incomplete"));
    }

    private void facts(String owner, String path, String hash) throws IOException {
        var header = Map.of("cacheSchemaVersion", FileFactCache.CACHE_SCHEMA_VERSION,
                "ownerGenerationId", owner);
        var data = Map.of("header", header, "entries", Map.of(path, Map.of("contentHash", hash)));
        try (var gzip = new GZIPOutputStream(Files.newOutputStream(cache))) {
            new ObjectMapper().writeValue(gzip, data);
        }
    }

    private Map<String,String> hashes() throws Exception {
        return AgentInventory.published(workspace, generation, name -> name.endsWith(".java"));
    }

    @Test void ownerAndDigestAreValidatedBeforeComparison() throws Exception {
        String expected = FileFactCache.contentHash(Files.readAllBytes(file));
        facts(generation,"a.java",expected);
        assertThat(hashes()).containsExactlyEntriesOf(Map.of("a.java",expected));
        facts("previous", "a.java", expected);
        assertThrows(IllegalArgumentException.class, this::hashes);
        facts(generation, "a.java", "bad");
        assertThrows(IllegalArgumentException.class, this::hashes);
    }

    @ParameterizedTest
    @ValueSource(strings={"../other.java", "/tmp/Foo.java", "a//b.java", "dir/./Foo.java", "a\\b.java"})
    void neverAcceptsUnsafePublishedPaths(String path) throws Exception {
        facts(generation, path, FileFactCache.contentHash(new byte[0]));
        assertThrows(IllegalArgumentException.class, this::hashes);
    }

    @Test void generatedSourcesAreExcludedOnBothSides() throws Exception {
        facts(generation, "nested/target/Other.java", FileFactCache.contentHash(new byte[0]));
        assertThat(hashes()).isEmpty();
    }

    @Test void compressedLimitIsAppliedBeforeParsing() throws Exception {
        try (var sparse = new RandomAccessFile(cache.toFile(), "rw")) {
            sparse.setLength(192L * 1024 * 1024 + 1);
        }
        assertThrows(IllegalArgumentException.class, this::hashes);
    }

    @Test void inflatedBudgetStopsHighlyCompressibleInputs() throws Exception {
        try (var gzip = new GZIPOutputStream(Files.newOutputStream(cache))) {
            gzip.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] whitespace = new byte[1024];
            java.util.Arrays.fill(whitespace, (byte)' ');
            gzip.write(whitespace);
        }
        assertThrows(IllegalArgumentException.class, () -> {
            try (var parser = IncomingEvidence.parser(cache, 1024)) {
                while (parser.nextToken() != null) parser.skipChildren();
            }
        });
    }
}
