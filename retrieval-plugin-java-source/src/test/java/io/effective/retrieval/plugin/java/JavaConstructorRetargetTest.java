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
 * Feature 278 / CG6 US1 (FR-001/FR-002/FR-003/FR-004): {@code new Foo(..)} constructor {@code calls} edges
 * are retargeted to the bytecode-confirmed DECLARED constructor artifact — the matching overload (selected
 * by arity, and on an arity tie by the bytecode descriptor), with {@code EXACT} + {@code bytecode-confirmed}
 * and a {@code java.parse.call.retargeted} diagnostic carrying {@code details.calleeKind=constructor}.
 */
class JavaConstructorRetargetTest {

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-278");
    }

    private record Run(List<Link> links, LinkContext context) {
    }

    private Run run(Path project, Map<String, String> files) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        List<Path> sources = new java.util.ArrayList<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            Path p = src.resolve(e.getKey());
            Files.writeString(p, e.getValue());
            sources.add(p);
        }
        compile(project, sources);
        ProjectProfile profile = profile(project);
        ParseRunState shared = ParseRunState.create();
        ParseService svc = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, svc).artifacts();
        LinkContext ctx = new LinkContext(profile, query -> null, artifacts, null);
        ctx.setParseRunState(shared);
        return new Run(new JavaCallLinkExtractor().extract(ctx), ctx);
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

    private static Link ctorCall(List<Link> links, String callerMember, String targetContains) {
        return links.stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains(callerMember)
                        && l.targetId().contains(targetContains)
                        && "constructor".equals(l.fields().get("callKind")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no constructor calls edge " + callerMember + " → " + targetContains + "; links=" + links));
    }

    private static List<Diagnostic> retargetedConstructorDiagnostics(LinkContext ctx) {
        return ctx.diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_RETARGETED.equals(d.code()))
                .filter(d -> "constructor".equals(d.details().get("calleeKind")))
                .toList();
    }

    @Test
    void argTypeOverloadIsRetargetedToTheMatchingDeclaredConstructor(@TempDir Path project) throws IOException {
        // Foo() and Foo(String) — distinct arities; new Foo("x") (the sole ctor invoke in this caller, so an
        // unambiguous <init>,1 bucket). The heuristic already resolves it exact-member to the (String)
        // overload at INFERRED; bytecode CONFIRMS the same target → EXACT + bytecode-confirmed (pure
        // same-target confirm: the diagnostic arm is covered by the upgrade test below).
        Run run = run(project, Map.of(
                "Foo.java", "package com.acme; public class Foo { public Foo() {} public Foo(String s) {} }",
                "Caller.java", "package com.acme; public class Caller { void run() { new Foo(\"x\"); } }"));
        Link edge = ctorCall(run.links(), "Caller#run", "Foo#<init>");
        assertThat(edge.targetId()).isEqualTo("java.constructor:com.acme.Foo#<init>(String)");
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    @Test
    void confidenceUpgradeOnCorrectTargetEmitsCalleeKindConstructorDiagnostic(@TempDir Path project)
            throws IOException {
        // Same-arity overload set where the heuristic falls to declaring-class-fallback (HEURISTIC, type
        // target) and bytecode both RETARGETS to the matching <init> AND upgrades confidence → a retarget
        // diagnostic IS emitted with calleeKind=constructor (the upgrade arm, distinct from pure-confirm).
        Run run = run(project, Map.of(
                "Foo.java", "package com.acme; public class Foo { public Foo(int i) {} public Foo(String s) {} }",
                "Caller.java", "package com.acme; public class Caller { void run() { new Foo(\"x\"); } }"));
        Link edge = ctorCall(run.links(), "Caller#run", "Foo#<init>");
        assertThat(edge.targetId()).isEqualTo("java.constructor:com.acme.Foo#<init>(String)");
        assertThat(retargetedConstructorDiagnostics(run.context()))
                .as("the target-change/upgrade arm emits a constructor retarget diagnostic")
                .anySatisfy(d -> assertThat(d.details())
                        .containsEntry("calleeKind", "constructor")
                        .containsEntry("newTarget", "java.constructor:com.acme.Foo#<init>(String)"));
    }

    @Test
    void sameAritySiblingOverloadIsDisambiguatedByBytecodeDescriptor(@TempDir Path project) throws IOException {
        // Foo(int) and Foo(String) are BOTH arity 1: arity alone cannot pick; the bytecode descriptor must.
        Run run = run(project, Map.of(
                "Foo.java", "package com.acme; public class Foo { public Foo(int i) {} public Foo(String s) {} }",
                "Caller.java", "package com.acme; public class Caller { void run() { new Foo(\"x\"); } }"));
        Link edge = ctorCall(run.links(), "Caller#run", "Foo#<init>");
        assertThat(edge.targetId()).isEqualTo("java.constructor:com.acme.Foo#<init>(String)");
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }
}
