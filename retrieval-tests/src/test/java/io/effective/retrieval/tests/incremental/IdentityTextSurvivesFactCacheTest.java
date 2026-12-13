package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (final review round 2, C2) — the deferred flatten must not depend on WHERE the
 * artifact's fields came from.
 *
 * <p>Before 347 the flattened {@code searchableText} was computed at extraction and stored, so the
 * incremental fact cache carried the finished string. 347 rebuilds it at Lucene write from
 * {@code fields}, and {@code SearchableText.orderedValues} sorts a map only when it is NOT sequenced.
 * The factory's sub-maps were {@code Map.of} (unordered ⇒ sorted), but the fact cache serialises with
 * Jackson, which writes them in hash-salted iteration order and reads them back as
 * {@code LinkedHashMap} — sequenced, so the sort stops applying and the same artifact flattens
 * differently after a cache round trip. Measured before the fix: {@code "… Override m v"} fresh
 * versus {@code "… v Override m"} cached. That is feature 205's byte-stability guarantee broken on
 * the incremental path, where no golden was looking.
 *
 * <p>The fix makes those sub-maps key-ordered on BOTH sides (a {@code TreeMap} serialises sorted and
 * deserialises into a {@code LinkedHashMap} in that same order), which also reproduces exactly what
 * sorting a {@code Map.of} produced pre-347.
 */
class IdentityTextSurvivesFactCacheTest {

    @Test
    void aCachedArtifactFlattensToTheSameTextAsAFreshlyExtractedOne(@TempDir Path root) throws IOException {
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>c</artifactId><version>1</version></project>
                """);
        write(root, "src/main/java/app/Annotated.java", """
                package app;

                import java.util.List;

                public class Annotated<T extends Comparable<T>> {
                    @Override
                    public String toString() {
                        return "x";
                    }

                    @SuppressWarnings("unchecked")
                    public List<T> values(String name, int count) {
                        return null;
                    }
                }
                """);

        index(root);
        var contents = FileFactCache.load(IndexingCoordinator.workspacePath(root));
        assertThat(contents)
                .as("the run must have written a fact cache, or this test proves nothing")
                .isPresent();

        List<Artifact> cached = contents.orElseThrow().entries().values().stream()
                .flatMap(entry -> entry.materializedArtifacts().stream())
                .filter(artifact -> artifact.id().contains("app.Annotated"))
                .toList();
        assertThat(cached).as("the fixture's artifacts round-tripped through the cache").isNotEmpty();

        for (Artifact artifact : cached) {
            String fromCache = SearchableText.flatten(artifact.id(), artifact.kind(), artifact.name(),
                    artifact.qualifiedName(), artifact.fields());
            String keyOrdered = SearchableText.flatten(artifact.id(), artifact.kind(), artifact.name(),
                    artifact.qualifiedName(), deepKeyOrder(artifact.fields()));

            assertThat(fromCache)
                    .as("identity text for %s must be the key-ordered flatten whether the fields came "
                            + "back from the cache or straight from the extractor — otherwise the "
                            + "first incremental run rewrites every document with different BM25 "
                            + "tokens and nothing notices", artifact.id())
                    .isEqualTo(keyOrdered);
        }
    }

    @Test
    void everyNestedFieldMapIsKeyOrderedByCONSTRUCTION(@TempDir Path root) throws IOException {
        // The round-trip test above is necessary but NOT sufficient as a pin, and both weaker forms
        // were measured before landing this one:
        //   * comparing cached text to a canonical re-ordering passes or fails on the JVM's hash
        //     salt, because Map.of's iteration order matches key order on some launches;
        //   * inspecting maps that came BACK from the cache cannot see the defect at all, since
        //     Jackson has already turned every one of them into a LinkedHashMap.
        // The deterministic observation is on the FRESHLY EXTRACTED artifact, where the map's TYPE is
        // still visible — and the type is the guarantee: a SortedMap serialises in key order and
        // deserialises in that same order, so the flatten cannot depend on which side of the cache
        // the artifact came from. Reverting to Map.of fails this on every run rather than half.
        write(root, "pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>c</artifactId><version>1</version></project>
                """);
        write(root, "src/main/java/app/Annotated.java", """
                package app;

                import java.util.List;

                public class Annotated<T extends Comparable<T>> {
                    @Override
                    public String toString() {
                        return "x";
                    }

                    @SuppressWarnings("unchecked")
                    public List<T> values(String name, int count) {
                        return null;
                    }
                }
                """);

        io.effective.retrieval.core.api.model.ProjectProfile profile =
                new io.effective.retrieval.core.api.model.ProjectProfile("test", root, List.of(),
                        List.of(), Map.of(), List.of(), Map.of(), "gen-1");
        List<Artifact> fresh = new io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, path -> true).artifacts();
        assertThat(fresh).as("the fixture produced artifacts").isNotEmpty();

        List<String> unstable = new java.util.ArrayList<>();
        for (Artifact artifact : fresh) {
            artifact.fields().values()
                    .forEach(value -> collectUnstableMaps(artifact.id(), value, unstable));
        }

        assertThat(unstable)
                .as("nested field maps whose iteration order is not defined by their KEYS. Such a map "
                        + "serialises into the fact cache in hash-salted order and comes back as a "
                        + "LinkedHashMap, so the same artifact flattens differently before and after "
                        + "the cache — silently rewriting every BM25 document on the first "
                        + "incremental run (347 final-review C2)")
                .isEmpty();
    }

    /** Records any nested map whose ordering is not key-defined. */
    private static void collectUnstableMaps(String artifactId, Object value, List<String> out) {
        if (value instanceof Map<?, ?> map) {
            if (!(map instanceof java.util.SortedMap)) {
                out.add(artifactId + " -> " + map.getClass().getSimpleName() + " " + map.keySet());
            }
            map.values().forEach(nested -> collectUnstableMaps(artifactId, nested, out));
        } else if (value instanceof List<?> list) {
            list.forEach(nested -> collectUnstableMaps(artifactId, nested, out));
        }
    }

    /** Records any nested map whose iteration order differs from its key order. */
    private static void collectUnorderedMaps(String artifactId, Object value, List<String> out) {
        if (value instanceof Map<?, ?> map) {
            List<String> asIterated = map.keySet().stream().map(String::valueOf).toList();
            List<String> asSorted = asIterated.stream().sorted().toList();
            if (!asIterated.equals(asSorted)) {
                out.add(artifactId + " -> " + asIterated);
            }
            map.values().forEach(nested -> collectUnorderedMaps(artifactId, nested, out));
        } else if (value instanceof List<?> list) {
            list.forEach(nested -> collectUnorderedMaps(artifactId, nested, out));
        }
    }

    /** The canonical ordering: every nested map re-emitted in key order. */
    private static Map<String, Object> deepKeyOrder(Map<String, Object> fields) {
        Map<String, Object> ordered = new java.util.LinkedHashMap<>();
        fields.forEach((key, value) -> ordered.put(key, canonical(value)));
        return ordered;
    }

    private static Object canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonical(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(IdentityTextSurvivesFactCacheTest::canonical).toList();
        }
        return value;
    }

    private static void index(Path root) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(root);
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
