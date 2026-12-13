package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 397 contracts C9, C10, C11 and C19 — the hint on the served result.
 *
 * <p>These run through the SHARED {@link SourceContentSearchService}, not through the classifier, so
 * they test what a caller receives rather than what a predicate returns.
 */
class SourceFrontDoorHintTest {

    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    // --- C9 ------------------------------------------------------------------------------------

    @Test
    @DisplayName("C9: a firing scan carries exactly one diagnostic, and it is the hint")
    void aFiringScanCarriesExactlyOneDiagnostic() throws IOException {
        write("src/A.java", "class PatientService {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("PatientService"));

        assertThat(result.diagnostics()).hasSize(1);
        Diagnostic hint = result.diagnostics().getFirst();
        assertThat(hint.code()).isEqualTo("source.identifier_shaped_query");
        assertThat(hint.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(hint.producer()).isEqualTo(SourceDiagnosticCodes.PRODUCER);
        assertThat(result.hits()).hasSize(1);
    }

    @Test
    @DisplayName("C9: a non-firing scan carries none")
    void aNonFiringScanCarriesNoDiagnostic() throws IOException {
        write("src/A.java", "class A { String password; }");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("password"));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.hits()).hasSize(1);
    }

    // --- C10 -----------------------------------------------------------------------------------

    @Test
    @DisplayName("C10: two different firing queries produce byte-identical diagnostics")
    void theHintCarriesNoPartOfTheCallersQuery() throws IOException {
        write("src/A.java", "class PatientService { void getPatientById() {} }");

        List<Diagnostic> first =
                service.search(projectRoot, new SourceSearchRequest("PatientService")).diagnostics();
        List<Diagnostic> second =
                service.search(projectRoot, new SourceSearchRequest("getPatientById")).diagnostics();

        assertThat(first).isEqualTo(second);
        assertThat(first.getFirst().message()).doesNotContain("PatientService", "getPatientById");
        assertThat(first.getFirst().recommendedAction()).doesNotContain("PatientService", "getPatientById");
    }

    // --- C11 -----------------------------------------------------------------------------------

    @Test
    @DisplayName("C11: the hint serializes to a constant 500 bytes, 501 on a page that had none")
    void theHintCostsAConstantNumberOfBytes() throws Exception {
        write("src/A.java", "class PatientService {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("PatientService"));
        Diagnostic hint = result.diagnostics().getFirst();

        Map<String, Object> served = new LinkedHashMap<>();
        served.put("code", hint.code());
        served.put("severity", hint.severity().name());
        served.put("message", hint.message());
        served.put("recommendedAction", hint.recommendedAction());
        served.put("producer", hint.producer());
        String wrapped = "\"diagnostics\":[" + new ObjectMapper().writeValueAsString(served) + "]";

        assertThat(wrapped.getBytes(StandardCharsets.UTF_8)).hasSize(500);
        assertThat(wrapped.length()).as("ASCII only, so bytes == characters").isEqualTo(500);
        // The number that matters to a caller is the delta on a SERVED page, and it is one byte
        // more -- Rule 1 strips an empty diagnostics array, so the key is absent before the hint and
        // present after it, and the separating comma is that byte. That 501 is pinned end to end in
        // SourceFrontDoorDeliveryBoundaryTest, where a served payload actually exists; asserting a
        // literal against a literal here would be a constant-true check (TQ-004).
    }

    // --- C19 -----------------------------------------------------------------------------------

    @Test
    @DisplayName("C19: the blank exit cannot carry the hint")
    void theBlankQueryExitCarriesOnlyItsOwnDiagnostic() throws IOException {
        write("src/A.java", "class PatientService {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("   "));

        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.diagnostics().getFirst().code()).isEqualTo(SourceDiagnosticCodes.EMPTY_QUERY);
    }

    @Test
    @DisplayName("C19: the narrowed-and-empty exit cannot carry the hint")
    void theNarrowedAndEmptyExitCarriesOnlyItsOwnDiagnostic() throws IOException {
        write("src/A.java", "class PatientService {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest(
                "PatientService", 50, 65536, 2, 200, "no/such/prefix/", null, null));

        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.diagnostics().getFirst().code())
                .isIn(SourceDiagnosticCodes.SCOPE_EMPTY, SourceDiagnosticCodes.EXCLUDED_BY_RULE);
    }

    @Test
    @DisplayName("C19: there is no third source.* emission site to grow into")
    void theServiceHasExactlyTwoDiagnosticExits() throws IOException {
        Path source = repoRoot().resolve("retrieval-core-runtime/src/main/java/io/effective/"
                + "retrieval/core/runtime/source/SourceContentSearchService.java");
        long emptyReturns = Files.readAllLines(source).stream()
                .filter(line -> line.contains("return empty("))
                .count();

        // The exclusivity in FR-011 is a property of the CODE, not of the two cases above: a third
        // exit added later would carry a diagnostic beside the hint and no behavioural test would
        // notice. This is the guard that does.
        assertThat(emptyReturns).isEqualTo(2);
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("index.sh"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("no .specify ancestor; cannot resolve the repo root");
        }
        return dir;
    }
}
