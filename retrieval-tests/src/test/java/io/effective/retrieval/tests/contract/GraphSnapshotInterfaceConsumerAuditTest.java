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
 * Feature 055 task T011 (FR-019 / SC-009).
 *
 * <p>Static audit: asserts that production source files contain ZERO
 * occurrences of the patterns that indicate unauthorized use of the
 * pre-055 {@code record GraphSnapshot} type or its removed accessors.
 * After Feature 055, the {@code record GraphSnapshot} type is deleted;
 * its removed accessors ({@code forwardAdjacency()}, {@code reverseAdjacency()},
 * {@code links()}, {@code List<Artifact> artifacts()}) MUST NOT appear in
 * production code.
 *
 * <p>Mirrors the 054 {@link GraphSnapshotConsumerSearchableTextAuditTest}
 * pattern and 037's {@code CorePluginSettingsBoundaryTest}.
 *
 * <p>Allowlist (pre-populated per pre-impl critique S1):
 * <ul>
 *   <li>{@code IndexingCoordinator.java} for the {@code \.links\(\s*\)} pattern
 *       only — that file contains {@code roleAssignment.links()} (line 185),
 *       where the receiver is {@code RoleAssignmentService.Result}, NOT
 *       {@code GraphSnapshot}. This is a confirmed false positive per
 *       the Feature 055 T002 consumer-site re-audit (2026-05-27).</li>
 * </ul>
 *
 * <p>Any post-feature addition to the allowlist requires an explicit comment
 * citing the receiver type and a reference to the pre-impl critique that
 * approved it.
 */
class GraphSnapshotInterfaceConsumerAuditTest {

    // ===== Forbidden patterns =====

    private static final Pattern PATTERN_RECORD_GRAPH_SNAPSHOT =
            Pattern.compile("\\brecord\\s+GraphSnapshot\\b");
    private static final Pattern PATTERN_FORWARD_ADJACENCY =
            Pattern.compile("\\.forwardAdjacency\\(\\s*\\)");
    private static final Pattern PATTERN_REVERSE_ADJACENCY =
            Pattern.compile("\\.reverseAdjacency\\(\\s*\\)");
    private static final Pattern PATTERN_LINKS =
            Pattern.compile("\\.links\\(\\s*\\)");
    private static final Pattern PATTERN_LIST_ARTIFACT_ARTIFACTS =
            Pattern.compile("List<Artifact>\\s+artifacts\\(\\s*\\)");

    /**
     * Per-pattern allowlist entries. An entry is a record of the file path
     * substring that must be allowlisted for the given pattern.
     *
     * <p>Pre-populated entries (per pre-impl critique S1 and post-auth review):
     * <ul>
     *   <li>{@code IndexingCoordinator.java} for {@code \.links\(\s*\)} — matches
     *       {@code roleAssignment.links()} at line 185, where the receiver type
     *       is {@code RoleAssignmentService.Result} (NOT {@code GraphSnapshot}).
     *       Confirmed false positive per Feature 055 T002 re-audit (2026-05-27).</li>
     *   <li>{@code GraphSnapshot.java} (the interface itself) for {@code \brecord\s+GraphSnapshot\b} —
     *       the interface Javadoc references the prior {@code record GraphSnapshot} type in
     *       {@code @code} tags as historical documentation. This is the interface, not
     *       a usage of the deleted record type.</li>
     *   <li>{@code LinkContext.java} for {@code List<Artifact>\s+artifacts\(\s*\)} — this
     *       class has a {@code List<Artifact> artifacts()} method that returns the plugin's
     *       artifact list (receiver type: {@code LinkContext}, NOT {@code GraphSnapshot}).
     *       Confirmed false positive per T011 post-auth review (2026-05-27).</li>
     * </ul>
     * Any new entry requires an explicit comment citing the receiver type.
     */
    private record AllowlistEntry(Pattern pattern, String filePathSubstring, String comment) {
    }

    private static final List<AllowlistEntry> ALLOWLIST = List.of(
            new AllowlistEntry(
                    PATTERN_LINKS,
                    "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/index/IndexingCoordinator.java",
                    "Receiver type: RoleAssignmentService.Result (not GraphSnapshot) — roleAssignment.links() at line 185"),
            new AllowlistEntry(
                    PATTERN_RECORD_GRAPH_SNAPSHOT,
                    "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/GraphSnapshot.java",
                    "This IS the GraphSnapshot interface — the Javadoc mentions the prior record type in @code tags as historical documentation"),
            new AllowlistEntry(
                    PATTERN_LIST_ARTIFACT_ARTIFACTS,
                    "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/plugin/LinkContext.java",
                    "Receiver type: LinkContext (not GraphSnapshot) — LinkContext.artifacts() returns the plugin's artifact list")
    );

    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void productionCodeContainsNoUnauthorizedGraphSnapshotRecordOrRemovedAccessorReferences() throws IOException {
        Path repoRoot = projectRoot();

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

        List<Pattern> forbidden = List.of(
                PATTERN_RECORD_GRAPH_SNAPSHOT,
                PATTERN_FORWARD_ADJACENCY,
                PATTERN_REVERSE_ADJACENCY,
                PATTERN_LINKS,
                PATTERN_LIST_ARTIFACT_ARTIFACTS
        );

        List<String> violations = new ArrayList<>();

        for (Path srcDir : moduleSrcDirs) {
            if (!Files.isDirectory(srcDir)) {
                continue;
            }
            try (var walk = Files.walk(srcDir)) {
                walk.filter(p -> p.toString().endsWith(".java"))
                        .forEach(file -> {
                            try {
                                String content = Files.readString(file);
                                String[] lines = content.split("\n");
                                for (Pattern pat : forbidden) {
                                    if (isAllowlisted(file, pat)) {
                                        continue;
                                    }
                                    Matcher m = pat.matcher(content);
                                    while (m.find()) {
                                        // Find the line number for a clear error message
                                        int offset = m.start();
                                        int lineNum = countNewlines(content, offset) + 1;
                                        violations.add(file + ":" + lineNum
                                                + " — matches forbidden pattern /" + pat.pattern() + "/");
                                    }
                                }
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to read " + file, e);
                            }
                        });
            }
        }

        assertThat(violations)
                .as("Production code must not contain record GraphSnapshot, removed accessors "
                        + "(forwardAdjacency(), reverseAdjacency(), links(), List<Artifact> artifacts()). "
                        + "Feature 055 deleted these — any surviving reference is an unmigrated call site. "
                        + "To allowlist a false positive, add an AllowlistEntry citing the receiver type. "
                        + "Offending references: %s", violations)
                .isEmpty();
    }

    private boolean isAllowlisted(Path file, Pattern pattern) {
        String filePath = file.toString();
        for (AllowlistEntry entry : ALLOWLIST) {
            if (entry.pattern().equals(pattern) && filePath.contains(entry.filePathSubstring())) {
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
