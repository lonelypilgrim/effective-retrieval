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
import java.util.TreeMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 472 (TQ-007, FR-005, RC-005): over a real Lucene index, a method found only by a code-shaped
 * literal in its body survives BM25 suppression at all four policy sites: the main search, the
 * graph-seed re-search, the path-excluded probe and the {@code assemble_*} seed search.
 *
 * <p>Fixture: artifacts shaped like java-source output, whose stored text is the deferred flatten of
 * their identity and structural fields (package, containing type, parameter and return types) plus
 * their body literals. {@code HqlBuilder#build} holds {@code c.patient.patientId} in a body literal, and
 * nothing in its name matches the query. {@code Util#run} shares the sub-terms ({@code patient},
 * {@code c}, {@code id}) but not the literal. Neither has name support, so before 472 both are dropped
 * and the page is empty.
 *
 * <p>The precision cases (diff gate r1, Critical) put a package, a kind, a thrown or a return type next to an
 * unknown identifier. Those words stand alone in the flatten, but they are the row's structure, not its
 * literal content, so they are never support.
 */
class VerbatimTokenSupportEndToEndTest {

    private static final String GEN = "gen-1";
    private static final String QUERY = "c.patient.patientId";
    private static final String TARGET_ID = "java.method:com.acme.data.HqlBuilder#build()";
    private static final String NOISE_ID = "java.method:com.acme.util.Util#run(Date)";
    private static final String CALLER_ID = "java.class:com.acme.data.EncounterRepository";

    @TempDir
    Path projectRoot;

    private static List<Artifact> corpus() {
        return List.of(
                member(TARGET_ID, "build", "com.acme.data.HqlBuilder#build", "com.acme.data.HqlBuilder",
                        List.of(), "java.lang.String", List.of("select c.patient.patientId from Encounter c"),
                        "src/main/java/com/acme/data/HqlBuilder.java"),
                member(NOISE_ID, "run", "com.acme.util.Util#run", "com.acme.util.Util",
                        List.of("java.util.Date"), "void", List.of("patient c id helper"),
                        "src/main/java/com/acme/util/Util.java"),
                type(CALLER_ID, "EncounterRepository", "com.acme.data.EncounterRepository",
                        "src/main/java/com/acme/data/EncounterRepository.java"));
    }

    @Test
    void mainSearchReturnsTheBodyLiteralMethodAtHeuristicConfidence() {
        RetrievalService service = indexed(List.of());

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, null, null, controls(), null);

        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(TARGET_ID);
        assertThat(response.data().get(0).matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(response.data().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
        // FR-003: the same diagnostics as a name-supported BM25 survivor (a non-empty BM25 page).
        assertThat(response.diagnostics()).containsExactly("retrieval.bm25_false_positive_risk");
    }

    @Test
    void aQueryWithoutTheLiteralIsStillSuppressedToEmpty() {
        // Same sub-terms, scattered: no composite token occurs verbatim anywhere.
        RetrievalService service = indexed(List.of());

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("c.patient.patientName", null, null, controls(), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains("retrieval.bm25_suppressed");
    }

    @Test
    void aPackageNextToAnUnknownIdentifierIsNotSupport() {
        // com.acme.data stands alone in HqlBuilder's and EncounterRepository's flatten (their packageName).
        assertSuppressedButFoundByBm25("com.acme.data NoSuchMethodXyz", TARGET_ID, CALLER_ID);
    }

    @Test
    void aKindWordIsNotSupport() {
        // java.method stands alone in every member's flatten (its kind).
        assertSuppressedButFoundByBm25("java.method NoSuchHelperXyz", TARGET_ID, NOISE_ID);
    }

    @Test
    void aThrownTypeIsNotSupport() {
        // java.io.UncheckedIOException stands alone in Util#run's flatten (its throwsTypes). A parameter
        // type is not used here: its simple name is in the id, which the 137 name test already counts.
        assertSuppressedButFoundByBm25("java.io.UncheckedIOException NoSuchReaderXyz", NOISE_ID);
    }

    @Test
    void aReturnTypeIsNotSupport() {
        // java.lang.String stands alone in HqlBuilder#build's flatten (its returnType).
        assertSuppressedButFoundByBm25("java.lang.String NoSuchFormatterXyz", TARGET_ID);
    }

    @Test
    void anAnnotationTypeNameIsNotSupportButItsValueIs() {
        // annotationValues entries are {annotation, member, value}; only the value is literal content.
        assertSuppressedButFoundByBm25("RequestMapping NoSuchHandlerXyz", TARGET_ID, NOISE_ID);

        AgentNavigationResponse<RankedResult> byValue = indexed(List.of())
                .searchArtifactsForAgent("/dliub-route", null, null, controls(), null);
        assertThat(byValue.data()).extracting(RankedResult::artifactId).containsExactly(TARGET_ID);
    }

    /** Suppressed to an empty page, while the fuzzy page proves BM25 did find the structural match. */
    private void assertSuppressedButFoundByBm25(String query, String... foundIds) {
        RetrievalService service = indexed(List.of());

        AgentNavigationResponse<RankedResult> suppressed =
                service.searchArtifactsForAgent(query, null, null, controls(), null);
        AgentNavigationResponse<RankedResult> fuzzy =
                service.searchArtifactsForAgent(query, null, null, controls().withIncludeFuzzyMatches(true), null);

        assertThat(fuzzy.data()).extracting(RankedResult::artifactId).contains(foundIds);
        assertThat(suppressed.data()).isEmpty();
        assertThat(suppressed.diagnostics()).contains("retrieval.bm25_suppressed");
    }

    @Test
    void theGraphSeedReSearchSeedsFromTheVerbatimSupportedRow() {
        // kindFilter=java.class hides the method from the visible rows, so the graph appendix can only
        // come from the kind-stripped seed re-search: EncounterRepository calls HqlBuilder#build.
        RetrievalService service = indexed(List.of(callsLink(CALLER_ID, TARGET_ID)));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                QUERY, "java.class", null, controls().withGraphExpand(true), null);

        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(CALLER_ID);
        assertThat(response.data().get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(response.data().get(0).explanation()).contains("graph-expanded from " + TARGET_ID);
    }

    @Test
    void thePathExcludedProbeRecoversTheVerbatimSupportedRow() {
        // The pathFilter excludes every candidate; the probe re-searches without it, and its policy must
        // keep the literal-holding method for the honest path_excluded_all signal to fire.
        // The probe's freshness gate needs an explicit CURRENT generation (PathExcludedAllLuceneTriggerTest).
        RetrievalService service = indexed(List.of()).withFreshness("CURRENT");
        RetrievalControls scoped = controls().withQueryFilters(
                new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/test/**")));

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, null, null, scoped, null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
    }

    @Test
    void theAssembleSeedSearchKeepsTheVerbatimSupportedRow() {
        RetrievalService service = indexed(List.of());

        RelatedContextAssembler.SeedSearchHits hits = service.seedSearch(QUERY, 5, Set.of());

        assertThat(hits.postPolicyHits()).extracting(RankedResult::artifactId).containsExactly(TARGET_ID);
        assertThat(hits.droppedCount()).isEqualTo(1);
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

    /** A java-source-shaped member: stored text is its id, so Lucene writes the full deferred flatten. */
    private static Artifact member(String id, String name, String qualifiedName, String containingType,
            List<String> parameterTypes, String returnType, List<String> bodyLiterals, String path) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", containingType);
        fields.put("packageName", containingType.substring(0, containingType.lastIndexOf('.')));
        fields.put("sourceRoot", "src/main/java");
        fields.put("parameterTypes", parameterTypes);
        fields.put("returnType", returnType);
        fields.put("throwsTypes", List.of("java.io.UncheckedIOException"));
        fields.put("bodyStringLiterals", bodyLiterals);
        Map<String, Object> mapping = new TreeMap<>();
        mapping.put("annotation", "RequestMapping");
        mapping.put("member", "path");
        // The route shares no word with the member's name (diff r2): a name word in the query would keep
        // the row by the 137 name test before verbatim support is consulted.
        mapping.put("value", "\"/" + new StringBuilder(name).reverse() + "-route\"");
        fields.put("annotationValues", List.of(mapping));
        return new Artifact(id, "java.method", "module", name, qualifiedName, "summary " + name, id, path,
                fields, "test", GEN, List.of(new Evidence("test", path, 1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static Artifact type(String id, String name, String qualifiedName, String path) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("packageName", qualifiedName.substring(0, qualifiedName.lastIndexOf('.')));
        fields.put("sourceRoot", "src/main/java");
        fields.put("imports", List.of("java.util.List"));
        return new Artifact(id, "java.class", "module", name, qualifiedName, "summary " + name, id, path,
                fields, "test", GEN, List.of(new Evidence("test", path, 1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static Link callsLink(String source, String target) {
        Evidence evidence = new Evidence("test", "src/main/java/com/acme/data/EncounterRepository.java", 5, 5,
                "EncounterRepository -> build", "fixture", Confidence.EXACT);
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", GEN, List.of(evidence));
    }
}
