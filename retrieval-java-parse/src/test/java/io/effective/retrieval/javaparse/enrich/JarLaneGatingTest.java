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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 315 US1 (FR-001/002/003/004a/004b/006): each declared list suppresses auto-discovery for its
 * OWN lane and no other.
 *
 * <p>Before this feature the whole auto-discovery block was gated on {@code declaredRootStrings
 * .isEmpty()}, so declaring {@code bytecodeRoots} — ER's own documented remedy for an out-of-tree
 * build — silently cost the operator every in-tree dependency jar. That is the only defect here that
 * changes which edges exist.
 *
 * <p>Also pinned: the {@code BytecodeRootResolver.resolve} fallback, which runs an UNGUARDED
 * {@code discoverRoots} walk whenever both merged lists arrive empty and silently substitutes a
 * classpath the operator never declared. Three configurations reach it today; all three are closed.
 */
class JarLaneGatingTest {

    private static final String GEN = "gen-1";

    private static final List<BytecodeFixtures.Source> DEP =
            List.of(new BytecodeFixtures.Source("com.dep.Lib315", "package com.dep; public class Lib315 {}"));
    private static final List<BytecodeFixtures.Source> DECLARED =
            List.of(new BytecodeFixtures.Source("com.ex.Declared315",
                    "package com.ex; public class Declared315 {}"));
    private static final List<BytecodeFixtures.Source> AUTO =
            List.of(new BytecodeFixtures.Source("com.ex.Auto315", "package com.ex; public class Auto315 {}"));

    private EnricherContext context(Path root, Map<String, Object> pluginSettings, Consumer<Diagnostic> sink) {
        return new EnricherContext(root, profile(root, pluginSettings), ParseRunState.create(), sink);
    }

    private ProjectProfile profile(Path root, Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", root, List.of(), List.of(), pluginSettings, List.of(), Map.of(), GEN);
    }

    private JavaParseSettings settings(Path root, Map<String, Object> pluginSettings) {
        return JavaParseSettings.from(profile(root, pluginSettings), d -> { });
    }

    private List<Diagnostic> withCode(List<Diagnostic> sink, String code) {
        return sink.stream().filter(d -> code.equals(d.code())).toList();
    }

    private Diagnostic single(List<Diagnostic> sink, String code) {
        List<Diagnostic> matching = withCode(sink, code);
        assertThat(matching).as("exactly one %s", code).hasSize(1);
        return matching.get(0);
    }

    @SuppressWarnings("unchecked")
    private List<String> rootLabels(List<Diagnostic> sink) {
        return (List<String>) single(sink, JavaParseDiagnosticCodes.ASM_ENABLED).details().get("roots");
    }

    private String abs(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    // ---- The four-combination matrix (SC-002) --------------------------------------------------
    // One row is RED (bytecodeRoots-declared keeps the jar); the other three are GUARDs pinning that
    // this feature moved nothing else.

    @Test
    void neitherDeclaredDiscoversBothLanes(@TempDir Path dir) throws IOException {
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);
        Path auto = BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("out/production/modA"), AUTO)
                .getParent();

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(rootLabels(sink)).containsExactlyInAnyOrder(abs(auto), abs(jar));
        assertThat(enricher.resolveType(new TypeQuery("com.dep.Lib315"))).isPresent();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Auto315"))).isPresent();
    }

    @Test
    void declaredBytecodeRootsSuppressesTheDirectoryLaneOnlyAndKeepsInTreeJars(@TempDir Path dir)
            throws IOException {
        // THE central assertion of US1. Before feature 315 the in-tree jar was silently dropped here.
        Path declared = BytecodeFixtures.compile(dir.resolve("d"), dir.resolve("declared"), DECLARED);
        BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("out/production/modA"), AUTO);
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("bytecodeRoots", List.of(declared.toString())));

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(rootLabels(sink)).containsExactlyInAnyOrder(abs(declared), abs(jar));
        assertThat(enricher.resolveType(new TypeQuery("com.dep.Lib315"))).isPresent();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Declared315"))).isPresent();
        // Directory auto-detection stays suppressed — opt-in wins, unchanged from feature 286.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Auto315"))).isEmpty();
        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).isEmpty();
    }

    @Test
    void declaredDependencyJarsSuppressesTheJarLaneOnly(@TempDir Path dir) throws IOException {
        // Feature 286's U7 boundary, preserved byte-for-byte: a declared dependencyJars must never
        // have undeclared in-tree jars re-admitted alongside it.
        Path declaredJar = BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("declared.jar"), DEP);
        Path strayJar = BytecodeFixtures.jar(dir.resolve("j2"), dir.resolve("lib/stray.jar"), AUTO);
        Path auto = BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("out/production/modA"), DECLARED)
                .getParent();

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps =
                Map.of("java-parse", Map.of("dependencyJars", List.of(declaredJar.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(rootLabels(sink)).containsExactlyInAnyOrder(abs(auto), abs(declaredJar));
        assertThat(rootLabels(sink)).doesNotContain(abs(strayJar));
    }

    @Test
    void bothDeclaredSuppressesBothLanes(@TempDir Path dir) throws IOException {
        Path declared = BytecodeFixtures.compile(dir.resolve("d"), dir.resolve("declared"), DECLARED);
        Path declaredJar = BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("declared.jar"), DEP);
        BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("out/production/modA"), AUTO);
        Path strayJar = BytecodeFixtures.jar(dir.resolve("j2"), dir.resolve("lib/stray.jar"), AUTO);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of(
                "bytecodeRoots", List.of(declared.toString()),
                "dependencyJars", List.of(declaredJar.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(rootLabels(sink)).containsExactlyInAnyOrder(abs(declared), abs(declaredJar));
        assertThat(rootLabels(sink)).doesNotContain(abs(strayJar));
    }

    // ---- FR-006 / FR-004a: the three configurations that reach the unguarded resolve fallback ----

    @Test
    void declaredBytecodeRootsAllDeniedStillSuppressesTheDirectoryLane(@TempDir Path tmp) throws IOException {
        // The fixture MUST carry an auto-detectable compiled-output directory. Without it this test
        // false-greens: the fallback returns the same jar set before and after the change, leaving
        // root set, order and the denial WARN byte-identical. The DIRECTORY is the only observable
        // that separates the two builds here.
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path outside = BytecodeFixtures.compile(tmp.resolve("o"), tmp.resolve("outside/classes"), DECLARED);
        Path autoDir = BytecodeFixtures.compile(project.resolve("a"),
                project.resolve("target/classes"), AUTO);
        Path jar = BytecodeFixtures.jar(project.resolve("j"), project.resolve("lib/dep.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("bytecodeRoots", List.of(outside.toString())));

        AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps));

        assertThat(rootLabels(sink)).containsExactly(abs(jar));
        assertThat(rootLabels(sink)).doesNotContain(abs(autoDir));
        assertThat(withCode(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED)).hasSize(1);
    }

    @Test
    void declaredDependencyJarsAllDeniedResolvesExactlyNoRoots(@TempDir Path tmp) throws IOException {
        // The mirror case, and a pre-existing defect this feature closes: today the fallback
        // re-admits EVERY undeclared in-tree jar, silently falsifying feature 286's U7 boundary.
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path outsideJar = BytecodeFixtures.jar(tmp.resolve("o"), tmp.resolve("outside/dep.jar"), DEP);
        BytecodeFixtures.jar(project.resolve("j"), project.resolve("lib/stray.jar"), AUTO);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps =
                Map.of("java-parse", Map.of("dependencyJars", List.of(outsideJar.toString())));

        AsmBytecodeEnricher enricher =
                AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).isEmpty();
        Diagnostic skipped = single(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped.details()).containsEntry("reason", "no-roots");
        assertThat(skipped.message()).isEqualTo("ASM bytecode enrichment skipped: no bytecode roots resolved.");
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Auto315"))).isEmpty();
    }

    @Test
    void neitherDeclaredWithEveryCandidateDeniedDoesNotResurrectTheRealWalk(@TempDir Path tmp)
            throws IOException {
        // The fixture MUST contain real in-tree bytecode that the injected discoverer does NOT
        // report. Otherwise `resolve`'s fallback calls the real discoverRoots on an empty tree, finds
        // nothing, and "exactly empty" passes before the production change. Note what actually gets
        // resurrected: the real IN-TREE set, not the denied out-of-tree one — the guard admits every
        // in-tree path lexically, so a denied in-tree candidate is unreachable by construction.
        Path project = Files.createDirectories(tmp.resolve("project"));
        BytecodeFixtures.compile(project.resolve("a"), project.resolve("target/classes"), AUTO);
        BytecodeFixtures.jar(project.resolve("j"), project.resolve("lib/dep.jar"), DEP);
        Path outsideJar = BytecodeFixtures.jar(tmp.resolve("o"), tmp.resolve("outside/ext.jar"), DECLARED);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        BytecodeRootResolver resolver = new BytecodeRootResolver();

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context(project, ps, sink::add),
                settings(project, ps), resolver,
                root -> List.of(new BytecodeRootResolver.Root(outsideJar, BytecodeRootResolver.RootKind.JAR)));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).isEmpty();
        assertThat(single(sink, JavaParseDiagnosticCodes.ASM_SKIPPED).details())
                .containsEntry("reason", "no-roots");
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Auto315"))).isEmpty();
        assertThat(enricher.resolveType(new TypeQuery("com.dep.Lib315"))).isEmpty();
    }

    // ---- The walk runs at most once (FR-025's cost, and the double-walk regression) --------------

    @Test
    void theDiscoveryWalkRunsExactlyOnceWhenEitherLaneIsOpenAndNeverWhenBothAreClosed(@TempDir Path dir)
            throws IOException {
        Path declared = BytecodeFixtures.compile(dir.resolve("d"), dir.resolve("declared"), DECLARED);
        Path declaredJar = BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("declared.jar"), DEP);

        // RED today: with bytecodeRoots declared the whole block is skipped, so discover runs ZERO
        // times and the jar lane never opens.
        assertThat(walkCount(dir, Map.of("java-parse",
                Map.of("bytecodeRoots", List.of(declared.toString()))))).isEqualTo(1);

        // GUARD: the configuration where the naive two-sibling-`if` double-walk regression lives.
        assertThat(walkCount(dir, Map.of())).isEqualTo(1);

        // GUARD: the false branch of the hoisted gate — the one configuration in which the added
        // walk cost must stay at zero.
        assertThat(walkCount(dir, Map.of("java-parse", Map.of(
                "bytecodeRoots", List.of(declared.toString()),
                "dependencyJars", List.of(declaredJar.toString()))))).isEqualTo(0);
    }

    private int walkCount(Path dir, Map<String, Object> ps) {
        AtomicInteger calls = new AtomicInteger();
        BytecodeRootResolver resolver = new BytecodeRootResolver();
        AsmBytecodeEnricher.forRun(context(dir, ps, d -> { }), settings(dir, ps), resolver, root -> {
            calls.incrementAndGet();
            return resolver.discoverRoots(root);
        });
        return calls.get();
    }

    // ---- Cardinality: the verbatim no-roots INFO stays single across two forRun calls -------------

    @Test
    void noRootsInfoIsEmittedExactlyOnceAcrossTwoForRunCallsSharingOneRunState(@TempDir Path dir) {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        EnricherContext shared = context(dir, ps, sink::add);

        AsmBytecodeEnricher.forRun(shared, settings(dir, ps));
        AsmBytecodeEnricher.forRun(shared, settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED)).hasSize(1);
    }

    @Test
    void aDeclaredGlobThatResolvesToNothingIsReportedAsMisconfiguredNotAsAnEmptyProject(@TempDir Path dir)
            throws IOException {
        // FR-006 honesty. This shape reaches the no-roots skip WITHOUT any guard denial: a glob whose
        // parent directory does not exist expands to nothing and emits nothing. Before feature 315 it
        // silently fell through to auto-discovery and produced a working classpath, so suppressing the
        // fallback is a deliberate behaviour change — and reporting it with the unqualified hint "set
        // java-parse.bytecodeRoots" to an operator who DID set it would be the same absent-vs-
        // misconfigured conflation US2 exists to close, one lane over.
        BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("target/classes"), AUTO);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse",
                Map.of("bytecodeRoots", List.of("build/classes/java/*")));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        Diagnostic skipped = single(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped.details())
                .containsEntry("reason", "no-roots")
                .containsEntry("declaredButUnresolved", true)
                .containsEntry("declaredEntries", 1);
        assertThat(skipped.recommendedAction())
                .contains("resolved to nothing")
                .doesNotContain("Build the project");
        // The message itself stays verbatim — FR-005 requires that; only the details and the hint move.
        assertThat(skipped.message())
                .isEqualTo("ASM bytecode enrichment skipped: no bytecode roots resolved.");
    }

    @Test
    void anEmptyProjectStillReportsTheUnqualifiedNoRootsSkip(@TempDir Path dir) {
        // The other side of FR-006: nothing declared, nothing found. `declaredButUnresolved` must be
        // false, so an agent can tell "no bytecode here" from "your configuration resolved to nothing".
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        Diagnostic skipped = single(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped.details())
                .containsEntry("reason", "no-roots")
                .containsEntry("declaredButUnresolved", false)
                .containsEntry("declaredEntries", 0);
        assertThat(skipped.recommendedAction())
                .isEqualTo("Build the project (compile classes) or set java-parse.bytecodeRoots.");
    }

    @Test
    void theJarCountIsReportedBeforeTheRootCapNotAfterIt(@TempDir Path dir) throws IOException {
        // FR-008 says `count` is pre-cap and the message says "admitted", not "indexed". Until now that
        // was asserted only through message wording; this pins the number against a shrunk cap.
        for (int i = 0; i < 3; i++) {
            BytecodeFixtures.jar(dir.resolve("j" + i), dir.resolve("lib/dep" + i + ".jar"), DEP);
        }
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps),
                new BytecodeRootResolver(2), new BytecodeRootResolver()::discoverRoots);

        assertThat(single(sink, JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED).details())
                .containsEntry("count", 3);
        assertThat(single(sink, JavaParseDiagnosticCodes.ASM_ENABLED).details())
                .containsEntry("rootCount", 2);
        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED)).hasSize(1);
    }

    @Test
    void everyDiscoveredJarDeniedEmitsNoSummaryWhileTheDirectoryLaneStillReports(@TempDir Path tmp)
            throws IOException {
        // The zero-admitted-WITH-denials cell: neither the all-admitted case nor the no-jars-at-all
        // case covers it, so nothing pinned that the summary stays absent rather than reporting zero.
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path autoDir = BytecodeFixtures.compile(project.resolve("a"), project.resolve("target/classes"), AUTO);
        Path outsideJar = BytecodeFixtures.jar(tmp.resolve("o"), tmp.resolve("outside/ext.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        BytecodeRootResolver resolver = new BytecodeRootResolver();

        AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps), resolver,
                root -> List.of(
                        new BytecodeRootResolver.Root(autoDir, BytecodeRootResolver.RootKind.COMPILED_DIR,
                                "target/classes"),
                        new BytecodeRootResolver.Root(outsideJar, BytecodeRootResolver.RootKind.JAR)));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.DEPENDENCY_JARS_AUTODETECTED)).isEmpty();
        assertThat(rootLabels(sink)).containsExactly(abs(autoDir));
        assertThat(withCode(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED)).hasSize(1);
    }
}
