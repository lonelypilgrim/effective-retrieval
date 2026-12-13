package io.effective.retrieval.core.runtime.context;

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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Feature 396 — the shared graph fixtures and the COUNTING fix-context port for the packet
 * change-surface suite.
 *
 * <p>The port counts because TQ-002 says the FR-002 claim is about <b>work done</b>, not about how many
 * {@code changeSurface} fields survive onto the wire. Those are different claims: an implementation
 * that assembles every surface and then emits only rank 1's satisfies the second and violates the
 * first, and it is sabotage (b).
 *
 * <p>The graphs are hand-built (no fixture corpus, no index), in the shape
 * {@link RelatedContextAssemblerTest} established: a seed plus {@code calls} edges, which
 * {@code packetModifyWeightBp} follows at 9000 bp, so a {@code modify} packet reaches every callee.
 */
final class PacketChangeSurfaceFixture {

    static final String GEN = "gen-396";
    static final String SEED_METHOD = "java.method:com.x.PatientService#savePatient()";
    static final String CALLEE_A = "java.method:com.x.AuditLog#record(String)";
    static final String CALLEE_B = "java.method:com.x.Notifier#notify(String)";
    static final String CALLEE_C = "java.method:com.x.Validator#check(String)";
    static final String SEED_CLASS = "java.class:com.x.PatientService";
    static final String SEED_TABLE = "db.table:patient";

    private PacketChangeSurfaceFixture() {
    }

    /** A port that records every subject it is handed, in call order, and returns a distinct surface. */
    static final class CountingFixContextPort implements RelatedContextAssembler.FixContextPort {
        private final List<String> subjects = new ArrayList<>();
        private final AtomicInteger calls = new AtomicInteger();

        /**
         * A LinkedHashMap, deliberately. {@code Map.of}'s iteration order is salted per JVM launch
         * (feature 390's lesson), and {@code MapOrderCanonicalizer} — like {@code ResponseJson} Rule 1
         * — does not descend into a RECORD, so a map nested inside {@code RankedResource.changeSurface}
         * is never canonicalized and its salted order reaches the wire. Production is safe:
         * {@code ChangePacketWire.toWire} builds every level with {@code LinkedHashMap}. An earlier
         * draft of this fixture used {@code Map.of} and made contract C9 fail intermittently against
         * its own merge-base capture, which is the bug this comment exists to stop being re-introduced.
         */
        @Override
        public Object changeSurface(String subjectId) {
            calls.incrementAndGet();
            subjects.add(subjectId);
            java.util.Map<String, Object> subject = new java.util.LinkedHashMap<>();
            subject.put("id", subjectId);
            java.util.Map<String, Object> surface = new java.util.LinkedHashMap<>();
            surface.put("subject", subject);
            surface.put("callers", List.of("c1", "c2"));
            return surface;
        }

        int callCount() {
            return calls.get();
        }

        List<String> subjects() {
            return List.copyOf(subjects);
        }
    }

    /** A port that throws — the edge case FR/C11 pins as unchanged. */
    static RelatedContextAssembler.FixContextPort throwingPort() {
        return subjectId -> {
            throw new IllegalStateException("fix-context unavailable for " + subjectId);
        };
    }

    private static Artifact artifact(String id, String kind) {
        Evidence evidence = new Evidence("java-source", "src/" + simple(id) + ".java", 1, 4, "code",
                "declaration", Confidence.EXACT);
        return new Artifact(id, kind, "root", simple(id), id, "summary " + simple(id),
                simple(id) + " patient save audit", "src/" + simple(id) + ".java", Map.of(),
                "java-source", GEN, List.of(evidence));
    }

    private static String simple(String id) {
        return id.substring(id.indexOf(':') + 1).replaceAll("[^A-Za-z0-9]", "_");
    }

    private static Link link(String id, String from, String to, String type) {
        Evidence evidence = new Evidence("java-source", "src/edge.java", 2, 2, "edge", type + " edge",
                Confidence.EXACT);
        return new Link(id, from, to, type, Confidence.EXACT, type + " from " + from, Map.of(),
                "java-source", GEN, List.of(evidence));
    }

    /** Seed method calling three other methods: four eligible resources under {@code modify}. */
    static GraphSnapshot fourMethods() {
        List<Artifact> artifacts = List.of(
                artifact(SEED_METHOD, "java.method"),
                artifact(CALLEE_A, "java.method"),
                artifact(CALLEE_B, "java.method"),
                artifact(CALLEE_C, "java.method"));
        List<Link> links = new ArrayList<>(List.of(
                link("l1", SEED_METHOD, CALLEE_A, "calls"),
                link("l2", SEED_METHOD, CALLEE_B, "calls"),
                link("l3", SEED_METHOD, CALLEE_C, "calls")));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    /** A NON-method seed (a class) that declares methods: rank 1 is ineligible, its neighbours are not. */
    static GraphSnapshot nonMethodTopWithMethodNeighbours() {
        List<Artifact> artifacts = List.of(
                artifact(SEED_CLASS, "java.class"),
                artifact(SEED_METHOD, "java.method"),
                artifact(CALLEE_A, "java.method"));
        List<Link> links = new ArrayList<>(List.of(
                link("l1", SEED_CLASS, SEED_METHOD, "declares"),
                link("l2", SEED_CLASS, CALLEE_A, "declares")));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    /** A seed method with no method neighbours: exactly one eligible resource, and it is rank 1. */
    static GraphSnapshot loneMethod() {
        List<Artifact> artifacts = List.of(
                artifact(SEED_METHOD, "java.method"),
                artifact(SEED_TABLE, "db.table"));
        List<Link> links = new ArrayList<>(List.of(link("l1", SEED_METHOD, SEED_TABLE, "writes")));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    /** A graph with NO method at all: `eligibleCount` reaches 0 by kind rather than by intent. */
    static GraphSnapshot noMethods() {
        List<Artifact> artifacts = List.of(
                artifact(SEED_TABLE, "db.table"),
                artifact("db.table:visit", "db.table"));
        List<Link> links = new ArrayList<>(List.of(
                link("l1", SEED_TABLE, "db.table:visit", "writes")));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    static RelatedContextAssembler.SearchPort seedSearch(String seedId) {
        return (query, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(
                List.of(RankedResult.exact(seedId, seedId, 1)));
    }

    static RelatedContextAssembler assembler(GraphSnapshot snapshot, String seedId,
                                             RelatedContextAssembler.FixContextPort port) {
        return new RelatedContextAssembler(seedSearch(seedId), snapshot, port,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    /** The FR-006 identity population, by name — the four arms the plan's Phase 2.2 captures. */
    static RelatedContextResponse identityArm(String arm, RelatedContextAssembler.FixContextPort port) {
        return switch (arm) {
            case "understand-with-methods" -> assembler(fourMethods(), SEED_METHOD, port)
                    .assemble(RelatedContextRequest.builder("understand patient save").build());
            case "modify-no-methods" -> assembler(noMethods(), SEED_TABLE, port)
                    .assemble(RelatedContextRequest.builder("change the patient table")
                            .intent(RelatedIntent.MODIFY).build());
            case "modify-only-rank-one-eligible" -> assembler(loneMethod(), SEED_METHOD, port)
                    .assemble(RelatedContextRequest.builder("safely change savePatient")
                            .intent(RelatedIntent.MODIFY).build());
            case "modify-max-artifacts-one" -> assembler(fourMethods(), SEED_METHOD, port)
                    .assemble(RelatedContextRequest.builder("safely change savePatient")
                            .intent(RelatedIntent.MODIFY).maxArtifacts(1).build());
            default -> throw new IllegalArgumentException("unknown identity arm: " + arm);
        };
    }

    static final List<String> IDENTITY_ARMS = List.of(
            "understand-with-methods", "modify-no-methods",
            "modify-only-rank-one-eligible", "modify-max-artifacts-one");
}
