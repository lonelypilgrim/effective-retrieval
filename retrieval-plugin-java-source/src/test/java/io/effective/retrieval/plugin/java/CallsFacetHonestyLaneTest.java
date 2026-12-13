package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, US1 (SC-001) — the FR-002 lane table asserted on REAL extractor output, one cell at a time.
 *
 * <p>Every case drives the shipped extractor over {@code @TempDir} sources. None constructs a
 * {@code Resolution} by hand and none goes through a helper that injects the two keys: "every link has both
 * keys" is true-by-construction under such a helper, which is exactly the refutation US1 records. The
 * criterion is the per-lane VALUES.
 *
 * <p><b>TQ-001 — why each case asserts more than the facet keys.</b> A 244 test and a 246 test that both
 * only assert {@code invocationForm = direct} cover one lane twice under two names. Each case below also
 * pins the observable that DISTINGUISHES its lane: the {@code targetPrecision} the producing factory set,
 * and, where the lane emits one, its audit diagnostic code ({@code CALL_MINTED_BROAD} vs
 * {@code CALL_MINTED_LAMBDA} vs {@code CALL_MINTED_METHODREF} — three codes that are the ONLY thing telling
 * three {@code direct} rows apart).
 *
 * <p>Bytecode-on vs bytecode-off over the SAME sources is what separates the heuristic rows (1–5) from the
 * bytecode rows (6–11): with {@code asm=off} the same fixture takes the heuristic lane, so the differential
 * is a property of the run, not of two hand-picked corpora.
 *
 * <p>Fixture names deliberately avoid the {@code secret} substring and the {@code .key}/{@code .pem}/
 * {@code /.env} suffixes — {@code ProjectProfileLoader.shouldExclude} would drop such a file and the test
 * would then be exercising the secret-skip rule rather than the lane under test (TQ-008).
 */
class CallsFacetHonestyLaneTest {

    private static final String FORM = "invocationForm";
    private static final String BAND = "targetResolution";
    private static final String DIRECT = "direct";
    private static final String METHOD_REF = "method-ref";
    private static final String MUST = "must";
    private static final String MAY = "may";

    // ---- fixtures (row -> source) --------------------------------------------------------------

    /** Rows 1 and 4: a unique project-local method and a unique project-local constructor. */
    private static final String DIRECT_INVOKE = """
            package com.acme;
            public class DirectInvoke {
                private final Helper helper = new Helper();
                void run() {
                    helper.handle();            // row 1: unique member -> exact-member / direct / must
                    Helper made = new Helper(); // row 4: unique ctor   -> exact-member / direct / must
                    made.settle();
                }
            }
            class Helper {
                Helper() {}
                void handle() {}
                void settle() {}
            }
            """;

    /**
     * Rows 3 and 5: the declaring class resolves but the member does not, because the declaring type
     * declares SEVERAL same-name members / constructors. This is the ONLY lane that produces {@code may}.
     */
    private static final String CLASS_FALLBACK_CALLER = """
            package com.acme;
            public class ClassFallbackCaller {
                void run() {
                    Ambiguous other = new Ambiguous(1); // row 5: two same-ARITY ctors -> class fallback
                    other.handle(1);                    // row 3: two same-ARITY handles -> class fallback
                }
            }
            class Ambiguous {
                Ambiguous(int a) {}
                Ambiguous(String a) {}
                void handle(int a) {}
                void handle(String a) {}
            }
            """;

    /** Row 10: the only {@code MethodReferenceExpr} lane in the extractor (feature 245). */
    private static final String METHOD_REF_CALLER = """
            package com.acme;
            import java.util.List;
            public class MethodRefCaller {
                void run(List<Widget> widgets) {
                    widgets.forEach(Widget::activate);   // row 10: method-ref mint
                }
            }
            class Widget { void activate() {} }
            """;

    /** Row 11: a {@code MethodCallExpr} that happens to live inside a lambda body (feature 246). */
    private static final String LAMBDA_BODY_CALLER = """
            package com.acme;
            import java.util.List;
            public class LambdaBodyCaller {
                void run(List<Gadget> gadgets) {
                    gadgets.forEach(g -> g.activate());  // row 11: lambda-body mint, still MethodCallExpr
                }
            }
            class Gadget { void activate() {} }
            """;

    /**
     * Rows 6/8 — the feature-242 RETARGET lane. The heuristic types this receiver well enough to emit an
     * edge; bytecode then confirms/upgrades it, so the run's audit code is {@code CALL_RETARGETED} and the
     * precision is {@code bytecode-confirmed}. It is deliberately NOT a mint fixture: the mint lanes get
     * their own fixtures below, because a cell that accepts {@code bytecode-minted} OR
     * {@code bytecode-confirmed} stays green whichever lane goes dark (the final review's finding).
     */
    private static final String RETARGET_CALLER = """
            package com.acme;
            public class RetargetCaller {
                void run() {
                    unknown().activate();      // receiver is a call chain -> heuristic edge, bytecode confirms
                }
                private Sprocket unknown() { return new Sprocket(); }
            }
            class Sprocket { void activate() {} }
            """;

    /**
     * Row 9a — the feature-243 SINGLE-SITE mint. A method chain deeper than the heuristic's
     * {@code MAX_CHAIN_DEPTH} (4): the heuristic cannot type the receiver of the final {@code z()} and
     * DROPS it, so the drop branch mints from bytecode and emits {@code CALL_MINTED}.
     */
    private static final String SINGLE_SITE_MINT_CALLER = """
            package com.acme;
            public class SingleSiteMintCaller {
                public static class N1 { N2 n2() { return new N2(); } }
                public static class N2 { N3 n3() { return new N3(); } }
                public static class N3 { N4 n4() { return new N4(); } }
                public static class N4 { N5 n5() { return new N5(); } }
                public static class N5 { Target t() { return new Target(); } }
                public static class Target { void z() {} }
                void run(N1 n1) { n1.n2().n3().n4().n5().t().z(); }   // row 9a: 243 single-site mint
            }
            """;

    /**
     * Row 9b — the feature-244 BROAD per-caller enumeration mint. A call to an INHERITED interface method
     * on a type-variable receiver: the heuristic types {@code attr} as the type variable and emits nothing,
     * and it does not reach 243's drop branch either, so ONLY the broad pass mints it
     * ({@code CALL_MINTED_BROAD}). This is the population 243 misses, mirroring the OpenMRS
     * {@code BaseCustomizableData#getActiveAttributes → Voidable#getVoided} shape.
     */
    private static final String BROAD_ENUM_CALLER = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class BroadEnumCaller {
                public interface Voidable { boolean getVoided(); }
                public interface Attribute extends Voidable { }
                public static class Holder<T extends Attribute> {
                    private final List<T> attributes = new ArrayList<>();
                    List<T> getActive() {
                        List<T> active = new ArrayList<>();
                        for (T attr : attributes) {
                            if (!attr.getVoided()) {   // row 9b: 244 broad mint
                                active.add(attr);
                            }
                        }
                        return active;
                    }
                }
            }
            """;

    /** Rows 12/13: the opt-in symbol-solver lane, which builds its own {@code Resolution}. */
    private static final String SOLVER_CALLER = """
            package com.acme;
            public class SolverCaller {
                void run() {
                    Cog cog = new Cog();       // row 13: solver constructor
                    cog.spin();                // row 12: solver method
                }
            }
            class Cog {
                Cog() {}
                void spin() {}
            }
            """;

    // ---- rows 1 / 4 -----------------------------------------------------------------------------

    @Test
    @DisplayName("row 1: heuristic unique method is exact-member -> direct / must")
    void heuristicUniqueMethodIsDirectMust(@TempDir Path project) throws IOException {
        List<Link> links = runHeuristic(project, "DirectInvoke", DIRECT_INVOKE);

        Link row1 = one(links, "DirectInvoke#run", "Helper#handle");
        assertThat(row1.fields()).containsEntry("targetPrecision", "exact-member");
        assertThat(row1.fields()).containsEntry("callKind", "method");
        assertThat(row1.fields()).containsEntry(FORM, DIRECT);
        assertThat(row1.fields()).containsEntry(BAND, MUST);
    }

    @Test
    @DisplayName("row 4: heuristic unique constructor is exact-member -> direct / must (callKind constructor)")
    void heuristicUniqueConstructorIsDirectMust(@TempDir Path project) throws IOException {
        List<Link> links = runHeuristic(project, "DirectInvoke", DIRECT_INVOKE);

        Link row4 = constructorLink(links, "Helper");
        // The distinguishing observable against row 1 is the callKind: same form, same band, different node.
        assertThat(row4.fields()).containsEntry("callKind", "constructor");
        assertThat(row4.fields()).containsEntry("targetPrecision", "exact-member");
        assertThat(row4.fields()).containsEntry(FORM, DIRECT);
        assertThat(row4.fields()).containsEntry(BAND, MUST);
    }

    // ---- rows 3 / 5 — the only two `may` rows ---------------------------------------------------

    @Test
    @DisplayName("row 3: heuristic method class-fallback is declaring-class-fallback -> direct / may")
    void heuristicMethodClassFallbackIsDirectMay(@TempDir Path project) throws IOException {
        List<Link> links = runHeuristic(project, "ClassFallbackCaller", CLASS_FALLBACK_CALLER);

        Link row3 = fallbackLink(links, "method");
        assertThat(row3.fields()).containsEntry("resolutionStrategy", "declaring-class-fallback");
        assertThat(row3.fields()).containsEntry(FORM, DIRECT);
        assertThat(row3.fields()).containsEntry(BAND, MAY);
        // The §5.3 biconditional, on real extractor output: `may` iff declaring-class-fallback.
        assertThat(row3.fields().get(BAND)).isEqualTo(MAY);
    }

    @Test
    @DisplayName("SC-005a / row 5: a CONSTRUCTOR on the class-fallback lane is direct / may")
    void constructorClassFallbackIsDirectMay(@TempDir Path project) throws IOException {
        List<Link> links = runHeuristic(project, "ClassFallbackCaller", CLASS_FALLBACK_CALLER);

        Link row5 = fallbackLink(links, "constructor");
        // SC-005a exists because rows 4 and 5 differ ONLY in the band. A derivation keyed on callKind
        // rather than on Resolution.state would give both rows `must` and this is the cell that catches it.
        assertThat(row5.fields()).containsEntry("callKind", "constructor");
        assertThat(row5.fields()).containsEntry("resolutionStrategy", "declaring-class-fallback");
        assertThat(row5.fields()).containsEntry(FORM, DIRECT);
        assertThat(row5.fields()).containsEntry(BAND, MAY);
    }

    @Test
    @DisplayName("the two axes are orthogonal: the constructor lane produces both must and may")
    void constructorLaneProducesBothBands(@TempDir Path project) throws IOException {
        List<Link> mustSide = runHeuristic(project.resolve("a"), "DirectInvoke", DIRECT_INVOKE);
        List<Link> maySide = runHeuristic(project.resolve("b"), "ClassFallbackCaller", CLASS_FALLBACK_CALLER);

        assertThat(constructorLink(mustSide, "Helper").fields()).containsEntry(BAND, MUST);
        assertThat(fallbackLink(maySide, "constructor").fields()).containsEntry(BAND, MAY);
        // Both are `direct`: the form axis does not move with the band axis.
        assertThat(constructorLink(mustSide, "Helper").fields()).containsEntry(FORM, DIRECT);
        assertThat(fallbackLink(maySide, "constructor").fields()).containsEntry(FORM, DIRECT);
    }

    // ---- row 10 — the ONLY method-ref row -------------------------------------------------------

    @Test
    @DisplayName("row 10: the 245 method-reference mint is method-ref / must")
    void methodReferenceMintIsMethodRefMust(@TempDir Path project) throws IOException {
        Run run = runBytecode(project, "MethodRefCaller", METHOD_REF_CALLER);

        Link row10 = mintedTo(run.links(), "Widget#activate");
        assertThat(row10.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(row10.fields()).containsEntry(FORM, METHOD_REF);
        assertThat(row10.fields()).containsEntry(BAND, MUST);
        // The lane's own audit code — the observable that separates row 10 from rows 9 and 11, all three
        // of which carry targetPrecision = bytecode-minted.
        assertThat(codes(run)).contains(JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF);
        // Form is read off the AST node, not off provenance: this row is bytecode-minted like rows 9/11
        // and is nonetheless the only one of the three that is NOT direct.
        assertThat(row10.confidence()).isEqualTo(Confidence.INFERRED);
    }

    // ---- row 11 — direct despite living in a lambda ---------------------------------------------

    @Test
    @DisplayName("row 11: the 246 lambda-body mint is direct / must — LAMBDA is location, not form")
    void lambdaBodyMintIsDirectMust(@TempDir Path project) throws IOException {
        Run run = runBytecode(project, "LambdaBodyCaller", LAMBDA_BODY_CALLER);

        Link row11 = mintedTo(run.links(), "Gadget#activate");
        assertThat(row11.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(row11.fields()).containsEntry(FORM, DIRECT);
        assertThat(row11.fields()).containsEntry(BAND, MUST);
        // ROADMAP #161 proposed a LAMBDA form value. This code — not the form key — is where "the call
        // lives in a lambda" is recorded, and it is what distinguishes this row from row 9.
        assertThat(codes(run)).contains(JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA);
    }

    // ---- rows 6/8 — the 242 RETARGET lane ---------------------------------------------------------

    @Test
    @DisplayName("rows 6/8: the 242 bytecode-CONFIRMED retarget is direct / must, precision bytecode-confirmed")
    void bytecodeConfirmedRetargetIsDirectMust(@TempDir Path project) throws IOException {
        Run run = runBytecode(project, "RetargetCaller", RETARGET_CALLER);

        Link recovered = one(run.links(), "RetargetCaller#run", "Sprocket#activate");
        // Provenance lives in targetPrecision, which is where ROADMAP #161's BROAD actually belongs — and it
        // is pinned to ONE value. The earlier `isIn(bytecode-minted, bytecode-confirmed)` form stayed green
        // whichever of the two lanes went dark, which is exactly the SC-001 failure mode.
        assertThat(recovered.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(recovered.fields()).containsEntry(FORM, DIRECT);
        assertThat(recovered.fields()).containsEntry(BAND, MUST);
        // The lane's own audit code: this run RETARGETS, it does not mint. If the retarget lane went dark and
        // some mint lane covered for it, the precision above and this code would both move.
        assertThat(codes(run)).contains(JavaExtractionDiagnosticCodes.CALL_RETARGETED);
        assertThat(codes(run)).doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED,
                JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }

    // ---- rows 9a / 9b — the two mint lanes, SEPARATED ---------------------------------------------

    @Test
    @DisplayName("row 9a: the 243 single-site mint is direct / must, bytecode-minted, CALL_MINTED")
    void singleSiteMintIsDirectMust(@TempDir Path project) throws IOException {
        Run run = runBytecode(project, "SingleSiteMintCaller", SINGLE_SITE_MINT_CALLER);

        Link row9a = one(run.links(), "SingleSiteMintCaller#run", "Target#z");
        assertThat(row9a.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(row9a.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        assertThat(row9a.fields()).containsEntry("callKind", "method");
        assertThat(row9a.fields()).containsEntry(FORM, DIRECT);
        assertThat(row9a.fields()).containsEntry(BAND, MUST);
        assertThat(row9a.confidence()).isEqualTo(Confidence.INFERRED);
        // 243's OWN audit code, and NOT 244's — the two mint lanes are attributable, so neither can cover
        // for the other going dark.
        assertThat(codes(run)).contains(JavaExtractionDiagnosticCodes.CALL_MINTED);
        assertThat(codes(run)).doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }

    @Test
    @DisplayName("row 9b: the 244 broad-enumeration mint is direct / must, bytecode-minted, CALL_MINTED_BROAD")
    void broadEnumerationMintIsDirectMust(@TempDir Path project) throws IOException {
        Run run = runBytecode(project, "BroadEnumCaller", BROAD_ENUM_CALLER);

        Link row9b = one(run.links(), "Holder#getActive", "Voidable#getVoided");
        assertThat(row9b.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(row9b.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        assertThat(row9b.fields()).containsEntry(FORM, DIRECT);
        assertThat(row9b.fields()).containsEntry(BAND, MUST);
        assertThat(row9b.confidence()).isEqualTo(Confidence.INFERRED);
        // 244's OWN audit code, and NOT 243's. Row 9b and row 9a are byte-identical on all four facet-facing
        // fields, so this diagnostic is the ONLY observable separating them — which is why the pre-fold
        // single BroadEnumCaller cell could stay green with 244 entirely unhit.
        assertThat(codes(run)).contains(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
        assertThat(codes(run)).doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED);
    }

    // ---- row 7 — the 278 CONSTRUCTOR retarget -----------------------------------------------------

    @Test
    @DisplayName("row 7: the 278 constructor retarget is constructor / direct / must / bytecode-confirmed")
    void constructorRetargetIsDirectMustBytecodeConfirmed(@TempDir Path project) throws IOException {
        // The 278 lane is the ObjectCreationExpr twin of 242: `new Ambiguous(1)` where two same-ARITY
        // constructors exist, so the heuristic can only reach declaring-class-fallback (`may`) and bytecode's
        // descriptor picks the exact one. Nothing else in this suite reaches retargetConstructor(), so before
        // this cell the whole 278 lane could go dark with the suite green.
        Run run = runBytecode(project, "ClassFallbackCaller", CLASS_FALLBACK_CALLER);

        Link row7 = one(run.links(), "ClassFallbackCaller#run", "Ambiguous#<init>");
        assertThat(row7.fields()).containsEntry("callKind", "constructor");
        assertThat(row7.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(row7.fields()).containsEntry("resolutionStrategy", "bytecode-confirmed");
        assertThat(row7.fields()).containsEntry(FORM, DIRECT);
        assertThat(row7.fields()).containsEntry(BAND, MUST);
        assertThat(row7.confidence()).isEqualTo(Confidence.EXACT);
        // The lane's own audit code, tagged `constructor` — the ONLY thing separating row 7 from row 6/8,
        // which carry the identical four facet-facing values under calleeKind=method.
        assertThat(retargetedCalleeKinds(run)).contains("constructor");
    }

    @Test
    @DisplayName("row 5 -> row 7: the 278 retarget MOVES the band may -> must (FR-003 keys on state)")
    void constructorRetargetMovesTheBandFromMayToMust(@TempDir Path project) throws IOException {
        // The band is derived from Resolution.state AFTER enrichment, not from the AST node or the callKind.
        // Same source, same call site, two runs: the heuristic run is `may` (row 5) and the bytecode run is
        // `must` (row 7). A derivation frozen at heuristic time would leave both `may` and this cell fails.
        List<Link> off = runHeuristic(project.resolve("off"), "ClassFallbackCaller", CLASS_FALLBACK_CALLER);
        Run on = runBytecode(project.resolve("on"), "ClassFallbackCaller", CLASS_FALLBACK_CALLER);

        assertThat(fallbackLink(off, "constructor").fields()).containsEntry(BAND, MAY);
        assertThat(one(on.links(), "ClassFallbackCaller#run", "Ambiguous#<init>").fields())
                .containsEntry(BAND, MUST);
    }

    @Test
    @DisplayName("bytecode-on vs bytecode-off over the SAME source: the band never moves to may")
    void bytecodeOnAndOffAgreeOnTheBand(@TempDir Path project) throws IOException {
        Run on = runBytecode(project.resolve("on"), "DirectInvoke", DIRECT_INVOKE);
        List<Link> off = runHeuristic(project.resolve("off"), "DirectInvoke", DIRECT_INVOKE);

        Link withBytecode = one(on.links(), "DirectInvoke#run", "Helper#handle");
        Link withoutBytecode = one(off, "DirectInvoke#run", "Helper#handle");

        // The PRECISION differs between the two runs (that is what the differential proves is live)...
        assertThat(withBytecode.fields().get("targetPrecision"))
                .isNotEqualTo(withoutBytecode.fields().get("targetPrecision"));
        // ...while the facet keys do not. Both lanes reach EXACT_MEMBER, so both are must; both anchor on
        // a MethodCallExpr, so both are direct. This is the FR-003 claim that the band is keyed on state
        // and NOT on the producing lane.
        assertThat(withBytecode.fields()).containsEntry(FORM, DIRECT).containsEntry(BAND, MUST);
        assertThat(withoutBytecode.fields()).containsEntry(FORM, DIRECT).containsEntry(BAND, MUST);
    }

    // ---- rows 12 / 13 — the opt-in symbol-solver lane --------------------------------------------

    @Test
    @DisplayName("rows 12/13: the symbol-solver lane mints both keys (it builds Resolution itself)")
    void symbolSolverLaneMintsBothKeys(@TempDir Path project) throws IOException {
        // The SS lane constructs a Resolution directly rather than through JavaCallResolver.exact(), so a
        // test that only covered exact() would miss this emit site entirely. The lane's default-OFF gate
        // is NOT flipped here — the fixture opts in through the profile, as the shipped SS tests do.
        List<Link> links = runSymbolSolver(project, "SolverCaller", SOLVER_CALLER);

        Link row12 = one(links, "SolverCaller#run", "Cog#spin");
        assertThat(row12.fields()).containsEntry("callKind", "method");
        assertThat(row12.fields()).containsEntry(FORM, DIRECT);
        assertThat(row12.fields()).containsEntry(BAND, MUST);

        Link row13 = constructorLink(links, "Cog");
        assertThat(row13.fields()).containsEntry("callKind", "constructor");
        assertThat(row13.fields()).containsEntry(FORM, DIRECT);
        assertThat(row13.fields()).containsEntry(BAND, MUST);
    }

    // ---- totality -------------------------------------------------------------------------------

    @Test
    @DisplayName("every emitted calls link on every fixture carries BOTH keys with in-set values")
    void everyEmittedLinkCarriesBothKeysWithClosedValues(@TempDir Path project) throws IOException {
        List<Link> all = new ArrayList<>();
        all.addAll(runHeuristic(project.resolve("h1"), "DirectInvoke", DIRECT_INVOKE));
        all.addAll(runHeuristic(project.resolve("h2"), "ClassFallbackCaller", CLASS_FALLBACK_CALLER));
        all.addAll(runBytecode(project.resolve("b1"), "MethodRefCaller", METHOD_REF_CALLER).links());
        all.addAll(runBytecode(project.resolve("b2"), "LambdaBodyCaller", LAMBDA_BODY_CALLER).links());
        all.addAll(runBytecode(project.resolve("b3"), "RetargetCaller", RETARGET_CALLER).links());
        all.addAll(runBytecode(project.resolve("b4"), "SingleSiteMintCaller", SINGLE_SITE_MINT_CALLER).links());
        all.addAll(runBytecode(project.resolve("b5"), "BroadEnumCaller", BROAD_ENUM_CALLER).links());
        all.addAll(runBytecode(project.resolve("b6"), "ClassFallbackCaller", CLASS_FALLBACK_CALLER).links());

        List<Link> calls = all.stream().filter(l -> "calls".equals(l.type())).toList();
        // Not a standalone criterion (US1 records that refutation) — it is the closure check on top of the
        // per-lane VALUE cells above, and it is only meaningful because those cells exist.
        assertThat(calls).isNotEmpty();
        assertThat(calls).allSatisfy(link -> {
            assertThat(link.fields().get(FORM)).isIn(DIRECT, METHOD_REF);
            assertThat(link.fields().get(BAND)).isIn(MUST, MAY);
        });
    }

    // ---- helpers --------------------------------------------------------------------------------

    private record Run(List<Link> links, LinkContext context) {
    }

    private static List<String> codes(Run run) {
        return run.context().diagnostics().stream().map(Diagnostic::code).toList();
    }

    /**
     * The {@code calleeKind} tags on this run's {@code java.parse.call.retargeted} diagnostics — the ONLY
     * observable separating the 242 method-retarget lane from the 278 constructor-retarget lane, which agree
     * on all four facet-facing field values.
     */
    private static List<String> retargetedCalleeKinds(Run run) {
        return run.context().diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_RETARGETED.equals(d.code()))
                .map(d -> String.valueOf(d.details().get("calleeKind")))
                .toList();
    }

    /** Exactly one `calls` link between the two id suffixes — an ambiguous match is an assertion error. */
    private static Link one(List<Link> links, String sourceSuffix, String targetSuffix) {
        List<Link> matches = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> l.sourceId().contains(sourceSuffix))
                .filter(l -> l.targetId().contains(targetSuffix))
                .toList();
        assertThat(matches).as("calls links %s -> %s", sourceSuffix, targetSuffix).hasSize(1);
        return matches.get(0);
    }

    private static Link constructorLink(List<Link> links, String targetType) {
        List<Link> matches = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "constructor".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.targetId().contains(targetType))
                .toList();
        assertThat(matches).as("constructor calls links to %s", targetType).isNotEmpty();
        return matches.get(0);
    }

    private static Link fallbackLink(List<Link> links, String callKind) {
        List<Link> matches = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "declaring-class-fallback".equals(
                        String.valueOf(l.fields().get("resolutionStrategy"))))
                .filter(l -> callKind.equals(String.valueOf(l.fields().get("callKind"))))
                .toList();
        assertThat(matches).as("declaring-class-fallback %s links", callKind).isNotEmpty();
        return matches.get(0);
    }

    private static Link mintedTo(List<Link> links, String targetSuffix) {
        List<Link> matches = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "bytecode-minted".equals(String.valueOf(l.fields().get("targetPrecision"))))
                .filter(l -> l.targetId().contains(targetSuffix))
                .toList();
        assertThat(matches).as("minted calls links to %s", targetSuffix).hasSize(1);
        return matches.get(0);
    }

    /** The heuristic lane only — no compiled classes on disk, so no enricher can retarget or mint. */
    private static List<Link> runHeuristic(Path project, String className, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve(className + ".java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "off"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-343");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(ctx);
    }

    /** The bytecode lanes — the fixture is really compiled, so 242/243/244/245/246/278 can fire. */
    private static Run runBytecode(Path project, String className, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path file = src.resolve(className + ".java");
        Files.writeString(file, source);
        compile(project, file);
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
        return new Run(new JavaCallLinkExtractor().extract(ctx), ctx);
    }

    /** The opt-in symbol-solver lane, enabled through the profile exactly as the shipped SS tests do. */
    private static List<Link> runSymbolSolver(Path project, String className, String source)
            throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve(className + ".java"), source);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-source", Map.of("symbolSolver", true)), List.of(),
                Map.of("java", List.of("src/main/java")), "gen-343");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        return new JavaCallLinkExtractor().extract(ctx);
    }

    private static void compile(Path project, Path source) throws IOException {
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int rc = compiler.run(null, null, null, "-d", out.toString(), source.toString());
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }
    }
}
