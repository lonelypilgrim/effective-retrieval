package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 483: the fixtures {@code RetrievalServiceNamedSubjectAnchorTest} shares with the one-off capture
 * run against the pre-483 build (the recorded {@code subject_seed} fixture and the 481 applied cursors).
 * It uses only APIs that existed before 483, so the capture compiles against that build unchanged.
 */
final class NamedAnchorFixtures {

    static final String GEN = "gen-483";
    static final String NAMED_QUERY = "lost confirms channel Orchestrator";
    static final String MEMBER_QUERY = "lost confirms channel Gamma#run";
    static final String ANCHOR = "java.class:Orchestrator";
    static final String GAMMA_RUN = "java.method:com.example.Gamma#run";

    private static final Map<String, List<StructuralAttribute>> MEMBER_PROJECTION = Map.of(
            "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));

    private NamedAnchorFixtures() {
    }

    /** subjectSeed on, expansion off; the request-side posture of feature 402's fixtures. */
    static RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, java.util.Set.of(), java.util.Set.of())
                .withSubjectSeed(true);
    }

    /** subjectSeed, memberSeed and the GRAPH appendix on: what the seed-parity scenarios run with. */
    static RetrievalControls seeding() {
        return controls().withGraphExpand(true).withMemberSeed(true).withMaxResults(4);
    }

    static RetrievalService wired(Path projectRoot, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(MEMBER_PROJECTION);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-21T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    /** The named-class corpus: {@code Orchestrator} below {@code n} members that carry more query words. */
    static List<Artifact> namedCorpus(int nonAnchors) {
        List<Artifact> corpus = new ArrayList<>();
        corpus.add(type("Orchestrator", "src/Orchestrator.java"));
        corpus.addAll(confirmsChannelMethods(nonAnchors, "orchestrator"));
        return corpus;
    }

    /** With two test methods linked to the anchor and to a member, so subject seeding injects rows. */
    static List<Artifact> namedSeedingCorpus() {
        List<Artifact> corpus = new ArrayList<>(namedCorpus(16));
        corpus.add(testMethod("CoverageProbe"));
        corpus.add(testMethod("SliceEdgeProbe"));
        return corpus;
    }

    static List<Link> namedSeedingLinks() {
        return List.of(testsLink("CoverageProbe", ANCHOR),
                testsLink("SliceEdgeProbe", "java.method:com.example.Unrelated#confirmsChannel15"));
    }

    /** The member-only corpus: {@code Gamma#run} resolves through its containing type; no class Gamma. */
    static List<Artifact> memberCorpus(boolean withProbe) {
        List<Artifact> corpus = new ArrayList<>(confirmsChannelMethods(12, "gamma run"));
        corpus.add(gammaRun());
        if (withProbe) {
            corpus.add(testMethod("GammaRunProbe"));
        }
        return corpus;
    }

    static List<Link> memberLinks() {
        return List.of(testsLink("GammaRunProbe", GAMMA_RUN));
    }

    static Artifact type(String name, String path) {
        String id = "java.class:" + name;
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary",
                name + " coordinates the " + name.toLowerCase(java.util.Locale.ROOT) + " pipeline", path,
                Map.of(), "test", GEN, List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    static Artifact gammaRun() {
        return new Artifact(GAMMA_RUN, "java.method", "root", "run", "com.example.Gamma#run", "summary",
                "run coordinates the gamma pipeline", "src/Gamma.java",
                Map.of("containingType", "com.example.Gamma"), "test", GEN,
                List.of(new Evidence("test", "src/Gamma.java", 5, 5, GAMMA_RUN, "fixture", Confidence.EXACT)));
    }

    static List<Artifact> confirmsChannelMethods(int count, String extraText) {
        List<Artifact> methods = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            String suffix = String.format("%02d", i);
            String id = "java.method:com.example.Unrelated#confirmsChannel" + suffix;
            String path = "src/Unrelated.java";
            methods.add(new Artifact(id, "java.method", "root", "confirmsChannel" + suffix,
                    "com.example.Unrelated#confirmsChannel" + suffix, "summary",
                    "lost confirms channel " + extraText + " lost confirms channel", path,
                    Map.of("containingType", "com.example.Unrelated"), "test", GEN,
                    List.of(new Evidence("test", path, i, i, id, "fixture", Confidence.EXACT))));
        }
        return methods;
    }

    static Artifact testMethod(String name) {
        String id = "test.junit.method:" + name;
        String path = "src/" + name + ".java";
        return new Artifact(id, "test.junit.method", "root", name, "com.example." + name, "summary",
                "unrelated coverage text", path, Map.of(), "test", GEN,
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    static Link testsLink(String testName, String targetId) {
        String source = "test.junit.method:" + testName;
        return new Link(source + "|tests|" + targetId, source, targetId, "tests", Confidence.EXACT, "fixture",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/" + testName + ".java", 1, 1, "x",
                "fixture", Confidence.EXACT)));
    }

    /**
     * FR-008: everything subject seeding contributes to a response, one line per item, in served order:
     * the {@code subject_seed.*} and {@code member_seed.*} diagnostics and hints, and every GRAPH row with
     * the subject that seeded it. Hint payloads are written with sorted keys, so the record does not
     * depend on map iteration order.
     */
    static String seedRecord(AgentNavigationResponse<RankedResult> response) {
        StringBuilder out = new StringBuilder();
        for (String code : response.diagnostics()) {
            if (isSeedCode(code)) {
                out.append("diag ").append(code).append('\n');
            }
        }
        for (RefinementHint hint : response.refinementHints()) {
            if (isSeedCode(hint.reason())) {
                out.append("hint ").append(hint.reason()).append(' ')
                        .append(sorted(hint.suggestedPatch())).append(" | ").append(hint.expectedEffect()).append('\n');
            }
        }
        for (RankedResult row : response.data()) {
            if (row.matchPhase() == MatchPhase.GRAPH || row.seedSubjectId() != null) {
                out.append("row ").append(row.rank()).append(' ').append(row.artifactId()).append(' ')
                        .append(row.matchPhase()).append(" seed=").append(row.seedSubjectId()).append('\n');
            }
        }
        return out.toString();
    }

    private static boolean isSeedCode(String code) {
        return code.startsWith("subject_seed.") || code.startsWith("member_seed.");
    }

    @SuppressWarnings("unchecked")
    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new TreeMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), sorted(v)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            list.forEach(v -> out.add(sorted(v)));
            return out;
        }
        return value;
    }
}
