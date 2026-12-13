package io.effective.retrieval.core.runtime.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 467 (TQ-001): the always-on secret-skip, {@link ProjectProfileLoader#shouldExclude}, pinned
 * row by row. Each row is one path in and the exact decision out; the display name is the path.
 *
 * <p>The rule under test: after lowercasing, {@code \}→{@code /} and stripping trailing {@code /}
 * (FR-000), {@code secret} is tested against the file name only (FR-001), a closed set of code
 * extensions is exempt from that clause (FR-002), {@code .key}/{@code .pem} are unchanged (FR-003),
 * and {@code .env} also matches at the project root (FR-004).
 */
class SecretSkipPredicateTest {

    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void secretSkipDecidesEachPathExactly(String path, boolean excluded) {
        assertThat(loader.shouldExclude(path))
                .as("shouldExclude(%s)", path)
                .isEqualTo(excluded);
    }

    @Test
    void nullAndEmptyAreNotExcluded() {
        assertThat(loader.shouldExclude(null)).isFalse();
        assertThat(loader.shouldExclude("")).isFalse();
    }

    static Stream<Arguments> rows() {
        return Stream.of(
                // FR-000: normalisation runs before every clause.
                excluded("config\\.env"),
                excluded("config\\.env.local"),
                admitted("docs\\secret\\README"),
                admitted("SRC\\SECRET\\HOLDER.JAVA"),
                admitted("src/secret/App.java/"),
                excluded("deploy/secret/"),
                // Path forms no consumer produces today (all pass project-relative '/' paths).
                excluded("./.env"),
                excluded("./config/secrets.yml"),
                admitted("/home/u/secret-proj/src/App.java"),

                // FR-001: directory segments never trigger the name clause.
                admitted("src/main/java/com/acme/secret/Holder.java"),
                admitted("secret/config.properties"),
                admitted("secret/.java"),

                // FR-002: every code extension is exempt, one row per extension.
                admitted("src/main/java/com/acme/auth/SharedConsumerSecret.java"),
                admitted("src/main/kotlin/SecretStore.kt"),
                admitted("build/secrets.gradle.kts"),
                admitted("src/main/groovy/com/acme/secret/SecretValue.groovy"),
                admitted("src/main/scala/SecretReader.scala"),
                admitted("web/js/secretPanel.js"),
                // Chosen exposure: a code file conventionally holding credentials is still indexed.
                admitted("config/secrets.js"),
                admitted("web/js/secretPanel.mjs"),
                admitted("web/js/secretPanel.cjs"),
                admitted("web/js/SecretPanel.jsx"),
                admitted("web/ts/secret-service.ts"),
                admitted("web/ts/SecretForm.tsx"),
                admitted("template/secret/SecretAuditLog.ftl"),
                admitted("template/SecretAuditLog.ftlh"),
                admitted("template/SecretAuditLog.ftlx"),
                admitted("webapp/secretList.jsp"),
                admitted("webapp/secretList.jspx"),
                admitted("webapp/secretHeader.jspf"),
                admitted("WEB-INF/tags/secretField.tag"),
                admitted("WEB-INF/tags/secretField.tagx"),
                admitted("templates/secretMail.vm"),
                admitted("src/MySecret.JAVA"),
                admitted(".secret.java"),

                // FR-002: every other extension, and none, stays excluded when the name says secret.
                excluded("src/main/resources/application-secret.properties"),
                excluded("SECRET.properties"),
                excluded("config/secrets.yml"),
                excluded("conf/client_secret.json"),
                excluded("entitydef/entitymodel-secret.xml"),
                excluded("src/Secret.java.bak"),
                excluded("backup/secret.tar.gz"),
                excluded("deploy/secret"),
                excluded("secrets"),
                excluded(".secret"),
                excluded("deploy/secret_key"),
                excluded("bin/secret-token"),

                // FR-003: the key-material suffixes are unchanged.
                excluded("certs/server.pem"),
                excluded("keys/id.key"),
                excluded("A.PEM"),

                // FR-004: .env matches at the root and in a subdirectory.
                excluded(".env"),
                excluded(".env.local"),
                excluded("config/.env"),
                // Unchanged: the clause matches any segment that starts with .env.
                excluded("src/.envelope.java"));
    }

    private static Arguments excluded(String path) {
        return Arguments.of(path, true);
    }

    private static Arguments admitted(String path) {
        return Arguments.of(path, false);
    }
}
