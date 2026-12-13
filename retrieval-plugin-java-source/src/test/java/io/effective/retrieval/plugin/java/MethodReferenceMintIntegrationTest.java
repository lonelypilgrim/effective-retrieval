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
 * Feature 245 (Phase 3a, US1/US2/US3): end-to-end method-reference minting. Compiles a fixture (real
 * {@code invokedynamic} method references), runs the artifact + call extractors over one shared run state, and
 * asserts the minted {@code calls} edges are AST-anchored to the {@code MethodReferenceExpr} line, project-local,
 * {@code INFERRED}/{@code bytecode-minted}, deduped, deterministic — and that external/constructor/ambiguous
 * references mint nothing.
 */
class MethodReferenceMintIntegrationTest {

    private static final String MINTS = """
            package com.acme;
            import java.util.List;
            import java.util.function.Supplier;
            public class Refs {
                void wire(List<Item> items) {
                    items.forEach(Item::activate);      // unbound instance ref → Item.activate (net-new)
                    Runnable r = this::setup;           // bound this:: ref → Refs.setup (net-new)
                    Supplier<Item> s = Item::make;      // static ref → Item.make (net-new)
                    r.run();
                    s.get();
                }
                void setup() {}
            }
            class Item {
                void activate() {}
                static Item make() { return new Item(); }
            }
            """;

    private static final String EXTERNAL_AND_CTOR = """
            package com.acme;
            import java.util.function.Function;
            import java.util.function.Supplier;
            public class Externals {
                void run() {
                    Function<String, Integer> f = String::length;  // external → silent
                    Supplier<Externals> s = Externals::new;         // constructor ref → skipped
                    f.apply("");
                    s.get();
                }
            }
            """;

    private static final String DEDUP = """
            package com.acme;
            import java.util.function.Consumer;
            public class Dedup {
                void run() {
                    convert("direct");                          // direct call → heuristic edge to convert(String)
                    Consumer<String> c = this::convert;         // ref to SAME convert → suppressed (already edged)
                    Runnable r = this::reset;                   // ref-only → net-new mint
                    c.accept("x");
                    r.run();
                }
                void convert(String s) {}
                void reset() {}
            }
            """;

    private static final String OVERLOAD = """
            package com.acme;
            import java.util.function.Consumer;
            public class Overloads {
                void run() {
                    Consumer<String> c = this::handle;   // compiler picks handle(String) by SAM
                    c.accept("x");
                }
                void handle(String s) {}
                void handle(Integer i) {}
            }
            """;

    private static final String AMBIGUOUS = """
            package com.acme;
            import java.util.function.Consumer;
            import java.util.function.IntConsumer;
            public class Ambig {
                void run() {
                    Consumer<String> a = this::touch;   // touch(String)
                    IntConsumer b = this::touch;         // touch(int)
                    a.accept("x");
                    b.accept(1);
                }
                void touch(String s) {}
                void touch(int i) {}
            }
            """;

    private static final String CTOR_BODY = """
            package com.acme;
            import java.util.function.Supplier;
            public class CtorBody {
                final Supplier<Built> s;
                CtorBody() {
                    this.s = Built::build;   // static ref in CONSTRUCTOR body → mints (caller <init>)
                }
            }
            class Built { static Built build() { return new Built(); } }
            """;

    private static final String NESTED = """
            package com.acme;
            import java.util.List;
            public class Nested {
                void run(List<String> xs) {
                    Runnable r = this::keep;                 // top-level ref → must mint Nested#keep
                    xs.forEach(s -> { Runnable q = this::keep; q.run(); }); // lambda-nested ref, SAME identifier
                    r.run();
                }
                void keep() {}
            }
            """;

    private static final String SUPER_REF = """
            package com.acme;
            public class Sub extends Sup {
                void run() {
                    Runnable r = super::base;   // super:: ref → mints Sup#base
                    r.run();
                }
            }
            class Sup { void base() {} }
            """;

    private static final String MIXED = """
            package com.acme;
            public class Mixed {
                void run(Helper3 h) {
                    h.go();                      // regular call → bytecode-confirmed edge to Helper3#go
                    Runnable r = Helper3::stat;  // static ref → mints Mixed#run → Helper3#stat
                    r.run();
                }
            }
            class Helper3 { void go() {} static void stat() {} }
            """;

    private static final String MIXED_NOREF = """
            package com.acme;
            public class Mixed {
                void run(Helper3 h) {
                    h.go();                      // regular call only — the ref-free baseline
                }
            }
            class Helper3 { void go() {} static void stat() {} }
            """;

    private static final String CONCAT = """
            package com.acme;
            public class Concat {
                String run(String a) { return "x" + a + "y"; }  // makeConcatWithConstants indy → no mint
            }
            """;

    // ---- assertions ----

    @Test
    void mintsBoundUnboundAndStaticMethodReferenceEdges(@TempDir Path project) throws IOException {
        Run run = run(project, "Refs", MINTS, "auto");
        assertThat(mintedTo(run.links(), "Item#activate")).hasSize(1);
        assertThat(mintedTo(run.links(), "Refs#setup")).hasSize(1);
        assertThat(mintedTo(run.links(), "Item#make")).hasSize(1);

        Link activate = mintedTo(run.links(), "Item#activate").get(0);
        assertThat(activate.sourceId()).contains("Refs#wire");
        assertThat(activate.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(activate.fields()).containsEntry("targetPrecision", "bytecode-minted");
        assertThat(activate.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        assertThat(activate.reason()).contains("method-reference");
        assertThat(activate.evidence()).allSatisfy(ev -> assertThat(ev.lineStart()).isNotNull());

        // The audit diagnostic is emitted (separable from 243/244).
        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF);
    }

    @Test
    void externalAndConstructorReferencesMintNothing(@TempDir Path project) throws IOException {
        Run run = run(project, "Externals", EXTERNAL_AND_CTOR, "auto");
        assertThat(minted(run.links())).isEmpty();
        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF);
    }

    @Test
    void suppressesReferenceAlreadyEdgedAndMintsRefOnlyTarget(@TempDir Path project) throws IOException {
        Run run = run(project, "Dedup", DEDUP, "auto");
        // convert(String) is called directly AND referenced — exactly one edge, NOT minted (the direct one).
        List<Link> toConvert = callsTo(run.links(), "Dedup#convert");
        assertThat(toConvert).hasSize(1);
        assertThat(toConvert.get(0).fields()).doesNotContainEntry("targetPrecision", "bytecode-minted");
        // reset is ref-only → genuinely net-new minted edge.
        assertThat(mintedTo(run.links(), "Dedup#reset")).hasSize(1);
    }

    @Test
    void overloadedReferenceDisambiguatesByBytecodeDescriptor(@TempDir Path project) throws IOException {
        Run run = run(project, "Overloads", OVERLOAD, "auto");
        List<Link> minted = mintedTo(run.links(), "Overloads#handle");
        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).targetId()).contains("handle(String)"); // not handle(Integer)
    }

    @Test
    void ambiguousSameNameReferencesMintNothing(@TempDir Path project) throws IOException {
        // Two this::touch refs resolve to two distinct same-name targets → target-side gate skips the name.
        Run run = run(project, "Ambig", AMBIGUOUS, "auto");
        assertThat(mintedTo(run.links(), "Ambig#touch")).isEmpty();
    }

    @Test
    void mintsMethodReferenceInConstructorBody(@TempDir Path project) throws IOException {
        Run run = run(project, "CtorBody", CTOR_BODY, "auto");
        List<Link> minted = mintedTo(run.links(), "Built#build");
        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).sourceId()).contains("CtorBody");
    }

    @Test
    void mintedEdgesAreDeterministicAcrossRuns(@TempDir Path project) throws IOException {
        Run first = run(project, "Refs", MINTS, "auto"); // writes + compiles
        // Re-extract over the SAME compiled project with fresh state — no recompile.
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> second = new JavaCallLinkExtractor().extract(ctx);

        assertThat(mintedIds(first.links())).isNotEmpty();
        assertThat(mintedIds(second)).isEqualTo(mintedIds(first.links()));
    }

    @Test
    void asmOffMintsNothing(@TempDir Path project) throws IOException {
        assertThat(minted(run(project, "Refs", MINTS, "off").links())).isEmpty();
    }

    @Test
    void mintsTopLevelRefWhenSameIdentifierRefNestedInLambda(@TempDir Path project) throws IOException {
        // HIGH-1 regression (FR-008): a lambda-nested this::keep must NOT inflate the candidate count and skip
        // the legitimate top-level this::keep — exactly one edge to keep is minted.
        Run run = run(project, "Nested", NESTED, "auto");
        assertThat(mintedTo(run.links(), "Nested#keep")).hasSize(1);
    }

    @Test
    void superMethodReferenceMintsNothingViaSyntheticBridge(@TempDir Path project) throws IOException {
        // super::base does NOT compile to a direct handle to Sup#base — javac desugars it to a SYNTHETIC bridge
        // method (lambda$run$0) that internally calls super.base(); the implMethod handle names that synthetic
        // method, which is not a project artifact → declaringMethod returns empty → silent (no wrong edge, no
        // dangling). Recovering super:: targets requires decoding the synthetic bridge body (Phase 3b).
        Run run = run(project, "Sub", SUPER_REF, "auto");
        assertThat(minted(run.links())).isEmpty();
    }

    @Test
    void mixedPopulationLeavesRegularLaneByteIdentical(@TempDir Path project, @TempDir Path baseline)
            throws IOException {
        // FR-016 at integration level: a body with BOTH a regular invoke and a method ref — the non-minted
        // (regular) calls edges are byte-identical to the ref-free baseline, and the ref adds its minted edge.
        Run withRef = run(project, "Mixed", MIXED, "auto");
        Run noRef = run(baseline, "Mixed", MIXED_NOREF, "auto");

        java.util.function.Function<List<Link>, List<String>> regular = links -> links.stream()
                .filter(l -> "calls".equals(l.type())
                        && !"bytecode-minted".equals(l.fields().get("targetPrecision")))
                .map(l -> l.id() + "|" + l.targetId() + "|" + l.fields().get("targetPrecision"))
                .sorted().toList();
        assertThat(regular.apply(withRef.links())).isEqualTo(regular.apply(noRef.links()));
        // The regular go() edge is bytecode-confirmed in both; the ref adds a minted stat() edge only with the ref.
        assertThat(callsTo(withRef.links(), "Helper3#go").get(0).fields())
                .containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(mintedTo(withRef.links(), "Helper3#stat")).hasSize(1);
        assertThat(mintedTo(noRef.links(), "Helper3#stat")).isEmpty();
    }

    @Test
    void unresolvableReferenceEmitsNoMissingFromGraph(@TempDir Path project) throws IOException {
        // FR-011: the method-ref lane is silent on unresolvable (external) refs — it NEVER emits the 243
        // missing-from-graph residual, keeping that metric pristine.
        Run run = run(project, "Externals", EXTERNAL_AND_CTOR, "auto");
        assertThat(run.context().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    @Test
    void stringConcatInRealBodyMintsNothing(@TempDir Path project) throws IOException {
        // End-to-end noise filter: makeConcatWithConstants invokedynamic is not a LambdaMetafactory ref → no mint.
        assertThat(minted(run(project, "Concat", CONCAT, "auto").links())).isEmpty();
    }

    // ---- helpers ----

    private record Run(List<Link> links, LinkContext context) {
    }

    private static List<Link> minted(List<Link> links) {
        return links.stream().filter(l -> "calls".equals(l.type())
                && "bytecode-minted".equals(l.fields().get("targetPrecision"))).toList();
    }

    private static List<Link> mintedTo(List<Link> links, String targetFragment) {
        return minted(links).stream().filter(l -> l.targetId().contains(targetFragment)).toList();
    }

    private static List<Link> callsTo(List<Link> links, String targetFragment) {
        return links.stream().filter(l -> "calls".equals(l.type()) && l.targetId().contains(targetFragment)).toList();
    }

    private static List<String> mintedIds(List<Link> links) {
        return minted(links).stream().map(Link::id).sorted().toList();
    }

    private ProjectProfile profile(Path root, String asmMode) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", asmMode))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-245");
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
