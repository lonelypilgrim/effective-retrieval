package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 315 (SC-010, FR-005/FR-005a): pin the two pre-existing observables that carry resolved root
 * ORDER, in the neither-declared configuration.
 *
 * <p>FR-005 says no pre-existing diagnostic code, severity, message or detail may change; FR-005a
 * names the closed list of exactly two that a future convention re-sort could move — and they are
 * asserted nowhere else in the shipping scope, because the only other {@code chosen}/{@code source}
 * assertions live in the measurement-gated Phase 3 that is predicted never to run.
 *
 * <p>The collision fixture is deliberately a <strong>compiled-dir vs jar</strong> pair. {@code dedupe}
 * sorts on {@code kind.ordinal()} first, so this assertion is immune to a within-{@code JAR} re-sort
 * and cannot be invalidated by the conditional Phase 3 — it pins FR-005 without being hostage to
 * FR-012.
 */
class Fr005aObservablesTest {

    private static final String GEN = "gen-1";

    /** The same FQN, compiled twice — one copy into a compiled-output dir, one into a jar. */
    private static final List<BytecodeFixtures.Source> SHARED =
            List.of(new BytecodeFixtures.Source("com.ex.Shared315",
                    "package com.ex; public class Shared315 {}"));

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

    @Test
    @SuppressWarnings("unchecked")
    void theOrderedRootsListAndTheCollisionChosenAndSourceAreExact(@TempDir Path dir) throws IOException {
        Path classesDir = BytecodeFixtures.compile(dir.resolve("c"), dir.resolve("target/classes"), SHARED);
        Path jar = BytecodeFixtures.jar(dir.resolve("j"), dir.resolve("lib/shared.jar"), SHARED);

        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of();

        AsmBytecodeEnricher.forRun(context(dir, ps, sink::add), settings(dir, ps));

        // FR-005a observable 1: the ORDERED roots list. Compiled-dir precedes jar by RootKind.
        List<String> roots = (List<String>) single(sink, JavaParseDiagnosticCodes.ASM_ENABLED)
                .details().get("roots");
        assertThat(roots).containsExactly(
                classesDir.toAbsolutePath().normalize().toString(),
                jar.toAbsolutePath().normalize().toString());

        // FR-005a observable 2: the collision diagnostic's `chosen` detail and its `source` field.
        // `chosen` is the first-seen (resolved-order-first) root's bytecode path; `source` is the
        // LOSER's. A reorder swaps both, which is exactly why they are enumerated in FR-005a.
        Diagnostic collision = single(sink, JavaParseDiagnosticCodes.ASM_ROOT_COLLISION);
        assertThat(collision.details()).containsEntry("fqn", "com.ex.Shared315")
                .containsEntry("precedence", "compiled-dir>exploded-archive>jar");
        assertThat((String) collision.details().get("chosen"))
                .startsWith(classesDir.toAbsolutePath().normalize().toString());
        assertThat(collision.sourceLocation())
                .startsWith(jar.toAbsolutePath().normalize().toString());
    }
}
