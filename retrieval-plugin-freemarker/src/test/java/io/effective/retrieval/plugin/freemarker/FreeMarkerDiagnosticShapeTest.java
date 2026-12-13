package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeMarkerDiagnosticShapeTest {

    @TempDir
    Path projectRoot;

    private final FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();

    @Test
    void noRootsMatchDiagnosticCarriesAllSixMandatoryFields() {
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("missing-dir"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.no_roots_match");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("freemarker");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).isNotBlank().contains("existing directory");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsKey("configuredRoots");
    }

    @Test
    void malformedSettingsDiagnosticCarriesAllSixMandatoryFields() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/x.ftl", "${y}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("/etc"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("freemarker");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).contains("project-root-relative");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsEntry("rejectedEntry", "/etc");
    }

    @Test
    void emptyTemplateDiagnosticCarriesPathAndSensibleFields() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/empty.ftl", "no tokens at all");
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.empty_template");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("freemarker");
        assertThat(d.sourceLocation()).isEqualTo("webapp/WEB-INF/templates/empty.ftl");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("Skipped FreeMarker template");
        assertThat(d.recommendedAction()).isNotBlank();
        assertThat(d.details()).containsEntry("path", "webapp/WEB-INF/templates/empty.ftl");
    }

    @Test
    void fileTooLargeDiagnosticCarriesObservedSizeAndCap() throws IOException {
        Path p = projectRoot.resolve("webapp/WEB-INF/templates/huge.ftl");
        Files.createDirectories(p.getParent());
        byte[] data = new byte[(int) FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES + 1024];
        java.util.Arrays.fill(data, (byte) 'x');
        Files.write(p, data);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.file_too_large");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("freemarker");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.details()).containsEntry("cap", FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES);
        assertThat(d.details()).containsKey("observedSize");
        assertThat((Long) d.details().get("observedSize"))
                .isGreaterThan(FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES);
    }

    @Test
    void traversalRejectsWholeRootsListAndReportsOffender() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/default.ftl", "${y}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of("roots", List.of("safe", "../escape"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("freemarker.malformed_settings");
        assertThat(d.message()).contains("../escape");
        // safe was not the offender; should not be named in this diagnostic.
        assertThat(d.message()).doesNotContain("/safe ");
    }

    @Test
    void emptyTemplateDiagnosticUsesInfoSeverityNotWarn() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/empty.ftl", "plain");
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void parseFailureDiagnosticCarriesAllSixMandatoryFields() throws IOException {
        // REVIEW-5 C1 + C2: trigger IOException via malformed UTF-8 bytes
        // (Files.readString uses strict UTF-8 by default and throws
        // MalformedInputException, which is an IOException).
        Path goodFile = projectRoot.resolve("webapp/WEB-INF/templates/good.ftl");
        Files.createDirectories(goodFile.getParent());
        Files.writeString(goodFile, "${ok}");

        Path badFile = projectRoot.resolve("webapp/WEB-INF/templates/bad.ftl");
        // 0xFF 0xFE are invalid as standalone UTF-8.
        Files.write(badFile, new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xFF});
        List<Diagnostic> sink = new ArrayList<>();

        List<io.effective.retrieval.core.api.model.Artifact> artifacts =
                extractor.extract(projectRoot, null, sink::add);

        // Resilience (US4 AC1): good.ftl still produces an artifact despite
        // bad.ftl's IOException.
        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).id()).isEqualTo("ftl.template:webapp/WEB-INF/templates/good.ftl");

        // Find the parse_failure diagnostic among emitted ones.
        Diagnostic parseFailure = sink.stream()
                .filter(d -> "freemarker.parse_failure".equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(parseFailure.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(parseFailure.producer()).isEqualTo("freemarker");
        assertThat(parseFailure.sourceLocation()).isEqualTo("webapp/WEB-INF/templates/bad.ftl");
        assertThat(parseFailure.generationId()).isEqualTo("artifacts-1");
        assertThat(parseFailure.recommendedAction()).contains("readable");
        assertThat(parseFailure.message()).contains("Failed to read");
        assertThat(parseFailure.affectedArtifactIds()).isEmpty();
        assertThat(parseFailure.evidence()).isEmpty();
        assertThat(parseFailure.details()).containsEntry("path", "webapp/WEB-INF/templates/bad.ftl");
    }

    @Test
    void multipleMalformedKeysEmitMultipleDiagnostics() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/x.ftl", "${y}");
        ProjectProfile profile = profile(
                Map.of("freemarker", Map.of(
                        "roots", List.of("/abs"),
                        "extensions", "single-string")));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        // One for malformed roots + one for malformed extensions.
        assertThat(sink).hasSize(2);
        assertThat(sink).extracting(Diagnostic::code)
                .containsExactlyInAnyOrder("freemarker.malformed_settings", "freemarker.malformed_settings");
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private void writeTemplate(String relativePath, String content) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }
}
