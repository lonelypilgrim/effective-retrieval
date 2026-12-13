package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.context.RelatedContextAssembler;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 472 (plan D4): {@code RetrievalService.literalTexts} on the Lucene and in-memory routes. */
class RetrievalServiceLiteralTextsTest {

    private static final String GEN = "gen-1";
    private static final String TARGET_ID = "java.method:com.acme.data.HqlBuilder#build()";

    @TempDir
    Path projectRoot;

    private static final String PLAIN_ID = "java.method:com.acme.util.Util#run()";

    private static List<Artifact> corpus() {
        Map<String, Object> literalFields = new LinkedHashMap<>();
        literalFields.put("packageName", "com.acme.data");
        literalFields.put("containingType", "com.acme.data.HqlBuilder");
        literalFields.put("bodyStringLiterals", List.of("select c.patient.patientId from Encounter c"));
        literalFields.put("annotationValues", List.of("/encounters"));
        return List.of(
                artifact(TARGET_ID, "build", "com.acme.data.HqlBuilder#build", literalFields,
                        "src/main/java/com/acme/data/HqlBuilder.java"),
                artifact(PLAIN_ID, "run", "com.acme.util.Util#run", Map.of("packageName", "com.acme.util"),
                        "src/main/java/com/acme/util/Util.java"));
    }

    @Test
    void bothRoutesReadTheLiteralContentAndNeverTheIdentityOrStructure() {
        RetrievalService lucene = indexed(List.of());
        RetrievalService inMemory = new RetrievalService();
        inMemory.addArtifacts(corpus());
        List<String> ids = List.of(TARGET_ID, PLAIN_ID, "java.method:absent#x()");

        Map<String, String> fromLucene = lucene.literalTexts(ids);
        Map<String, String> fromMemory = inMemory.literalTexts(ids);

        String expected = "select c.patient.patientId from Encounter c\n/encounters";
        assertThat(SearchLiteralFields.literalText(corpus().get(0).fields())).isEqualTo(expected);
        assertThat(fromLucene).containsOnly(Map.entry(TARGET_ID, expected));
        assertThat(fromMemory).containsEntry(TARGET_ID, expected);
        // The in-memory route maps a row with no literal content to "", which grants no support either.
        assertThat(fromMemory.getOrDefault(PLAIN_ID, "")).isEmpty();
        assertThat(fromLucene.get(TARGET_ID)).doesNotContain("com.acme.data").doesNotContain("java.method");
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService indexed(List<Link> links) {
        List<Artifact> artifacts = corpus();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-11-13T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String name, String qualifiedName, Map<String, Object> fields,
            String path) {
        return new Artifact(id, "java.method", "module", name, qualifiedName, "summary " + name, id, path,
                fields, "test", GEN, List.of(new Evidence("test", path, 1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static Link callsLink(String source, String target) {
        Evidence evidence = new Evidence("test", "src/main/java/com/acme/data/EncounterRepository.java", 5, 5,
                "EncounterRepository -> build", "fixture", Confidence.EXACT);
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", GEN, List.of(evidence));
    }
}
