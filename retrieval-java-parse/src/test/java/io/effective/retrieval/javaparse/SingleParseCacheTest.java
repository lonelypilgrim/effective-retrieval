package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 T026 (FR-003/SC-003): a {@code .java} file consumed by two extractors that share the
 * per-run {@link ParseRunState} is parsed exactly once — the second consumer is served the very same
 * cached {@link ParsedUnit} instance (a fresh parse would yield a distinct object).
 */
class SingleParseCacheTest {

    private static ProjectProfile profile() {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void fileConsumedByTwoExtractorsIsParsedOnce(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Once.java");
        Files.writeString(file, "package p; class Once { void a() {} void b() {} }");

        // One shared run state, two ParseService instances (modeling two extractors in one run).
        ParseRunState shared = ParseRunState.create();
        ParseService extractorA = ParseService.forRun(shared, profile(), Optional.of(17), 25, "gen-1");
        ParseService extractorB = ParseService.forRun(shared, profile(), Optional.of(17), 25, "gen-1");

        ParsedUnit fromA = extractorA.parse(file);
        ParsedUnit fromB = extractorB.parse(file);

        assertThat(fromA.success()).isTrue();
        assertThat(fromB).isSameAs(fromA); // exactly one parse — same cached instance reused.
    }

    @Test
    void distinctRunStatesDoNotShareTheCache(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Two.java");
        Files.writeString(file, "package p; class Two {}");

        ParsedUnit run1 = ParseService.forRun(ParseRunState.create(), profile(), Optional.of(17), 25, "g")
                .parse(file);
        ParsedUnit run2 = ParseService.forRun(ParseRunState.create(), profile(), Optional.of(17), 25, "g")
                .parse(file);

        // Different runs => different caches => distinct ParsedUnit instances (re-parsed per run).
        assertThat(run2).isNotSameAs(run1);
        assertThat(run1.success()).isTrue();
        assertThat(run2.success()).isTrue();
    }
}
