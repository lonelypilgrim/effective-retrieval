package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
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
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.store.FSDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (final review round 2, I2) — no value written into {@code fields} AFTER extraction may
 * appear in the indexed identity text.
 *
 * <p>347 rebuilds that text at Lucene write, so anything the indexing path stamps onto an artifact
 * between extraction and indexing lands in the BM25 field. {@code SearchableText.POST_EXTRACT_KEYS}
 * strips the known writers, and the first version of that list enumerated three of four — a deduped
 * artifact's text gained an occurrence-count token.
 *
 * <p>Enumerating one more writer does not fix that SHAPE, so this test asserts the property instead
 * of the list: index a fixture that actually triggers the post-extract writers (duplicate ids across
 * modules, and role assignment on every artifact), then check the stored text for their VALUES. A
 * future writer leaks a value and fails here without anyone having to remember to update a list.
 */
class PostExtractValuesDoNotLeakIntoIndexTest {

    @TempDir
    Path projectRoot;

    @Test
    void neitherRolesNorDuplicateCountsReachTheIndexedText() throws IOException {
        // Two modules declaring the SAME fully-qualified type: the dedup path stamps
        // duplicateOccurrenceCount on the survivor. Role assignment runs on everything.
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>root</artifactId><version>1</version>
                <modules><module>a</module><module>b</module></modules></project>
                """);
        for (String module : List.of("a", "b")) {
            write(module + "/pom.xml", """
                    <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                    <artifactId>%s</artifactId><version>1</version></project>
                    """.formatted(module));
            write(module + "/src/main/java/app/Service.java", """
                    package app;

                    public class Service {
                        public void handle() {
                        }
                    }
                    """);
        }

        index();

        Map<String, String> stored = storedIdentityText();
        assertThat(stored)
                .as("the fixture must have produced indexed documents")
                .isNotEmpty();

        // The post-extract keys are DERIVED, not listed: whatever an artifact has after indexing that
        // it did not have fresh from the extractor IS the post-extract set, whoever added it. An
        // earlier version of this test listed the keys and asserted the text did not contain them —
        // and three of those four assertions could never fail, because the flatten emits map VALUES,
        // never keys. Deleting `duplicateOccurrenceCount` from POST_EXTRACT_KEYS would have leaked
        // the token `2` and that test would still have passed.
        io.effective.retrieval.core.api.model.ProjectProfile profile =
                new io.effective.retrieval.core.api.model.ProjectProfile("test", projectRoot, List.of(),
                        List.of(), Map.of(), List.of(),
                        Map.of("java", List.of("a/src/main/java", "b/src/main/java")), "gen-1");
        Map<String, io.effective.retrieval.core.api.model.Artifact> fresh =
                new io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor()
                        .extractWithDiagnostics(projectRoot, profile, path -> true).artifacts().stream()
                        .collect(java.util.stream.Collectors.toMap(
                                io.effective.retrieval.core.api.model.Artifact::id, a -> a, (a, b) -> a));
        assertThat(fresh).as("the fixture must extract").isNotEmpty();

        io.effective.retrieval.core.api.model.GraphSnapshot snapshot =
                new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        int checked = 0;
        for (io.effective.retrieval.core.api.model.Artifact indexed : snapshot.artifacts()) {
            io.effective.retrieval.core.api.model.Artifact original = fresh.get(indexed.id());
            String text = stored.get(indexed.id());
            if (original == null || text == null) {
                continue;
            }
            java.util.Set<String> postExtractKeys = new java.util.LinkedHashSet<>(indexed.fields().keySet());
            postExtractKeys.removeAll(original.fields().keySet());
            if (postExtractKeys.isEmpty()) {
                continue;
            }
            checked++;

            // Compare against the FRESH extractor output, not the snapshot's copy of the fields: the
            // snapshot layer reorders the top-level map, so a flatten of its fields differs from the
            // written text by ordering alone and would fail for the wrong reason. The invariant that
            // matters is that the written text equals what the EXTRACT-TIME fields flatten to.
            String expected = io.effective.retrieval.core.api.model.SearchableText.flatten(
                    original.id(), original.kind(), original.name(), original.qualifiedName(),
                    original.fields());

            assertThat(text)
                    .as("indexed text for %s must equal the flatten of its EXTRACT-TIME fields. The "
                            + "keys added afterwards here were %s; if any of them is missing from "
                            + "SearchableText.POST_EXTRACT_KEYS its VALUE lands in the BM25 text, "
                            + "which the pre-347 index could not contain", indexed.id(), postExtractKeys)
                    .isEqualTo(expected);
        }

        assertThat(checked)
                .as("at least one artifact must actually have gained a field after extraction, or "
                        + "this test asserts nothing about post-extract keys at all")
                .isGreaterThan(0);
    }

    private Map<String, String> storedIdentityText() throws IOException {
        Map<String, String> byId = new TreeMap<>();
        Path lucene = IndexingCoordinator.workspacePath(projectRoot).resolve("lucene").resolve("artifacts");
        try (FSDirectory directory = FSDirectory.open(lucene);
                DirectoryReader reader = DirectoryReader.open(directory)) {
            StoredFields fields = reader.storedFields();
            for (int doc = 0; doc < reader.maxDoc(); doc++) {
                Document document = fields.document(doc);
                String id = document.get("id");
                if (id != null) {
                    byId.put(id, String.valueOf(document.get("searchableText")));
                }
            }
        }
        return byId;
    }

    private void index() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
