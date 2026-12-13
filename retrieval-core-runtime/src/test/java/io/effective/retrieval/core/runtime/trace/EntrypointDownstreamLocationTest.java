package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 525 (FR-001, FR-007; plan D2 and the plan gate's Important fold) — the forward trace's read model reads a
 * downstream row's reached artifact snapshot-first. The step crossing {@code H#run -> Svc#find} carries the call
 * site's evidence {@code (Handler.java, 9, 9)}; the callee's own location is {@code (Svc.java, 20, 25)} in the
 * snapshot and, deliberately different, {@code (SvcIndex.java, 70, 75)} in the index lookup. A snapshot hit serves the
 * snapshot's range, so an index-first composition fails; a snapshot miss serves the index's. Before 525 the row
 * served {@code Svc.java} with the call site's line 9 and no end line.
 */
class EntrypointDownstreamLocationTest {

    private static final String GEN = "gen-1";
    private static final String KIND = "spring.endpoint";
    private static final String HANDLED_BY = "spring.endpoint.handled_by";
    private static final String ENDPOINT = "spring.endpoint:GET /find";
    private static final String HANDLER = "java.method:com.x.H#run()";
    private static final String CALLEE = "java.method:com.x.Svc#find()";
    private static final String CALLEE_PATH = "src/main/java/com/x/Svc.java";
    private static final Evidence CALL_SITE = new Evidence("java-source", "src/main/java/com/x/Handler.java", 9, 9,
            "svc.find()", "call", Confidence.INFERRED);

    private static Artifact art(String id, String kind, String path, int start, int end) {
        Evidence evidence = new Evidence("java-source", path, start, end, id, "declaration", Confidence.EXACT);
        return new Artifact(id, kind, "root", id, id, "summary", "search", path,
                id.equals(ENDPOINT) ? Map.of("urlPatterns", List.of("/find")) : Map.of(), "java-source", GEN,
                List.of(evidence));
    }

    private static GraphSnapshot snapshot(boolean withCallee) {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                art(ENDPOINT, KIND, "src/main/java/com/x/Handler.java", 7, 7),
                art(HANDLER, "java.method", "src/main/java/com/x/Handler.java", 8, 10)));
        if (withCallee) {
            artifacts.add(art(CALLEE, "java.method", CALLEE_PATH, 20, 25));
        }
        Evidence handled = new Evidence("spring-mvc", "src/main/java/com/x/Handler.java", 7, 7, "GET", "route",
                Confidence.EXACT);
        Link link = new Link(ENDPOINT + "|" + HANDLED_BY + "|" + HANDLER, ENDPOINT, HANDLER, HANDLED_BY,
                Confidence.EXACT, "route", Map.of(), "spring-mvc", GEN, List.of(handled));
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, List.of(link));
    }

    /** The index lookup: the callee with a different range than the snapshot's; other ids as in the snapshot. */
    private static Function<String, Optional<Artifact>> index(GraphSnapshot snapshot) {
        return id -> id.equals(CALLEE)
                ? Optional.of(art(CALLEE, "java.method", "src/main/java/com/x/SvcIndex.java", 70, 75))
                : snapshot.artifact(id);
    }

    /** One accepted call, as the flow engine builds it: the callee's sourceLocation, the link's evidence. */
    private static FlowExplanationResult oneCall(String handlerId, int maxDepth) {
        FlowStep step = new FlowStep(1, 1, HANDLER, CALLEE, "java.method", "find", "com.x.Svc#find()",
                "role.unknown", "l-1", "calls", Confidence.INFERRED, "Resolved Java method call from AST",
                "java-source", GEN, CALLEE_PATH, List.of(CALL_SITE));
        return new FlowExplanationResult(handlerId, GEN, GenerationFreshnessState.CURRENT, "1 step", List.of(step),
                null, List.of());
    }

    /** The callee reached twice (spec Acceptance Scenario 2): from the handler, and at distance 2 via a helper. */
    private static FlowExplanationResult twoPaths(String handlerId, int maxDepth) {
        FlowStep direct = new FlowStep(1, 1, HANDLER, CALLEE, "java.method", "find", "com.x.Svc#find()",
                "role.unknown", "l-1", "calls", Confidence.INFERRED, "Resolved Java method call from AST",
                "java-source", GEN, CALLEE_PATH, List.of(CALL_SITE));
        FlowStep viaHelper = new FlowStep(2, 2, "java.method:com.x.Helper#go()", CALLEE, "java.method", "find",
                "com.x.Svc#find()", "role.unknown", "l-2", "calls", Confidence.INFERRED,
                "Resolved Java method call from AST", "java-source", GEN, CALLEE_PATH,
                List.of(new Evidence("java-source", "src/main/java/com/x/Helper.java", 31, 31, "svc.find()", "call",
                        Confidence.INFERRED)));
        return new FlowExplanationResult(handlerId, GEN, GenerationFreshnessState.CURRENT, "2 steps",
                List.of(viaHelper, direct), null, List.of());
    }

    private static EntrypointKindRegistry registry() {
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("decl", "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(new EntrypointKindDeclaration(KIND, List.of(HANDLED_BY)));
            }
        };
        return EntrypointKindRegistry.build(List.of(plugin));
    }

    private static TraceHop downstreamRow(GraphSnapshot snapshot) {
        return downstreamRow(snapshot, EntrypointDownstreamLocationTest::oneCall);
    }

    private static TraceHop downstreamRow(GraphSnapshot snapshot, FlowRunner flow) {
        EntrypointTraceResult result = new EntrypointTraceReadModel(snapshot, index(snapshot), flow,
                id -> new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED, "subject", "java.method",
                        TestCoverageView.DIRECTION_COVERED_BY, List.of(), null, false, 0, null),
                GEN, GenerationFreshnessState.CURRENT, registry())
                .compose("/find", null, 8, 20, null);
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId).containsExactly(CALLEE);
        return result.downstreamCalls().get(0);
    }

    @Test
    void aSnapshotHitServesTheSnapshotsOwnRangeNotTheIndexOrTheCallSite() {
        TraceHop row = downstreamRow(snapshot(true));

        assertThat(row.sourcePath()).isEqualTo(CALLEE_PATH);
        assertThat(row.sourceLine()).isEqualTo(20);
        assertThat(row.sourceLineEnd()).isEqualTo(25);
        assertThat(row.linkType()).isEqualTo("calls");
        assertThat(row.producer()).isEqualTo("java-source");
        assertThat(row.reason()).isEqualTo("Resolved Java method call from AST");
        assertThat(row.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void aSnapshotMissServesTheIndexRange() {
        TraceHop row = downstreamRow(snapshot(false));

        assertThat(row.sourcePath()).isEqualTo("src/main/java/com/x/SvcIndex.java");
        assertThat(row.sourceLine()).isEqualTo(70);
        assertThat(row.sourceLineEnd()).isEqualTo(75);
    }

    @Test
    void aCalleeReachedTwiceIsOneRowAtItsOwnRangeWhicheverCallSiteReachedIt() {
        TraceHop row = downstreamRow(snapshot(true), EntrypointDownstreamLocationTest::twoPaths);

        assertThat(row.sourcePath()).isEqualTo(CALLEE_PATH);
        assertThat(row.sourceLine()).isEqualTo(20);
        assertThat(row.sourceLineEnd()).isEqualTo(25);
    }
}
