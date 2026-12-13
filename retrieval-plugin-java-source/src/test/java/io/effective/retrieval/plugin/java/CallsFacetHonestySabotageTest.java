package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, TQ-007 + PG-4 — the two ROADMAP rules this feature deliberately REFUTED, encoded as oracles
 * that must FAIL against shipped extractor output, plus the fail-loud branch on an unmapped state.
 *
 * <p>These are not renamed duplicates of the lane cells. Each one below states a rule a reasonable reader
 * would have implemented from the ROADMAP text and then demonstrates, against real output, that the rule is
 * wrong. Without them the corrections in FR-002/FR-003 are commentary rather than a tested claim.
 */
class CallsFacetHonestySabotageTest {

    private static final String FORM = "invocationForm";
    private static final String BAND = "targetResolution";

    /**
     * A caller whose receiver the heuristic cannot type, so the call is recovered from bytecode with
     * {@code candidateCount = 0}. This is the population ROADMAP #170's cardinality rule would mislabel.
     */
    private static final String RETARGET_CALLER = """
            package com.acme;
            public class RetargetCaller {
                void run() {
                    unknown().activate();
                }
                private Sprocket unknown() { return new Sprocket(); }
            }
            class Sprocket { void activate() {} }
            """;

    private static final String LAMBDA_BODY_CALLER = """
            package com.acme;
            import java.util.List;
            public class LambdaBodyCaller {
                void run(List<Gadget> gadgets) {
                    gadgets.forEach(g -> g.activate());
                }
            }
            class Gadget { void activate() {} }
            """;

    private static final String METHOD_REF_CALLER = """
            package com.acme;
            import java.util.List;
            public class MethodRefCaller {
                void run(List<Widget> widgets) {
                    widgets.forEach(Widget::activate);
                }
            }
            class Widget { void activate() {} }
            """;

    // ---- TQ-007(a): #170's cardinality rule, refuted -------------------------------------------

    @Test
    @DisplayName("TQ-007a: the `candidateCount == 0 => may` oracle FAILS against shipped bytecode output")
    void cardinalityOracleFailsAgainstMintedOutput(@TempDir Path project) throws IOException {
        List<Link> links = runBytecode(project, "RetargetCaller", RETARGET_CALLER);
        Link recovered = callsLink(links, "Sprocket#activate");

        // The premise the oracle needs: this really IS a candidateCount == 0 link. If the fixture stopped
        // producing one, the refutation below would pass vacuously, so it is asserted first.
        assertThat(intField(recovered, "candidateCount"))
                .as("the whole sabotage hinges on this link carrying candidateCount == 0")
                .isZero();

        // ROADMAP #170 as written: "exactly-resolved AND cardinality 1 -> MUST; otherwise MAY".
        String underRoadmapRule = intField(recovered, "candidateCount") == 1 ? "must" : "may";

        assertThat(underRoadmapRule)
                .as("the ROADMAP rule labels this link `may` — that is the inversion this feature corrects")
                .isEqualTo("may");
        assertThat(recovered.fields().get(BAND))
                .as("the SHIPPED derivation, keyed on Resolution.state, labels it `must`. Bytecode "
                        + "resolution is a single exact target with no candidate list, so candidateCount is "
                        + "0 precisely BECAUSE the resolution is exact — the highest-precision population "
                        + "in the graph is what the cardinality rule would have thrown away.")
                .isEqualTo("must");
        assertThat(recovered.fields().get(BAND))
                .as("shipped output must DISAGREE with the ROADMAP oracle; agreement means someone "
                        + "implemented the cardinality rule")
                .isNotEqualTo(underRoadmapRule);
    }

    @Test
    @DisplayName("TQ-007a (other half): `candidateCount == 1` does not imply must-by-cardinality either")
    void cardinalityOracleAlsoMislabelsTheFallbackLane(@TempDir Path project) throws IOException {
        // The mirror-image counterexample: a class-fallback link with candidateCount == 2 is `may` under
        // BOTH rules, which proves nothing — so the case that discriminates is the heuristic EXACT lane,
        // where candidateCount == 1 and the two rules happen to agree. The cell that matters is that the
        // shipped value is not READ from candidateCount at all, which the zero-count case above shows.
        List<Link> links = runHeuristic(project, "Chain", """
                package com.acme;
                public class Chain {
                    void run() {
                        make().activate();     // method-chain receiver: HEURISTIC, candidateCount 1, must
                    }
                    Cog make() { return new Cog(); }
                }
                class Cog { void activate() {} }
                """);
        Link chained = callsLink(links, "Cog#activate");
        assertThat(intField(chained, "candidateCount")).isEqualTo(1);
        assertThat(chained.fields()).containsEntry(BAND, "must");
        // ...and this is a HEURISTIC-confidence link. #170's rule would call it `must` too, but for the
        // wrong reason; FR-003 pins that the band tracks state, never confidence and never cardinality.
        assertThat(chained.confidence().name())
                .as("a heuristic chain is still `must` — the band is a resolution state, not a quality score")
                .isIn("HEURISTIC", "INFERRED", "EXACT");
    }

    // ---- TQ-007(b): #161's DIRECT-as-worded, refuted -------------------------------------------

    @Test
    @DisplayName("TQ-007b: the 244 broad mint stays `direct` — BROAD is provenance, not an invocation form")
    void broadMintStaysDirect(@TempDir Path project) throws IOException {
        List<Link> links = runBytecode(project, "RetargetCaller", RETARGET_CALLER);
        Link recovered = callsLink(links, "Sprocket#activate");

        // The oracle a reader would build from #161's {DIRECT, METHOD_REF, LAMBDA, BROAD}: anything the
        // bytecode lane produced is BROAD, hence not DIRECT, hence dropped by a DIRECT-only default.
        boolean roadmapWouldCallItBroad =
                "bytecode-minted".equals(recovered.fields().get("targetPrecision"))
                        || "bytecode-confirmed".equals(recovered.fields().get("targetPrecision"));
        assertThat(roadmapWouldCallItBroad)
                .as("premise: this link IS bytecode-provenanced, so #161's rule would classify it BROAD")
                .isTrue();

        assertThat(recovered.fields())
                .as("shipped form is DIRECT: the node is a MethodCallExpr, and #161's DIRECT-only default "
                        + "would therefore have deleted the entire 243/244/246 recall programme from the "
                        + "default surface")
                .containsEntry(FORM, "direct");
    }

    @Test
    @DisplayName("TQ-007b: the 246 lambda-body mint stays `direct` — LAMBDA is location, not form")
    void lambdaBodyMintStaysDirect(@TempDir Path project) throws IOException {
        List<Link> links = runBytecode(project, "LambdaBodyCaller", LAMBDA_BODY_CALLER);
        Link inLambda = callsLink(links, "Gadget#activate");

        assertThat(inLambda.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(inLambda.fields()).containsEntry(FORM, "direct");
        // The contrast that makes this a second lane rather than the same one renamed: over the SAME
        // bytecode-minted provenance, only the MethodReferenceExpr node yields method-ref.
        List<Link> refLinks = runBytecode(project.resolve("ref"), "MethodRefCaller", METHOD_REF_CALLER);
        assertThat(callsLink(refLinks, "Widget#activate").fields())
                .containsEntry("targetPrecision", "bytecode-minted")
                .containsEntry(FORM, "method-ref");
    }

    // ---- FR-013: 084 fields are untouched -------------------------------------------------------

    @Test
    @DisplayName("FR-013: callKind and every other 084 field are unchanged on every lane")
    void feature084FieldsAreUnchanged(@TempDir Path project) throws IOException {
        List<Link> bytecode = runBytecode(project.resolve("b"), "LambdaBodyCaller", LAMBDA_BODY_CALLER);
        List<Link> heuristic = runHeuristic(project.resolve("h"), "Plain", """
                package com.acme;
                public class Plain {
                    private final Cog cog = new Cog();
                    void run() { cog.activate(); }
                }
                class Cog { void activate() {} }
                """);

        for (Link link : List.of(callsLink(bytecode, "Gadget#activate"), callsLink(heuristic, "Cog#activate"))) {
            assertThat(link.fields()).containsKeys("callKind", "targetPrecision", "sourcePath",
                    "resolutionReason", "resolutionStrategy", "candidateCount", "candidateIds");
            assertThat(link.fields()).containsEntry("callKind", "method");
            // resolutionStrategy mirrors targetPrecision — the invariant the SC-006 agreement rests on.
            assertThat(link.fields().get("resolutionStrategy"))
                    .isEqualTo(link.fields().get("targetPrecision"));
        }
    }

    // ---- PG-4: fail loud on an unmapped state ---------------------------------------------------

    @Test
    @DisplayName("PG-4: an unmapped Resolution.state throws rather than silently minting `must`")
    void unmappedStateFailsLoudly() {
        // emitsLink() admits only EXACT_MEMBER and CLASS_FALLBACK, so no emit site can reach the mint with
        // any of the three states below. Unreachability is NOT a substitute for the branch: `else -> must`
        // would be indistinguishable from a correct mapping in every golden in this feature, and `must` is
        // the value the default walk KEEPS — a leaked state would silently widen the blast radius.
        for (JavaCallResolver.State unmapped : List.of(
                JavaCallResolver.State.UNRESOLVED_PROJECT_LOOKING,
                JavaCallResolver.State.AMBIGUOUS,
                JavaCallResolver.State.IGNORED_EXTERNAL)) {
            assertThatThrownBy(() -> JavaCallEvidenceFactory.targetResolution(unmapped))
                    .as("state %s must fail loudly, never default to must", unmapped)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("targetResolution")
                    .hasMessageContaining(unmapped.name());
        }
    }

    @Test
    @DisplayName("PG-4: the two mapped states still map, so the throw is not a blanket failure")
    void mappedStatesStillMap() {
        assertThat(JavaCallEvidenceFactory.targetResolution(JavaCallResolver.State.EXACT_MEMBER))
                .isEqualTo("must");
        assertThat(JavaCallEvidenceFactory.targetResolution(JavaCallResolver.State.CLASS_FALLBACK))
                .isEqualTo("may");
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static int intField(Link link, String key) {
        return ((Number) link.fields().get(key)).intValue();
    }

    private static Link callsLink(List<Link> links, String targetSuffix) {
        List<Link> matches = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> l.targetId().contains(targetSuffix))
                .toList();
        assertThat(matches).as("calls links to %s", targetSuffix).hasSize(1);
        return matches.get(0);
    }

    private static List<Link> runHeuristic(Path project, String className, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve(className + ".java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "off"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-343");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts();
        return new JavaCallLinkExtractor().extract(new LinkContext(profile, query -> null, artifacts,
                io.effective.retrieval.core.api.model.LinkExtractionScope.PROJECT_WIDE));
    }

    private static List<Link> runBytecode(Path project, String className, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path file = src.resolve(className + ".java");
        Files.writeString(file, source);
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int rc = compiler.run(null, null, null, "-d", out.toString(), file.toString());
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-343");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        return new JavaCallLinkExtractor().extract(ctx);
    }
}
