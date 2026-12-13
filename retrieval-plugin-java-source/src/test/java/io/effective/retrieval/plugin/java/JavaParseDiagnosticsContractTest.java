package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (T041/T044, contracts/diagnostics.md): the diagnostic-contract golden for the two
 * {@code java-source}-produced codes ({@code java.recall.typed-miss} and
 * {@code java.parse.symbol-solver.runtime-jdk-only}) plus the RC-006 high-cardinality sampling fixture.
 * Asserts exact code/severity/key-details with DISTINCT payloads (TQ-001), and that a fixture producing
 * many typed-misses is sampled to the budget with an omitted-count summary rather than flooded.
 */
class JavaParseDiagnosticsContractTest {

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(), Map.of(), "gen-1");
    }

    // --- typed-miss (RecallMissDetector) ---------------------------------------------------

    @Test
    void typedMissWarnCarriesFqnAndSourcePathWithActionableHint(@TempDir Path dir) throws IOException {
        // A file that fails to parse (truncated) but declares a top-level type ⇒ exactly one typed-miss.
        Path src = dir.resolve("com/ex/Broken.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.ex; public class Broken { void m() { int x = ; } ");
        List<Diagnostic> out = new ArrayList<>();
        RecallMissDetector.detect(dir, src, out::add, "gen-1");
        assertThat(out).hasSize(1);
        Diagnostic d = out.get(0);
        assertThat(d.code()).isEqualTo("java.recall.typed-miss");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("java-source");
        assertThat(d.details()).containsEntry("fqn", "com.ex.Broken")
                .containsEntry("sourcePath", "com/ex/Broken.java");
        assertThat(d.recommendedAction()).contains("languageLevel");
    }

    // --- symbol-solver.runtime-jdk-only (SymbolSolverEnricher) ------------------------------

    @Test
    void runtimeJdkOnlyInfoCarriesTarget() {
        // An owner FQN with no project artifact ⇒ resolution satisfied only by host reflection.
        List<Diagnostic> out = new ArrayList<>();
        SymbolSolverEnricher enricher = new SymbolSolverEnricher(
                JavaCallProjectIndex.from(List.of()), out::add, "gen-1");
        Optional<MethodFacts> facts = enricher.resolveCall(new CallQuery("java.util.List", "add", "Object"));
        assertThat(facts).isPresent();
        List<Diagnostic> runtimeOnly = out.stream()
                .filter(d -> JavaParseDiagnosticCodes.SYMBOL_SOLVER_RUNTIME_JDK_ONLY.equals(d.code()))
                .toList();
        assertThat(runtimeOnly).hasSize(1);
        Diagnostic d = runtimeOnly.get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("java-parse");
        assertThat(d.details()).containsEntry("target", "java.util.List#add");
    }

    // --- RC-006 high-cardinality sampling (T044) -------------------------------------------

    @Test
    void manyTypedMissesAreSampledWithOmittedCount(@TempDir Path dir) throws IOException {
        // 30 files that each fail to parse but declare a top-level type ⇒ 30 typed-misses; the plugin
        // budgets the code to 10, so the channel carries exactly 10 sampled + a summary with 20 omitted.
        Path srcRoot = dir.resolve("src/main/java/com/ex");
        Files.createDirectories(srcRoot);
        int total = 30;
        for (int i = 0; i < total; i++) {
            Files.writeString(srcRoot.resolve("Broken" + i + ".java"),
                    "package com.ex; public class Broken" + i + " { void m() { int x = ; } ");
        }

        ExtractionContext context = new ExtractionContext(profile(dir), query -> null);
        ArtifactExtractor extractor = new JavaSourceRetrievalPlugin().artifactExtractors().get(0);
        extractor.extract(dir, context);

        List<Diagnostic> typedMisses = context.diagnostics().stream()
                .filter(d -> "java.recall.typed-miss".equals(d.code()))
                .toList();
        assertThat(typedMisses).as("sampled to the per-code budget of 10").hasSize(10);

        List<DiagnosticSummary> summaries = context.diagnosticSummaries().stream()
                .filter(s -> "java.recall.typed-miss".equals(s.code()))
                .toList();
        assertThat(summaries).hasSize(1);
        DiagnosticSummary summary = summaries.get(0);
        assertThat(summary.sampledCount()).isEqualTo(10);
        assertThat(summary.omittedCount()).isEqualTo(total - 10);
        assertThat(summary.totalCount()).isEqualTo(total);
    }
}
