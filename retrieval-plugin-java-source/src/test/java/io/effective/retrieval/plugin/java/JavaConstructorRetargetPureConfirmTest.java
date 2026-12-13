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
 * Feature 278 / CG6 US1 (FR-004, same-target confirm arm): when the heuristic ALREADY targets the correct
 * declared constructor (a class with exactly one constructor of the called arity), bytecode CONFIRMS the
 * same target. The edge gains the {@code bytecode-confirmed} marker + {@code EXACT} confidence, but NO
 * {@code java.parse.call.retargeted} diagnostic is emitted (pure same-target confirm — parity with the
 * method relabel-only confirm branch).
 */
class JavaConstructorRetargetPureConfirmTest {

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
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new java.util.ArrayList<>(List.of("-d", out.toString()));
        sources.forEach(s -> args.add(s.toString()));
        if (compiler.run(null, null, null, args.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("compile failed");
        }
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

    @Test
    void sameTargetConfirmRelabelsExactButEmitsNoDiagnostic(@TempDir Path project) throws IOException {
        // Single-constructor class: the heuristic resolves new Foo("x") EXACT_MEMBER to Foo#<init>(String)
        // already (unique arity). Bytecode confirms the SAME target → relabel-only confirm, no diagnostic.
        Run run = run(project, Map.of(
                "Foo.java", "package com.acme; public class Foo { public Foo(String s) {} }",
                "Caller.java", "package com.acme; public class Caller { void run() { new Foo(\"x\"); } }"));
        Link edge = run.links().stream()
                .filter(l -> "calls".equals(l.type()) && l.sourceId().contains("Caller#run")
                        && l.targetId().contains("Foo#<init>"))
                .findFirst().orElseThrow(() -> new AssertionError("no ctor edge; " + run.links()));
        assertThat(edge.targetId()).isEqualTo("java.constructor:com.acme.Foo#<init>(String)");
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(edge.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        // Pure same-target confirm → NO retarget diagnostic for this constructor site.
        List<Diagnostic> ctorRetargets = run.context().diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_RETARGETED.equals(d.code()))
                .filter(d -> "constructor".equals(d.details().get("calleeKind")))
                .toList();
        assertThat(ctorRetargets).as("pure same-target confirm emits no retarget diagnostic").isEmpty();
    }
}
