package io.effective.retrieval.plugin.security;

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

class SpringSecurityDiagnosticShapeTest {

    @TempDir
    Path projectRoot;

    private final SpringSecurityRuleExtractor extractor = new SpringSecurityRuleExtractor();

    @Test
    void malformedSettingsDiagnosticCarriesAllSixMandatoryFields() throws IOException {
        // REVIEW-4+5 C1: cover spring-security.malformed_settings via
        // path-traversal entry rejected by PluginRootResolver.
        Path defaultDir = projectRoot.resolve("src/main/resources");
        Files.createDirectories(defaultDir);
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of("spring-security", Map.of("roots", List.of("../escape"))),
                List.of(), Map.of(), null);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, profile, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("spring-security.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("spring-security");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction()).contains("project-root-relative");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsEntry("rejectedEntry", "../escape");
    }

    @Test
    void fileTooLargeDiagnosticCarriesObservedSizeAndCap() throws IOException {
        // REVIEW-4+5 C2: cover spring-security.file_too_large via 11 MB fixture.
        Path file = projectRoot.resolve("src/main/resources/applicationContext-security.xml");
        Files.createDirectories(file.getParent());
        byte[] data = new byte[(int) SpringSecurityRuleExtractor.MAX_FILE_SIZE_BYTES + 1024];
        java.util.Arrays.fill(data, (byte) 'x');
        Files.write(file, data);
        List<Diagnostic> sink = new ArrayList<>();

        extractor.extract(projectRoot, null, sink::add);

        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("spring-security.file_too_large");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("spring-security");
        assertThat(d.sourceLocation()).isEqualTo("src/main/resources/applicationContext-security.xml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("exceeds cap");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        assertThat(d.details()).containsEntry("cap", SpringSecurityRuleExtractor.MAX_FILE_SIZE_BYTES);
        assertThat(d.details()).containsKey("observedSize");
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs({org.junit.jupiter.api.condition.OS.LINUX,
            org.junit.jupiter.api.condition.OS.MAC})
    void parseFailureDiagnosticFromIoExceptionCarriesAllSixMandatoryFields() throws IOException {
        // REVIEW-4+5 C3: cover the IOException catch branch in extractFromRoot
        // by making a file unreadable via POSIX permissions. Linux/Mac only;
        // Windows uses ACLs and would need a separate approach.
        Path file = projectRoot.resolve("src/main/resources/applicationContext-security.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/x" access="hasRole('A')"/>
                </http>
                """);
        Files.setPosixFilePermissions(file,
                java.util.EnumSet.noneOf(java.nio.file.attribute.PosixFilePermission.class));
        // A second file so resilience can be verified.
        Path readable = projectRoot.resolve("src/main/resources/applicationContext-security-dev.xml");
        Files.writeString(readable, """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/ok" access="hasRole('A')"/>
                </http>
                """);
        List<Diagnostic> sink = new ArrayList<>();
        try {
            var artifacts = extractor.extract(projectRoot, null, sink::add);

            // Resilience: the readable file still produces an artifact.
            assertThat(artifacts).hasSize(1);
            assertThat(artifacts.get(0).fields()).containsEntry("pattern", "/ok");

            Diagnostic d = sink.stream()
                    .filter(diag -> "spring-security.parse_failure".equals(diag.code()))
                    .findFirst().orElseThrow();
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("spring-security");
            assertThat(d.sourceLocation()).isEqualTo("src/main/resources/applicationContext-security.xml");
            assertThat(d.generationId()).isEqualTo("artifacts-1");
            assertThat(d.recommendedAction()).contains("well-formed").contains("readable");
            assertThat(d.affectedArtifactIds()).isEmpty();
            assertThat(d.evidence()).isEmpty();
            assertThat(d.details()).containsEntry("path", "src/main/resources/applicationContext-security.xml");
        } finally {
            // Restore permissions so JUnit's @TempDir cleanup succeeds.
            Files.setPosixFilePermissions(file,
                    java.util.EnumSet.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
        }
    }
}
