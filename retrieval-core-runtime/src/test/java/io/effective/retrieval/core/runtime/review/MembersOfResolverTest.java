package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.FragmentsSection;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 224 (FR-003 / AC8): the snapshot-backed {@code membersOf} member-anchor resolver — declares-edge
 * enumeration, dangling-target drop, sort by resolved {@code id()} — and the end-to-end selector integration
 * proving the re-derived members reach a non-empty {@code fragments} section via a stub body-resolver.
 */
class MembersOfResolverTest {

    private static final String CLASS = "java.class:Big";
    private static final String M_A = "java.method:alpha";
    private static final String M_B = "java.method:beta";
    private static final String M_C = "java.method:gamma";
    private static final String DANGLING = "java.method:ghost"; // declares edge present, artifact absent

    /** FR-003: declares edges resolved, dangling dropped, sorted by resolved id(). */
    @Test
    void resolvesDeclaredMembersSortedAndDropsDanglingTargets() {
        GraphSnapshot snapshot = graph();

        assertThat(AssembleReviewContextService.membersOf(snapshot, CLASS))
                .containsExactly(M_A, M_B, M_C); // alpha < beta < gamma; ghost dropped
    }

    /** A class with no declared members yields an empty list (not null). */
    @Test
    void returnsEmptyForClassWithNoDeclaredMembers() {
        GraphSnapshot snapshot = graph();
        assertThat(AssembleReviewContextService.membersOf(snapshot, M_A)).isEmpty();
    }

    /**
     * AC8: a truncated-empty-members target, anchored via the real {@code membersOf} resolver, yields a
     * non-empty fragments section whose entries are the re-derived members' bodies (stub body-resolver).
     */
    @Test
    void truncatedTargetYieldsFragmentsFromReDerivedMembersEndToEnd() {
        GraphSnapshot snapshot = graph();

        List<String> anchors = AssembleReviewContextService.membersOf(snapshot, CLASS);
        assertThat(anchors).containsExactly(M_A, M_B, M_C);

        Map<String, FragmentResult> bodies = Map.of(
                M_A, body("Big.java", 10, 12, "alphaBody"),
                M_B, body("Big.java", 20, 22, "betaBody"),
                M_C, body("Big.java", 30, 32, "gammaBody"));

        FragmentsSection section = ReviewFragmentSelector.select(
                anchors, List.of(), 1_000_000, 1_000_000, resolver(bodies), d -> { });

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo)
                .containsExactly(M_A, M_B, M_C);
        assertThat(section.fragments()).extracting(ReviewFragment::text)
                .containsExactly("alphaBody", "betaBody", "gammaBody");
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isEqualTo(0);
    }

    /**
     * FR-003: the resolver's OWN dangling-drop branch and {@code "declares"}-only filter, exercised against a
     * stub snapshot that returns links the production {@code GraphSnapshotStore} would otherwise prune. The
     * class declares one resolvable member (kept) and one dangling target (artifact absent → dropped), and has
     * a {@code calls} edge (non-declares → ignored).
     */
    @Test
    void resolverDropsDanglingDeclaresAndIgnoresNonDeclaresEdges() {
        Link declaresKept = link("l1", CLASS, M_A, "declares");
        Link declaresDangling = link("l2", CLASS, "java.method:nope", "declares");
        Link callsEdge = link("l3", CLASS, M_B, "calls");
        Artifact memberA = artifact(M_A);
        Artifact memberB = artifact(M_B);

        GraphSnapshot stub = new GraphSnapshot() {
            @Override public String schemaVersion() { return GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1; }
            @Override public String artifactGenerationId() { return "g"; }
            @Override public String graphGenerationId() { return "g"; }
            @Override public long artifactCount() { return 2; }
            @Override public long linkCount() { return 3; }
            @Override public Optional<Artifact> artifact(String id) {
                if (M_A.equals(id)) {
                    return Optional.of(memberA);
                }
                if (M_B.equals(id)) {
                    return Optional.of(memberB);
                }
                return Optional.empty(); // "java.method:nope" is dangling
            }
            @Override public boolean exists(String id) { return artifact(id).isPresent(); }
            @Override public Iterable<Artifact> artifacts() { return List.of(memberA, memberB); }
            @Override public Iterable<String> neighborsOut(String id) { return List.of(); }
            @Override public Iterable<String> neighborsIn(String id) { return List.of(); }
            @Override public Iterable<Link> linksFrom(String id) {
                return CLASS.equals(id) ? List.of(declaresKept, declaresDangling, callsEdge) : List.of();
            }
            @Override public Iterable<Link> linksTo(String id) { return List.of(); }
            @Override public Iterable<Link> linksUnboundedScan() {
                return List.of(declaresKept, declaresDangling, callsEdge);
            }
        };

        // Only the resolvable declares target survives: dangling dropped, calls-edge ignored.
        assertThat(AssembleReviewContextService.membersOf(stub, CLASS)).containsExactly(M_A);
    }

    private static Link link(String id, String src, String tgt, String type) {
        Evidence ev = new Evidence("test", "Link.java", 7, 7, "snip", "fixture", Confidence.EXACT);
        return new Link(id, src, tgt, type, Confidence.EXACT, "reason", Map.of(), "test", "g", List.of(ev));
    }

    private static Artifact artifact(String id) {
        Evidence ev = new Evidence("test", "Big.java", 1, 6, "snip", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", id, id, id, id, "Big.java:1", Map.of(), "test", "g",
                List.of(ev));
    }

    private static GraphSnapshot graph() {
        ReviewFixtures.Builder b = ReviewFixtures.builder();
        b.add(CLASS, "java.class", "Big", "Big.java", 1, Confidence.EXACT);
        // Insert members OUT of sorted order so the assertion proves the sort, not insertion order.
        b.add(M_C, "java.method", "gamma", "Big.java", 30, Confidence.EXACT);
        b.add(M_A, "java.method", "alpha", "Big.java", 10, Confidence.EXACT);
        b.add(M_B, "java.method", "beta", "Big.java", 20, Confidence.EXACT);
        b.declares(CLASS, M_C);
        b.declares(CLASS, M_A);
        b.declares(CLASS, M_B);
        b.declares(CLASS, DANGLING); // dangling: no artifact added for DANGLING → must be dropped
        return b.build();
    }

    private static Function<String, Optional<FragmentResult>> resolver(Map<String, FragmentResult> bodies) {
        return id -> Optional.ofNullable(bodies.get(id));
    }

    private static FragmentResult body(String path, int lineStart, int lineEnd, String content) {
        return new FragmentResult("id", "gen", path, lineStart, lineEnd, 0, content, false, "note", List.of());
    }
}
