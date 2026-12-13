package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 260 (T040/FR-001/A8): the additive, OPTIONAL {@code externalDependencyRoots} list on
 * {@link JavaParseSettings}. Absent ⇒ empty (indistinguishable from {@code []}); a populated list parses
 * to the exact trimmed strings; a malformed value falls back to {@code []} with the standard
 * {@code java.parse.malformed_settings} WARN (reusing the shared {@code parseStringList} contract).
 */
class ExternalDependencyRootsSettingTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile parseBlock(Map<String, Object> block) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, block), List.of(), Map.of(), "gen");
    }

    @Test
    void absentFieldIsEmptyNoDiagnostic() {
        JavaParseSettings settings = JavaParseSettings.from(parseBlock(Map.of()), diagnostics::add);
        assertThat(settings.externalDependencyRoots()).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void emptyListFieldIsEmptyNoDiagnostic() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("externalDependencyRoots", List.of())), diagnostics::add);
        assertThat(settings.externalDependencyRoots()).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void populatedListParsesToExactTrimmedStrings() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("externalDependencyRoots",
                        List.of("/home/u/.gradle/caches", "  /home/u/.m2/repository  "))),
                diagnostics::add);
        assertThat(settings.externalDependencyRoots())
                .containsExactly("/home/u/.gradle/caches", "/home/u/.m2/repository");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void malformedFieldFallsBackToEmptyWithWarn() {
        JavaParseSettings settings = JavaParseSettings.from(
                parseBlock(Map.of("externalDependencyRoots", "not-a-list")), diagnostics::add);
        assertThat(settings.externalDependencyRoots()).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(JavaParseDiagnosticCodes.MALFORMED_SETTINGS);
        assertThat(diagnostics).anySatisfy(d ->
                assertThat(d.details()).containsEntry("key", "java-parse.externalDependencyRoots"));
    }
}
