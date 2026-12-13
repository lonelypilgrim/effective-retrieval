package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Feature 345 — the serve-time fixture the coverage precedence, traverse and suppression cells share.
 *
 * <p>A REAL {@code RetrievalService} over a real Lucene index, a real graph snapshot and a persisted
 * manifest. The only thing the tests vary is what that manifest says about coverage, which is exactly
 * the axis under test: FR-017 makes the verdict a function of the PERSISTED generation and nothing
 * else, so a fixture that reached the filesystem to decide would be measuring the wrong thing.
 *
 * <p>The demoting census is INTERNALLY CONSISTENT on purpose — two artifacts in the graph, two files in
 * the denominator, both contributing, and one extractor recorded {@code FAILED} while its domain
 * matched. Building the demotion out of a manifest that claimed zero artifacts while the snapshot held
 * two would have demoted just as well and would have proved the rule fires on nonsense.
 */
final class CoverageServiceFixture {

    static final String HEAD = "java.class:fixture.Head";
    static final String TAIL = "java.class:fixture.Tail";
    static final String GENERATION = "generation-1";
    static final String PRODUCING = "coverage-producing";
    static final String FAILING = "coverage-failing";

    private CoverageServiceFixture() {
    }

    /** Two artifacts and one {@code calls} edge {@code HEAD -> TAIL} — a graph a traverse can walk. */
    static List<Artifact> artifacts() {
        return List.of(artifact(HEAD, "Head"), artifact(TAIL, "Tail"));
    }

    static List<Link> links() {
        return List.of(callsLink(HEAD, TAIL));
    }

    /** A census that demotes: an active extractor recorded FAILED with its type domain matching files. */
    static CoverageCensus demotingCensus() {
        return demotingCensusFor(GENERATION);
    }

    /**
     * {@link #demotingCensus()} bound to an arbitrary generation.
     *
     * <p>A census whose {@code generationId} does not equal the manifest's is FR-037 (census_missing),
     * NOT a coverage violation — so a fixture that wants the FR-014 shape on a differently-named
     * generation has to rebind the census rather than reuse the {@code generation-1} one.
     */
    static CoverageCensus demotingCensusFor(String generationId) {
        return new CoverageCensus(generationId,
                List.of(new CoverageCensus.ExtractorRow(PRODUCING, 2, 2, PluginRunStatus.COMPLETED,
                                CoverageCensus.DOMAIN_MATCHED_NONZERO),
                        new CoverageCensus.ExtractorRow(FAILING, 2, 0, PluginRunStatus.FAILED,
                                CoverageCensus.DOMAIN_MATCHED_NONZERO)),
                2, 2, false, false, Map.of(FAILING, List.of("src/fixture/Head.java")));
    }

    /**
     * The FR-015 shape: NOTHING was published, and two extractors' declared type domains matched files.
     *
     * <p>The distinction from {@link #demotingCensus()} is the whole point of the round-3 C1 fix — the two
     * kinds are different facts about the generation ("it failed" vs "it produced nothing"), they were
     * being described by one hard-coded sentence written for this one, and this one is the RARE shape.
     */
    static CoverageCensus wholeIndexZeroCensus() {
        return new CoverageCensus(GENERATION,
                List.of(new CoverageCensus.ExtractorRow(PRODUCING, 3, 0, PluginRunStatus.COMPLETED,
                                CoverageCensus.DOMAIN_MATCHED_NONZERO),
                        new CoverageCensus.ExtractorRow(FAILING, 2, 0, PluginRunStatus.COMPLETED,
                                CoverageCensus.DOMAIN_MATCHED_NONZERO)),
                0, 3, false, false, Map.of(PRODUCING, List.of("src/fixture/Head.java")));
    }

    /** The same shape with nothing failed — the control that must NOT demote. */
    static CoverageCensus healthyCensus() {
        return new CoverageCensus(GENERATION,
                List.of(new CoverageCensus.ExtractorRow(PRODUCING, 2, 2, PluginRunStatus.COMPLETED,
                        CoverageCensus.DOMAIN_MATCHED_NONZERO)),
                2, 2, false, false, Map.of());
    }

    /**
     * A service over a persisted generation.
     *
     * @param marker the census-schema marker; {@code null} is the FR-021 legacy generation
     * @param census the persisted census; {@code null} with a PRESENT marker is FR-037
     * @param kindCounts pass {@link #implausibleKinds()} to also arm the 337 verdict
     */
    static RetrievalService serviceWith(Path projectRoot, Integer marker, CoverageCensus census,
            Map<String, Integer> kindCounts, Map<String, Integer> linkTypeCounts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts(), GENERATION);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GENERATION, GENERATION, artifacts(), links()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                manifest(GENERATION, marker, census, kindCounts, linkTypeCounts));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot)
                .withStructuralPlausibilityRegistry(
                        StructuralPlausibilityRegistry.build(List.of(new RulePlugin())));
    }

    static IndexingManifest manifest(String generationId, Integer marker, CoverageCensus census,
            Map<String, Integer> kindCounts, Map<String, Integer> linkTypeCounts) {
        int artifactCount = kindCounts.values().stream().mapToInt(Integer::intValue).sum();
        int linkCount = linkTypeCounts.values().stream().mapToInt(Integer::intValue).sum();
        return new IndexingManifest(generationId, artifactCount, kindCounts, List.of(), List.of(),
                List.of(), "2026-08-16T00:00:00Z", Map.of(), Map.of(), linkCount, linkTypeCounts,
                List.of(PRODUCING, FAILING), 0L, linkCount, Map.of(), null, null, null, marker, census);
    }

    /** The graph the fixture really holds: two classes, one call. */
    static Map<String, Integer> healthyKinds() {
        return Map.of("java.class", 2);
    }

    static Map<String, Integer> healthyLinkTypes() {
        return Map.of("calls", 1);
    }

    /** Counts that fire the 337 structural-plausibility rule: many methods, zero calls. */
    static Map<String, Integer> implausibleKinds() {
        return Map.of("java.method", 47_312);
    }

    static Map<String, Integer> implausibleLinkTypes() {
        return Map.of("declares", 119_176);
    }

    /** Removes the graph snapshot, leaving the manifest and Lucene index intact. */
    static void deleteSnapshot(Path projectRoot) {
        try {
            Files.deleteIfExists(IndexingCoordinator.graphSnapshotPath(projectRoot));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    static RetrievalService.TraverseQuery walk(String from, String to) {
        return new RetrievalService.TraverseQuery(from, to, 3, 5, java.util.Set.of(),
                RetrievalService.TraverseDirection.FORWARD);
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("coverage-fixture", "src/fixture/" + name + ".java", 1, 1, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "fixture", name, "fixture." + name, "summary", "search",
                "src/fixture/" + name + ".java:L1-L9", Map.of(), "coverage-fixture", GENERATION,
                List.of(evidence));
    }

    private static Link callsLink(String sourceId, String targetId) {
        Evidence evidence = new Evidence("coverage-fixture", "src/fixture/Head.java", 3, 3, "calls",
                "fixture", Confidence.EXACT);
        return new Link(sourceId + "|calls|" + targetId, sourceId, targetId, "calls", Confidence.EXACT,
                "fixture", Map.of(), "coverage-fixture", GENERATION, List.of(evidence));
    }

    private record RulePlugin() implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("coverage-stub", "1.0.0", List.of(), List.of(),
                    List.of("java.method"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return List.of(new StructuralPlausibilityRule("java.method", 1000, "calls"));
        }
    }
}
