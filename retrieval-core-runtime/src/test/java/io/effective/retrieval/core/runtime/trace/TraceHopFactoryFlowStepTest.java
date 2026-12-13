package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 525 (FR-001, FR-002, FR-003) — {@link TraceHopFactory#fromFlowStep}, the downstream-hop builder. A
 * downstream hop's location is the <em>reached</em> artifact's own location, by the rule {@code fromLink} applies:
 * its first evidence (path, start, end), else its {@code sourceLocation} (path and {@code :L} line), else the crossed
 * link's evidence (path, start, end), always one pair. The step's {@code sourceLocation} stands in for the reached
 * artifact when no lookup finds it (the flow engine copied it from that artifact). Identity, kind, link type,
 * producer, reason and band come from the step. Before 525 the line came from the link (the call site, in the
 * caller's file) and the path from the callee: a pair that pointed nowhere.
 */
class TraceHopFactoryFlowStepTest {

    private static final String CALLEE = "java.method:com.x.Svc#find()";
    private static final Evidence CALL_SITE =
            new Evidence("java-source", "src/Caller.java", 42, 43, "find()", "call", Confidence.INFERRED);

    private static FlowStep step(String sourceLocation, List<Evidence> linkEvidence) {
        return new FlowStep(1, 2, "java.method:com.x.Caller#run()", CALLEE, "java.method", "find",
                "com.x.Svc#find()", "service", "link-1", "calls", Confidence.INFERRED, "calls find",
                "java-calls", "gen", sourceLocation, linkEvidence);
    }

    /** A null {@code evidence} gives the artifact pathless evidence only (an artifact must carry some). */
    private static Artifact callee(String sourceLocation, Evidence evidence) {
        Evidence first = evidence != null ? evidence
                : new Evidence("java-source", null, null, null, "find", "declaration", Confidence.EXACT);
        return new Artifact(CALLEE, "java.method", "root", "find", "com.x.Svc#find()", "summary", "search",
                sourceLocation, Map.of(), "java-source", "gen", List.of(first));
    }

    private static Evidence own(String path, Integer start, Integer end) {
        return new Evidence("java-source", path, start, end, "find", "declaration", Confidence.EXACT);
    }

    private static TraceHopFactory reaching(Artifact artifact) {
        return new TraceHopFactory(id -> Optional.empty(), id -> Optional.ofNullable(artifact));
    }

    private static void assertLocation(TraceHop hop, String path, Integer start, Integer end) {
        assertThat(hop.sourcePath()).isEqualTo(path);
        assertThat(hop.sourceLine()).isEqualTo(start);
        assertThat(hop.sourceLineEnd()).isEqualTo(end);
    }

    @Test
    void theReachedArtifactsOwnEvidenceIsTheLocationAndTheStepKeepsTheLinkFields() {
        TraceHop hop = reaching(callee("src/Svc.java", own("src/Svc.java", 10, 14)))
                .fromFlowStep(step("src/Svc.java", List.of(CALL_SITE)));

        assertLocation(hop, "src/Svc.java", 10, 14);
        assertThat(hop.artifactId()).isEqualTo(CALLEE);
        assertThat(hop.kind()).isEqualTo("java.method");
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.producer()).isEqualTo("java-calls");
        assertThat(hop.reason()).isEqualTo("calls find");
        assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void theReachedArtifactsEvidencePathWinsOverADifferentStepLocation() {
        TraceHop hop = reaching(callee("src/Svc.java", own("src/main/Svc.java", 10, 14)))
                .fromFlowStep(step("src/Other.java:L3", List.of(CALL_SITE)));

        assertLocation(hop, "src/main/Svc.java", 10, 14);
    }

    @Test
    void aBlankEvidencePathServesTheSourceLocationRungNotTheEvidenceLinesOrTheLink() {
        TraceHop hop = reaching(callee("src/X.java:L5", own(" ", 7, 9)))
                .fromFlowStep(step("src/Step.java:L30", List.of(CALL_SITE)));

        assertLocation(hop, "src/X.java", 5, null);
    }

    @Test
    void aReachedArtifactWithoutEvidenceServesItsSourceLocationLine() {
        TraceHop hop = reaching(callee("src/Svc.java:L12-L19", null))
                .fromFlowStep(step("src/Svc.java:L12-L19", List.of(CALL_SITE)));

        assertLocation(hop, "src/Svc.java", 12, null);
    }

    @Test
    void aReachedArtifactWithABareSourceLocationServesItsPathAndNoLine() {
        TraceHop hop = reaching(callee("src/Svc.java", null)).fromFlowStep(step("src/Svc.java", List.of(CALL_SITE)));

        assertLocation(hop, "src/Svc.java", null, null);
    }

    @Test
    void aReachedArtifactWithNoLocationFallsBackToTheWholeLinkEvidencePair() {
        TraceHop hop = reaching(callee("", null)).fromFlowStep(step(null, List.of(CALL_SITE)));

        assertLocation(hop, "src/Caller.java", 42, 43);
    }

    @Test
    void anUnreachableArtifactServesTheStepsSourceLocationBeforeTheLinkEvidence() {
        TraceHop hop = reaching(null).fromFlowStep(step("src/Svc.java:L12", List.of(CALL_SITE)));

        assertLocation(hop, "src/Svc.java", 12, null);
    }

    @Test
    void anUnreachableArtifactWithABareStepLocationServesThePathAndNoLine() {
        TraceHop hop = reaching(null).fromFlowStep(step("src/Svc.java", List.of(CALL_SITE)));

        assertLocation(hop, "src/Svc.java", null, null);
    }

    @Test
    void anUnreachableArtifactWithoutAStepLocationServesTheWholeLinkEvidencePair() {
        TraceHop hop = reaching(null).fromFlowStep(step(null, List.of(CALL_SITE)));

        assertLocation(hop, "src/Caller.java", 42, 43);
    }

    @Test
    void noLocationAnywhereServesAnEmptyPathAndNoLines() {
        TraceHop hop = reaching(null).fromFlowStep(step(null, List.of()));

        assertLocation(hop, "", null, null);
    }

    @Test
    void theDownstreamLookupIsTheReachedLookupWhileFromLinkKeepsTheIndexLookup() {
        Function<String, Optional<Artifact>> index =
                id -> Optional.of(callee("src/Index.java", own("src/Index.java", 70, 75)));
        Function<String, Optional<Artifact>> reached =
                id -> Optional.of(callee("src/Snapshot.java", own("src/Snapshot.java", 20, 25)));
        TraceHopFactory factory = new TraceHopFactory(index, reached);
        Link link = new Link("l", "java.method:com.x.Caller#run()", CALLEE, "calls", Confidence.INFERRED, "r",
                Map.of(), "java-source", "gen", List.of(CALL_SITE));

        assertLocation(factory.fromFlowStep(step("src/Svc.java", List.of(CALL_SITE))), "src/Snapshot.java", 20, 25);
        assertLocation(factory.fromLink(CALLEE, link), "src/Index.java", 70, 75);
    }

    @Test
    void theOneArgumentFactoryReadsTheReachedArtifactThroughItsOnlyLookup() {
        TraceHopFactory factory = new TraceHopFactory(id -> Optional.of(callee("src/Svc.java",
                own("src/Svc.java", 10, 14))));

        assertLocation(factory.fromFlowStep(step("src/Svc.java", List.of(CALL_SITE))), "src/Svc.java", 10, 14);
    }

    @Test
    void kindOfDerivesThePrefixAndReturnsTheWholeIdWhenThereIsNoColon() {
        assertThat(TraceHopFactory.kindOf("db.table:public.users")).isEqualTo("db.table");
        assertThat(TraceHopFactory.kindOf("nocolon")).isEqualTo("nocolon");
    }

    @Test
    void theKindComesFromTheStepEvenWhenTheReachedArtifactIsAbsent() {
        TraceHop hop = reaching(null).fromFlowStep(step("src/X.java:L1", List.of()));

        assertThat(hop.kind()).isEqualTo("java.method");
    }
}
