package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.expr.Expression;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 278 / CG6 US1 (FR-005/FR-006): the constructor-retarget guard matrix — one assertion per
 * distinct no-retarget rule. External owner / stale-or-ambiguous (empty facts) / synthetic caller /
 * rangeless site / unmapped project-looking owner / anonymous-class instantiation all KEEP the heuristic
 * edge unchanged (no fabricated target, no mint). Unit rows use a fake enricher; the two source-shape rows
 * (external {@code new ArrayList}, anonymous class) run end-to-end against compiled bytecode.
 */
class JavaConstructorRetargetGuardsTest {

    // ---- fake-enricher unit rows ----------------------------------------------------------------

    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final CallTargetFacts facts;

        FakeEnricher(CallTargetFacts facts) {
            this.facts = facts;
        }

        @Override public EnricherId id() {
            return EnricherId.ASM_BYTECODE;
        }

        @Override public boolean isAvailable(EnricherContext context) {
            return true;
        }

        @Override public Optional<TypeFacts> resolveType(TypeQuery query) {
            return Optional.empty();
        }

        @Override public Optional<MethodFacts> resolveCall(CallQuery query) {
            return Optional.empty();
        }

        @Override public Optional<CallTargetFacts> resolveCallSite(CallSiteQuery query) {
            return Optional.ofNullable(facts);
        }
    }

    private static Evidence ev() {
        return new Evidence("test", "X.java", 1, 1, "x", "r", Confidence.EXACT);
    }

    private static Artifact type(String fqn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.INTERFACES, List.of());
        return new Artifact("java.class:" + fqn, "java.class", "root", fqn, fqn, "s", "", null, fields,
                "test", "gen", List.of(ev()));
    }

    private static Artifact ctor(String owner, String paramSimpleName) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.CONTAINING_TYPE, owner);
        String params = paramSimpleName == null ? "" : paramSimpleName;
        fields.put(JavaArtifactFields.PARAMETERS, paramSimpleName == null ? List.of()
                : List.of(Map.of("type", paramSimpleName)));
        String qn = owner + "#<init>(" + params + ")";
        return new Artifact("java.constructor:" + qn, "java.constructor", "root", "<init>", qn, "s", "", null,
                fields, "test", "gen", List.of(ev()));
    }

    private static CallTargetFacts initFacts(String owner, String descriptor) {
        return new CallTargetFacts(owner, descriptor, EnricherProvenance.bytecode("/out/Caller.class", false),
                Confidence.INFERRED);
    }

    private JavaCallResolver.Resolution classFallback(String typeTargetId) {
        return new JavaCallResolver.Resolution(JavaCallResolver.State.CLASS_FALLBACK,
                "java.method:com.ex.Caller#run()", typeTargetId, Confidence.HEURISTIC, "reason", "evReason",
                "constructor", "declaring-class-fallback", "resReason", List.of(), 1, List.of(typeTargetId));
    }

    private JavaCallEvidenceFactory.CallSite ctorCallSite() {
        Expression node = StaticJavaParser.parseExpression("new Foo(\"x\")");
        return new JavaCallEvidenceFactory.CallSite(node, "com/ex/Caller.java", "new Foo(\"x\")");
    }

    private JavaCallEvidenceFactory.CallSite rangelessCtorCallSite() {
        // A programmatically built node carries no parser range (FR-006 refuse path).
        Expression node = new com.github.javaparser.ast.expr.ObjectCreationExpr(null,
                StaticJavaParser.parseClassOrInterfaceType("Foo"),
                new com.github.javaparser.ast.NodeList<>());
        return new JavaCallEvidenceFactory.CallSite(node, "com/ex/Caller.java", "new Foo()");
    }

    private CallSiteRetargeter.CallerIdentity caller(boolean synthetic) {
        return new CallSiteRetargeter.CallerIdentity("com.ex.Caller", "run", 0, synthetic);
    }

    private LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("t", Path.of("/tmp/x"), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen");
        return new LinkContext(profile, query -> null, artifacts, null);
    }

    @Test
    void emptyFactsStaleOrAmbiguousKeepsHeuristicCtorEdge() {
        // Enricher empty = stale / ambiguous <init> bucket / no bytecode → keep heuristic, no retarget.
        List<Artifact> artifacts = List.of(type("com.ex.Foo"), ctor("com.ex.Foo", "String"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(null),
                JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(false), 1,
                ctorCallSite(), "gen", context(artifacts));
        assertThat(out).isSameAs(in);
        assertThat(out.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void syntheticCallerIsNotRetargeted() {
        List<Artifact> artifacts = List.of(type("com.ex.Foo"), ctor("com.ex.Foo", "String"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(initFacts("com.ex.Foo",
                "(Ljava/lang/String;)V")), JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(true), 1,
                ctorCallSite(), "gen", context(artifacts));
        assertThat(out).isSameAs(in);
    }

    @Test
    void rangelessCtorSiteIsNotRetargeted() {
        // FR-006: a rangeless ctor site cannot carry consistent evidence → not eligible for a rewrite.
        List<Artifact> artifacts = List.of(type("com.ex.Foo"), ctor("com.ex.Foo", null));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(initFacts("com.ex.Foo", "()V")),
                JavaCallProjectIndex.from(artifacts));
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(false), 0,
                rangelessCtorCallSite(), "gen", context(artifacts));
        assertThat(out).isSameAs(in);
    }

    @Test
    void externalCtorOwnerKeepsHeuristicSilently() {
        // Bytecode owner external (java.util.ArrayList) → no project ctor → keep heuristic, no diagnostic.
        List<Artifact> artifacts = List.of(type("com.ex.Foo"), ctor("com.ex.Foo", "String"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(initFacts("java.util.ArrayList",
                "()V")), JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(false), 0,
                ctorCallSite(), "gen", ctx);
        assertThat(out).isSameAs(in);
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_RETARGETED,
                        JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET);
    }

    @Test
    void unmappedProjectLookingOwnerEmitsUnmappedAndKeepsHeuristic() {
        // Owner is a project type but no matching <init> artifact present → unmapped-target, keep heuristic.
        List<Artifact> artifacts = List.of(type("com.ex.Foo")); // type present, NO ctor artifact
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(initFacts("com.ex.Foo",
                "(Ljava/lang/String;)V")), JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(false), 1,
                ctorCallSite(), "gen", ctx);
        assertThat(out).isSameAs(in);
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET);
    }

    @Test
    void ambiguousSameArityBucketKeepsHeuristicNoRetarget() {
        // Two same-arity ctors and a descriptor that matches NEITHER → matchByDescriptor empty → keep heuristic.
        List<Artifact> artifacts = List.of(type("com.ex.Foo"), ctor("com.ex.Foo", "String"),
                ctor("com.ex.Foo", "int"));
        CallSiteRetargeter retargeter = new CallSiteRetargeter(new FakeEnricher(initFacts("com.ex.Foo",
                "(Ljava/lang/Object;)V")), JavaCallProjectIndex.from(artifacts));
        LinkContext ctx = context(artifacts);
        JavaCallResolver.Resolution in = classFallback("java.class:com.ex.Foo");
        JavaCallResolver.Resolution out = retargeter.retargetConstructor(in, caller(false), 1,
                ctorCallSite(), "gen", ctx);
        assertThat(out).isSameAs(in);
        ctx.flushDiagnosticBudgets();
        assertThat(ctx.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_RETARGETED);
    }

    // ---- end-to-end source-shape rows ----------------------------------------------------------

    private List<Link> indexLinks(Path project, Map<String, String> files) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        List<Path> sources = new java.util.ArrayList<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            Path p = src.resolve(e.getKey());
            Files.writeString(p, e.getValue());
            sources.add(p);
        }
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new java.util.ArrayList<>(List.of("-d", out.toString()));
        sources.forEach(s -> args.add(s.toString()));
        if (compiler.run(null, null, null, args.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("compile failed");
        }
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-278");
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        return new JavaCallLinkExtractor().extract(ctx);
    }

    @Test
    void externalArrayListConstructionMintsNoProjectEdge(@TempDir Path project) throws IOException {
        // new ArrayList<>() → external <init> owner → NO project-local calls edge to a fabricated target.
        List<Link> links = indexLinks(project, Map.of(
                "Caller.java", "package com.acme; import java.util.ArrayList; "
                        + "public class Caller { void run() { new ArrayList<String>(); } }"));
        assertThat(links.stream()
                .filter(l -> "calls".equals(l.type()) && l.targetId().contains("ArrayList")))
                .as("no project-local calls edge minted for an external constructor")
                .isEmpty();
    }

    @Test
    void twoSameArityCtorInvokesInOneCallerAreAmbiguousAndKeepHeuristic(@TempDir Path project)
            throws IOException {
        // Real-corpus shape: a method that does `new Foo()` AND `new Bar()` has TWO (name=<init>, arity=0)
        // invokes in its bytecode bucket with DISTINCT owners → the single-target gate sees an ambiguous
        // bucket → neither constructor edge is bytecode-confirmed (conservative, no guess). Both edges still
        // target valid artifacts (the heuristic exact-member resolution stands).
        List<Link> links = indexLinks(project, Map.of(
                "Foo.java", "package com.acme; public class Foo {}",
                "Bar.java", "package com.acme; public class Bar {}",
                "Caller.java", "package com.acme; public class Caller { "
                        + "void run() { Object a = new Foo(); Object b = new Bar(); } }"));
        assertThat(links.stream()
                .filter(l -> "calls".equals(l.type()) && "constructor".equals(l.fields().get("callKind"))))
                .as("ambiguous arity-0 <init> bucket → no constructor edge is bytecode-confirmed")
                .allSatisfy(l -> assertThat(l.fields().get("targetPrecision"))
                        .isNotEqualTo("bytecode-confirmed"));
    }

    @Test
    void anonymousClassInstantiationKeepsHeuristicNoBytecodeConfirm(@TempDir Path project) throws IOException {
        // new Runnable(){…}: the anonymous subtype has no project-indexed declared constructor → no confirm.
        List<Link> links = indexLinks(project, Map.of(
                "Caller.java", "package com.acme; public class Caller { "
                        + "void run() { Runnable r = new Runnable() { public void run() {} }; r.run(); } }"));
        assertThat(links.stream()
                .filter(l -> "calls".equals(l.type()) && "constructor".equals(l.fields().get("callKind"))))
                .as("anonymous-class constructor edges are never bytecode-confirmed")
                .allSatisfy(l -> assertThat(l.fields().get("targetPrecision"))
                        .isNotEqualTo("bytecode-confirmed"));
    }
}
