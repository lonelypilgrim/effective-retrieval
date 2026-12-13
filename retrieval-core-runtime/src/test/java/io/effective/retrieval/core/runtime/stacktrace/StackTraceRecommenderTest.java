package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (US1/US2/US3 — T022, T031) — the pinned recommendation total order (FR-025..FR-028):
 * status priority over section priority over frame position, the I2 cross-cause walk, suppressed
 * sections last, the ambiguous-winner candidates form, the class_only fallback labelling, and the
 * honest no_project_frame_resolved verdict.
 */
class StackTraceRecommenderTest {

    private static final StackTraceParser PARSER = new StackTraceParser();

    private static Recommendation recommend(GraphSnapshot snapshot, String trace) {
        ParsedTrace parsed = PARSER.parse(trace);
        List<FrameResolution> resolutions = new StackFrameResolver(snapshot).resolveAll(parsed.frames());
        return StackTraceRecommender.recommend(parsed, resolutions);
    }

    private static GraphSnapshot projectSnapshot() {
        return StackTraceFixtures.builder()
                .javaClass("com.x.A", "com.x")
                .javaClass("com.x.B", "com.x")
                .javaClass("com.x.C", "com.x")
                .method("com.x.A", "com.x", "a", "",
                        StackTraceFixtures.exactEvidence("src/A.java", 10, 20))
                .method("com.x.B", "com.x", "b", "",
                        StackTraceFixtures.exactEvidence("src/B.java", 10, 20))
                .method("com.x.C", "com.x", "c", "",
                        StackTraceFixtures.exactEvidence("src/C.java", 10, 20))
                .build();
    }

    @Test
    void deepestCauseTopmostProjectFrameWinsOnAMultiCauseChain() {
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: outer
                \tat com.x.A.a(A.java:12)
                Caused by: java.lang.IllegalStateException: mid
                \tat com.x.B.b(B.java:12)
                Caused by: java.sql.SQLException: deepest
                \tat java.util.HashMap.hash(HashMap.java:1)
                \tat com.x.C.c(C.java:12)
                \tat com.x.B.b(B.java:13)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        // Deepest cause (section 2); its topmost PROJECT frame is C.c (the HashMap frame above it
        // is unmapped and never eligible).
        assertThat(recommendation.sectionIndex()).isEqualTo(2);
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.C#c()");
        assertThat(recommendation.frameIndex()).isEqualTo(3);
        assertThat(recommendation.confidence()).isEqualTo("EXACT");
        assertThat(recommendation.evidence())
                .isEqualTo(new FrameResolution.EvidenceRef("src/C.java", 10, 20, "EXACT"));
        assertThat(recommendation.suggestedCall())
                .isEqualTo(new Recommendation.SuggestedCall("assemble_fix_context",
                        "java.method:com.x.C#c()"));
        assertThat(recommendation.reason())
                .isEqualTo("Topmost exact-resolved project frame of the deepest eligible cause "
                        + "(section 2, depth 2).");
    }

    @Test
    void statusPriorityBeatsSectionPriorityExactInPrimaryOverClassOnlyInDeepestCause() {
        // The deepest cause's only project hit is class_only; the primary has an EXACT hit.
        // Status priority is the OUTER order → the primary's EXACT frame wins.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.A", "com.x")
                .javaClass("com.x.D", "com.x")
                .method("com.x.A", "com.x", "a", "",
                        StackTraceFixtures.exactEvidence("src/A.java", 10, 20))
                .build();
        Recommendation recommendation = recommend(snapshot, """
                java.lang.RuntimeException: outer
                \tat com.x.A.a(A.java:12)
                Caused by: java.sql.SQLException: deepest
                \tat com.x.D.unknownMember(D.java:5)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.A#a()");
        assertThat(recommendation.sectionIndex()).isEqualTo(0);
    }

    @Test
    void allLibraryDeepestCauseYieldsTheProjectWrappingFrame() {
        // I2: the deepest cause is ALL JDK/library frames → it contributes no eligible frame and
        // the walk proceeds to the shallower cause, naming the project WRAPPING frame.
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: outer
                \tat com.x.A.a(A.java:12)
                Caused by: java.lang.IllegalStateException: project wrapper
                \tat com.x.B.b(B.java:12)
                Caused by: org.postgresql.util.PSQLException: connection refused
                \tat org.postgresql.Driver.connect(Driver.java:1)
                \tat java.sql.DriverManager.getConnection(DriverManager.java:1)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        assertThat(recommendation.sectionIndex()).isEqualTo(1);
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.B#b()");
    }

    @Test
    void topmostFramePositionBreaksTiesWithinTheWinningSection() {
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: x
                \tat com.x.B.b(B.java:12)
                \tat com.x.A.a(A.java:12)
                """);
        assertThat(recommendation.frameIndex()).isEqualTo(0); // topmost = nearest the throw site.
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.B#b()");
    }

    @Test
    void suppressedSectionsAreSearchedLastEvenWhenTheyAppearEarlier() {
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: outer
                \tSuppressed: java.io.IOException: closing
                \t\tat com.x.A.a(A.java:12)
                Caused by: java.lang.IllegalStateException: cause
                \tat com.x.B.b(B.java:12)
                """);
        // The suppressed section holds an EXACT frame too, but suppressed sections come LAST in
        // the middle order → the cause's frame wins.
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.B#b()");
        assertThat(recommendation.sectionIndex()).isEqualTo(2);
    }

    @Test
    void ambiguousWinnerPresentsCandidatesAndDisambiguationReasonWithNoSuggestedCall() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Svc", "com.x")
                .method("com.x.Svc", "com.x", "run", "",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .method("com.x.Svc", "com.x", "run", "int",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .build();
        Recommendation recommendation = recommend(snapshot, """
                java.lang.RuntimeException: x
                \tat com.x.Svc.run(Unknown Source)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_AMBIGUOUS);
        assertThat(recommendation.artifactId()).isNull();
        assertThat(recommendation.suggestedCall()).isNull();
        assertThat(recommendation.candidates()).extracting(FrameResolution.Candidate::artifactId)
                .containsExactly("java.method:com.x.Svc#run()", "java.method:com.x.Svc#run(int)");
        assertThat(recommendation.reason()).contains("2 overloads")
                .contains("assemble_fix_context");
    }

    @Test
    void classOnlyFallbackWinsWithClassLevelLabelWhenNoMemberResolvesAnywhere() {
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Gen", "com.x")
                .build();
        Recommendation recommendation = recommend(snapshot, """
                java.lang.RuntimeException: x
                \tat com.x.Gen.access$000(Gen.java:1)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        assertThat(recommendation.artifactId()).isEqualTo("java.class:com.x.Gen");
        assertThat(recommendation.confidence()).isEqualTo("HEURISTIC");
        assertThat(recommendation.reason()).contains("class-level starting point");
        assertThat(recommendation.suggestedCall())
                .isEqualTo(new Recommendation.SuggestedCall("assemble_fix_context",
                        "java.class:com.x.Gen"));
    }

    @Test
    void noProjectFrameAnywhereYieldsTheHonestEmptyVerdict() {
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: x
                \tat java.util.HashMap.hash(HashMap.java:1)
                \tat org.lib.Thing.go(Thing.java:2)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_NO_PROJECT_FRAME);
        assertThat(recommendation.artifactId()).isNull();
        assertThat(recommendation.frameIndex()).isNull();
        assertThat(recommendation.suggestedCall()).isNull();
        assertThat(recommendation.candidates()).isNull();
        assertThat(recommendation.reason()).contains("No project-owned frame resolved");
    }

    @Test
    void ambiguousOverloadStatusBeatsClassOnlyAcrossSections() {
        // Status priority is the OUTER order: an ambiguous_overload hit anywhere outranks a
        // class_only hit even in a deeper cause.
        GraphSnapshot snapshot = StackTraceFixtures.builder()
                .javaClass("com.x.Svc", "com.x")
                .javaClass("com.x.Gen", "com.x")
                .method("com.x.Svc", "com.x", "run", "",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .method("com.x.Svc", "com.x", "run", "int",
                        StackTraceFixtures.rangelessEvidence("src/Svc.java"))
                .build();
        Recommendation recommendation = recommend(snapshot, """
                java.lang.RuntimeException: x
                \tat com.x.Svc.run(Unknown Source)
                Caused by: java.io.IOException: y
                \tat com.x.Gen.access$000(Gen.java:1)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_AMBIGUOUS);
        assertThat(recommendation.sectionIndex()).isEqualTo(0);
        assertThat(recommendation.candidates()).hasSize(2);
    }

    @Test
    void suppressedSectionWinsWhenItHoldsTheOnlyProjectFrame() {
        // Suppressed last in the walk — but still ELIGIBLE: when nothing else resolves, the
        // suppressed frame is the honest starting point (never a fabricated empty verdict).
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: outer
                \tat org.lib.Thing.go(Thing.java:1)
                \tSuppressed: java.io.IOException: closing
                \t\tat com.x.A.a(A.java:12)
                """);
        assertThat(recommendation.status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.A#a()");
        assertThat(recommendation.reason()).contains("suppressed section 1");
    }

    @Test
    void concatenatedTracesWalkChainsInDocumentOrderDeepestFirstWithinEachChain() {
        Recommendation recommendation = recommend(projectSnapshot(), """
                java.lang.RuntimeException: first trace
                \tat org.lib.Thing.go(Thing.java:2)
                Caused by: java.io.IOException: first deep
                \tat com.x.B.b(B.java:12)
                java.lang.IllegalStateException: second trace
                \tat com.x.A.a(A.java:12)
                """);
        // Q1: chain 1 (sections 0+1) is walked first, deepest-first → B.b wins over the second
        // trace's A.a even though both are EXACT.
        assertThat(recommendation.artifactId()).isEqualTo("java.method:com.x.B#b()");
        assertThat(recommendation.sectionIndex()).isEqualTo(1);
    }
}
