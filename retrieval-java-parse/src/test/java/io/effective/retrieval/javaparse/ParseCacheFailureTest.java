package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.Problem;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484 (FR-001, TQ-012): a parse failure is never admitted.
 *
 * <p>Every plugin that asks for a failing file gets a fresh backend parse. The failure unit is
 * deterministic for a given file and level, so what each plugin sees, and therefore every per-plugin
 * failure diagnostic, is unchanged. Before 484 a failure stayed cached while it was inside the
 * 512-entry window, which on any project above 512 files meant it was reparsed per plugin anyway.
 */
class ParseCacheFailureTest {

    private static final int FAILING_FILES = 50;
    private static final int PASSES = 3;

    @Test
    void failuresAreNeverAdmittedAndEachRequestReparses(@TempDir Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < FAILING_FILES; i++) {
            Path file = dir.resolve("Broken" + i + ".java");
            Files.writeString(file, "package p; class Broken" + i + " { void m( }");
            files.add(file);
        }
        ProjectProfile profile = new ProjectProfile("test", dir, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
        ParseRunState runState = ParseRunState.create();

        Map<Path, List<String>> firstProblems = new HashMap<>();
        long backendParses = 0;
        for (int pass = 0; pass < PASSES; pass++) {
            ParseService plugin = ParseService.forRun(runState, profile, Optional.of(17), 25, "gen-1");
            for (Path file : files) {
                ParsedUnit unit = plugin.parse(file);
                assertThat(unit.success()).as("%s must fail to parse", file.getFileName()).isFalse();
                assertThat(unit.skippedTooLarge()).isFalse();
                List<String> problems = unit.problems().stream().map(Problem::getVerboseMessage).toList();
                List<String> earlier = firstProblems.putIfAbsent(file, problems);
                if (earlier != null) {
                    assertThat(problems).as("the same failure on every pass").isEqualTo(earlier);
                }
            }
            backendParses += plugin.backendParseInvocations();
        }

        assertThat(firstProblems.values()).allSatisfy(problems -> assertThat(problems).isNotEmpty());
        assertThat(backendParses)
                .as("one backend parse per request: %d files x %d passes", FAILING_FILES, PASSES)
                .isEqualTo((long) FAILING_FILES * PASSES);
        assertThat(runState.<Map<?, ?>>get("java-parse.parse-cache"))
                .as("no failure is resident")
                .isEmpty();
    }
}
