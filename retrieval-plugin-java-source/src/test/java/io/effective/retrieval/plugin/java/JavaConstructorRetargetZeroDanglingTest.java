package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.Set;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 278 / CG6 US1 (FR-007/SC-001): over a multi-shape fixture (overloaded ctors, method calls, an
 * external ctor, an inheritance chain), EVERY emitted {@code calls} edge — constructor and method — targets
 * an artifact id present in the indexed artifact set. The emptiness assertion over the dangling set IS the
 * behavior under test (zero dangling).
 */
class JavaConstructorRetargetZeroDanglingTest {

    // Each caller method holds AT MOST ONE constructor invoke per (name=<init>, arity) so the bytecode bucket
    // is unambiguous and the retarget can fire; the second method mixes a project + external ctor of the same
    // arity (an ambiguous <init> bucket) plus a method call, exercising the zero-dangling invariant across
    // BOTH the confirmed and the kept-heuristic constructor paths and a method edge.
    private static final Map<String, String> FILES = Map.of(
            "Foo.java", "package com.acme; public class Foo { "
                    + "public Foo() {} public Foo(String s) {} public Foo(int i) {} "
                    + "void go() {} }",
            "Base.java", "package com.acme; public class Base { void greet() {} }",
            "Child.java", "package com.acme; public class Child extends Base {}",
            "Caller.java", "package com.acme; import java.util.ArrayList; public class Caller {"
                    + " void single() {"
                    + "   Foo a = new Foo();"   // arity-0, no sibling arity-0 ctor in THIS method → confirmed
                    + "   a.go();"
                    + " }"
                    + " void mixed(Child c) {"
                    + "   Foo b = new Foo(\"x\");"        // arity-1 project ctor ...
                    + "   new ArrayList<String>();"        // ... collides with this external arity-0? no: arity 1 vs 0
                    + "   Foo d = new Foo(1);"             // arity-1 sibling → ambiguous <init>,1 bucket → kept heuristic
                    + "   c.greet();"
                    + " } }");

    @Test
    void everyCallsEdgeTargetsAnIndexedArtifact(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        List<Path> sources = new java.util.ArrayList<>();
        for (Map.Entry<String, String> e : FILES.entrySet()) {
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
        List<Link> links = new JavaCallLinkExtractor().extract(ctx);

        Set<String> ids = artifacts.stream().map(Artifact::id).collect(Collectors.toSet());
        // Precondition: a constructor edge WAS bytecode-confirmed (the retarget actually ran) — the
        // unambiguous arity-0 `new Foo()` in single().
        assertThat(links.stream().filter(l -> "calls".equals(l.type())
                && "constructor".equals(l.fields().get("callKind"))
                && l.sourceId().contains("Caller#single")
                && "bytecode-confirmed".equals(l.fields().get("targetPrecision"))))
                .as("the unambiguous arity-0 constructor edge is bytecode-confirmed")
                .hasSize(1);
        // US1 AC5 (same-owner ambiguity): the two same-arity (String / int) Foo ctors in mixed() share the
        // (<init>, 1) bucket → ambiguous → BOTH stay heuristic (never bytecode-confirmed), no guess.
        assertThat(links.stream().filter(l -> "calls".equals(l.type())
                && "constructor".equals(l.fields().get("callKind"))
                && l.sourceId().contains("Caller#mixed")))
                .as("ambiguous same-arity Foo ctors in mixed() stay heuristic")
                .isNotEmpty()
                .allSatisfy(l -> assertThat(l.fields().get("targetPrecision"))
                        .isNotEqualTo("bytecode-confirmed"));
        List<String> dangling = links.stream()
                .filter(l -> "calls".equals(l.type()))
                .map(Link::targetId)
                .filter(targetId -> !ids.contains(targetId))
                .toList();
        assertThat(dangling).as("zero dangling: every calls edge targets an indexed artifact").isEmpty();
    }
}
