package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T039 (RC-005/RC-003, SC-002) — through the REAL IndexingCoordinator + full ServiceLoader plugin set,
 * index a source+apidocs fixture; assert the documents link is traversable in BOTH directions
 * (java.method ↔ javadoc.method) and a javadoc.references link is traversable; assert the new kinds are
 * searchable + gettable exactly as other kinds.
 */
class JavadocCrossPluginRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final Path FIXTURE = Path.of(
            "../retrieval-plugin-javadoc/src/test/resources/fixtures/javadoc-matrix");

    private RetrievalService indexAndLoad() throws Exception {
        copyTree(FIXTURE.resolve("src"), projectRoot.resolve("src"));
        copyTree(FIXTURE.resolve("apidocs"), projectRoot.resolve("apidocs"));

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void documentsLinkTraversableJavaMethodToJavadocMethodAndReverse() throws Exception {
        RetrievalService service = indexAndLoad();
        String javadocMethod = "javadoc.method:org.example.matrix.Api#greet(String)";
        String javaMethod = "java.method:org.example.matrix.Api#greet(String)";

        // Forward: javadoc.method --documents--> java.method (the stored direction).
        TraverseResult forward = service.traverse(new TraverseQuery(
                javadocMethod, javaMethod, 2, 10, Set.of("documents"), TraverseDirection.FORWARD));
        assertThat(forward.paths()).anyMatch(p -> p.artifactIds().contains(javaMethod));

        // Reverse: java.method <--documents-- javadoc.method (graph exposes both directions).
        TraverseResult reverse = service.traverse(new TraverseQuery(
                javaMethod, javadocMethod, 2, 10, Set.of("documents"), TraverseDirection.REVERSE));
        assertThat(reverse.paths()).anyMatch(p -> p.artifactIds().contains(javadocMethod));
    }

    @Test
    void javadocReferencesLinkIsTraversable() throws Exception {
        RetrievalService service = indexAndLoad();
        String describe = "javadoc.method:org.example.matrix.Api#describe()";
        String patient = "javadoc.class:org.example.matrix.Patient";
        TraverseResult result = service.traverse(new TraverseQuery(
                describe, patient, 2, 10, Set.of("javadoc.references"), TraverseDirection.FORWARD));
        assertThat(result.paths()).anyMatch(p -> p.artifactIds().contains(patient));
    }

    @Test
    void newKindsAreSearchableAndGettableLikeOtherKinds() throws Exception {
        RetrievalService service = indexAndLoad();
        // get a javadoc.method with its round-tripped doc-trust trio + body.
        var served = service.getArtifact("javadoc.method:org.example.matrix.Api#greet(String)").orElseThrow();
        assertThat(served.fields().get("docTrust")).isEqualTo("AUTHORITATIVE");
        assertThat((String) served.fields().get("docBody")).isNotBlank();
        // search filtered by the new kind returns the artifact.
        var results = service.searchArtifacts("greet", "javadoc.method", null,
                io.effective.retrieval.core.api.model.RetrievalControls.defaults());
        assertThat(results).anyMatch(r -> r.artifactId()
                .equals("javadoc.method:org.example.matrix.Api#greet(String)"));
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path dest = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(path, dest);
                }
            }
        }
    }
}
