package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 261 (T011, US4) — the core kind-dispatched terminal fan-out seam. A {@code terminalFanOut=false}
 * kind stays SINGLETON even with &gt;1 terminal link in the snapshot (flag-pinned, guards FR-009/SC-004); a
 * {@code terminalFanOut=true} kind with 2 terminal links fans out to 2 candidate rows; the primary (the one
 * expanded into downstream) is the lowest target id; an {@code entrypoint.ambiguous_handler} WARN names the
 * entrypoint + every candidate id + states the pick is arbitrary; N=0 still yields
 * {@code entrypoint.unresolved_handler}; N=1 fan-out yields exactly one candidate with NO ambiguous_handler.
 * Read-model-only (the full-service path is the GOLDEN/e2e job).
 */
class EntrypointFanoutSeamTest {

    private static final String GEN = "gen-1";

    private static final String FANOUT_KIND = "entrypoint.profile";
    private static final String FANOUT_LINK = "entrypoint.profile.handled_by";
    private static final String SINGLE_KIND = "spring.endpoint";
    private static final String SINGLE_LINK = "spring.endpoint.handled_by";

    private static EntrypointKindRegistry registry() {
        return EntrypointKindRegistry.build(List.of(declaring(
                // terminalFanOut=false (default via 2-arg ctor): pinned to singleton.
                new EntrypointKindDeclaration(SINGLE_KIND, List.of(SINGLE_LINK)),
                // terminalFanOut=true: may surface >1 candidate row.
                new EntrypointKindDeclaration(FANOUT_KIND, List.of(FANOUT_LINK), true))));
    }

    private static RetrievalPlugin declaring(EntrypointKindDeclaration... declarations) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("decl", "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(declarations);
            }
        };
    }

    private static Artifact art(String id, String kind, String name, String sourcePath, int line,
                                Confidence confidence, String producer, Map<String, Object> fields) {
        Evidence evidence = new Evidence(producer, sourcePath, line, line, name, "fixture", confidence);
        return new Artifact(id, kind, "root", name, name, "summary " + name, "search " + name,
                sourcePath + ":L" + line, fields, producer, GEN, List.of(evidence));
    }

    private static Link link(String src, String tgt, String type) {
        Evidence e = new Evidence("p", "src/l.txt", 1, 1, type, "fixture " + type, Confidence.INFERRED);
        return new Link(src + "|" + type + "|" + tgt, src, tgt, type, Confidence.INFERRED, "fixture " + type,
                Map.of(), "p", GEN, List.of(e));
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private EntrypointTraceReadModel readModel(GraphSnapshot snapshot, FlowRunner flowRunner) {
        return new EntrypointTraceReadModel(snapshot, snapshot::artifact, flowRunner,
                id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT, registry());
    }

    private static TestCoverageView emptyCoverage() {
        return new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED, "subject", "java.method",
                TestCoverageView.DIRECTION_COVERED_BY, List.of(), null, false, 0, null);
    }

    private static FlowExplanationResult emptyFlow() {
        return new FlowExplanationResult("none", GEN, GenerationFreshnessState.CURRENT, "0 steps",
                List.of(), null, List.of());
    }

    private static List<String> codes(EntrypointTraceResult result) {
        return result.envelope().diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static Diagnostic diagnostic(EntrypointTraceResult result, String code) {
        return result.envelope().diagnostics().stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow(() -> new AssertionError("no diagnostic " + code + " in " + codes(result)));
    }

    // (a) A non-fan-out kind stays singleton EVEN WITH >1 terminal link in the snapshot (flag-pinned).
    @Test
    void nonFanoutKindStaysSingletonEvenWithMultipleTerminalLinks() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("spring.endpoint:E", SINGLE_KIND, "GET /e", "src/main/java/E.java", 10,
                                Confidence.EXACT, "spring-mvc", Map.of("urlPatterns", List.of("/e"))),
                        art("java.method:E.a", "java.method", "a", "src/main/java/E.java", 11,
                                Confidence.EXACT, "java-source", Map.of()),
                        art("java.method:E.b", "java.method", "b", "src/main/java/E.java", 12,
                                Confidence.EXACT, "java-source", Map.of())),
                // TWO handled_by links of the registered type — the non-fan-out kind must still pick ONE.
                List.of(link("spring.endpoint:E", "java.method:E.b", SINGLE_LINK),
                        link("spring.endpoint:E", "java.method:E.a", SINGLE_LINK)));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/e", null, 8, 20, null);

        assertThat(result.candidates()).singleElement().satisfies(c -> {
            assertThat(c.artifactId()).isEqualTo("spring.endpoint:E");
            assertThat(c.handler()).isNotNull();
            // MIN(targetId) tie-break → java.method:E.a (byte-identical legacy walk).
            assertThat(c.handler().artifactId()).isEqualTo("java.method:E.a");
            assertThat(c.handler().linkType()).isEqualTo(SINGLE_LINK);
        });
        assertThat(codes(result)).doesNotContain("entrypoint.ambiguous_handler",
                "entrypoint.unresolved_handler");
    }

    // (b)+(c)+(d) A fan-out kind with 2 terminal links fans out to 2 candidate rows; primary = lowest id;
    // ambiguous_handler WARN names entrypoint + BOTH candidate ids + arbitrary-pick note.
    @Test
    void fanoutKindWithTwoTerminalsFansOutPrimaryLowestIdAmbiguousNamesAll() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.profile:c.xml#/foo", FANOUT_KIND, "/foo",
                                "webapp/WEB-INF/c.xml", 5, Confidence.INFERRED, "entrypoint-xml",
                                Map.of("urlPatterns", List.of("/foo"))),
                        art("java.method:com.x.H#do(int)", "java.method", "do",
                                "src/main/java/com/x/H.java", 20, Confidence.EXACT, "java-source", Map.of()),
                        art("java.method:com.x.H#do(java.lang.String)", "java.method", "do",
                                "src/main/java/com/x/H.java", 30, Confidence.EXACT, "java-source", Map.of())),
                List.of(link("entrypoint.profile:c.xml#/foo", "java.method:com.x.H#do(java.lang.String)",
                                FANOUT_LINK),
                        link("entrypoint.profile:c.xml#/foo", "java.method:com.x.H#do(int)", FANOUT_LINK)));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/foo", null, 8, 20, null);

        // Two candidate rows, both for the same entrypoint, one handler each, ordered by target id asc.
        assertThat(result.candidates()).hasSize(2);
        assertThat(result.candidates()).allSatisfy(c ->
                assertThat(c.artifactId()).isEqualTo("entrypoint.profile:c.xml#/foo"));
        assertThat(result.candidates()).extracting(c -> c.handler().artifactId())
                .containsExactly("java.method:com.x.H#do(int)",
                        "java.method:com.x.H#do(java.lang.String)");
        // Primary (the expanded one, lowest target id) is first.
        EntrypointCandidate primary = result.candidates().get(0);
        assertThat(primary.handler().artifactId()).isEqualTo("java.method:com.x.H#do(int)");
        assertThat(primary.handler().linkType()).isEqualTo(FANOUT_LINK);

        Diagnostic ambiguous = diagnostic(result, "entrypoint.ambiguous_handler");
        assertThat(ambiguous.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(ambiguous.message()).contains("entrypoint.profile:c.xml#/foo")
                .contains("java.method:com.x.H#do(int)")
                .contains("java.method:com.x.H#do(java.lang.String)")
                .containsIgnoringCase("arbitrary");
        // The candidate ids are named in the structured affected list too.
        assertThat(ambiguous.affectedArtifactIds())
                .contains("java.method:com.x.H#do(int)",
                        "java.method:com.x.H#do(java.lang.String)");
    }

    // (e) N=0 → unchanged entrypoint.unresolved_handler.
    @Test
    void fanoutKindWithZeroTerminalsYieldsUnresolvedHandler() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.profile:c.xml#/bar", FANOUT_KIND, "/bar",
                        "webapp/WEB-INF/c.xml", 5, Confidence.INFERRED, "entrypoint-xml",
                        Map.of("urlPatterns", List.of("/bar")))),
                List.of());

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/bar", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNull();
        assertThat(c.unresolvedReason()).isNotBlank();
        assertThat(codes(result)).contains("entrypoint.unresolved_handler")
                .doesNotContain("entrypoint.ambiguous_handler");
    }

    // (f) N=1 fan-out → exactly one candidate, NO ambiguous_handler (happy path).
    @Test
    void fanoutKindWithOneTerminalYieldsSingleCandidateNoAmbiguous() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.profile:c.xml#/baz", FANOUT_KIND, "/baz",
                                "webapp/WEB-INF/c.xml", 5, Confidence.INFERRED, "entrypoint-xml",
                                Map.of("urlPatterns", List.of("/baz"))),
                        art("java.method:com.x.H#only()", "java.method", "only",
                                "src/main/java/com/x/H.java", 20, Confidence.EXACT, "java-source", Map.of())),
                List.of(link("entrypoint.profile:c.xml#/baz", "java.method:com.x.H#only()", FANOUT_LINK)));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/baz", null, 8, 20, null);

        assertThat(result.candidates()).singleElement().satisfies(c -> {
            assertThat(c.handler()).isNotNull();
            assertThat(c.handler().artifactId()).isEqualTo("java.method:com.x.H#only()");
            assertThat(c.handler().linkType()).isEqualTo(FANOUT_LINK);
        });
        assertThat(codes(result)).doesNotContain("entrypoint.ambiguous_handler",
                "entrypoint.unresolved_handler");
    }
}
