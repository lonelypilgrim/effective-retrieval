package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 278 / CG6 US2 (FR-008/FR-009/FR-010, SC-003): the ASM activation/skip records are HONEST and
 * survive into the run's diagnostic stream. {@code java.parse.asm.enabled} carries an exact
 * {@code details.rootCount}; {@code java.parse.asm.skipped} carries {@code reason=no-roots} (with its
 * recovery hint) or {@code reason=disabled-by-profile} (distinct hint, no no-roots hint); exactly one
 * activation-or-skip record is emitted per ASM-lane evaluation; and the record is emitted through the
 * non-budgeted enricher sink, so it is NOT subject to per-diagnostic sampling pressure (FR-009).
 */
class AsmDiagnosticSurfacingTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base {}");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base {}");

    private EnricherContext context(Path projectRoot, Map<String, Object> pluginSettings,
            Consumer<Diagnostic> sink) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "gen-1");
        return new EnricherContext(projectRoot, profile, ParseRunState.create(), sink);
    }

    private JavaParseSettings settings(Map<String, Object> pluginSettings) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "gen-1");
        return JavaParseSettings.from(profile, d -> { });
    }

    private static List<Diagnostic> activationOrSkip(List<Diagnostic> sink) {
        return sink.stream()
                .filter(d -> JavaParseDiagnosticCodes.ASM_ENABLED.equals(d.code())
                        || JavaParseDiagnosticCodes.ASM_SKIPPED.equals(d.code()))
                .toList();
    }

    @Test
    void enabledReportsExactRootCount(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "auto")));
        EnricherContext context = context(dir, ps, sink::add);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));
        // Force index build (lazy until first resolve).
        enricher.resolveType(new TypeQuery("com.ex.Child"));

        List<Diagnostic> enabled = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(enabled).hasSize(1);
        // One conventional output root (target/classes) → rootCount exactly 1, honest (FR-010).
        assertThat(enabled.get(0).details()).containsEntry("rootCount", 1);
        // Exactly one activation-or-skip record (SC-003 cardinality).
        assertThat(activationOrSkip(sink)).hasSize(1);
    }

    @Test
    void noRootsSkipCarriesReasonAndRecoveryHint(@TempDir Path dir) throws IOException {
        // No compiled classes anywhere under the project root → no-roots.
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "auto")));
        EnricherContext context = context(dir, ps, sink::add);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));
        enricher.resolveType(new TypeQuery("com.ex.Child"));

        List<Diagnostic> skipped = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped).hasSize(1);
        Diagnostic d = skipped.get(0);
        assertThat(d.details()).containsEntry("reason", "no-roots");
        assertThat(d.recommendedAction())
                .isEqualTo("Build the project (compile classes) or set java-parse.bytecodeRoots.");
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).isEmpty();
        assertThat(activationOrSkip(sink)).hasSize(1);
    }

    @Test
    void disabledByProfileReasonIsDistinctFromNoRoots(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "off")));
        EnricherContext context = context(dir, ps, sink::add);

        AsmBytecodeEnricher.forRun(context, settings(ps)).isAvailable(context);

        List<Diagnostic> skipped = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped).hasSize(1);
        Diagnostic d = skipped.get(0);
        assertThat(d.details()).containsEntry("reason", "disabled-by-profile");
        // Distinct from no-roots: NOT the no-roots recovery hint.
        assertThat(d.recommendedAction())
                .isEqualTo("Set java-parse.enrichers.asm to auto or on to enable bytecode enrichment.")
                .isNotEqualTo("Build the project (compile classes) or set java-parse.bytecodeRoots.");
        assertThat(activationOrSkip(sink)).hasSize(1);
    }

    @Test
    void activationRecordSurvivesHighCardinalityFallbackDiagnostics(@TempDir Path dir) throws IOException {
        // FR-009: the ASM activation record is emitted through the NON-budgeted EnricherContext sink, so it
        // is never aggregated/sampled the way per-file fallback diagnostics are. To exercise that honestly
        // we interleave a high-cardinality flood of DISTINCT fallback diagnostics on the SAME sink (the
        // shape that would trigger summary sampling for budgeted codes), then assert the single ASM record
        // is STILL present in the resulting stream — not crowded out — and the flood actually landed.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        AtomicInteger floodEmitted = new AtomicInteger();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "auto")));
        // Real diagnostics, distinct per emission, interleaved around every sink delivery (5000 of them).
        Consumer<Diagnostic> pressured = d -> {
            for (int i = 0; i < 5000; i++) {
                sink.add(new Diagnostic("java.parse.fallback.noise",
                        io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO,
                        "fallback noise " + floodEmitted.incrementAndGet(), List.of(), "noise.java",
                        List.of(), "ignore", "gen-1", JavaParseDiagnosticCodes.PRODUCER, Map.of()));
            }
            sink.add(d);
        };
        EnricherContext context = context(dir, ps, pressured);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));
        enricher.resolveType(new TypeQuery("com.ex.Child"));

        // The flood actually happened (the sink saw thousands of competing diagnostics) ...
        assertThat(floodEmitted.get()).isGreaterThanOrEqualTo(5000);
        assertThat(sink.stream().filter(d -> "java.parse.fallback.noise".equals(d.code())).count())
                .isGreaterThanOrEqualTo(5000);
        // ... and the SINGLE ASM activation record survived intact in the stream, with its honest detail.
        List<Diagnostic> enabled = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(enabled).hasSize(1);
        assertThat(enabled.get(0).details()).containsEntry("rootCount", 1);
    }
}
