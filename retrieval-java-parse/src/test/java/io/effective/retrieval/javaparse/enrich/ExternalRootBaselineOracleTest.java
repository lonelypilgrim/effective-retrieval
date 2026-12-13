package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T002 (260) — BASELINE ORACLE (gated prerequisite). Pins TODAY's behavior for a MISSING in-tree
 * relative {@code dependencyJars} entry, BEFORE {@link ExternalRootGuard} is wired into either lane.
 *
 * <p>The FR-005 fast-path rule ("admit missing in-tree → downstream no-op") depends on this assumption.
 * The characterization here records the actual current downstream outcome so T044b can prove byte-parity
 * AFTER the guard lands. The key invariant for the feature: a missing in-tree relative jar must NOT cause
 * an index FAILURE / exception, and must NOT be denied/blocked by any new gate (there is no gate today).
 */
class ExternalRootBaselineOracleTest {

    private ProjectProfile profile(Map<String, Object> pluginSettings, Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen-1");
    }

    private EnricherContext enricherContext(Path projectRoot, List<Diagnostic> sink) {
        return new EnricherContext(projectRoot, profile(Map.of(), projectRoot),
                ParseRunState.create(), sink::add);
    }

    @Test
    void missingInTreeRelativeDependencyJarIsADownstreamNoOpAndNeverThrows(@TempDir Path dir) {
        // A relative in-tree dependencyJars entry pointing at a jar that does NOT exist on disk.
        JavaParseSettings settings = JavaParseSettings.from(profile(Map.of("java-parse",
                Map.of("dependencyJars", List.of("lib/absent.jar"))), dir), d -> { });

        List<Diagnostic> out = new ArrayList<>();
        // Must not throw: building the enricher tolerates the missing jar.
        AsmBytecodeEnricher.forRun(enricherContext(dir, out), settings);

        // Characterization: the missing in-tree jar does not abort the run; the index simply self-skips
        // (no roots usable). The pre-feature behavior surfaces the standard no-roots / corrupt-bytecode
        // resilience path — NEVER a hard failure, NEVER an EXTERNAL_ROOT_DENIED (no gate exists today).
        assertThat(out).extracting(Diagnostic::code)
                .doesNotContain("java-parse.external_root_denied");
        // The downstream resilience path fires (the jar is missing): asm.skipped is the no-op signal.
        assertThat(out).extracting(Diagnostic::code)
                .contains(JavaParseDiagnosticCodes.ASM_SKIPPED);
    }

    @Test
    void resolvePathsKeepsAMissingInTreeRelativeEntryVerbatim(@TempDir Path dir) {
        // The path-string layer keeps a literal (non-glob) missing in-tree entry as projectRoot-resolved,
        // exactly as today (AsmBytecodeRootGlobTest#literalPathIsKeptUnchangedEvenWhenItDoesNotExist).
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(dir, List.of("lib/absent.jar"));
        assertThat(resolved).containsExactly(dir.resolve("lib/absent.jar"));
    }
}
