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
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 286 (FR-001/003/004/005/006, AC-002/003/005/006/008/009/010): enricher-level coverage for
 * compiled-output root auto-detection wired into {@link AsmBytecodeEnricher#forRun(EnricherContext,
 * JavaParseSettings)} — the per-root {@code compiled_root_autodetected} INFO (U2), opt-in-wins +
 * empty-list-vs-absent (U3), the {@code external_roots_summary} not being inflated by in-tree
 * auto-detected roots (U5), {@code dependencyJars}-only not suppressing detection (U6), the jar-boundary
 * regression at the seam level (U7), and the full-determinism no-compiled-output case (D1).
 */
class CompiledRootAutodetectEnricherTest {

    private static final String GEN = "gen-1";

    private EnricherContext context(Path root, Map<String, Object> pluginSettings, Consumer<Diagnostic> sink) {
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), pluginSettings,
                List.of(), Map.of(), GEN);
        return new EnricherContext(root, profile, ParseRunState.create(), sink);
    }

    private JavaParseSettings settings(Path root, Map<String, Object> pluginSettings) {
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), pluginSettings,
                List.of(), Map.of(), GEN);
        return JavaParseSettings.from(profile, d -> { });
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
    private List<String> rootLabels(Diagnostic asmEnabled) {
        return (List<String>) asmEnabled.details().get("roots");
    }

    // ---- U2: per-root diagnostic (single + multi, incl. legacy WEB-INF) -----------------------------

    @Test
    void singleOutProductionRootEmitsExactlyOneCompiledRootAutodetectedInfo(@TempDir Path dir) throws IOException {
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA")).getParent();
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        List<Diagnostic> info = withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED);
        assertThat(info).hasSize(1);
        Diagnostic d = info.get(0);
        assertThat(d.details())
                .containsEntry("path", outProduction.toAbsolutePath().normalize().toString())
                .containsEntry("layout", "out/production")
                .containsEntry("origin", "auto-detected");
    }

    @Test
    void multiLayoutTreeEmitsExactlyOneInfoPerAdmittedRootIncludingLegacyWebInf(@TempDir Path dir)
            throws IOException {
        Path targetClasses = Files.createDirectories(dir.resolve("target/classes"));
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA")).getParent();
        Path outTest = Files.createDirectories(dir.resolve("out/test/modA")).getParent();
        Path webInf = Files.createDirectories(dir.resolve("src/main/webapp/WEB-INF/classes"));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        List<Diagnostic> info = withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED);
        assertThat(info).hasSize(4);
        Map<String, Object> layoutByPath = info.stream().collect(
                Collectors.toMap(d -> (String) d.details().get("path"), d -> d.details().get("layout")));
        assertThat(layoutByPath)
                .containsEntry(targetClasses.toAbsolutePath().normalize().toString(), "target/classes")
                .containsEntry(outProduction.toAbsolutePath().normalize().toString(), "out/production")
                .containsEntry(outTest.toAbsolutePath().normalize().toString(), "out/test")
                .containsEntry(webInf.toAbsolutePath().normalize().toString(), "WEB-INF/classes");
        assertThat(info).allSatisfy(d -> assertThat(d.details()).containsEntry("origin", "auto-detected"));
    }

    // ---- U3: opt-in wins + empty-vs-absent -----------------------------------------------------------

    @Test
    void nonEmptyDeclaredBytecodeRootsSuppressesTheDIRECTORYLaneOnly(@TempDir Path dir)
            throws IOException {
        // Feature 315 (FR-001/FR-021) RENAMED AND WIDENED this case. Its old name —
        // `...AndOnlyDeclaredRootIsUsed` — asserted a property feature 315 deliberately reverses: a
        // declared `bytecodeRoots` used to suppress the in-tree JAR lane as well, which silently cost
        // an operator every dependency jar for following ER's own documented out-of-tree remedy. The
        // old fixture only survived the change because it happened to contain no jar at all, so a jar
        // is now part of it and the jar lane is asserted explicitly. Feature 286's actual property —
        // opt-in wins for compiled-output DIRECTORY detection — is unchanged and still pinned here.
        BytecodeFixtures.Source declaredClass = new BytecodeFixtures.Source(
                "com.ex.Declared286", "package com.ex; public class Declared286 {}");
        BytecodeFixtures.Source autoClass = new BytecodeFixtures.Source(
                "com.ex.Auto286", "package com.ex; public class Auto286 {}");
        BytecodeFixtures.Source jarClass = new BytecodeFixtures.Source(
                "com.ex.Jar286", "package com.ex; public class Jar286 {}");
        Path declaredRoot = BytecodeFixtures.compile(dir.resolve("d"), dir.resolve("declared"),
                List.of(declaredClass));
        BytecodeFixtures.compile(dir.resolve("a"), dir.resolve("out/production/modA"), List.of(autoClass));
        BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/dep286.jar"), List.of(jarClass));

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse",
                Map.of("bytecodeRoots", List.of(declaredRoot.toString())));

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).isEmpty();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Declared286"))).isPresent();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Auto286"))).isEmpty();
        // Feature 315 FR-001: the jar lane is NOT suppressed by a declared bytecodeRoots.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Jar286"))).isPresent();
    }

    @Test
    void explicitEmptyBytecodeRootsListBehavesIdenticallyToAbsentField(@TempDir Path dir) throws IOException {
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA")).getParent();
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("bytecodeRoots", List.of()));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        List<Diagnostic> info = withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED);
        assertThat(info).hasSize(1);
        assertThat(info.get(0).details())
                .containsEntry("path", outProduction.toAbsolutePath().normalize().toString());
    }

    // ---- U5: external_roots_summary not inflated (co-oracle) -----------------------------------------

    @Test
    void externalRootsSummaryNotInflatedByInTreeAutoDetectedRoots(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declaredExtRoot = Files.createDirectories(tmp.resolve("ext-root"));
        Files.createFile(declaredExtRoot.resolve("dep.jar"));
        Files.createDirectories(project.resolve("out/production/modA"));

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of(
                "externalDependencyRoots", List.of(declaredExtRoot.toString()),
                "dependencyJars", List.of(declaredExtRoot.resolve("dep.jar").toString())));

        AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps));

        // Co-oracle: detection actually ran for the in-tree out/production root — otherwise this test
        // could false-green if detection silently never fired.
        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).hasSize(1);

        Diagnostic summary = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
        assertThat(summary.details()).containsEntry("rootsAdmitted", 1)
                .containsEntry("rootsDropped", 0)
                .containsEntry("jarsResolved", 1);
    }

    // ---- U6: dependencyJars-only does not suppress detection ------------------------------------------

    @Test
    void dependencyJarsAloneDoesNotSuppressCompiledOutputDetection(@TempDir Path dir) throws IOException {
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA")).getParent();
        Path jar = Files.createFile(dir.resolve("dep.jar"));

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("dependencyJars", List.of(jar.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).hasSize(1);
        Diagnostic enabled = single(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(rootLabels(enabled)).containsExactlyInAnyOrder(
                outProduction.toAbsolutePath().normalize().toString(),
                jar.toAbsolutePath().normalize().toString());
    }

    // ---- U7 (jar-boundary regression, enricher-level) --------------------------------------------------

    @Test
    void declaredDependencyJarsSuppressesUndeclaredInTreeJarWhileCompiledDirDetectionStillRuns(@TempDir Path dir)
            throws IOException {
        Path outProduction = Files.createDirectories(dir.resolve("out/production/modA")).getParent();
        Path declaredJar = Files.createFile(dir.resolve("declared.jar"));
        Path strayJar = Files.createFile(dir.resolve("stray.jar"));

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("dependencyJars", List.of(declaredJar.toString())));

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).hasSize(1);
        Diagnostic enabled = single(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        List<String> roots = rootLabels(enabled);
        assertThat(roots).containsExactlyInAnyOrder(
                outProduction.toAbsolutePath().normalize().toString(),
                declaredJar.toAbsolutePath().normalize().toString());
        assertThat(roots).doesNotContain(strayJar.toAbsolutePath().normalize().toString());
    }

    @Test
    void bothListsEmptyAutoDiscoversInTreeJarPreFeatureParity(@TempDir Path dir) throws IOException {
        Path jar = Files.createFile(dir.resolve("dep.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        Diagnostic enabled = single(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(rootLabels(enabled)).containsExactly(jar.toAbsolutePath().normalize().toString());
        // No dir was admitted -> no compiled_root_autodetected INFO for the jar-only tree.
        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).isEmpty();
    }

    // ---- D1: determinism / full byte-identity on an uncompiled tree -----------------------------------

    @Test
    void uncompiledTreeYieldsExactSingleVerbatimNoRootsSkipNoAutodetectedInfoAndUnavailable(@TempDir Path dir) {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();
        EnricherContext context = context(dir, ps, sink::add);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(dir, ps));

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(d.message()).isEqualTo("ASM bytecode enrichment skipped: no bytecode roots resolved.");
        assertThat(d.recommendedAction())
                .isEqualTo("Build the project (compile classes) or set java-parse.bytecodeRoots.");
        assertThat(d.details()).containsEntry("reason", "no-roots");
        assertThat(enricher.isAvailable(context)).isFalse();
    }
}
