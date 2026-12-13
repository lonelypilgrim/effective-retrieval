package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 302 (FR-007/FR-007a): the broad-enumeration lane's anchor-node selection.
 *
 * <p>When several unconsumed call nodes in one caller body share a {@code name#arity}, the pre-302 lane
 * skipped the mint outright — losing the EDGE, not merely the anchor (feature 244, plan-critique C2). It
 * now selects the anchor by CONTAINMENT of a compiler-attributed invoke line, resolves against THAT
 * anchor's own range, and mints once per decisive line.
 *
 * <p>Fixtures use the shape that genuinely reaches the broad lane: a call to an inherited interface method
 * on a TYPE-VARIABLE receiver. The source heuristic types the receiver as the type variable (not a
 * concrete project class) and emits no edge, and it does not reach the 243 drop branch either — so only
 * the broad pass can recover it. Fixtures are multi-line by necessity: the behavior under test is which
 * source line each invoke is attributed to.
 */
class BroadCallLineAnchorTest {

    /**
     * Two calls of the SAME {@code name#arity} on two type-variable receivers, on two DIFFERENT lines,
     * resolving to two DIFFERENT owners ({@code Voidable#check} vs {@code Auditable#check}). Pre-302 this
     * skipped twice over: the bucket held two distinct targets (ambiguous), and the body held two
     * candidate nodes (ambiguous anchor).
     */
    private static final String TWO_TARGETS = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class TwoTargets {
                public interface Voidable { boolean check(); }
                public interface Auditable { boolean check(); }
                public static class Holder<T extends Voidable, U extends Auditable> {
                    private final List<T> voidables = new ArrayList<>();
                    private final List<U> auditables = new ArrayList<>();
                    int count() {
                        int n = 0;
                        for (T t : voidables) { if (t.check()) { n++; } }
                        for (U u : auditables) { if (u.check()) { n--; } }
                        return n;
                    }
                }
            }
            """;

    /** The SAME target invoked from two lines — must still mint exactly ONE edge (ledger dedup). */
    private static final String SAME_TARGET = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class SameTarget {
                public interface Voidable { boolean check(); }
                public interface Attribute extends Voidable { }
                public static class Holder<T extends Attribute> {
                    private final List<T> attributes = new ArrayList<>();
                    int count() {
                        int n = 0;
                        for (T a : attributes) { if (a.check()) { n++; } }
                        for (T b : attributes) { if (!b.check()) { n--; } }
                        return n;
                    }
                }
            }
            """;

    /** Both calls on ONE source line — the line genuinely cannot decide, so the lane must abstain. */
    private static final String SAME_LINE = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class SameLine {
                public interface Voidable { boolean check(); }
                public interface Auditable { boolean check(); }
                public static class Holder<T extends Voidable, U extends Auditable> {
                    private final List<T> voidables = new ArrayList<>();
                    private final List<U> auditables = new ArrayList<>();
                    int count() {
                        int n = 0;
                        for (T t : voidables) { for (U u : auditables) { if (t.check()) { n++; } if (u.check()) { n--; } } }
                        return n;
                    }
                }
            }
            """;

    private record Run(List<Link> links, List<Diagnostic> diagnostics) {
    }

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-302");
    }

    private Run run(Path project, String simpleName, String source, List<String> javacOptions)
            throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path file = src.resolve(simpleName + ".java");
        Files.writeString(file, source);

        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-d", out.toString()));
        args.addAll(javacOptions);
        args.add(file.toString());
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }

        ProjectProfile profile = profile(project);
        ParseRunState shared = ParseRunState.create();
        ParseService artifactService = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, artifactService).artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, null);
        context.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        return new Run(links, List.copyOf(context.diagnostics()));
    }

    private Run run(Path project, String simpleName, String source) throws IOException {
        return run(project, simpleName, source, List.of());
    }

    private static List<Link> mintsTo(Run run, String targetSuffix) {
        return run.links().stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision")))
                .filter(l -> l.targetId().endsWith(targetSuffix))
                .toList();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-007a — two DIFFERENT targets at two lines: two edges, each bound to its OWN call site.
    // ---------------------------------------------------------------------------------------------

    @Test
    void twoTargetsAtTwoLinesMintTwoEdgesEachBoundToItsOwnCallSite(@TempDir Path project) throws IOException {
        Run run = run(project, "TwoTargets", TWO_TARGETS);

        List<Link> toVoidable = mintsTo(run, "Voidable#check()");
        List<Link> toAuditable = mintsTo(run, "Auditable#check()");

        // BOTH recovered. A `break`-after-first-decisive-line rule would produce only one of these, and
        // resolve-by-signature would produce two edges to the SAME (arbitrarily chosen) target.
        assertThat(toVoidable).hasSize(1);
        assertThat(toAuditable).hasSize(1);

        // FR-007a: each edge's evidence cites the call site of ITS OWN target. `t.check()` is on source
        // line 12 and `u.check()` on line 13 — the edges must not be cross-attributed.
        assertThat(toVoidable.get(0).evidence().get(0).lineStart()).isEqualTo(12);
        assertThat(toAuditable.get(0).evidence().get(0).lineStart()).isEqualTo(13);
        assertThat(toVoidable.get(0).sourceId()).isEqualTo("java.method:com.acme.TwoTargets.Holder#count()");
        assertThat(toAuditable.get(0).sourceId()).isEqualTo("java.method:com.acme.TwoTargets.Holder#count()");
    }

    @Test
    void lineAnchoredMintsKeepInferredConfidenceAndNodeRangeEvidence(@TempDir Path project)
            throws IOException {
        Run run = run(project, "TwoTargets", TWO_TARGETS);
        Link minted = mintsTo(run, "Voidable#check()").get(0);

        // RC-002: a line disambiguates, it NEVER promotes. Broad mints stay INFERRED.
        assertThat(minted.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(minted.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        // Evidence is the ANCHOR NODE's own range — not the compiler-attributed line used to pick it.
        assertThat(minted.evidence()).hasSize(1);
        assertThat(minted.evidence().get(0).lineStart()).isEqualTo(12);
        assertThat(minted.evidence().get(0).lineEnd()).isEqualTo(12);
        assertThat(minted.evidence().get(0).snippet()).isEqualTo("t.check()");
    }

    @Test
    void bothMintsAreAuditedByTheBroadDiagnostic(@TempDir Path project) throws IOException {
        Run run = run(project, "TwoTargets", TWO_TARGETS);

        List<Diagnostic> broadMints = run.diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD.equals(d.code()))
                .toList();

        assertThat(broadMints).hasSize(2);
        assertThat(broadMints).extracting(d -> String.valueOf(d.details().get("target")))
                .containsExactlyInAnyOrder(
                        "java.method:com.acme.TwoTargets.Voidable#check()",
                        "java.method:com.acme.TwoTargets.Auditable#check()");
    }

    // ---------------------------------------------------------------------------------------------
    // Intra-signature dedup — the SAME target at two lines is still ONE edge.
    // ---------------------------------------------------------------------------------------------

    @Test
    void sameTargetAtTwoLinesMintsExactlyOneEdgeAnchoredAtTheFirstDecisiveLine(@TempDir Path project)
            throws IOException {
        Run run = run(project, "SameTarget", SAME_TARGET);

        List<Link> minted = mintsTo(run, "Voidable#check()");

        // Two decisive lines, one target: the ledger dedup must still yield exactly one edge.
        assertThat(minted).hasSize(1);
        // Deterministically the FIRST decisive line (`a.check()` on line 11), not the second (line 12).
        assertThat(minted.get(0).evidence().get(0).lineStart()).isEqualTo(11);
        assertThat(minted.get(0).evidence().get(0).snippet()).isEqualTo("a.check()");
    }

    // ---------------------------------------------------------------------------------------------
    // Story 2 AS-2 / AS-3 — abstain when nothing is decisive. Today's behavior, preserved.
    // ---------------------------------------------------------------------------------------------

    @Test
    void twoCandidatesOnOneLineAreNotDecisiveAndMintNothing(@TempDir Path project) throws IOException {
        // AS-2: both invokes attributed to the same line and both nodes contain it → no unique containment.
        Run run = run(project, "SameLine", SAME_LINE);

        assertThat(mintsTo(run, "Voidable#check()")).isEmpty();
        assertThat(mintsTo(run, "Auditable#check()")).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-005a item 2 — the ONE bounded new observable this feature permits.
    // ---------------------------------------------------------------------------------------------

    /**
     * The shape that produces it: a NESTED call spanning two lines. The outer node's range (12-13)
     * contains BOTH attributed invokes, while line 12 is contained only by the outer node — so the line
     * IS decisive for anchoring, but the anchor's range then covers two distinct targets and cannot
     * resolve. Pre-302 the lane skipped on the two-candidate gate before resolution was attempted, so no
     * diagnostic was emitted; now one is.
     */
    private static final String NESTED = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class Nested {
                public interface Alpha { String check(String s); }
                public interface Beta { String check(String s); }
                public static class Holder<T extends Alpha, U extends Beta> {
                    private final List<T> alphas = new ArrayList<>();
                    private final List<U> betas = new ArrayList<>();
                    String run(String s) {
                        for (T a : alphas) { for (U b : betas) {
                            return a.check(
                                b.check(s));
                        } }
                        return s;
                    }
                }
            }
            """;

    @Test
    void aDecisiveAnchorWhoseRangeStillCannotResolveEmitsExactlyOneAmbiguityDiagnostic(
            @TempDir Path project) throws IOException {
        Run run = run(project, "Nested", NESTED);

        List<Diagnostic> ambiguous = run.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.CALL_AMBIGUOUS.equals(d.code()))
                .filter(d -> String.valueOf(d.details().get("caller")).contains("Nested"))
                .toList();

        // The bound: this is ONE emission, not a flood. It requires all three conditions at once
        // (>1 candidate, a decisive line, a range that still cannot resolve).
        assertThat(ambiguous).hasSize(1);
        assertThat(ambiguous.get(0).details())
                .containsEntry("distinctTargets", 2)
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_NOT_UNIQUE);

        // The algorithm degrades PER LINE rather than per signature, which is the point of iterating
        // all decisive lines instead of breaking at the first:
        //   line 12 → contained only by the OUTER node (12-13) → decisive → that node is anchored and
        //             marked used; its range spans BOTH invokes, so it cannot resolve → the one
        //             diagnostic above, and no mint. Abstaining, exactly as FR-008 requires.
        //   line 13 → the outer node is now in usedNodes, so only the INNER node contains it →
        //             decisive → anchored, range (13,13) → one target → minted.
        assertThat(mintsTo(run, "Alpha#check(String)"))
                .as("the outer call could not be resolved by its own range, so it must abstain")
                .isEmpty();
        List<Link> inner = mintsTo(run, "Beta#check(String)");
        assertThat(inner)
                .as("the inner call IS decidable and must still be recovered — an undecidable sibling "
                        + "must not suppress a decidable one")
                .hasSize(1);
        assertThat(inner.get(0).evidence().get(0).lineStart()).isEqualTo(13);
        assertThat(inner.get(0).evidence().get(0).snippet()).isEqualTo("b.check(s)");
    }

    @Test
    void withoutLineInformationTheLaneStillSkips(@TempDir Path project) throws IOException {
        // AS-3: -g:none strips the LineNumberTable, so no line can ever be decisive and the pre-302
        // skip stands. This is the SC-004 shape at fixture scale.
        Run run = run(project, "TwoTargets", TWO_TARGETS, List.of("-g:none"));

        assertThat(mintsTo(run, "Voidable#check()")).isEmpty();
        assertThat(mintsTo(run, "Auditable#check()")).isEmpty();
        assertThat(run.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }
}
