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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 315: the two boundaries FR-001 makes reachable in configurations that did not exist before.
 *
 * <ol>
 *   <li><strong>SC-013 / FR-004b</strong> — the NO-settings {@code forRun(EnricherContext)} factory.
 *       It performs no guarded discovery at all; {@code BytecodeRootResolver.resolve}'s fallback is
 *       its ONLY discovery mechanism, and roughly thirty call sites depend on that. Its resolved root
 *       list — set <em>and order</em> — must be unchanged. This is the mirror of the defect the
 *       settings path guards against, so it is deliberately driven through the no-settings factory
 *       rather than the settings one.</li>
 *   <li><strong>Feature 286 U5, in the new lane combination</strong> — {@code external_roots_summary}'s
 *       {@code jarsResolved} counts out-of-tree candidates under a DECLARED root only, and must not be
 *       inflated by an in-tree jar that FR-001 newly auto-discovers alongside a declared
 *       {@code bytecodeRoots}. That shape did not exist when 286 pinned the property.</li>
 * </ol>
 */
class InTreeJarLaneBoundaryTest {

    private static final String GEN = "gen-1";

    private static final List<BytecodeFixtures.Source> DEP =
            List.of(new BytecodeFixtures.Source("com.dep.Lib315", "package com.dep; public class Lib315 {}"));
    private static final List<BytecodeFixtures.Source> OTHER =
            List.of(new BytecodeFixtures.Source("com.ex.Other315", "package com.ex; public class Other315 {}"));

    private EnricherContext context(Path root, Map<String, Object> ps, Consumer<Diagnostic> sink) {
        ProjectProfile profile =
                new ProjectProfile("test", root, List.of(), List.of(), ps, List.of(), Map.of(), GEN);
        return new EnricherContext(root, profile, ParseRunState.create(), sink);
    }

    private JavaParseSettings settings(Path root, Map<String, Object> ps) {
        ProjectProfile profile =
                new ProjectProfile("test", root, List.of(), List.of(), ps, List.of(), Map.of(), GEN);
        return JavaParseSettings.from(profile, d -> { });
    }

    private Diagnostic single(List<Diagnostic> sink, String code) {
        List<Diagnostic> matching = sink.stream().filter(d -> code.equals(d.code())).toList();
        assertThat(matching).as("exactly one %s", code).hasSize(1);
        return matching.get(0);
    }

    private String abs(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theNoSettingsFactoryResolvesTheSameRootsInTheSameOrder(@TempDir Path dir) throws IOException {
        // The `lib/` jar is placed so it sorts AFTER the non-convention jar, so any convention re-sort
        // that leaked onto the resolver's fallback branch — the branch these factories depend on —
        // would be visible here as a reordering.
        Path classesDir = BytecodeFixtures.compile(dir.resolve("c"), dir.resolve("target/classes"), OTHER);
        Path plainJar = BytecodeFixtures.jar(dir.resolve("j1"), dir.resolve("aaa/plain.jar"), DEP);
        Path conventionJar = BytecodeFixtures.jar(dir.resolve("j2"), dir.resolve("lib/zzz.jar"), OTHER);

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context(dir, Map.of(), sink::add));

        List<String> roots = (List<String>) single(sink, JavaParseDiagnosticCodes.ASM_ENABLED)
                .details().get("roots");
        assertThat(roots).containsExactly(abs(classesDir), abs(plainJar), abs(conventionJar));
        assertThat(enricher.resolveType(new TypeQuery("com.dep.Lib315"))).isPresent();
    }

    @Test
    void theExternalRootsSummaryIsNotInflatedByANewlyAutoDiscoveredInTreeJar(@TempDir Path tmp)
            throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path externalRoot = Files.createDirectories(tmp.resolve("ext-root"));
        Path externalJar = BytecodeFixtures.jar(tmp.resolve("e"), externalRoot.resolve("ext.jar"), OTHER);
        Path declaredRoot = BytecodeFixtures.compile(project.resolve("d"), project.resolve("declared"), OTHER);
        Path inTreeJar = BytecodeFixtures.jar(project.resolve("j"), project.resolve("lib/dep.jar"), DEP);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of(
                "externalDependencyRoots", List.of(externalRoot.toString()),
                "bytecodeRoots", List.of(declaredRoot.toString(), externalJar.toString())));

        AsmBytecodeEnricher enricher =
                AsmBytecodeEnricher.forRun(context(project, ps, sink::add), settings(project, ps));

        // Co-oracle: FR-001's jar lane really did run, so this test cannot false-green by the summary
        // being uninflated for the wrong reason.
        assertThat(enricher.resolveType(new TypeQuery("com.dep.Lib315"))).isPresent();

        Diagnostic summary = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOTS_SUMMARY);
        assertThat(summary.details()).containsEntry("rootsAdmitted", 1)
                .containsEntry("rootsDropped", 0)
                // Exactly the ONE out-of-tree jar under the declared root. The in-tree jar FR-001
                // newly admits must not appear here — `jarsResolved` is out-of-tree only.
                .containsEntry("jarsResolved", 1);
        assertThat(abs(inTreeJar)).isNotEqualTo(abs(externalJar));
    }
}
