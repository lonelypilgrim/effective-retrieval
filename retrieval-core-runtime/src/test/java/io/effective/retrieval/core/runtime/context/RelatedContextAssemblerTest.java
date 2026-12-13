package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 — assembler-level unit tests over a hand-built in-memory snapshot (no fixture corpus): a
 * method→class→table→test chain. Exercises ≤2-hop expansion + the intent policy filter, the structural
 * seed-floor end-to-end, relationship-path extraction with evidence refs, evidence dedup, kind filters,
 * source-only labeling, and the modify changeSurface route.
 */
class RelatedContextAssemblerTest {

    private static final String GEN = "gen-180";

    private static Artifact a(String id, String kind, Map<String, Object> fields) {
        Evidence ev = new Evidence("java-source", "src/" + simple(id) + ".java", 1, 4, "code",
                "declaration", Confidence.EXACT);
        return new Artifact(id, kind, "root", simple(id), id, "summary " + simple(id),
                simple(id) + " loadFoo patient save", "src/" + simple(id) + ".java", fields, "java-source",
                GEN, List.of(ev));
    }

    private static String simple(String id) {
        return id.substring(id.indexOf(':') + 1).replaceAll("[^A-Za-z0-9]", "_");
    }

    private static Link link(String id, String from, String to, String type, Confidence conf) {
        Evidence ev = new Evidence("java-source", "src/edge.java", 2, 2, "edge", type + " edge", conf);
        return new Link(id, from, to, type, conf, type + " from " + from, Map.of(), "java-source", GEN,
                List.of(ev));
    }

    private GraphSnapshot chainSnapshot() {
        String method = "java.method:com.x.PatientService#savePatient()";
        String clazz = "java.class:com.x.PatientService";
        String table = "db.table:patient";
        String test = "test.junit.method:com.x.PatientServiceTest#shouldSave";
        List<Artifact> artifacts = List.of(
                a(method, "java.method", Map.of("role", "service")),
                a(clazz, "java.class", Map.of()),
                a(table, "db.table", Map.of()),
                a(test, "test.junit.method", Map.of()));
        List<Link> links = new ArrayList<>(List.of(
                link("l1", clazz, method, "declares", Confidence.EXACT),
                link("l2", method, table, "writes", Confidence.INFERRED),
                link("l3", test, method, "tests", Confidence.EXACT)));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private RelatedContextAssembler.SearchPort seedSearch(String seedId) {
        return (query, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(
                List.of(RankedResult.exact(seedId, seedId, 1)));
    }

    private RelatedContextAssembler assembler(GraphSnapshot snapshot, String seedId,
                                              RelatedContextAssembler.FixContextPort fix) {
        return new RelatedContextAssembler(seedSearch(seedId), snapshot, fix, new RelatedExpansionPolicy(),
                GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    @Test
    void understandPacketSeedRanksFirstAndExpandsTheChain() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        RelatedContextResponse r = assembler(snapshot, method, null)
                .assemble(RelatedContextRequest.builder("understand patient save").build());

        assertThat(r.interpretedIntent()).isEqualTo("understand");
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(method);
        assertThat(r.rankedResources().get(0).rank()).isEqualTo(1);
        // ≤2-hop expansion reached the table (method→table) and the declaring class/test.
        List<String> ids = r.rankedResources().stream().map(RankedResource::artifactId).toList();
        assertThat(ids).contains("db.table:patient");
        // every resource has whyRelated.
        r.rankedResources().forEach(res -> assertThat(res.whyRelated()).isNotEmpty());
    }

    @Test
    void relationshipPathsCarryRegistryLinkTypeConfidenceAndEvidence() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        RelatedContextResponse r = assembler(snapshot, method, null)
                .assemble(RelatedContextRequest.builder("understand patient save").build());
        assertThat(r.relationshipPaths()).isNotEmpty();
        r.relationshipPaths().forEach(p -> p.path().forEach(hop -> {
            assertThat(hop.linkType()).isIn("writes", "declares", "tests");
            assertThat(hop.confidence()).isIn("EXACT", "INFERRED");
            hop.evidenceRefs().forEach(ref ->
                    assertThat(r.evidencePacket().stream().anyMatch(e -> e.id().equals(ref))).isTrue());
        }));
    }

    @Test
    void excludedKindsFilterDropsNonSeedCandidates() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        RelatedContextResponse r = assembler(snapshot, method, null)
                .assemble(RelatedContextRequest.builder("understand patient save")
                        .excludedKinds(List.of("db.table")).build());
        assertThat(r.rankedResources().stream().anyMatch(res -> res.kind().equals("db.table"))).isFalse();
        // the seed is never dropped by a kind filter.
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(method);
    }

    @Test
    void modifyMethodSeedEmbedsTheChangeSurface() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        Object stubSurface = Map.of("subject", Map.of("id", method));
        RelatedContextResponse r = assembler(snapshot, method, subjectId -> stubSurface)
                .assemble(RelatedContextRequest.builder("safely change savePatient")
                        .intent(RelatedIntent.MODIFY).maxResponseSize(131072).build());
        assertThat(r.interpretedIntent()).isEqualTo("modify");
        RankedResource methodRes = r.rankedResources().stream()
                .filter(res -> res.artifactId().equals(method)).findFirst().orElseThrow();
        assertThat(methodRes.changeSurface()).isEqualTo(stubSurface);
    }

    @Test
    void nonMethodSeedModifyHasNoChangeSurface() {
        GraphSnapshot snapshot = chainSnapshot();
        String table = "db.table:patient";
        RelatedContextResponse r = new RelatedContextAssembler(seedSearch(table), snapshot,
                subjectId -> Map.of("should", "not be called"), new RelatedExpansionPolicy(), GEN,
                "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(RelatedContextRequest.builder("change patient table")
                        .intent(RelatedIntent.MODIFY).seedArtifactIds(List.of(table)).build());
        RankedResource tableRes = r.rankedResources().stream()
                .filter(res -> res.artifactId().equals(table)).findFirst().orElseThrow();
        assertThat(tableRes.changeSurface()).isNull();
    }

    @Test
    void emptySeedSetYieldsHonestLowSignal() {
        GraphSnapshot snapshot = chainSnapshot();
        RelatedContextAssembler.SearchPort noHits =
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.of());
        RelatedContextResponse r = new RelatedContextAssembler(noHits, snapshot, null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(RelatedContextRequest.builder("zzznothingmatches").build());
        assertThat(r.rankedResources()).isEmpty();
        assertThat(r.diagnostics().stream().anyMatch(d -> d.code().equals("related.low_signal"))).isTrue();
    }

    @Test
    void sourceOnlyHitsAreLabeledLowerConfidence() {
        GraphSnapshot snapshot = chainSnapshot();
        // a search hit whose id is NOT a typed artifact in the snapshot → source-only.
        RelatedContextAssembler.SearchPort sourceHit =
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.of(
                        RankedResult.exact("source:src/Unknown.java#10", "source:src/Unknown.java#10", 1)));
        RelatedContextResponse r = new RelatedContextAssembler(sourceHit, snapshot, null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(RelatedContextRequest.builder("understand mystery").build());
        assertThat(r.uncertainty().stream().anyMatch(u -> u.code().equals("source_only"))).isTrue();
    }

    @Test
    void unknownSuppliedSeedIsDroppedWithADiagnostic() {
        GraphSnapshot snapshot = chainSnapshot();
        RelatedContextResponse r = new RelatedContextAssembler(
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.of()),
                snapshot, null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(RelatedContextRequest.builder("understand x")
                        .seedArtifactIds(List.of("java.method:ghost#x()")).build());
        assertThat(r.diagnostics().stream().anyMatch(d -> d.code().equals("related.unknown_seed"))).isTrue();
    }

    @Test
    void maxArtifactsCapsTheRankedSet() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        RelatedContextResponse r = assembler(snapshot, method, null)
                .assemble(RelatedContextRequest.builder("understand patient save").maxArtifacts(2).build());
        assertThat(r.rankedResources()).hasSizeLessThanOrEqualTo(2);
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(method);
    }

    @Test
    void callerOverrideEchoesWithHighConfidence() {
        GraphSnapshot snapshot = chainSnapshot();
        String method = "java.method:com.x.PatientService#savePatient()";
        RelatedContextResponse r = assembler(snapshot, method, null)
                .assemble(RelatedContextRequest.builder("understand patient save")
                        .intent(RelatedIntent.MODIFY).build());
        assertThat(r.interpretedIntent()).isEqualTo("modify");
        assertThat(r.intentConfidence()).isEqualTo("high");
        assertThat(r.intentEvidence()).contains("caller-override:modify");
    }
}
