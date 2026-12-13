package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 467 (TQ-003, search half): {@code search_source} goes through the same secret-skip as
 * indexing, so a code file whose name or directory says "secret" is searchable, while secret-named
 * configuration, key material and a project-root {@code .env} stay skipped and are reported with the
 * {@code secret_skip} rule kind.
 */
class SecretSkipSourceSearchTest {

    private static final String NEEDLE = "needle467";

    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    @BeforeEach
    void fixture() throws IOException {
        write("src/main/java/com/acme/secret/Holder.java", "class Holder { String s = \"" + NEEDLE + "\"; }");
        write("src/main/java/com/acme/auth/SharedConsumerSecret.java",
                "class SharedConsumerSecret { String s = \"" + NEEDLE + "\"; }");
        write("src/main/groovy/com/acme/secret/SecretValue.groovy", "def s = '" + NEEDLE + "'");
        write("template/secret/SecretAuditLog.ftl", "<#-- " + NEEDLE + " -->");
        write("src/main/resources/application-secret.properties", "db.password=" + NEEDLE);
        write("config/secrets.yml", "token: " + NEEDLE);
        write("certs/server.pem", "-----BEGIN CERTIFICATE----- " + NEEDLE);
        write(".env", "API_TOKEN=" + NEEDLE + "\nROOT_ENV_ONLY_467=1\n");
    }

    @Test
    void secretNamedSourceFilesAreSearchable() {
        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest(NEEDLE));

        assertThat(result.hits()).extracting(SourceHit::path).containsExactly(
                "src/main/groovy/com/acme/secret/SecretValue.groovy",
                "src/main/java/com/acme/auth/SharedConsumerSecret.java",
                "src/main/java/com/acme/secret/Holder.java",
                "template/secret/SecretAuditLog.ftl");
    }

    @Test
    void secretNamedConfigIsReportedAsSecretSkip() {
        SourceSearchResult result = service.search(projectRoot, request(NEEDLE, "src/main/resources/", null));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
    }

    @Test
    void rootEnvIsReportedAsSecretSkip() {
        // A glob, not a prefix: a blank prefix is trimmed to none, and exclusion diagnostics need narrowing.
        SourceSearchResult result = service.search(projectRoot, request("ROOT_ENV_ONLY_467", null, ".env"));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
    }

    private static SourceSearchRequest request(String query, String pathPrefix, String pathGlob) {
        return new SourceSearchRequest(query,
                SourceSearchRequest.DEFAULT_MAX_RESULTS,
                SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE,
                SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES,
                SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH,
                pathPrefix, pathGlob, null);
    }

    private static Diagnostic only(SourceSearchResult result) {
        assertThat(result.diagnostics()).hasSize(1);
        return result.diagnostics().get(0);
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
