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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 260 — ASM-lane WIRING guardrails (T041/T041b/T041c/T043b/T043c/T044b/T045). These assert the
 * containment gate runs BEFORE any enumeration through {@link AsmBytecodeEnricher#resolvePaths}, that the
 * FR-009 summary is exact, and that in-tree behavior stays byte-identical. The glob-expansion SPY proves
 * {@code expandGlob} is NEVER invoked for an out-of-gate base (FR-003a, I2).
 */
class ExternalRootEnricherWiringTest {

    private static final String GEN = "gen-1";

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(), Map.of(), GEN);
    }

    private ExternalRootGuard guard(Path projectRoot, List<String> roots, List<Diagnostic> sink) {
        return ExternalRootGuard.create(projectRoot, roots, GEN, sink::add);
    }

    private AtomicInteger spy = new AtomicInteger();

    private AsmBytecodeEnricher.GlobExpander countingSpy() {
        return (globPath, pattern) -> {
            spy.incrementAndGet();
            return AsmBytecodeEnricher.resolvePaths(globPath.getParent(), List.of()); // no-op real expansion
        };
    }

    // ---- T041b: out-of-gate glob → expandGlob SPY never invoked ---------------------------------
    @Test
    void outOfGateGlobNeverInvokesExpandGlobSpy(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.createFile(outside.resolve("a.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard g = guard(project, List.of(declared.toString()), sink);

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of(outside + "/*.jar"), g, countingSpy());

        assertThat(resolved).isEmpty();
        assertThat(spy.get()).as("expandGlob must never run for an out-of-gate base").isZero();
        assertThat(sink).extracting(Diagnostic::code)
                .contains(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
    }

    // ---- T043b: declared-root glob → expandGlob RUNS, jars resolve ------------------------------
    @Test
    void declaredRootGlobExpandsAndResolvesEachJar(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Path a = Files.createFile(declared.resolve("a.jar"));
        Path b = Files.createFile(declared.resolve("b.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard g = guard(project, List.of(declared.toString()), sink);

        // Use the real expander here (base is in-gate).
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of(declared + "/*.jar"), g, AsmBytecodeEnricher::realExpandForTest);

        assertThat(resolved).containsExactlyInAnyOrder(a, b);
        assertThat(sink).extracting(Diagnostic::code)
                .doesNotContain(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
    }

    // ---- T041c: out-of-gate bytecodeRoots DIRECTORY → denied, no enumeration through resolvePaths
    @Test
    void outOfGateBytecodeRootsDirectoryIsDeniedBeforeResolution(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Path outsideClasses = Files.createDirectories(tmp.resolve("outside").resolve("classes"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard g = guard(project, List.of(declared.toString()), sink);

        // A literal directory entry out of gate is denied at resolvePaths (never handed to BytecodeRootResolver).
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of(outsideClasses.toString()), g, countingSpy());

        assertThat(resolved).isEmpty();
        assertThat(spy.get()).isZero();
        assertThat(sink).extracting(Diagnostic::code)
                .contains(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
    }

    // ---- T044b: missing in-tree relative entry post-wiring → no deny, byte-parity --------------
    @Test
    void missingInTreeRelativeEntryProducesNoDenyPostWiring(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard g = guard(project, List.of(declared.toString()), sink);

        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of("lib/absent.jar"), g, countingSpy());

        // In-tree fast path: kept verbatim, no deny, no glob enumeration (literal entry).
        assertThat(resolved).containsExactly(project.resolve("lib/absent.jar"));
        assertThat(spy.get()).isZero();
        assertThat(sink).extracting(Diagnostic::code)
                .doesNotContain(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
    }

    // ---- T045: FR-009 summary fires (incl. all-dropped); absent/[] → no summary ----------------
    @Test
    void summaryFiresWhenAllRootsDropped(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();
        // All declared roots missing → all dropped.
        JavaParseSettings settings = JavaParseSettings.from(new ProjectProfile("t", project, List.of(),
                List.of(), Map.of("java-parse",
                        Map.of("externalDependencyRoots", List.of(tmp.resolve("nope").toString()))),
                List.of(), Map.of(), GEN), d -> { });

        AsmBytecodeEnricher.forRun(new EnricherContext(project, profile(project),
                ParseRunState.create(), sink::add), settings);

        Diagnostic summary = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
        assertThat(summary.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(summary.details()).containsEntry("rootsAdmitted", 0)
                .containsEntry("rootsDropped", 1).containsEntry("jarsResolved", 0);
    }

    @Test
    void noSummaryWhenFieldAbsent(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();
        JavaParseSettings settings = JavaParseSettings.from(profile(project), d -> { });

        AsmBytecodeEnricher.forRun(new EnricherContext(project, profile(project),
                ParseRunState.create(), sink::add), settings);

        assertThat(sink).extracting(Diagnostic::code)
                .doesNotContain(JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
    }

    @Test
    void summaryCountsDistinctJarsResolvedUnderDeclaredRoots(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Files.createFile(declared.resolve("dep.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        JavaParseSettings settings = JavaParseSettings.from(new ProjectProfile("t", project, List.of(),
                List.of(), Map.of("java-parse", Map.of(
                        "externalDependencyRoots", List.of(declared.toString()),
                        "dependencyJars", List.of(declared.resolve("dep.jar").toString()))),
                List.of(), Map.of(), GEN), d -> { });

        AsmBytecodeEnricher.forRun(new EnricherContext(project, profile(project),
                ParseRunState.create(), sink::add), settings);

        Diagnostic summary = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
        assertThat(summary.details()).containsEntry("rootsAdmitted", 1)
                .containsEntry("rootsDropped", 0).containsEntry("jarsResolved", 1);
    }

    // ---- FR-009 (O1): a bytecodeRoots-glob jar under a declared root is counted in jarsResolved --
    @Test
    void summaryCountsBytecodeRootsGlobJarsUnderDeclaredRoots(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Files.createFile(declared.resolve("lib.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        // The jar is admitted via a bytecodeRoots GLOB (not dependencyJars) under the declared root.
        JavaParseSettings settings = JavaParseSettings.from(new ProjectProfile("t", project, List.of(),
                List.of(), Map.of("java-parse", Map.of(
                        "externalDependencyRoots", List.of(declared.toString()),
                        "bytecodeRoots", List.of(declared + "/*.jar"))),
                List.of(), Map.of(), GEN), d -> { });

        AsmBytecodeEnricher.forRun(new EnricherContext(project, profile(project),
                ParseRunState.create(), sink::add), settings);

        Diagnostic summary = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
        assertThat(summary.details()).containsEntry("rootsAdmitted", 1)
                .containsEntry("rootsDropped", 0).containsEntry("jarsResolved", 1);
    }

    private Diagnostic single(List<Diagnostic> sink, String code) {
        List<Diagnostic> matching = sink.stream().filter(d -> code.equals(d.code())).toList();
        assertThat(matching).as("exactly one %s", code).hasSize(1);
        return matching.get(0);
    }
}
