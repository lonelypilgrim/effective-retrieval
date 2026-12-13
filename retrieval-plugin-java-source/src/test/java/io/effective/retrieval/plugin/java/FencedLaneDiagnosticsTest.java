package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 302 (FR-009/FR-010 scope, SC-003): the method-reference (245) and lambda-body (246) lanes are
 * FENCED OUT of line-based decisions. Their minted-edge populations must be exactly unchanged, and their
 * diagnostics must NOT gain the {@code lineAnchoring} detail key that feature 302 adds to the one
 * diagnostic it owns.
 *
 * <p>This test lives in the plugin module on purpose: the 245/246 diagnostics are emitted by
 * {@link JavaCallLinkExtractor}. Asserting them from {@code retrieval-java-parse} would need either a
 * plugin→parse dependency inversion (a Principle I boundary break) or an assertion over an empty
 * collection that passes vacuously.
 *
 * <p>Every freeze assertion below is preceded by a NON-ZERO baseline assertion. A frozen-count assertion
 * over an empty population cannot detect a lane decrease and is false green.
 */
class FencedLaneDiagnosticsTest {

    /**
     * Exercises both fenced lanes at once. Both use receivers the source heuristic cannot type, which is
     * what makes the fenced lanes actually MINT rather than being suppressed as already-edged:
     *
     * <ul>
     *   <li>{@code Widget::render} — a method reference (245): an {@code invokedynamic} with no
     *       {@code MethodCallExpr} for the heuristic to resolve at all.</li>
     *   <li>{@code w -> w.paint()} — a lambda body (246): the receiver is the LAMBDA PARAMETER, which the
     *       heuristic cannot type, so it drops the call and only the lambda lane can recover it.</li>
     * </ul>
     *
     * {@code direct()} on a typed receiver keeps the unfenced lane non-trivial.
     */
    private static final String SINK = """
            package com.acme;
            public class Widget {
                public void render() {}
                public void paint() {}
                public void direct() {}
            }
            """;

    private static final String USER = """
            package com.acme;
            import java.util.List;
            public class User {
                void run(Widget w0, List<Widget> widgets) {
                    w0.direct();
                    widgets.forEach(Widget::render);
                    widgets.forEach(w -> w.paint());
                }
            }
            """;

    private record Run(List<Link> links, List<Diagnostic> diagnostics) {
    }

    private Run run(Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path sink = src.resolve("Widget.java");
        Path user = src.resolve("User.java");
        Files.writeString(sink, SINK);
        Files.writeString(user, USER);

        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-d", out.toString(), sink.toString(), user.toString()));
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }

        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-302");
        ParseRunState shared = ParseRunState.create();
        ParseService artifactService = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, artifactService).artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, null);
        context.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        return new Run(links, List.copyOf(context.diagnostics()));
    }

    private static List<Diagnostic> withCode(Run run, String code) {
        return run.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    /**
     * The same fixture plus an overload pair invoked twice on ONE source line — an ambiguity the line
     * cannot decide, so the owned diagnostic is emitted and carries the FR-010 key. Used to make the
     * exclusivity assertion non-vacuous while both fenced lanes are still firing in the same run.
     */
    private Run runWithAmbiguity(Path project) throws IOException {
        Path src = project.resolve("src/main/java/com/acme");
        Files.createDirectories(src);
        Path widget = src.resolve("Widget.java");
        Path user = src.resolve("User.java");
        Path overloads = src.resolve("Overloads.java");
        Path ambiguous = src.resolve("AmbiguousCaller.java");
        Files.writeString(widget, SINK);
        Files.writeString(user, USER);
        Files.writeString(overloads, """
                package com.acme;
                public class Overloads {
                    public void pick(String s) {}
                    public void pick(Integer i) {}
                }
                """);
        Files.writeString(ambiguous, """
                package com.acme;
                public class AmbiguousCaller {
                    void run(Overloads o, String s, Integer i) {
                        o.pick(s); o.pick(i);
                    }
                }
                """);

        Path out = project.resolve("target/classes");
        Files.createDirectories(out);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-d", out.toString(), widget.toString(),
                user.toString(), overloads.toString(), ambiguous.toString()));
        int rc = compiler.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) {
            throw new IllegalStateException("fixture compile failed rc=" + rc);
        }

        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("java-parse", Map.of("languageLevel", "21", "enrichers", Map.of("asm", "auto"))),
                List.of(), Map.of("java", List.of("src/main/java")), "gen-302");
        ParseRunState shared = ParseRunState.create();
        ParseService artifactService = ParseService.forRun(shared, profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile, p -> true, artifactService).artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, null);
        context.setParseRunState(shared);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        return new Run(links, List.copyOf(context.diagnostics()));
    }

    @Test
    void methodReferenceLanePopulationIsExactlyFrozen(@TempDir Path project) throws IOException {
        Run run = run(project);

        List<Diagnostic> methodRefMints = withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF);
        // NON-ZERO baseline first: a "frozen count" assertion over an empty population is false green.
        assertThat(methodRefMints)
                .as("the 245 lane must actually fire on this fixture, or the freeze below proves nothing")
                .hasSize(1);
        assertThat(String.valueOf(methodRefMints.get(0).details().get("target")))
                .isEqualTo("java.method:com.acme.Widget#render()");
    }

    @Test
    void lambdaBodyLanePopulationIsExactlyFrozen(@TempDir Path project) throws IOException {
        Run run = run(project);

        List<Diagnostic> lambdaMints = withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA);
        // NON-ZERO baseline first, for the same reason.
        assertThat(lambdaMints)
                .as("the 246 lane must actually fire on this fixture, or the freeze below proves nothing")
                .hasSize(1);
        assertThat(String.valueOf(lambdaMints.get(0).details().get("target")))
                .isEqualTo("java.method:com.acme.Widget#paint()");
    }

    @Test
    void noFencedLaneDiagnosticCarriesTheLineAnchoringKey(@TempDir Path project) throws IOException {
        Run run = run(project);

        List<Diagnostic> fenced = new ArrayList<>();
        fenced.addAll(withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF));
        fenced.addAll(withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA));

        // NON-ZERO baseline: both fenced lanes fired, so the absence assertion has something to bite on.
        assertThat(fenced).hasSize(2);
        assertThat(fenced).allSatisfy(diagnostic ->
                assertThat(diagnostic.details()).doesNotContainKey(JavaParseDiagnosticCodes.LINE_ANCHORING));
    }

    @Test
    void theLineAnchoringKeyAppearsOnTheOwnedDiagnosticAndNowhereElse(@TempDir Path project)
            throws IOException {
        // This fixture ADDS an ambiguous overload pair on one line, so the run provably produces at
        // least one carrier of the key. Without a carrier, "the key appears only on CALL_AMBIGUOUS"
        // is satisfied by a run that never emits it at all — a vacuous pass.
        Run run = runWithAmbiguity(project);

        List<Diagnostic> carriers = run.diagnostics().stream()
                .filter(d -> d.details().containsKey(JavaParseDiagnosticCodes.LINE_ANCHORING))
                .toList();

        assertThat(carriers)
                .as("the fixture must emit at least one carrier or the exclusivity claim is vacuous")
                .isNotEmpty();
        assertThat(carriers).allSatisfy(d ->
                assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.CALL_AMBIGUOUS));

        // ...and the fenced lanes still fired in the same run, without gaining the key.
        List<Diagnostic> fenced = new ArrayList<>();
        fenced.addAll(withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF));
        fenced.addAll(withCode(run, JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA));
        assertThat(fenced).hasSize(2);
        assertThat(fenced).allSatisfy(d ->
                assertThat(d.details()).doesNotContainKey(JavaParseDiagnosticCodes.LINE_ANCHORING));
    }
}
