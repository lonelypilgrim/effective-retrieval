package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T007, plan Q4) — committed PRE-CHANGE fixture goldens under
 * {@code src/test/resources/golden197/}, captured ONCE from the UNCHANGED pre-197 implementation
 * via {@code -Der197.regenGoldens=<dir>} (the 196 mechanism) and rendered through the D2 canonical
 * serializer ({@link Canonical197} — key-sorted maps; raw Jackson would flake on the
 * {@code Map.of} iteration salt, the 188/row-025 lesson).
 *
 * <p><b>Golden regeneration is FORBIDDEN for the life of feature 197</b>: a mismatch means the
 * inversion is wrong — never the golden. The three documented-divergence shapes (legacy-skew,
 * row-3, stale-skew) keep their OLD-byte goldens here as the HISTORICAL RECORD of pre-inversion
 * behavior; their post-inversion (new-rule) assertions live in {@code InversionSemanticsPinTest},
 * which is why this test stops asserting them once the inversion lands and instead delegates via
 * {@code DIVERGENCE_SHAPES} (the goldens stay untouched and are asserted as the ORACLE's output —
 * the oracle preserves the old behavior forever).
 */
class TraversalTailGoldenEnvelopeTest {

    private static final String GOLDEN_DIR = "/golden197/";

    @TempDir
    Path projectRoot;

    /**
     * The documented-divergence shapes: their goldens pin the OLD bytes, which after the inversion
     * are produced by the ORACLE path (not the live path). Everything else must match LIVE forever.
     */
    private static final Set<String> DIVERGENCE_SHAPES = Set.of(
            "flow-legacy-skew", "flow-row3-derived", "flow-stale-skew", "impact-divergence-origin");

    @Test
    void allEnvelopesMatchTheCommittedPreChangeGoldens() throws IOException {
        TraversalTailFixture.Wiring wiring = TraversalTailFixture.build(projectRoot);
        Map<String, String> rendered = new LinkedHashMap<>();

        // --- flow shapes (live path)
        rendered.put("flow-normal-cycle", Canonical197.flow(wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID))));
        FlowExplanationResult pageOne = wiring.service().explainFlow(new FlowExplanationQuery(
                TraversalTailFixture.ENTRY_ID, controls(3, 32768, 8), null));
        rendered.put("flow-truncated-page1", Canonical197.flow(pageOne));
        rendered.put("flow-truncated-page2", Canonical197.flow(wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID, controls(3, 32768, 8),
                        pageOne.continuation().cursor()))));
        rendered.put("flow-single-oversized-step", Canonical197.flow(wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.OVERSIZED_ENTRY_ID, controls(20, 400, 8), null))));
        rendered.put("flow-datastores-truncated", Canonical197.flow(wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID, controls(1, 32768, 8), null))));

        // --- divergence flow shapes: rendered via the ORACLE (the frozen OLD behavior), so the
        //     committed OLD-byte goldens stay assertable before AND after the inversion.
        rendered.put("flow-legacy-skew", oracleFlow(wiring,
                new FlowExplanationQuery(TraversalTailFixture.LEGACY_ENTRY_ID)));
        rendered.put("flow-row3-derived", oracleFlow(wiring,
                new FlowExplanationQuery(TraversalTailFixture.DERIVED_ENTRY_ID)));
        rendered.put("flow-stale-skew", oracleFlow(wiring,
                new FlowExplanationQuery(TraversalTailFixture.SKEW_ENTRY_ID)));

        // --- impact shapes
        rendered.put("impact-parity-hub", Canonical197.impact(wiring.service().impact(
                new ImpactQuery(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(20, 32768, 3), null))));
        rendered.put("impact-honest-empty", Canonical197.impact(wiring.service().impact(
                new ImpactQuery(TraversalTailFixture.ISOLATED_ID, controls(20, 32768, 3), null))));
        rendered.put("impact-divergence-origin", oracleImpact(wiring));
        rendered.put("impact-bothmiss-defensive", Canonical197.impact(bothMissService(wiring).impact(
                new ImpactQuery(TraversalTailFixture.IMPACT_ORIGIN_ID, controls(20, 32768, 3), null))));

        // --- trace_boundary_flow rider shape
        rendered.put("trace-rider-fixture", Canonical197.trace(wiring.service().traceFromEntrypoint(
                "/fixture/orders", null, RetrievalControls.defaults(), null)));

        String regenDir = System.getProperty("er197.regenGoldens");
        if (regenDir != null && !regenDir.isBlank()) {
            // One-time PRE-CHANGE capture: the oracle-rendered divergence shapes must equal the
            // LIVE (still-uninverted) path at capture time, or the historical goldens would not
            // be the unchanged implementation's bytes.
            assertThat(oracleFlowEqualsLive(wiring, TraversalTailFixture.LEGACY_ENTRY_ID)).isTrue();
            assertThat(oracleFlowEqualsLive(wiring, TraversalTailFixture.DERIVED_ENTRY_ID)).isTrue();
            assertThat(oracleFlowEqualsLive(wiring, TraversalTailFixture.SKEW_ENTRY_ID)).isTrue();
        }
        for (Map.Entry<String, String> entry : rendered.entrySet()) {
            byte[] actual = entry.getValue().getBytes(StandardCharsets.UTF_8);
            if (regenDir != null && !regenDir.isBlank()) {
                Path target = Path.of(regenDir).resolve(entry.getKey() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, actual);
                continue;
            }
            assertThat(actual)
                    .as("envelope bytes for shape %s vs the committed pre-change golden%s",
                            entry.getKey(),
                            DIVERGENCE_SHAPES.contains(entry.getKey())
                                    ? " (historical OLD bytes, served by the frozen oracle)" : "")
                    .isEqualTo(golden(entry.getKey()));
        }
        assertThat(regenDir).as("golden regeneration mode must never run in the suite").isNull();
    }

    /** OLD-rule render: the frozen oracle path (== production pre-inversion; transcription-validated). */
    private String oracleFlow(TraversalTailFixture.Wiring wiring, FlowExplanationQuery query) {
        return Canonical197.flow(FlowOracleRunner.explainFlowViaOracle(wiring.service(), wiring.lucene(),
                wiring.graphStore(), wiring.projectRoot(), query));
    }

    /**
     * OLD-rule impact render for the divergence origin: raw traversal + frozen oracle enrichment +
     * production sort, wrapped into the full live envelope SHAPE via a both-stage compare is not
     * possible without re-running the private pipeline — so this golden pins the per-hop canonical
     * list (the divergence surface; everything else in that envelope is hop-derived).
     */
    private String oracleImpact(TraversalTailFixture.Wiring wiring) {
        ImpactEnrichmentOracle oracle = new ImpactEnrichmentOracle(wiring.lucene()::getById);
        List<io.effective.retrieval.core.api.model.ImpactHop> hops = new GraphTraversalService()
                .findImpacted(wiring.snapshot(), TraversalTailFixture.IMPACT_ORIGIN_ID, 3).hops().stream()
                .map(oracle::enrich)
                .sorted(java.util.Comparator
                        .comparingInt(io.effective.retrieval.core.api.model.ImpactHop::hopDistance)
                        .thenComparing(io.effective.retrieval.core.api.model.ImpactHop::artifactId))
                .toList();
        return Canonical197.hops("impacted", hops);
    }

    /**
     * A service whose snapshot is the STUB (dangling in-link to the origin from an id absent from
     * BOTH sources) — the only way to reach impact's defensive both-miss branch (the real builder
     * drops dangling links). Lucene = the regular fixture index (the dangling id is absent there too).
     */
    private RetrievalService bothMissService(TraversalTailFixture.Wiring wiring) {
        Artifact origin = TraversalTailFixture.artifact(TraversalTailFixture.IMPACT_ORIGIN_ID,
                "java.class", "ImpactOrigin", "fixture.ImpactOrigin", "role.service",
                "src/fixture/ImpactOrigin.java:L1-L9");
        List<Link> links = new ArrayList<>();
        links.add(TraversalTailFixture.link("java.class:fixture.MissingEverywhere",
                TraversalTailFixture.IMPACT_ORIGIN_ID, "calls"));
        var stub = TraversalTailFixture.stubSnapshot(TraversalTailFixture.GENERATION,
                List.of(origin), links);
        return new RetrievalService(null, wiring.lucene(), new GraphTraversalService(),
                TraversalTailFixture.stubStore(stub), wiring.manifestStore(), wiring.projectRoot());
    }

    private static RetrievalControls controls(int maxResults, int maxResponseSize, int maxDepth) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, maxResponseSize,
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    private boolean oracleFlowEqualsLive(TraversalTailFixture.Wiring wiring, String entryId) {
        FlowExplanationQuery query = new FlowExplanationQuery(entryId);
        return oracleFlow(wiring, query)
                .equals(Canonical197.flow(wiring.service().explainFlow(query)));
    }

    private static byte[] golden(String label) throws IOException {
        try (InputStream in = TraversalTailGoldenEnvelopeTest.class
                .getResourceAsStream(GOLDEN_DIR + label + ".golden")) {
            if (in == null) {
                throw new IllegalStateException("Missing committed golden for shape " + label
                        + " — goldens are captured ONCE pre-change and regeneration is forbidden");
            }
            return in.readAllBytes();
        }
    }
}
