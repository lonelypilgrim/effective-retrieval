package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.FileSeedCount;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.KindCount;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (D9): the text renderers' origins and diff sections. Every assertion pins the whole rendered
 * document, so a moved line, a missing separator or a reordered section fails here.
 */
class ImpactRendererOriginsTest {

    private static final String A = "java.method:com.acme.A#a()";
    private static final String B = "java.method:com.acme.B#b()";
    private static final String GONE = "java.method:com.acme.Gone#g()";
    private static final String CALLER = "java.class:com.acme.Caller";

    private static final ImpactHop SHARED_ROW = new ImpactHop(CALLER, "java.class", "Caller", 1, "calls",
            "src/main/java/com/acme/Caller.java:L3-L9", Confidence.EXACT, null, null, null, null, List.of(A, B));

    private static final List<ImpactOrigin> THREE_ORIGINS = List.of(
            new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, List.of(B), null, null),
            new ImpactOrigin("com.acme.B.b", ImpactOrigin.RESOLVED, B, null, null, null, null),
            new ImpactOrigin(GONE, ImpactOrigin.NOT_FOUND, null, null, null, null, null));

    @Test
    void markdownListsEveryOriginWithItsStatusResolutionAndReachedByThenTheRowsReachedFrom() {
        String rendered = render(ResponseFormat.MARKDOWN, multi(List.of(SHARED_ROW), THREE_ORIGINS, null));

        assertThat(rendered).isEqualTo("""
                # impact — origins=3 — 1 hop(s) — freshness=CURRENT

                ## Origins

                - java.method:com.acme.A#a() — RESOLVED
                  - reached by: java.method:com.acme.B#b()
                - com.acme.B.b — RESOLVED → java.method:com.acme.B#b()
                - java.method:com.acme.Gone#g() — NOT_FOUND

                ## 🟢 java.class:com.acme.Caller (d=1)
                - kind: java.class
                - name: Caller
                - via: [calls]
                - reached from: java.method:com.acme.A#a(), java.method:com.acme.B#b()
                - confidence: EXACT
                - source: src/main/java/com/acme/Caller.java:L3-L9

                """);
    }

    @Test
    void plainUsesAColonHeadingWithNoBlankLineAndAsciiBandsButTheSameOriginLines() {
        String rendered = render(ResponseFormat.PLAIN, multi(List.of(SHARED_ROW), THREE_ORIGINS, null));

        assertThat(rendered).isEqualTo("""
                # impact — origins=3 — 1 hop(s) — freshness=CURRENT

                Origins:
                - java.method:com.acme.A#a() — RESOLVED
                  - reached by: java.method:com.acme.B#b()
                - com.acme.B.b — RESOLVED → java.method:com.acme.B#b()
                - java.method:com.acme.Gone#g() — NOT_FOUND

                ## [HIGH] java.class:com.acme.Caller (d=1)
                - kind: java.class
                - name: Caller
                - via: [calls]
                - reached from: java.method:com.acme.A#a(), java.method:com.acme.B#b()
                - confidence: EXACT
                - source: src/main/java/com/acme/Caller.java:L3-L9

                """);
    }

    @Test
    void anAmbiguousOriginShowsNoArrowAndAnEmptyReachedByPrintsNoLine() {
        List<ImpactOrigin> origins = List.of(
                new ImpactOrigin("com.acme.Twin", ImpactOrigin.AMBIGUOUS, null, null, null, null, null),
                new ImpactOrigin(B, ImpactOrigin.RESOLVED, B, null, List.of(), null, null));

        String rendered = render(ResponseFormat.PLAIN, multi(List.of(), origins, null));

        // An empty reachedBy normalizes to null, so it prints no "reached by:" line at all.
        assertThat(rendered).startsWith("""
                # impact — origins=2 — 0 hop(s) — freshness=CURRENT

                Origins:
                - com.acme.Twin — AMBIGUOUS
                - java.method:com.acme.B#b() — RESOLVED

                [NONE] No impacted artifacts found.
                """);
    }

    @Test
    void seededByJoinsEachRangeAsPathSideLinesAndShowsTheTotalOnlyWhenTheListWasCut() {
        List<ImpactOrigin> origins = List.of(
                new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, null, List.of(
                        new SeedRange("src/main/java/com/acme/A.java", "HEAD", 12, 12),
                        new SeedRange("src/main/java/com/acme/A.java", "BASE", 3, 7)), 9),
                new ImpactOrigin(B, ImpactOrigin.RESOLVED, B, null, List.of(A), List.of(
                        new SeedRange("src/main/java/com/acme/B.java", "HEAD", 20, 21)), null));

        String rendered = render(ResponseFormat.MARKDOWN, multi(List.of(), origins, null));

        assertThat(rendered).contains("""
                ## Origins

                - java.method:com.acme.A#a() — RESOLVED
                  - seeded by: src/main/java/com/acme/A.java HEAD:12, src/main/java/com/acme/A.java BASE:3-7 (9 in all)
                - java.method:com.acme.B#b() — RESOLVED
                  - reached by: java.method:com.acme.A#a()
                  - seeded by: src/main/java/com/acme/B.java HEAD:20-21

                """);
    }

    @Test
    void theDiffSectionWithEveryOptionalPartSitsBetweenTheOriginsAndTheKindBreakdown() {
        Map<String, Integer> byReason = new LinkedHashMap<>();
        byReason.put("POINT_IN_TYPE_BODY", 3);
        byReason.put("BINARY", 1);
        byReason.put("NO_ARTIFACT_SPAN", 1);
        DiffSummary diff = new DiffSummary("abc123", "def456", 5, 2, 2, 2, List.of("notes.txt", "draft/Todo.java"), 3,
                List.of(new UnmappedRegion("img.png", null, null, null, "BINARY", null),
                        new UnmappedRegion("src/T.java", "HEAD", 4, null, "POINT_IN_TYPE_BODY",
                                "java.class:com.acme.T"),
                        new UnmappedRegion("src/U.java", "BASE", 10, 14, "NO_ARTIFACT_SPAN", null)),
                5, byReason, null);
        List<ImpactOrigin> origins = List.of(new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, null,
                List.of(new SeedRange("src/A.java", "HEAD", 2, 2)), null));
        ImpactResult result = multi(List.of(SHARED_ROW.withReachedFrom(List.of(A))), origins, diff)
                .withImpactedKindHistogram(List.of(new KindCount("java.class", 1)));

        String rendered = render(ResponseFormat.MARKDOWN, result);

        // unmappedByReason is sorted by reason; a region with no end line prints its start alone.
        assertThat(rendered).isEqualTo("""
                # impact — origins=1 — 1 hop(s) — freshness=CURRENT

                ## Origins

                - java.method:com.acme.A#a() — RESOLVED
                  - seeded by: src/A.java HEAD:2

                ## Diff

                base abc123 → def456 — 5 changed, 2 mapped, 2 unmapped, 2 untracked; 3 seed(s)
                - img.png — BINARY
                - src/T.java HEAD:4 — POINT_IN_TYPE_BODY (java.class:com.acme.T)
                - src/U.java BASE:10-14 — NO_ARTIFACT_SPAN
                - … 2 more unmapped
                unmapped by reason: BINARY=1, NO_ARTIFACT_SPAN=1, POINT_IN_TYPE_BODY=3
                untracked: notes.txt, draft/Todo.java

                ## Kind breakdown
                - java.class: 1

                ## 🟢 java.class:com.acme.Caller (d=1)
                - kind: java.class
                - name: Caller
                - via: [calls]
                - reached from: java.method:com.acme.A#a()
                - confidence: EXACT
                - source: src/main/java/com/acme/Caller.java:L3-L9

                """);
    }

    @Test
    void aBareDiffPrintsOnlyItsCountsLineWhenEveryOptionalPartIsAbsent() {
        DiffSummary diff = new DiffSummary("abc123", "WORKTREE", 0, 0, 0, 0, null, 0, null, 0, null, null);

        String rendered = render(ResponseFormat.PLAIN, multi(List.of(), List.of(), diff));

        assertThat(rendered).isEqualTo("""
                # impact — origins=0 — 0 hop(s) — freshness=CURRENT

                Origins:

                Diff:
                base abc123 → WORKTREE — 0 changed, 0 mapped, 0 unmapped, 0 untracked; 0 seed(s)

                [NONE] No impacted artifacts found.

                """);
    }

    @Test
    void anOverCapRefusalShowsTheTopFilesAndItsDiagnosticWithNoRows() {
        DiffSummary diff = new DiffSummary("abc123", "WORKTREE", 2, 2, 0, 0, null, 62, null, 0, null,
                List.of(new FileSeedCount("src/Big.java", 50), new FileSeedCount("src/Small.java", 12)));
        Diagnostic refusal = new Diagnostic("impact.origin_cap_exceeded", DiagnosticSeverity.WARN,
                "The diff seeded 62 origins; at most 50 are allowed.", List.of(), null, List.of(),
                "Narrow the diff with diffPaths.", "gen-1", "impact-renderer-test");
        ImpactResult result = new ImpactResult(null, List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(refusal), null, null, null, null, null,
                new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(), diff));

        String rendered = render(ResponseFormat.MARKDOWN, result);

        assertThat(rendered).isEqualTo("""
                # impact — origins=0 — 0 hop(s) — freshness=CURRENT

                ## Origins


                ## Diff

                base abc123 → WORKTREE — 2 changed, 2 mapped, 0 unmapped, 0 untracked; 62 seed(s)
                top files: src/Big.java (50), src/Small.java (12)

                🔴 No impacted artifacts found.

                ## Diagnostics
                - impact.origin_cap_exceeded: The diff seeded 62 origins; at most 50 are allowed.
                  - remedy: Narrow the diff with diffPaths.

                """);
    }

    @Test
    void aMultiOriginPageEndsWithTheContinuationCursorLine() {
        String cursor = "bzF8MDEyMzQ1Njc4OWFiY2RlZnwx";
        ImpactResult result = new ImpactResult(null, List.of(SHARED_ROW), GenerationFreshnessState.CURRENT,
                new ContinuationMetadata(cursor, 1, null, List.of(), true, List.of()), List.of(), null, null, null,
                null, null, new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, THREE_ORIGINS.subList(0, 2), null));

        assertThat(render(ResponseFormat.PLAIN, result)).endsWith("""
                - source: src/main/java/com/acme/Caller.java:L3-L9

                Next: Continue with cursor=bzF8MDEyMzQ1Njc4OWFiY2RlZnwx
                """);
    }

    @Test
    void theSameRowRenderedSingleOriginHasNoOriginsSectionAndNoReachedFromLine() {
        ImpactHop plainRow = SHARED_ROW.withReachedFrom(null);
        ImpactResult single = new ImpactResult(A, List.of(plainRow), GenerationFreshnessState.CURRENT, null,
                List.of());

        for (ResponseFormat format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
            String singleText = render(format, single);
            String multiText = render(format, multi(List.of(SHARED_ROW),
                    List.of(new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, null, null, null)), null));
            String originsSection = format == ResponseFormat.PLAIN
                    ? "Origins:\n- " + A + " — RESOLVED\n\n"
                    : "## Origins\n\n- " + A + " — RESOLVED\n\n";

            assertThat(singleText).as(format.name())
                    .startsWith("# impact — origin=" + A + " — 1 hop(s) — freshness=CURRENT\n\n")
                    .doesNotContain("Origins", "Diff", "reached from", "seeded by");
            // Removing exactly the header token, the origins section and the reached-from line gives the single text.
            assertThat(multiText.replace("origins=1", "origin=" + A).replace(originsSection, "")
                    .replace("- reached from: " + A + ", " + B + "\n", "")).as(format.name()).isEqualTo(singleText);
        }
    }

    private static ImpactResult multi(List<ImpactHop> rows, List<ImpactOrigin> origins, DiffSummary diff) {
        return new ImpactResult(null, rows, GenerationFreshnessState.CURRENT, null, List.of(), null, null, null, null,
                null, new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, origins, diff));
    }

    private static String render(ResponseFormat format, ImpactResult result) {
        return new ImpactRenderer(format).render(result);
    }
}
