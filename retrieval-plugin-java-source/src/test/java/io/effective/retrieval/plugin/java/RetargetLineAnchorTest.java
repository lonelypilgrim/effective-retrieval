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
 * Feature 302 (FR-006, US1): the RETARGET lane end-to-end through the plugin — proving
 * {@link CallSiteRetargeter} really supplies the call node's source range and that overloads which were
 * previously abandoned as ambiguous now resolve to their own targets.
 *
 * <p>The enricher-level tests in {@code retrieval-java-parse} exercise ranged {@code resolveCallSite}
 * directly with hand-built ranges. This suite closes the gap the enricher tests cannot: that
 * {@code rangeOf(callSite.node())} is actually wired at the three node-bearing query sites, and that a
 * REAL multi-line chained {@code MethodCallExpr} range (not a hand-built one) contains its
 * compiler-attributed invoke line.
 */
class RetargetLineAnchorTest {

    private static final String API = """
            package com.acme;
            public class Api {
                public void foo(String s) {}
                public void foo(Integer i) {}
            }
            """;

    /** Two same-arity overloads called on two DIFFERENT lines — pre-302 both stayed heuristic. */
    private static final String TWO_LINE_CALLER = """
            package com.acme;
            public class TwoLineCaller {
                void run(Api a, String s, Integer i) {
                    a.foo(s);
                    a.foo(i);
                }
            }
            """;

    /**
     * A REAL multi-line chained call. The {@code MethodCallExpr} for {@code make().foo(s)} begins on
     * line 4 and ends on line 5, while javac attributes the invoke to a line inside that span. An
     * equality rule against the node's first line would fail; containment succeeds.
     */
    private static final String CHAINED_CALLER = """
            package com.acme;
            public class ChainedCaller {
                void run(String s, Integer i) {
                    make()
                        .foo(s);
                    make()
                        .foo(i);
                }
                Api make() { return new Api(); }
            }
            """;

    private record Run(List<Link> links, List<Diagnostic> diagnostics) {
    }

    private Run run(Path project, Map<String, String> sources) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            Path file = src.resolve(entry.getKey() + ".java");
            Files.writeString(file, entry.getValue());
            files.add(file);
        }
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-d", out.toString()));
        files.forEach(f -> args.add(f.toString()));
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }

        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-302");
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

    private static List<Link> callsTo(Run run, String caller, String target) {
        return run.links().stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> l.sourceId().contains(caller))
                .filter(l -> target.equals(l.targetId()))
                .toList();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-006 — the retargeter really supplies the node range (US1 AS-1, end to end).
    // ---------------------------------------------------------------------------------------------

    @Test
    void twoOverloadsOnSeparateLinesBothRetargetToTheirOwnOverload(@TempDir Path project)
            throws IOException {
        Run run = run(project, Map.of("Api", API, "TwoLineCaller", TWO_LINE_CALLER));

        List<Link> toString = callsTo(run, "TwoLineCaller#run", "java.method:com.acme.Api#foo(String)");
        List<Link> toInteger = callsTo(run, "TwoLineCaller#run", "java.method:com.acme.Api#foo(Integer)");

        // Pre-302 the (foo,1) bucket held two distinct targets, so BOTH call sites were abandoned as
        // ambiguous and kept their heuristic resolution. Each now resolves to its own overload.
        assertThat(toString).hasSize(1);
        assertThat(toInteger).hasSize(1);
        assertThat(toString.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(toInteger.get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(toString.get(0).fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(toInteger.get(0).fields()).containsEntry("targetPrecision", "bytecode-confirmed");

        // Each edge is evidenced at ITS OWN call site: `a.foo(s)` line 4, `a.foo(i)` line 5.
        assertThat(toString.get(0).evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(toInteger.get(0).evidence().get(0).lineStart()).isEqualTo(5);

        // Resolved, therefore no ambiguity diagnostic for this caller at all.
        assertThat(run.diagnostics())
                .filteredOn(d -> JavaParseDiagnosticCodes.CALL_AMBIGUOUS.equals(d.code()))
                .filteredOn(d -> String.valueOf(d.details().get("caller")).contains("TwoLineCaller"))
                .isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // US1 AS-4 — a REAL multi-line chained call, not a hand-built range.
    // ---------------------------------------------------------------------------------------------

    @Test
    void multiLineChainedCallResolvesBecauseMatchingIsContainmentNotEquality(@TempDir Path project)
            throws IOException {
        Run run = run(project, Map.of("Api", API, "ChainedCaller", CHAINED_CALLER));

        List<Link> toString = callsTo(run, "ChainedCaller#run", "java.method:com.acme.Api#foo(String)");
        List<Link> toInteger = callsTo(run, "ChainedCaller#run", "java.method:com.acme.Api#foo(Integer)");

        assertThat(toString).hasSize(1);
        assertThat(toInteger).hasSize(1);
        assertThat(toString.get(0).fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(toInteger.get(0).fields()).containsEntry("targetPrecision", "bytecode-confirmed");

        // The evidence range SPANS the chain (`make()` on one line, `.foo(s)` on the next), which is
        // exactly the shape an equality-against-first-line rule cannot handle: the node begins on line 4
        // and ends on line 5, so a single-line key could not describe it.
        assertThat(toString.get(0).evidence().get(0).lineStart()).isEqualTo(4);
        assertThat(toString.get(0).evidence().get(0).lineEnd()).isEqualTo(5);
        assertThat(toInteger.get(0).evidence().get(0).lineStart()).isEqualTo(6);
        assertThat(toInteger.get(0).evidence().get(0).lineEnd()).isEqualTo(7);

        assertThat(run.diagnostics())
                .filteredOn(d -> JavaParseDiagnosticCodes.CALL_AMBIGUOUS.equals(d.code()))
                .filteredOn(d -> String.valueOf(d.details().get("caller")).contains("ChainedCaller"))
                .isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-010 — the owned diagnostic carries an exact token, non-vacuously.
    // ---------------------------------------------------------------------------------------------

    @Test
    void bothOverloadsOnOneLineStillAmbiguousAndTaggedNotUnique(@TempDir Path project) throws IOException {
        String sameLine = """
                package com.acme;
                public class SameLineCaller {
                    void run(Api a, String s, Integer i) {
                        a.foo(s); a.foo(i);
                    }
                }
                """;
        Run run = run(project, Map.of("Api", API, "SameLineCaller", sameLine));

        List<Diagnostic> ambiguous = run.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.CALL_AMBIGUOUS.equals(d.code()))
                .filter(d -> String.valueOf(d.details().get("caller")).contains("SameLineCaller"))
                .toList();

        // NON-VACUOUS: the diagnostic must actually be emitted before its details can mean anything.
        assertThat(ambiguous).isNotEmpty();
        assertThat(ambiguous).allSatisfy(d -> assertThat(d.details())
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_NOT_UNIQUE));
        // And the key appears on NO other diagnostic in the same run (FR-010 exclusivity), asserted
        // against a run that provably produced at least one carrier.
        assertThat(run.diagnostics())
                .filteredOn(d -> d.details().containsKey(JavaParseDiagnosticCodes.LINE_ANCHORING))
                .isNotEmpty()
                .allSatisfy(d -> assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.CALL_AMBIGUOUS));
    }
}
