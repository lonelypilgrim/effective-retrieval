package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 246 (Phase 3b, US1/US2): end-to-end lambda-body call minting. Compiles a fixture (real
 * {@code lambda$} synthetic methods), runs the artifact + call extractors over one shared run state, and
 * asserts the minted {@code calls} edges are attributed to the lexically-enclosing real method, AST-anchored
 * to the {@code MethodCallExpr} line inside the lambda, project-local, {@code INFERRED}/{@code bytecode-minted}
 * — and that external calls, two-lambda collisions, super::, and anon-class-in-lambda mint nothing, with the
 * regular lane left byte-identical.
 */
class LambdaBodyMintIntegrationTest {

    private static final String STREAMS = """
            package com.acme;
            import java.util.List;
            public class Streams {
                void run(List<Item> items) {
                    items.forEach(i -> i.activate());   // lambda body → Item.activate (net-new)
                }
            }
            class Item { void activate() {} }
            """;

    private static final String EXTERNAL = """
            package com.acme;
            import java.util.List;
            public class Ext {
                void run(List<String> items) {
                    items.forEach(s -> s.trim());        // external String.trim → silent
                }
            }
            """;

    private static final String COLLAPSE = """
            package com.acme;
            import java.util.List;
            public class Collapse {
                private final Item item = new Item();
                void run(List<Item> items) {
                    item.activate();                     // field receiver typeable → heuristic edge run→Item#activate
                    items.forEach(i -> i.activate());    // lambda-param receiver → heuristic drops → lambda lane
                }                                        //   sees Item#activate already edged → skip (collapse)
            }
            class Item { void activate() {} }
            """;

    private static final String CTOR_LAMBDA = """
            package com.acme;
            import java.util.List;
            public class CtorLambda {
                CtorLambda(List<Item> items) {
                    items.forEach(i -> i.activate());    // lambda in CONSTRUCTOR body → caller <init>
                }
            }
            class Item { void activate() {} }
            """;

    private static final String NESTED = """
            package com.acme;
            import java.util.List;
            public class NestedL {
                void run(List<List<Item>> xss) {
                    xss.forEach(xs -> xs.forEach(i -> i.activate())); // NESTED lambda → attribute to run
                }
            }
            class Item { void activate() {} }
            """;

    private static final String TWO_LAMBDAS = """
            package com.acme;
            import java.util.List;
            public class TwoL {
                void run(List<Item> a, List<Item> b) {
                    a.forEach(i -> i.activate());        // two lambdas, SAME target+arity → >1 candidate → skip
                    b.forEach(i -> i.activate());
                }
            }
            class Item { void activate() {} }
            """;

    private static final String OVERLOAD_AMBIGUOUS = """
            package com.acme;
            import java.util.List;
            public class Ov {
                void run(Foo f) { List.of(f).forEach(x -> x.tick()); }  // lambda$run$N → Foo.tick
                void run(Bar b) { List.of(b).forEach(x -> x.tick()); }  // lambda$run$N → Bar.tick
            }                                                           // distinct-erasure overloads share enclosing
            class Foo { void tick() {} }                                // name "run" → over-union has TWO distinct
            class Bar { void tick() {} }                                // tick#0 targets → R4 skips both
            """;

    private static final String PRIVATE_HELPER = """
            package com.acme;
            import java.util.List;
            public class Priv {
                void run(List<Priv> items) {
                    items.forEach(p -> p.secret());      // PRIVATE method on a lambda-param receiver (heuristic
                }                                        //   drops the untyped receiver) → lambda lane mints
                private void secret() {}
            }
            """;

    private static final String SUPER_REF = """
            package com.acme;
            public class SubL extends BaseL {
                Runnable make() { return super::greet; } // super:: → synthetic bridge, no MethodCallExpr → silent
            }
            class BaseL { void greet() {} }
            """;

    private static final String ANON_IN_LAMBDA = """
            package com.acme;
            import java.util.List;
            public class AnonL {
                void run(List<String> xs) {
                    xs.forEach(s -> {
                        Runnable r = new Runnable() {
                            public void run() { helper(); }   // call inside ANON method inside a lambda
                        };
                        r.run();
                    });
                }
                void helper() {}
            }
            """;

    private static final String MIX_PROJECT = """
            package com.acme;
            import java.util.List;
            public class Mix {
                void run(List<Item> items) {
                    directHelper();                      // regular edge run→directHelper
                    items.forEach(i -> i.activate());    // lambda → Item.activate (lambda mint)
                }
                void directHelper() {}
            }
            class Item { void activate() {} }
            """;

    private static final String MIX_EXTERNAL = """
            package com.acme;
            import java.util.List;
            public class Mix {
                void run(List<Item> items) {
                    directHelper();                      // regular edge run→directHelper (same as MIX_PROJECT)
                    items.forEach(i -> i.toString());    // lambda → external Object.toString → no lambda mint
                }
                void directHelper() {}
            }
            class Item { void activate() {} }
            """;

    // ---- assertions ----

    @Test
    void mintsLambdaBodyProjectCallAttributedToEnclosingMethod(@TempDir Path project) throws IOException {
        Run run = run(project, "Streams", STREAMS, "auto");
        List<Link> minted = lambdaMintedTo(run.links(), "Item#activate");
        assertThat(minted).hasSize(1);

        Link edge = minted.get(0);
        assertThat(edge.sourceId()).contains("Streams#run");
        assertThat(edge.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(edge.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        assertThat(edge.reason()).contains("lambda-body");
        assertThat(edge.evidence()).allSatisfy(ev -> assertThat(ev.lineStart()).isNotNull());

        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA);
    }

    @Test
    void externalCallInLambdaMintsNothing(@TempDir Path project) throws IOException {
        Run run = run(project, "Ext", EXTERNAL, "auto");
        assertThat(lambdaMinted(run.links())).isEmpty();
        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA);
    }

    @Test
    void lambdaCallAlreadyEdgedDirectlyCollapses(@TempDir Path project) throws IOException {
        Run run = run(project, "Collapse", COLLAPSE, "auto");
        // Item#activate is edged directly (typeable field receiver) AND called in a lambda (untypeable param
        // receiver, heuristic-dropped) → the lambda lane sees it already edged from run → mints nothing.
        assertThat(lambdaMintedTo(run.links(), "Item#activate")).isEmpty();
        // The directly-edged call is present and is NOT a lambda mint (collapse to a single edge at the snapshot).
        assertThat(callsTo(run.links(), "Item#activate")).isNotEmpty();
    }

    @Test
    void mintsLambdaInConstructorBody(@TempDir Path project) throws IOException {
        Run run = run(project, "CtorLambda", CTOR_LAMBDA, "auto");
        List<Link> minted = lambdaMintedTo(run.links(), "Item#activate");
        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).sourceId()).contains("CtorLambda");
    }

    @Test
    void nestedLambdaAttributesToNearestEnclosingRealMethod(@TempDir Path project) throws IOException {
        Run run = run(project, "NestedL", NESTED, "auto");
        List<Link> minted = lambdaMintedTo(run.links(), "Item#activate");
        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).sourceId()).contains("NestedL#run");
    }

    @Test
    void twoLambdasCallingSameTargetMintNothing(@TempDir Path project) throws IOException {
        // FR-016: >1 unconsumed candidate node of the same name#arity → the single-node gate skips both.
        Run run = run(project, "TwoL", TWO_LAMBDAS, "auto");
        assertThat(lambdaMintedTo(run.links(), "Item#activate")).isEmpty();
    }

    @Test
    void overloadedEnclosingLambdasWithDistinctTargetsMintNothing(@TempDir Path project) throws IOException {
        // R4 target-side gate: the lambda enumeration is keyed by enclosing NAME only (the lambda$ segment
        // carries no arity), so both run(List<Foo>) and run(List<Bar>) over-union into key "Ov#run" → the
        // tick#0 signature has TWO distinct targets (Foo.tick, Bar.tick) → the distinct-target gate skips it
        // for BOTH overloads (conservative; bounds cross-overload mis-attribution to zero, FR-016).
        Run run = run(project, "Ov", OVERLOAD_AMBIGUOUS, "auto");
        assertThat(lambdaMintedTo(run.links(), "Foo#tick")).isEmpty();
        assertThat(lambdaMintedTo(run.links(), "Bar#tick")).isEmpty();
    }

    @Test
    void mintsLambdaCallToPrivateEnclosingHelper(@TempDir Path project) throws IOException {
        // declaringMethod applies NO visibility filter → an unqualified private helper call inside a lambda mints.
        Run run = run(project, "Priv", PRIVATE_HELPER, "auto");
        assertThat(lambdaMintedTo(run.links(), "Priv#secret")).hasSize(1);
    }

    @Test
    void superMethodReferenceInLambdaMintsNothing(@TempDir Path project) throws IOException {
        // super::greet desugars to a synthetic lambda$make$0 bridge; the bridge body's super.greet() invoke IS
        // recorded, but there is no MethodCallExpr inside a lambda body in source → no anchor → silent (FR-010).
        Run run = run(project, "SubL", SUPER_REF, "auto");
        assertThat(lambdaMinted(run.links())).isEmpty();
    }

    @Test
    void callInsideAnonClassInsideLambdaMintsNothing(@TempDir Path project) throws IOException {
        // C1: the helper() call's enclosing callable is the anon run(), NOT a direct member of AnonL
        // (memberOfEnclosing false) → excluded from the lambda lane → no spurious/dangling edge.
        Run run = run(project, "AnonL", ANON_IN_LAMBDA, "auto");
        assertThat(lambdaMintedTo(run.links(), "AnonL#helper")).isEmpty();
    }

    @Test
    void mintedEdgesAreDeterministicAcrossRuns(@TempDir Path project) throws IOException {
        Run first = run(project, "Streams", STREAMS, "auto");
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> second = new JavaCallLinkExtractor().extract(ctx);

        assertThat(lambdaMintedIds(first.links())).isNotEmpty();
        assertThat(lambdaMintedIds(second)).isEqualTo(lambdaMintedIds(first.links()));
    }

    @Test
    void asmOffMintsNothing(@TempDir Path project) throws IOException {
        assertThat(lambdaMinted(run(project, "Streams", STREAMS, "off").links())).isEmpty();
    }

    @Test
    void lambdaLaneAddsOnlyItsOwnEdgeNotRegularEdges(@TempDir Path project, @TempDir Path baseline)
            throws IOException {
        // FR-012 (integration signal): a body with a regular invoke AND a lambda-body call — the non-minted
        // (regular) calls edges are byte-identical whether the lambda body calls a project method (mints) or an
        // external one (no mint); only the lambda mint differs, so the lambda lane does not leak into regular
        // edges. (The RIGOROUS byte-identity proof — that the lambda recording/pass perturbs 244/245 not at all
        // — is at the ASM/index layer: BytecodeCallIndexTest.addLambdaCallDoesNotPerturb... +
        // AsmBytecodeEnricherLambdaTest.enclosingMethodRegularCallsFromIsUnchanged..., and the OpenMRS drift
        // where 243/244/245/missing-from-graph/artifacts are byte-identical.)
        Run withMint = run(project, "Mix", MIX_PROJECT, "auto");
        Run noMint = run(baseline, "Mix", MIX_EXTERNAL, "auto");

        java.util.function.Function<List<Link>, List<String>> regular = links -> links.stream()
                .filter(l -> "calls".equals(l.type())
                        && !"bytecode-minted".equals(l.fields().get("targetPrecision")))
                .map(l -> l.id() + "|" + l.targetId() + "|" + l.fields().get("targetPrecision"))
                .sorted().toList();
        assertThat(regular.apply(withMint.links())).isEqualTo(regular.apply(noMint.links()));
        assertThat(lambdaMintedTo(withMint.links(), "Item#activate")).hasSize(1);
        assertThat(lambdaMinted(noMint.links())).isEmpty();
    }

    @Test
    void lambdaLaneEmitsNoMissingFromGraph(@TempDir Path project) throws IOException {
        // FR-008: the lambda lane is silent on unresolvable (external) calls — it NEVER emits the 243
        // missing-from-graph residual, keeping that metric pristine.
        Run run = run(project, "Ext", EXTERNAL, "auto");
        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    // ---- helpers ----

    private record Run(List<Link> links, LinkContext context) {
    }

    private static List<Link> lambdaMinted(List<Link> links) {
        return links.stream().filter(l -> "calls".equals(l.type())
                && "bytecode-minted".equals(l.fields().get("targetPrecision"))
                && l.reason() != null && l.reason().contains("lambda-body")).toList();
    }

    private static List<Link> lambdaMintedTo(List<Link> links, String targetFragment) {
        return lambdaMinted(links).stream().filter(l -> l.targetId().contains(targetFragment)).toList();
    }

    private static List<Link> callsTo(List<Link> links, String targetFragment) {
        return links.stream().filter(l -> "calls".equals(l.type()) && l.targetId().contains(targetFragment)).toList();
    }

    private static List<String> lambdaMintedIds(List<Link> links) {
        return lambdaMinted(links).stream().map(Link::id).sorted().toList();
    }

    private ProjectProfile profile(Path root, String asmMode) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", asmMode))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-246");
    }

    private Run run(Path project, String className, String source, String asmMode) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path file = src.resolve(className + ".java");
        Files.writeString(file, source);
        compile(project, file);
        ProjectProfile profile = profile(project, asmMode);
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        return new Run(new JavaCallLinkExtractor().extract(ctx), ctx);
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
