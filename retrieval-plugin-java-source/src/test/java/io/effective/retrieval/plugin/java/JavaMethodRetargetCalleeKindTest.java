package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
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
 * Feature 278 / CG6 (R3, AC3 oracle anchor): a METHOD retarget emits {@code java.parse.call.retargeted}
 * with {@code details.calleeKind=method}. This locks the additive tag on the EXISTING method path without
 * changing its edge/target/confidence — the un-sampled-fixture surface the AC3 method-invariant baseline
 * rule reads (pre-CG6 total retargeted == post-CG6 calleeKind=method).
 */
class JavaMethodRetargetCalleeKindTest {

    private static final String BASE = "package com.acme; public class Base { public void greet() {} }";
    private static final String CHILD = "package com.acme; public class Child extends Base {}";
    private static final String CALLER =
            "package com.acme; public class Caller { void run(Child c) { c.greet(); } }";

    @Test
    void methodRetargetCarriesCalleeKindMethod(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Base.java"), BASE);
        Files.writeString(src.resolve("Child.java"), CHILD);
        Files.writeString(src.resolve("Caller.java"), CALLER);
        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler.run(null, null, null, "-d", out.toString(),
                src.resolve("Base.java").toString(), src.resolve("Child.java").toString(),
                src.resolve("Caller.java").toString()) != 0) {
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

        // The c.greet() call retargets Child-fallback → Base#greet (a method retarget).
        assertThat(links.stream().anyMatch(l -> "calls".equals(l.type())
                && l.targetId().equals("java.method:com.acme.Base#greet()")
                && "bytecode-confirmed".equals(l.fields().get("targetPrecision"))))
                .as("the method retarget fired (precondition)").isTrue();
        Diagnostic methodRetarget = ctx.diagnostics().stream()
                .filter(d -> JavaExtractionDiagnosticCodes.CALL_RETARGETED.equals(d.code()))
                .filter(d -> "java.method:com.acme.Base#greet()".equals(d.details().get("newTarget")))
                .findFirst().orElseThrow(() -> new AssertionError("no method retarget diagnostic; "
                        + ctx.diagnostics()));
        assertThat(methodRetarget.details()).containsEntry("calleeKind", "method");
    }
}
