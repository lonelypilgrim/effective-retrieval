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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 286 (N1, AC-006, FR-003): the seam-level negative control. The real in-tree {@code Files.walk}
 * can never surface a lexically out-of-tree candidate (it never leaves {@code projectRoot}), so this test
 * injects one via the package-private {@link AsmBytecodeEnricher.RootDiscoverer} seam (mirroring feature
 * 260's {@code GlobExpander}/{@code realExpandForTest} pattern) to prove the auto-detect lane routes EVERY
 * discovered candidate through {@code guard.admit(...)} BEFORE opening it — not merely that the guard
 * denies in isolation ({@link ExternalRootGuardDenyTest}).
 */
class CompiledRootAutodetectNegativeControlTest {

    private List<Diagnostic> withCode(List<Diagnostic> sink, String code) {
        return sink.stream().filter(d -> code.equals(d.code())).toList();
    }

    @Test
    void outOfTreeAutoDetectCandidateIsDeniedNeverOpenedAndEmitsNoAutodetectedInfo(@TempDir Path tmp)
            throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path outsideRoot = Files.createDirectories(tmp.resolve("outside").resolve("out").resolve("production"));
        // A REAL compiled class at the injected out-of-tree candidate: if the enricher ever opened it, its
        // FQN would resolve. It must not.
        BytecodeFixtures.Source strayClass = new BytecodeFixtures.Source(
                "com.ex.StrayOutside286", "package com.ex; public class StrayOutside286 {}");
        BytecodeFixtures.compile(tmp.resolve("stray-src"), outsideRoot, List.of(strayClass));

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of(); // no bytecodeRoots, no externalDependencyRoots declared
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), ps,
                List.of(), Map.of(), "gen-1");
        EnricherContext context = new EnricherContext(project, profile, ParseRunState.create(), sink::add);
        JavaParseSettings settings = JavaParseSettings.from(profile, d -> { });

        BytecodeRootResolver resolver = new BytecodeRootResolver();
        AsmBytecodeEnricher.RootDiscoverer injected = ignoredProjectRoot ->
                List.of(new BytecodeRootResolver.Root(outsideRoot, BytecodeRootResolver.RootKind.COMPILED_DIR,
                        "out/production"));

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings, resolver, injected);

        // Never opened: the stray class's FQN does not resolve.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.StrayOutside286"))).isEmpty();
        assertThat(enricher.isAvailable(context)).isFalse();
        // The guard denied it (before open) and no per-root INFO was emitted for it.
        List<Diagnostic> denials = withCode(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
        assertThat(denials).hasSize(1);
        assertThat(denials.get(0).details()).containsEntry("path", outsideRoot.toAbsolutePath().normalize().toString());
        assertThat(withCode(sink, JavaParseDiagnosticCodes.COMPILED_ROOT_AUTODETECTED)).isEmpty();
        // With the only candidate denied, the run honestly self-skips (no-roots).
        assertThat(withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED))
                .anySatisfy(d -> assertThat(d.details()).containsEntry("reason", "no-roots"));
    }
}
