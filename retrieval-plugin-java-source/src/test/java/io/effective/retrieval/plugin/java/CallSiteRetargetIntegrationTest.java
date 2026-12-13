package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 242 US1 (FR-002/FR-003/FR-007/FR-010, SC-001): end-to-end retargeting. Compiles a fixture to
 * bytecode, runs the artifact extractor then the call extractor over ONE shared run state, and asserts the
 * heuristic {@code calls} edges are retargeted/upgraded to the bytecode-confirmed target with
 * {@code EXACT} + {@code bytecode-confirmed} (CG3, 275: the confirm path is compiler ground truth for the
 * target). Recall-minted edges stay {@code INFERRED} + {@code bytecode-minted}.
 */
class CallSiteRetargetIntegrationTest {

    private static final String BASE = """
            package com.acme;
            public class Base { public void greet() {} }
            """;
    private static final String CHILD = """
            package com.acme;
            public class Child extends Base {}
            """;
    private static final String API = """
            package com.acme;
            public class Api { public void foo(String s) {} public void foo(Integer i) {} }
            """;
    private static final String CALLER = """
            package com.acme;
            public class Caller {
                void inherited(Child c) { c.greet(); }
                void overload(Api a) { a.foo(Integer.valueOf(1)); }
                void self() { helper(); }
                private void helper() {}
            }
            """;

    private ProjectProfile profile(Path root) {
        return profile(root, "auto");
    }

    private ProjectProfile profile(Path root, String asmMode) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", asmMode))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-242");
    }

    private List<Link> indexWithBytecode(Path project) throws IOException {
        return index(project, true, "auto");
    }

    private List<Link> index(Path project, boolean compile, String asmMode) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Base.java"), BASE);
        Files.writeString(src.resolve("Child.java"), CHILD);
        Files.writeString(src.resolve("Api.java"), API);
        Files.writeString(src.resolve("Caller.java"), CALLER);
        if (compile) {
            compile(project, List.of(src.resolve("Base.java"), src.resolve("Child.java"),
                    src.resolve("Api.java"), src.resolve("Caller.java")));
        }

        ProjectProfile profile = profile(project, asmMode);
        ParseRunState shared = ParseRunState.create();
        ParseService artifactService = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, artifactService).artifacts();

        LinkContext linkContext = new LinkContext(profile, query -> null, artifacts, null);
        linkContext.setParseRunState(shared);
        return new JavaCallLinkExtractor().extract(linkContext);
    }

    private static void compile(Path project, List<Path> sources) throws IOException {
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new java.util.ArrayList<>(List.of("-d", out.toString()));
        sources.forEach(s -> args.add(s.toString()));
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }
    }

    private static Optional<Link> callFrom(List<Link> links, String callerMember) {
        return links.stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains(callerMember))
                .findFirst();
    }

    @Test
    void inheritedCallRetargetsToDeclaringSupertypeMethod(@TempDir Path project) throws IOException {
        List<Link> links = indexWithBytecode(project);
        Link inherited = callFrom(links, "Caller#inherited").orElseThrow(
                () -> new AssertionError("no calls edge from Caller#inherited; links=" + links));
        assertThat(inherited.targetId()).isEqualTo("java.method:com.acme.Base#greet()");
        // CG3 (275, A1/D1): bytecode-confirmed confirm path is now EXACT (was INFERRED).
        assertThat(inherited.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(inherited.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    @Test
    void overloadCallRetargetsToExactOverload(@TempDir Path project) throws IOException {
        List<Link> links = indexWithBytecode(project);
        Link overload = callFrom(links, "Caller#overload").orElseThrow(
                () -> new AssertionError("no calls edge from Caller#overload; links=" + links));
        assertThat(overload.targetId()).isEqualTo("java.method:com.acme.Api#foo(Integer)");
        // CG3 (275, A1/D1): bytecode-confirmed confirm path is now EXACT (was INFERRED).
        assertThat(overload.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(overload.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    @Test
    void privateSelfCallResolvesToPrivateMethod(@TempDir Path project) throws IOException {
        List<Link> links = indexWithBytecode(project);
        Link self = callFrom(links, "Caller#self").orElseThrow(
                () -> new AssertionError("no calls edge from Caller#self; links=" + links));
        assertThat(self.targetId()).isEqualTo("java.method:com.acme.Caller#helper()");
        assertThat(self.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    private static long bytecodeConfirmed(List<Link> links) {
        return links.stream().filter(l -> "calls".equals(l.type())
                && "bytecode-confirmed".equals(l.fields().get("targetPrecision"))).count();
    }

    /** The call-site identity of a `calls` link: caller + source line (the link id's `:L<line>` suffix),
     *  independent of the target — this is the layer the no-minting invariant is asserted at. */
    private static String callSiteKey(Link l) {
        int lpos = l.id().lastIndexOf(":L");
        return l.sourceId() + (lpos < 0 ? "" : l.id().substring(lpos));
    }

    @Test
    void doesNotMintOrDropCallSites(@TempDir Path withBc, @TempDir Path noBc) throws IOException {
        List<Link> bytecode = index(withBc, true, "auto");
        List<Link> heuristic = index(noBc, false, "auto"); // no compiled bytecode → heuristic baseline
        // No minting (FR-008): the multiset of emitted call sites (caller + source line) is IDENTICAL with
        // and without bytecode — only targets/confidence change. (Graph distinct-edge COUNT may move either
        // way via split/collapse and is intentionally NOT asserted.)
        List<String> bcSites = bytecode.stream().filter(l -> "calls".equals(l.type()))
                .map(CallSiteRetargetIntegrationTest::callSiteKey).sorted().toList();
        List<String> heuSites = heuristic.stream().filter(l -> "calls".equals(l.type()))
                .map(CallSiteRetargetIntegrationTest::callSiteKey).sorted().toList();
        assertThat(bcSites).isEqualTo(heuSites);
        // No caller is newly minted: the caller set is identical.
        assertThat(bytecode.stream().filter(l -> "calls".equals(l.type())).map(Link::sourceId)
                .distinct().sorted().toList())
                .isEqualTo(heuristic.stream().filter(l -> "calls".equals(l.type())).map(Link::sourceId)
                        .distinct().sorted().toList());
        // The bytecode run actually retargeted (precision improved) — the comparison is meaningful.
        assertThat(bytecodeConfirmed(bytecode)).isGreaterThan(0);
        assertThat(bytecodeConfirmed(heuristic)).isZero();
    }

    @Test
    void noDuplicateCallerCalleePairsAfterRetarget(@TempDir Path project) throws IOException {
        // Even when a retarget splits a collapsed pair, no two emitted links share (caller, callee, line).
        List<Link> calls = indexWithBytecode(project).stream().filter(l -> "calls".equals(l.type())).toList();
        assertThat(calls.stream().map(Link::id).distinct().count()).isEqualTo(calls.size());
    }

    @Test
    void determinismByteIdenticalAcrossRuns(@TempDir Path a, @TempDir Path b) throws IOException {
        java.util.function.Function<List<Link>, List<String>> projection = links -> links.stream()
                .filter(l -> "calls".equals(l.type()))
                .map(l -> l.id() + "|" + l.targetId() + "|" + l.confidence() + "|"
                        + l.fields().get("targetPrecision"))
                .toList();
        assertThat(projection.apply(index(a, true, "auto")))
                .isEqualTo(projection.apply(index(b, true, "auto")));
    }

    @Test
    void asmOffDisablesRetargeting(@TempDir Path project) throws IOException {
        // FR-015: bytecode present but enrichers.asm=off → no bytecode-confirmed edges.
        assertThat(bytecodeConfirmed(index(project, true, "off"))).isZero();
    }

    @Test
    void noBytecodeYieldsNoRetargeting(@TempDir Path project) throws IOException {
        // Parity: with no compiled bytecode the retargeter is inert (no bytecode-confirmed edges).
        assertThat(bytecodeConfirmed(index(project, false, "auto"))).isZero();
    }

    private static final String LAMBDA_CALLER = """
            package com.acme;
            import java.util.List;
            public class LambdaCaller {
                void run(List<String> xs) {
                    consume("direct");
                    xs.forEach(s -> consume(s));
                }
                void consume(String s) {}
            }
            """;

    @Test
    void callInsideLambdaIsNotRetargeted(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("LambdaCaller.java"), LAMBDA_CALLER);
        compile(project, List.of(src.resolve("LambdaCaller.java")));
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(ctx);

        List<Link> runToConsume = links.stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("LambdaCaller#run")
                        && l.targetId().equals("java.method:com.acme.LambdaCaller#consume(String)"))
                .toList();
        // Two call sites target consume(String): the DIRECT call is bytecode-confirmed; the lambda-body call
        // is guarded (synthetic caller) and stays heuristic — proving the guard prevents mis-bucketing.
        assertThat(runToConsume).hasSizeGreaterThanOrEqualTo(2);
        assertThat(runToConsume).anyMatch(l -> "bytecode-confirmed".equals(l.fields().get("targetPrecision")));
        assertThat(runToConsume).anyMatch(l -> !"bytecode-confirmed".equals(l.fields().get("targetPrecision")));
    }

    // A method-chain deeper than the heuristic's MAX_CHAIN_DEPTH (4): the heuristic cannot type the
    // receiver of the final z() call and DROPS it, but bytecode resolves it to a project method.
    private static final String CHAIN = """
            package com.acme;
            public class Chain {
                public static class N1 { N2 n2() { return new N2(); } }
                public static class N2 { N3 n3() { return new N3(); } }
                public static class N3 { N4 n4() { return new N4(); } }
                public static class N4 { N5 n5() { return new N5(); } }
                public static class N5 { Target t() { return new Target(); } }
                public static class Target { void z() {} }
                void run(N1 n1) { n1.n2().n3().n4().n5().t().z(); }
            }
            """;

    @Test
    void mintsDroppedDeepChainCallResolvableFromBytecode(@TempDir Path project) throws IOException {
        // FR-001/FR-016 (242 inversion): the dropped deep-chain z() call is now MINTED end-to-end (242
        // reported it as missing-from-graph and minted nothing). The minted edge carries a real source line.
        Run run = runFixture(project, "Chain", CHAIN);

        List<Link> mintedToZ = run.links().stream()
                .filter(l -> "calls".equals(l.type())
                        && "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.targetId().contains("Target#z"))
                .toList();
        assertThat(mintedToZ).hasSize(1);
        Link minted = mintedToZ.get(0);
        assertThat(minted.sourceId()).contains("Chain#run");
        assertThat(minted.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(minted.fields()).containsEntry("resolutionStrategy", "bytecode-minted");
        assertThat(minted.evidence()).allSatisfy(ev -> assertThat(ev.lineStart()).isNotNull());

        // Audit diagnostic emitted; the now-minted z() call no longer appears as a missing-from-graph residual.
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED);
        assertThat(run.context().diagnostics().stream()
                .filter(d -> "java.parse.call.missing-from-graph".equals(d.code())))
                .noneMatch(d -> String.valueOf(d.details().get("target")).contains("Target#z"));
    }

    @Test
    void mintedEdgesAreDeterministicAcrossFullRuns(@TempDir Path project) throws IOException {
        // FR-012/SC-005: the minted set is a pure function of source + fresh bytecode (full re-index).
        Run first = runFixture(project, "Chain", CHAIN); // writes + compiles Chain.java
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

    private static List<String> mintedIds(List<Link> links) {
        return links.stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision")))
                .map(Link::id).sorted().toList();
    }

    // Same deep chain, but the dropped final call is to an OVERLOADED method invoked with a String arg.
    // Bytecode resolves the exact descriptor; the mint must target z(String), never the no-arg z().
    private static final String CHAIN_OVERLOAD = """
            package com.acme;
            public class ChainOv {
                public static class N1 { N2 n2() { return new N2(); } }
                public static class N2 { N3 n3() { return new N3(); } }
                public static class N3 { N4 n4() { return new N4(); } }
                public static class N4 { N5 n5() { return new N5(); } }
                public static class N5 { Target t() { return new Target(); } }
                public static class Target { void z() {} void z(String s) {} }
                void run(N1 n1) { n1.n2().n3().n4().n5().t().z("x"); }
            }
            """;

    @Test
    void mintedEdgeDisambiguatesOverloadByBytecodeDescriptor(@TempDir Path project) throws IOException {
        // MEDIUM-1 (post-impl gate): the mint site must honor bytecode arity/descriptor, not just name.
        Run run = runFixture(project, "ChainOv", CHAIN_OVERLOAD);
        List<Link> minted = run.links().stream()
                .filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.targetId().contains("Target#z"))
                .toList();
        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).targetId()).contains("Target#z(String)"); // the String overload, not z()
    }

    private record Run(List<Link> links, LinkContext context) {
    }

    private Run runFixture(Path project, String className, String source) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve(className + ".java"), source);
        compile(project, List.of(src.resolve(className + ".java")));
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        return new Run(new JavaCallLinkExtractor().extract(ctx), ctx);
    }

    @Test
    void retargetDiagnosticRecordsPriorAndNewTarget(@TempDir Path project) throws IOException {
        List<Link> links = indexWithBytecode(project);
        // The inherited call retargets Child-fallback → Base#greet; the diagnostic records both.
        assertThat(callFrom(links, "Caller#inherited")).isPresent();
        io.effective.retrieval.core.api.model.Diagnostic retarget = runFixtureDiagnostics(project).stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_RETARGETED.equals(d.code()))
                .filter(d -> String.valueOf(d.details().get("newTarget")).equals("java.method:com.acme.Base#greet()"))
                .findFirst().orElseThrow(() -> new AssertionError("no retarget diagnostic for Base#greet"));
        assertThat(retarget.details()).containsEntry("strategy", "bytecode-confirmed");
        assertThat(String.valueOf(retarget.details().get("priorTarget"))).isNotEqualTo(
                String.valueOf(retarget.details().get("newTarget")));
    }

    private List<io.effective.retrieval.core.api.model.Diagnostic> runFixtureDiagnostics(Path project)
            throws IOException {
        // Re-run capturing the LinkContext to read its diagnostics (indexWithBytecode discards the context).
        Path src = project.resolve("src/main/java/com/acme");
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        new JavaCallLinkExtractor().extract(ctx);
        return ctx.diagnostics();
    }

    @Test
    void constructorCallsAreBytecodeConfirmedInCg6(@TempDir Path project) throws IOException {
        // Feature 278 / CG6 (FR-001, FR-015): the Phase-1 deferral is removed — constructor (`new`) edges
        // are now retargeted to the bytecode-confirmed DECLARED constructor exactly like method edges.
        // Helper declares an explicit constructor (a synthesized default ctor has no constructor artifact).
        Run run = runFixture(project, "CtorFix",
                "package com.acme; public class CtorFix { void run() { new Helper(\"x\"); } } "
                        + "class Helper { Helper(String s) {} }");
        List<Link> ctorEdges = run.links().stream()
                .filter(l -> "calls".equals(l.type()) && "constructor".equals(l.fields().get("callKind"))
                        && l.targetId().contains("Helper#<init>"))
                .toList();
        assertThat(ctorEdges).as("the new Helper() constructor edge is emitted").isNotEmpty();
        assertThat(ctorEdges).allSatisfy(l ->
                assertThat(l.fields()).containsEntry("targetPrecision", "bytecode-confirmed"));
    }

    @Test
    void retargetWorksAcrossFiles(@TempDir Path project) throws IOException {
        // Caller and the inherited declaring type live in different files — the walk + index span files.
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Base.java"), BASE);
        Files.writeString(src.resolve("Child.java"), CHILD);
        Files.writeString(src.resolve("XCaller.java"),
                "package com.acme; public class XCaller { void run(Child c) { c.greet(); } }");
        compile(project, List.of(src.resolve("Base.java"), src.resolve("Child.java"), src.resolve("XCaller.java")));
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(ctx);
        assertThat(callFrom(links, "XCaller#run")).isPresent().get()
                .satisfies(l -> assertThat(l.targetId()).isEqualTo("java.method:com.acme.Base#greet()"));
    }

    @Test
    void cleanlyResolvedCallsEmitNoRecallSignal(@TempDir Path project) throws IOException {
        // No-false-positive: when every call is resolved+emitted, no missing-from-graph signal fires.
        Run run = runFixture(project, "Clean",
                "package com.acme; public class Clean { void run() { helper(); } void helper() {} }");
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .doesNotContain("java.parse.call.missing-from-graph");
    }

    @Test
    void staticCallIsBytecodeConfirmed(@TempDir Path project) throws IOException {
        // INVOKESTATIC: a same-class static call the heuristic already resolves (EXACT_MEMBER) is confirmed
        // and labelled bytecode-confirmed.
        Run run = runFixture(project, "StaticFix",
                "package com.acme; public class StaticFix { static void go() {} void run() { go(); } }");
        Link edge = run.links().stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("StaticFix#run")
                        && l.targetId().equals("java.method:com.acme.StaticFix#go()"))
                .findFirst().orElseThrow(() -> new AssertionError("no run→go edge; " + run.links()));
        // CG3 (275, A1/D1): the relabel-only confirm of an already-resolved call is now EXACT (was INFERRED).
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    @Test
    void interfaceCallRetargetsToDeclaringInterface(@TempDir Path project) throws IOException {
        // INVOKEINTERFACE: callee declared on a top-level interface the receiver implements.
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Mix.java"), "package com.acme; public interface Mix { void mix(); }");
        Files.writeString(src.resolve("Impl.java"),
                "package com.acme; public class Impl implements Mix { public void mix() {} }");
        Files.writeString(src.resolve("ICaller.java"),
                "package com.acme; public class ICaller { void run(Mix m) { m.mix(); } }");
        compile(project, List.of(src.resolve("Mix.java"), src.resolve("Impl.java"), src.resolve("ICaller.java")));
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(ctx);

        Link edge = links.stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("ICaller#run")
                        && l.targetId().equals("java.method:com.acme.Mix#mix()"))
                .findFirst().orElseThrow(() -> new AssertionError("no run→Mix#mix edge; " + links));
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    // ---- Feature 244: broad enumeration mint (the recall population 243's single drop-site MISSES) ----

    // The real Phase-2b population (mirrors OpenMRS BaseCustomizableData#getActiveAttributes → Voidable#getVoided):
    // a call to an INHERITED interface method on a type-variable receiver. The heuristic types `attr` as the type
    // variable T (not a concrete project class) and emits NO edge for `attr.getVoided()` — but it does not reach the
    // 243 drop branch the way a plain untyped scope does, so 243 mints nothing. Bytecode resolves the erased owner and
    // the declaring-method walk maps it to the project interface method → the BROAD pass mints it.
    private static final String BROAD = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class Broad {
                public interface Voidable { boolean getVoided(); }
                public interface Attribute extends Voidable { }
                public static class Holder<T extends Attribute> {
                    private final List<T> attributes = new ArrayList<>();
                    List<T> getActive() {
                        List<T> active = new ArrayList<>();
                        for (T attr : attributes) {
                            if (!attr.getVoided()) {
                                active.add(attr);
                            }
                        }
                        return active;
                    }
                }
            }
            """;

    @Test
    void broadMintsScopelessInheritedCallTheHeuristicDropped(@TempDir Path project) throws IOException {
        Run run = runFixture(project, "Broad", BROAD);
        List<Link> broadMinted = run.links().stream()
                .filter(l -> "calls".equals(l.type())
                        && "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.sourceId().contains("Holder#getActive")
                        && l.targetId().contains("Voidable#getVoided"))
                .toList();
        assertThat(broadMinted).hasSize(1);
        Link minted = broadMinted.get(0);
        assertThat(minted.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(minted.evidence()).allSatisfy(ev -> assertThat(ev.lineStart()).isNotNull());
        // The broad-lane audit diagnostic fired; the broad lane emitted NO missing-from-graph residual (FR-009/H1).
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }

    // Two unconsumed `getVoided()` call sites of the same (name, arity) in ONE body → the single-unconsumed-node
    // gate cannot tell which maps to the one bytecode bucket → skip BOTH (no guess); plan-critique C2.
    private static final String BROAD_AMBIGUOUS = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class BroadAmb {
                public interface Voidable { boolean getVoided(); }
                public interface Attribute extends Voidable { }
                public static class Holder<T extends Attribute> {
                    private final List<T> attributes = new ArrayList<>();
                    int count() {
                        int n = 0;
                        for (T a : attributes) { if (a.getVoided()) { n++; } }
                        for (T b : attributes) { if (!b.getVoided()) { n--; } }
                        return n;
                    }
                }
            }
            """;

    @Test
    void broadLaneEmitsNoMissingFromGraphResidual(@TempDir Path project) throws IOException {
        // FR-009/FR-016/H1 (post-impl gate H1): the broad lane must NEVER emit the 243 missing-from-graph code.
        // In the BROAD fixture the only dropped call (getVoided on a type variable) is broad-minted and does not
        // route through the 243 drop branch, so a correct broad lane leaves ZERO missing-from-graph diagnostics.
        Run run = runFixture(project, "Broad", BROAD);
        assertThat(run.links().stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))))
                .as("broad mint fired (precondition)").isNotEmpty();
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH);
    }

    @Test
    void broadDoesNotReMintAnAlreadyResolvedConsumedCall(@TempDir Path project) throws IOException {
        // FR-005/FR-008 (post-impl gate H2/H3): a cleanly heuristic-resolved call CONSUMES its node and edges its
        // target, so the broad pass must add nothing on top — neither re-anchoring the consumed node nor re-minting
        // the already-edged (caller,target) pair. helper() is resolved EXACT_MEMBER (then 242-confirmed).
        Run run = runFixture(project, "CleanSelf",
                "package com.acme; public class CleanSelf { void run() { helper(); } void helper() {} }");
        List<Link> runToHelper = run.links().stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("CleanSelf#run")
                        && l.targetId().equals("java.method:com.acme.CleanSelf#helper()"))
                .toList();
        assertThat(runToHelper).hasSize(1); // exactly one edge — no broad duplicate
        assertThat(runToHelper.get(0).fields().get("targetPrecision")).isNotEqualTo("bytecode-minted");
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }

    @Test
    void broadAnchorsByLineWhenMoreThanOneUnconsumedNodeOfSameSignature(@TempDir Path project)
            throws IOException {
        // SUPERSEDED BY FEATURE 302 (FR-007), deliberately. This test previously asserted that two
        // unconsumed `getVoided()` nodes of the same (name, arity) made the anchor ambiguous and the lane
        // skipped the mint — losing the EDGE, not merely the anchor. That skip was a consequence of the
        // ASM lane discarding the LineNumberTable, not a desired behavior: feature 244's own comment called
        // it "no guess" because at the time there was nothing to decide with.
        //
        // Feature 302 retains the line table, so the two call sites now sit at two distinct attributed
        // lines and the first decisive one anchors the mint. Both nodes are genuine call sites of the SAME
        // target, so the ledger dedup still yields exactly ONE edge — this is recovery, not duplication.
        Run run = runFixture(project, "BroadAmb", BROAD_AMBIGUOUS);
        List<Link> minted = run.links().stream()
                .filter(l -> "calls".equals(l.type())
                        && "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.targetId().contains("Voidable#getVoided"))
                .toList();

        assertThat(minted).hasSize(1);
        assertThat(minted.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        // Anchored at the FIRST decisive line — `a.getVoided()` on source line 11, not `b.getVoided()`.
        assertThat(minted.get(0).evidence()).hasSize(1);
        assertThat(minted.get(0).evidence().get(0).lineStart()).isEqualTo(11);
        assertThat(minted.get(0).evidence().get(0).snippet()).isEqualTo("a.getVoided()");
        // Exactly one broad-mint audit diagnostic — the dedup must not emit twice.
        assertThat(run.context().diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD.equals(d.code()))
                .filter(d -> String.valueOf(d.details().get("target")).contains("Voidable#getVoided"))
                .toList()).hasSize(1);
    }

    // R8 (plan-critique C4): two overloads share the arity-keyed caller key (flag#1) so callsFrom() returns the
    // UNION of their invokes — but each overload body has its OWN getVoided() node, so body-scoped anchoring mints
    // the correct edge from EACH source method. Proves no cross-overload mis-attribution.
    private static final String BROAD_OVERLOAD = """
            package com.acme;
            public class BroadOv {
                public interface Voidable { boolean getVoided(); }
                public static class H<T extends Voidable> {
                    private T item;
                    boolean flag(int unused) { return item.getVoided(); }
                    boolean flag(String unused) { return !item.getVoided(); }
                }
            }
            """;

    @Test
    void broadAnchorsOverloadsToTheirOwnBodies(@TempDir Path project) throws IOException {
        Run run = runFixture(project, "BroadOv", BROAD_OVERLOAD);
        List<Link> minted = run.links().stream()
                .filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.targetId().contains("Voidable#getVoided"))
                .toList();
        // Each overload body genuinely calls getVoided() → exactly one minted edge per source method.
        assertThat(minted).hasSize(2);
        assertThat(minted).extracting(Link::sourceId)
                .anyMatch(s -> s.contains("H#flag(int)"))
                .anyMatch(s -> s.contains("H#flag(String)"));
        assertThat(minted).allSatisfy(l -> assertThat(l.targetId())
                .isEqualTo("java.method:com.acme.BroadOv.Voidable#getVoided()"));
    }

    // An inherited method whose declaring owner is EXTERNAL (java.lang.Comparable): bytecode resolves the owner but
    // declaringMethod maps to no project artifact → the broad lane mints nothing AND stays silent (no diagnostic).
    private static final String BROAD_EXTERNAL = """
            package com.acme;
            public class BroadExt {
                public static class Holder<T extends Comparable<T>> {
                    int compare(T a, T b) { return a.compareTo(b); }
                }
            }
            """;

    @Test
    void broadStaysSilentForExternalOwner(@TempDir Path project) throws IOException {
        Run run = runFixture(project, "BroadExt", BROAD_EXTERNAL);
        assertThat(run.links().stream().filter(l -> "calls".equals(l.type())
                && "bytecode-minted".equals(l.fields().get("targetPrecision"))
                && l.targetId().contains("compareTo"))).isEmpty();
        // No broad audit diagnostic for the external compareTo, and no 243 residual code from the broad lane.
        assertThat(run.context().diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD.equals(d.code()))
                .filter(d -> String.valueOf(d.details().get("target")).contains("compareTo"))).isEmpty();
    }

    @Test
    void broadMintCarriesInferredBytecodeMintedFieldShape(@TempDir Path project) throws IOException {
        // RC-001/RC-002: the broad-minted link's schema fields match a 243 mint exactly (bytecode-minted in both
        // targetPrecision and resolutionStrategy; callKind=method; a real evidence line).
        Run run = runFixture(project, "Broad", BROAD);
        Link minted = run.links().stream()
                .filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))
                        && l.targetId().contains("Voidable#getVoided"))
                .findFirst().orElseThrow(() -> new AssertionError("no broad mint; " + run.links()));
        assertThat(minted.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(minted.fields()).containsEntry("resolutionStrategy", "bytecode-minted")
                .containsEntry("callKind", "method");
        assertThat(minted.reason()).contains("broad enumeration"); // broad-lane reason (separable from 243)
        assertThat(minted.id()).endsWith(":L12");
    }

    @Test
    void broadMintsProduceNoDuplicateLinkIds(@TempDir Path project) throws IOException {
        // FR-008: every emitted calls link (incl. broad mints) has a unique id (no duplicate call sites).
        List<Link> calls = runFixture(project, "Broad", BROAD).links().stream()
                .filter(l -> "calls".equals(l.type())).toList();
        assertThat(calls.stream().map(Link::id).distinct().count()).isEqualTo(calls.size());
    }

    @Test
    void asmOffDisablesBroadMinting(@TempDir Path project) throws IOException {
        // FR-015: bytecode present but enrichers.asm=off → the enricher is inert → callsFrom empty → no broad mint.
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Broad.java"), BROAD);
        compile(project, List.of(src.resolve("Broad.java")));
        ProjectProfile profile = profile(project, "off");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(ctx);
        assertThat(links.stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision")))).isEmpty();
    }

    @Test
    void broadMintIsByteIdenticalAcrossRuns(@TempDir Path project) throws IOException {
        Run first = runFixture(project, "Broad", BROAD);
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> second = new JavaCallLinkExtractor().extract(ctx);
        List<String> firstBroad = broadMintedIds(first.links());
        assertThat(firstBroad).isNotEmpty();
        assertThat(broadMintedIds(second)).isEqualTo(firstBroad);
    }

    private static List<String> broadMintedIds(List<Link> links) {
        return links.stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision")))
                .map(Link::id).sorted().toList();
    }

    @Test
    void broadOverloadMintIsByteIdenticalAcrossRuns(@TempDir Path project) throws IOException {
        // FR-012/SC-005 under the shared-key (overload) enumeration path: callsFrom returns the UNION of both
        // overload bodies' invokes, so this guards that the union enumeration + body-scoped anchoring is stable.
        Run first = runFixture(project, "BroadOv", BROAD_OVERLOAD);
        ProjectProfile profile = profile(project, "auto");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        List<Link> second = new JavaCallLinkExtractor().extract(ctx);
        assertThat(broadMintedIds(first.links())).hasSize(2).isEqualTo(broadMintedIds(second));
    }

    // One file exercising BOTH lanes: a deep-chain drop (243 single-site mint) AND a generic-interface drop (broad).
    private static final String BOTH_LANES = """
            package com.acme;
            import java.util.ArrayList;
            import java.util.List;
            public class BothLanes {
                public interface Voidable { boolean getVoided(); }
                public static class N1 { N2 n2() { return new N2(); } }
                public static class N2 { N3 n3() { return new N3(); } }
                public static class N3 { N4 n4() { return new N4(); } }
                public static class N4 { N5 n5() { return new N5(); } }
                public static class N5 { Target t() { return new Target(); } }
                public static class Target { void z() {} }
                public static class Holder<T extends Voidable> {
                    private final List<T> xs = new ArrayList<>();
                    int active() { int n = 0; for (T x : xs) { if (x.getVoided()) { n++; } } return n; }
                }
                void chain(N1 n1) { n1.n2().n3().n4().n5().t().z(); }
            }
            """;

    @Test
    void singleSiteAndBroadLanesCoexist(@TempDir Path project) throws IOException {
        Run run = runFixture(project, "BothLanes", BOTH_LANES);
        // 243 single-site mint of the dropped deep-chain z().
        assertThat(run.links().stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))
                && l.targetId().contains("Target#z"))).hasSize(1);
        // Broad mint of the dropped generic-interface getVoided().
        assertThat(run.links().stream().filter(l -> "bytecode-minted".equals(l.fields().get("targetPrecision"))
                && l.targetId().contains("Voidable#getVoided"))).hasSize(1);
        // Both audit diagnostics fired — the lanes are attributable and independent.
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_MINTED, JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD);
    }

    @Test
    void ambiguousOverloadCallEmitsDiagnosticAndIsNotRetargeted(@TempDir Path project) throws IOException {
        // FR-020 end-to-end: one method invokes BOTH same-arity overloads → ambiguous bucket, no retarget.
        Run run = runFixture(project, "AmbFix",
                "package com.acme; public class AmbFix { void foo(String s) {} void foo(Integer i) {} "
                        + "void run() { foo(\"a\"); foo(Integer.valueOf(1)); } }");
        assertThat(run.context().diagnostics()).extracting(
                io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains("java.parse.call.ambiguous");
        assertThat(run.links().stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("AmbFix#run")
                        && "bytecode-confirmed".equals(l.fields().get("targetPrecision"))))
                .as("ambiguous overload calls are not retargeted")
                .isEmpty();
        // CG3 (275, US3/FR-004, Story 3 AC3): an ambiguous bytecode target yields NO confirm edge → no calls
        // edge from the ambiguous caller is EXACT. The band never attaches to a divergent/ambiguous resolution.
        assertThat(run.links().stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("AmbFix#run")
                        && l.confidence() == Confidence.EXACT))
                .as("no ambiguous caller calls edge is promoted to EXACT")
                .isEmpty();
    }
}
