package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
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
 * Feature 241 T006 (FR-003/FR-015): ParseService success/failure contract, single-parse caching, and
 * unsupported-backend rejection.
 */
class ParseServiceTest {

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings,
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void successfulParseReturnsCompilationUnit(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Good.java");
        Files.writeString(file, "package p; class Good { void m() {} }");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(Map.of()),
                Optional.of(17), 25, "gen-1");

        ParsedUnit unit = service.parse(file);

        assertThat(unit.success()).isTrue();
        assertThat(unit.compilationUnit()).isPresent();
        assertThat(unit.problems()).isEmpty();
        assertThat(service.resolvedLevel()).isEqualTo(LanguageLevel.JAVA_17);
    }

    @Test
    void parseFailureYieldsUnsuccessfulUnitWithProblems(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Bad.java");
        Files.writeString(file, "package p; class Bad { this is not java }");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(Map.of()),
                Optional.of(17), 25, "gen-1");

        ParsedUnit unit = service.parse(file);

        assertThat(unit.success()).isFalse();
        assertThat(unit.compilationUnit()).isEmpty();
        assertThat(unit.problems()).isNotEmpty();
    }

    @Test
    void identicalFileServedFromCacheAcrossExtractorContexts(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Cached.java");
        Files.writeString(file, "package p; class Cached {}");
        // One shared run state simulating two extractors building their own ParseService for the run.
        ParseRunState runState = ParseRunState.create();
        ParseService first = ParseService.forRun(runState, profile(Map.of()), Optional.of(21), 25, "gen-1");
        ParseService second = ParseService.forRun(runState, profile(Map.of()), Optional.of(21), 25, "gen-1");

        ParsedUnit a = first.parse(file);
        ParsedUnit b = second.parse(file);

        // Identical (path, level) => the very same cached ParsedUnit instance (parsed once, SC-003).
        assertThat(b).isSameAs(a);
    }

    @Test
    void unsupportedBackendEmitsDiagnosticNamingJavaparser(@TempDir Path dir) throws IOException {
        ParseService service = ParseService.forRun(ParseRunState.create(),
                profile(Map.of("java-parse", Map.of("backend", "openrewrite"))),
                Optional.of(17), 25, "gen-1");

        assertThat(service.diagnostics())
                .anySatisfy(d -> {
                    assertThat(d.code()).isEqualTo(JavaParseDiagnosticCodes.UNSUPPORTED_BACKEND);
                    assertThat(d.details()).containsEntry("requested", "openrewrite")
                            .containsEntry("supported", "javaparser");
                });
        // Falls back to javaparser and still parses.
        Path file = dir.resolve("Ok.java");
        Files.writeString(file, "class Ok {}");
        assertThat(service.parse(file).success()).isTrue();
    }
}
