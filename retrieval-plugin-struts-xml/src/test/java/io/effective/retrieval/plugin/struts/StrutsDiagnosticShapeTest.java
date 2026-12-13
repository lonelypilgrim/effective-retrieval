package io.effective.retrieval.plugin.struts;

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

class StrutsDiagnosticShapeTest {

    @TempDir
    Path projectRoot;

    private final StrutsActionExtractor extractor = new StrutsActionExtractor();

    @Test
    void malformedSettingsDiagnosticCarriesAllMandatoryFields() throws IOException {
        Path defaultDir = projectRoot.resolve("src/main/webapp/WEB-INF");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = profile(
                Map.of("struts-xml", Map.of("roots", List.of("../escape"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsEntry("rejectedEntry", "../escape");
    }

    @Test
    void noRootsMatchDiagnosticCarriesAllMandatoryFields() {
        ProjectProfile profile = profile(
                Map.of("struts-xml", Map.of("roots", List.of("nonexistent"))));
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.no_roots_match");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
    }

    @Test
    void fileTooLargeDiagnosticCarriesObservedSizeAndCap() throws IOException {
        Path file = projectRoot.resolve("src/main/webapp/WEB-INF/struts-config.xml");
        Files.createDirectories(file.getParent());
        byte[] data = new byte[(int) StrutsActionExtractor.MAX_FILE_SIZE_BYTES + 1024];
        java.util.Arrays.fill(data, (byte) 'x');
        Files.write(file, data);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.file_too_large");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("src/main/webapp/WEB-INF/struts-config.xml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("exceeds cap");
        assertThat(d.details()).containsEntry("cap", StrutsActionExtractor.MAX_FILE_SIZE_BYTES);
        assertThat(d.details()).containsKey("observedSize");
    }

    @Test
    void misplacedActionDiagnosticCarriesAllMandatoryFields() throws IOException {
        writeStrutsConfig("src/main/webapp/WEB-INF/struts-config.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <global-exceptions>
                        <action path="/x" type="com.example.X"/>
                    </global-exceptions>
                </struts-config>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.misplaced_action");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.recommendedAction()).contains("<action-mappings>");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsKey("elementPath");
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs({org.junit.jupiter.api.condition.OS.LINUX,
            org.junit.jupiter.api.condition.OS.MAC})
    void parseFailureDiagnosticFromIoExceptionCarriesAllMandatoryFields() throws IOException {
        Path file = projectRoot.resolve("src/main/webapp/WEB-INF/struts-config.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/x" type="com.example.X"/>
                    </action-mappings>
                </struts-config>
                """);
        Files.setPosixFilePermissions(file,
                java.util.EnumSet.noneOf(java.nio.file.attribute.PosixFilePermission.class));
        List<Diagnostic> sink = new ArrayList<>();
        try {
            extractor.extract(projectRoot, null, sink::add);

            Diagnostic d = sink.stream()
                    .filter(diag -> "struts-xml.parse_failure".equals(diag.code()))
                    .findFirst().orElseThrow();
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("struts-xml");
            assertThat(d.sourceLocation()).isEqualTo("src/main/webapp/WEB-INF/struts-config.xml");
            assertThat(d.generationId()).isEqualTo("artifacts-1");
            assertThat(d.recommendedAction()).contains("well-formed").contains("readable");
            assertThat(d.affectedArtifactIds()).isEmpty();
            assertThat(d.evidence()).isEmpty();
            assertThat(d.details()).containsEntry("path", "src/main/webapp/WEB-INF/struts-config.xml");
        } finally {
            Files.setPosixFilePermissions(file,
                    java.util.EnumSet.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
        }
    }

    @Test
    void unsupportedFormatDiagnosticCarriesAllMandatoryFields() throws IOException {
        // Action under <struts> root but not inside <package> → unsupported_format.
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <action name="x" class="com.example.X"/>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.unsupported_format");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("src/main/resources/struts.xml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).contains("Struts 1.x").contains("Struts 2.x");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsKey("line").containsKey("detail").containsKey("path");
    }

    @Test
    void struts2MissingRequiredAttrsDiagnosticCarriesObservedValues() throws IOException {
        writeStrutsConfig("src/main/resources/struts.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts>
                    <package name="default">
                        <action name="onlyName"/>
                    </package>
                </struts>
                """);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("struts-xml.struts2_action_missing_required_attrs");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("struts-xml");
        assertThat(d.sourceLocation()).isEqualTo("src/main/resources/struts.xml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).contains("`name`").contains("`class`");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsEntry("observedName", "onlyName")
                .containsEntry("observedClass", "")
                .containsKey("line");
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private void writeStrutsConfig(String relativePath, String xml) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, xml);
    }
}
