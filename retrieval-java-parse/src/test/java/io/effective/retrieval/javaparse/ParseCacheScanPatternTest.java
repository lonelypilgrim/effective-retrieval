package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 484 (TQ-006): the defect, reproduced at unit level.
 *
 * <p>Indexing is plugin-major. Each Java plugin walks every file of the project in turn, through its
 * own {@link ParseService} built on the run's shared {@link ParseRunState}. Under 347's 512-entry
 * LRU, a sequential scan over more than 512 files evicts every unit before the next pass reaches it,
 * so every pass after the first gets zero hits. With 600 files and 4 passes that is 2,400 backend
 * parses. First-fit admission keeps what it admitted, so each file is parsed exactly once.
 */
class ParseCacheScanPatternTest {

    private static final int FILES = 600;
    private static final int PASSES = 4;

    @Test
    void eachFileIsParsedOncePerRunAcrossPluginPasses(@TempDir Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < FILES; i++) {
            Path file = dir.resolve("T" + i + ".java");
            Files.writeString(file, "package p; class T" + i + " { int f" + i + "; }");
            files.add(file);
        }
        ProjectProfile profile = new ProjectProfile("test", dir, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
        ParseRunState runState = ParseRunState.create();

        long backendParses = 0;
        for (int pass = 0; pass < PASSES; pass++) {
            // One service per pass, the way each plugin calls ParseService.forRun on its own.
            ParseService plugin = ParseService.forRun(runState, profile, Optional.of(17), 25, "gen-1");
            for (Path file : files) {
                assertThat(plugin.parse(file).success()).isTrue();
            }
            backendParses += plugin.backendParseInvocations();
        }

        assertThat(FILES).as("the fixture must exceed 347's 512-entry LRU, or it proves nothing")
                .isGreaterThan(512);
        assertThat(backendParses)
                .as("each of %d files parsed once across %d plugin passes (the 347 LRU gave %d)",
                        FILES, PASSES, FILES * PASSES)
                .isEqualTo(FILES);
    }
}
