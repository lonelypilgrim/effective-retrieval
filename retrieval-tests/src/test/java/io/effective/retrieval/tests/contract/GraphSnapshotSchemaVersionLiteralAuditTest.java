package io.effective.retrieval.tests.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T013 (FR-017).
 *
 * <p>Static audit: asserts that the string literal {@code "graph-snapshot.v1"}
 * appears ONLY in the following production source files:
 * <ol>
 *   <li>{@code GraphSnapshotSchemaVersions.java} — the constant definition
 *       (Feature 055 T005).</li>
 *   <li>{@code GraphSnapshotStore.java} — the load-path version check
 *       IF it reads the literal directly. (Post-055 the store uses the
 *       constant, so this allowlist entry is precautionary.)</li>
 * </ol>
 *
 * <p>All other production code must reference the constant
 * {@link io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1}
 * rather than hard-coding the literal. Duplication of string literals erodes
 * the single-source-of-truth guarantee and risks version-skew bugs when the
 * schema version changes.
 *
 * <p>Test fixture files under {@code src/test/} are NOT walked (these may
 * legitimately contain the literal for round-trip or serialization testing).
 *
 * <p>Mirrors the 054 {@link GraphSnapshotConsumerSearchableTextAuditTest} pattern.
 */
class GraphSnapshotSchemaVersionLiteralAuditTest {

    private static final Pattern VERSION_LITERAL = Pattern.compile("\"graph-snapshot\\.v1\"");

    /**
     * Files explicitly allowed to contain the {@code "graph-snapshot.v1"} literal.
     * Any addition requires a comment justifying why the constant cannot be used.
     */
    private static final List<String> ALLOWLIST = List.of(
            // The constant definition itself — this IS the canonical location.
            "GraphSnapshotSchemaVersions.java",

            // The load-path version check in GraphSnapshotStore — this is a
            // precautionary allowlist entry. Post-055, the store uses
            // GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1; if a future change
            // re-introduces the literal here (e.g., in an error message), it is
            // acceptable because it is the load path, not a schema-evolving path.
            "GraphSnapshotStore.java"
    );

    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void schemaVersionLiteralAppearsOnlyInAuthorizedFiles() throws IOException {
        Path repoRoot = projectRoot();

        // Walk only production source (src/main/java) paths — exclude src/test/
        List<Path> moduleSrcDirs = List.of(
                repoRoot.resolve("retrieval-core-api/src/main/java"),
                repoRoot.resolve("retrieval-graph-snapshot/src/main/java"),
                repoRoot.resolve("retrieval-core-runtime/src/main/java"),
                repoRoot.resolve("retrieval-mcp/src/main/java"),
                repoRoot.resolve("retrieval-cli/src/main/java"),
                repoRoot.resolve("retrieval-plugin-freemarker/src/main/java"),
                repoRoot.resolve("retrieval-plugin-javascript/src/main/java"),
                repoRoot.resolve("retrieval-plugin-java-source/src/main/java"),
                repoRoot.resolve("retrieval-plugin-jpa-hibernate/src/main/java"),
                repoRoot.resolve("retrieval-plugin-mybatis/src/main/java"),
                repoRoot.resolve("retrieval-plugin-properties/src/main/java"),
                repoRoot.resolve("retrieval-plugin-spring-beans/src/main/java"),
                repoRoot.resolve("retrieval-plugin-spring-security/src/main/java"),
                repoRoot.resolve("retrieval-plugin-sql-schema/src/main/java"),
                repoRoot.resolve("retrieval-plugin-annotation-entrypoint/src/main/java"),
                repoRoot.resolve("retrieval-plugin-struts-xml/src/main/java"),
                repoRoot.resolve("retrieval-plugin-tests-junit/src/main/java")
        );

        List<String> violations = new ArrayList<>();

        for (Path srcDir : moduleSrcDirs) {
            if (!Files.isDirectory(srcDir)) {
                continue;
            }
            try (var walk = Files.walk(srcDir)) {
                walk.filter(p -> p.toString().endsWith(".java"))
                        .forEach(file -> {
                            if (isAllowlisted(file)) {
                                return;
                            }
                            try {
                                String content = Files.readString(file);
                                Matcher m = VERSION_LITERAL.matcher(content);
                                while (m.find()) {
                                    int lineNum = countNewlines(content, m.start()) + 1;
                                    violations.add(file + ":" + lineNum
                                            + " — hard-coded literal \"graph-snapshot.v1\" "
                                            + "(use GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1 instead)");
                                }
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to read " + file, e);
                            }
                        });
            }
        }

        assertThat(violations)
                .as("The literal \"graph-snapshot.v1\" must only appear in GraphSnapshotSchemaVersions.java "
                        + "(constant definition) and optionally GraphSnapshotStore.java (load-path check). "
                        + "All other production code must use GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1 "
                        + "to preserve the single-source-of-truth guarantee (FR-017). "
                        + "Unauthorized references: %s", violations)
                .isEmpty();
    }

    /**
     * Verify that the constant definition is present in its expected location.
     * This ensures the allowlist entry for {@code GraphSnapshotSchemaVersions.java}
     * corresponds to a real file with the constant.
     */
    @Test
    void schemaVersionsConstantFileExistsAndContainsTheDefinition() throws IOException {
        Path repoRoot = projectRoot();
        Path constantFile = repoRoot.resolve(
                "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/GraphSnapshotSchemaVersions.java");

        assertThat(constantFile)
                .as("GraphSnapshotSchemaVersions.java must exist (Feature 055 T005)")
                .exists();

        String content = Files.readString(constantFile);

        assertThat(content)
                .as("GraphSnapshotSchemaVersions.java must define GRAPH_SNAPSHOT_V1")
                .contains("GRAPH_SNAPSHOT_V1");

        assertThat(content)
                .as("GraphSnapshotSchemaVersions.java must contain the literal graph-snapshot.v1 (the definition)")
                .contains("\"graph-snapshot.v1\"");
    }

    private boolean isAllowlisted(Path file) {
        String filePath = file.toString();
        for (String allowed : ALLOWLIST) {
            if (filePath.endsWith(allowed) || filePath.contains("/" + allowed)) {
                return true;
            }
        }
        return false;
    }

    private static int countNewlines(String content, int upToOffset) {
        int count = 0;
        for (int i = 0; i < upToOffset; i++) {
            if (content.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }
}
