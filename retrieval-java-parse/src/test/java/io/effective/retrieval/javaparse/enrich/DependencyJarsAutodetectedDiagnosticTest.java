package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 315 US2 (FR-007/008/009): the jar lane stops being silent.
 *
 * <p>Auto-discovered compiled-output DIRECTORIES have always emitted
 * {@code java-parse.compiled_root_autodetected} per root; auto-discovered JARS emitted nothing at all,
 * so an operator whose {@code trace} returned no paths could not distinguish "no jars exist" from
 * "jars exist but were denied" from "jars were admitted and simply don't carry that class".
 *
 * <p>Every assertion here is exact — code, severity, source, recovery hint, and the complete
 * four-key {@code details} map — because a presence-only assertion on a diagnostic whose whole
 * purpose is to be read would not test the thing that matters.
 */
class DependencyJarsAutodetectedDiagnosticTest {

    private static final String GEN = "gen-1";
    private static final int SAMPLE_BOUND = 20;

    private static final List<BytecodeFixtures.Source> DEP =
            List.of(new BytecodeFixtures.Source("com.dep.Lib315", "package com.dep; public class Lib315 {}"));

    private EnricherContext context(Path root, Map<String, Object> ps, Consumer<Diagnostic> sink) {
        return new EnricherContext(root, profile(root, ps), ParseRunState.create(), sink);
    }

    private ProjectProfile profile(Path root, Map<String, Object> ps) {
        return new ProjectProfile("test", root, List.of(), List.of(), ps, List.of(), Map.of(), GEN);
    }

    private JavaParseSettings settings(Path root, Map<String, Object> ps) {
        return JavaParseSettings.from(profile(root, ps), d -> { });
    }

    private List<Diagnostic> withCode(List<Diagnostic> sink, String code) {
        return sink.stream().filter(d -> code.equals(d.code())).toList();
    }

    private Diagnostic single(List<Diagnostic> sink) {
        List<Diagnostic> matching = withCode(sink, JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED);
        assertThat(matching).as("exactly one dependency_jars_autodetected").hasSize(1);
        return matching.get(0);
    }

    private String abs(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    @Test
    void oneJarTreeEmitsTheExactDiagnosticContract(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        Diagnostic d = single(sink);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(d.generationId()).isEqualTo(GEN);
        assertThat(d.recommendedAction())
                .isEqualTo("Set java-parse.dependencyJars to override auto-discovery with an explicit list.");
        assertThat(d.details()).containsOnlyKeys("count", "conventionCount", "sample", "truncated");
        assertThat(d.details()).containsEntry("count", 1)
                .containsEntry("conventionCount", 1)
                .containsEntry("sample", List.of(abs(jar)))
                .containsEntry("truncated", false);
        // The message must say "admitted", never "indexed": `count` is pre-cap, so above 256 roots it
        // can exceed the number the resolver actually indexed.
        assertThat(d.message()).contains("admitted").doesNotContain("indexed");
        assertThat(d.message()).contains(JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED);
    }

    @Test
    void moreJarsThanTheBoundReportTheTrueTotalAndMarkTheSampleTruncated(@TempDir Path dir)
            throws IOException {
        int total = SAMPLE_BOUND + 5;
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            expected.add(abs(BytecodeFixtures.jar(dir.resolve("j" + i),
                    dir.resolve("lib/dep%02d.jar".formatted(i)), DEP)));
        }
        expected.sort(String::compareTo);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        Diagnostic d = single(sink);
        assertThat(d.details()).containsEntry("count", total).containsEntry("truncated", true);
        assertThat(d.details()).containsEntry("sample", expected.subList(0, SAMPLE_BOUND));
    }

    @Test
    void conventionCountIsComputedAndDiffersFromTheTotal(@TempDir Path dir) throws IOException {
        // The fixture carries BOTH a convention jar and a non-convention one, so `count` and
        // `conventionCount` differ — a lib/-only fixture would be satisfied by a
        // `conventionCount = count` bug. Asserted in the bytecodeRoots-declared configuration, the
        // lane combination FR-001 creates.
        Path declared = BytecodeFixtures.compile(dir.resolve("d"), dir.resolve("declared"), DEP);
        BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("lib/conv.jar"), DEP);
        BytecodeFixtures.jar(dir.resolve("j2"), dir.resolve("vendor/plain.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("bytecodeRoots", List.of(declared.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(single(sink).details()).containsEntry("count", 2).containsEntry("conventionCount", 1);
    }

    @Test
    void aDeniedCandidateIsCountedInNeitherTheTotalNorTheSample(@TempDir Path tmp) throws IOException {
        // US2 AS4. The injected discoverer must ALSO report an admitted jar — with only the denied one
        // reported, autoJars is empty, FR-007 suppresses the diagnostic entirely, and this degenerates
        // into the zero-admitted case rather than proving exclusion. And the admitted jar must come
        // from the DISCOVERER: injecting a RootDiscoverer replaces the real walk.
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path admitted = BytecodeFixtures.jar(project.resolve("j"), project.resolve("lib/in.jar"), DEP);
        Path denied = BytecodeFixtures.jar(tmp.resolve("o"), tmp.resolve("outside/ext.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        BytecodeRootResolver resolver = new BytecodeRootResolver();

        AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps), resolver,
                root -> List.of(
                        new BytecodeRootResolver.Root(admitted, BytecodeRootResolver.RootKind.JAR),
                        new BytecodeRootResolver.Root(denied, BytecodeRootResolver.RootKind.JAR)));

        Diagnostic d = single(sink);
        assertThat(d.details()).containsEntry("count", 1)
                .containsEntry("sample", List.of(abs(admitted)));
        assertThat(withCode(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED)).hasSize(1);
    }

    @Test
    void aCorruptJarStillCountsAsAdmittedBecauseAdmissionIsNotReadability(@TempDir Path dir)
            throws IOException {
        Path corrupt = BytecodeFixtures.corruptJar(dir.resolve("lib/broken.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(single(sink).details()).containsEntry("count", 1)
                .containsEntry("sample", List.of(abs(corrupt)));
        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("reason", "corrupt-bytecode"));
    }

    @Test
    void theDiagnosticIsEmittedExactlyOnceAcrossTwoForRunCallsSharingOneRunState(@TempDir Path dir)
            throws IOException {
        // The sink here is UNFILTERED on purpose. In production the second copy would be swallowed by
        // JavaCallLinkExtractor's `java.parse.call.` sink filter — which lives in another module this
        // feature must not touch, so it is not a guarantee this module may rely on.
        BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        EnricherContext shared = context(dir, ps, sink::add);

        AsmBytecodeEnricher.forRun(shared, settings(dir, ps));
        AsmBytecodeEnricher.forRun(shared, settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED)).hasSize(1);
    }

    // ---- Negatives: absence stays absence, and never becomes a zero -----------------------------

    @Test
    void aTreeWithNoJarsEmitsNoDiagnosticRatherThanAZeroCount(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("target/classes"), DEP);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(sink.stream().map(Diagnostic::code).distinct())
                .containsExactlyInAnyOrder(JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED,
                        JavaParseDiagnosticCodes.ASM_ENABLED);
    }

    @Test
    void declaredDependencyJarsEmitNoDiagnosticBecauseItDescribesAutoDiscovery(@TempDir Path dir)
            throws IOException {
        Path declaredJar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps =
                Map.of("java-parse", Map.of("dependencyJars", List.of(declaredJar.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED)).isEmpty();
    }

    @Test
    void asmOffEmitsOnlyTheSingleDisabledByProfileSkip(@TempDir Path dir) throws IOException {
        BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "off")));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo(JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(sink.get(0).details()).containsEntry("reason", "disabled-by-profile");
    }
}
