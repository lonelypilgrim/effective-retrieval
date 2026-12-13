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
 * Feature 055 task T012 (FR-004 / SC-012).
 *
 * <p>Static audit: asserts that no production code under the per-retrieval-call
 * paths ({@code RetrievalService}, {@code GraphTraversalService},
 * {@code FlowExplanationEngine}, or any MCP tool-handler class) calls
 * {@code linksUnboundedScan()}. Calling this method on a hot path defeats the
 * O(degree) adjacency-driven access pattern that Feature 055 establishes.
 *
 * <p>Per {@link io.effective.retrieval.core.api.model.GraphSnapshot#linksUnboundedScan()}
 * Javadoc: save paths and diagnostic/admin paths MAY call it; per-retrieval-call
 * paths MUST NOT.
 *
 * <p>Mirrors the 054 {@link GraphSnapshotConsumerSearchableTextAuditTest} pattern.
 *
 * <p>Allowlist (explicitly named by file path substring):
 * <ul>
 *   <li>{@code GraphSnapshotStore.java} — the save path ({@code writeSnapshot}
 *       method) legitimately calls {@code linksUnboundedScan()} to serialize
 *       all links. This is the designated allowed call site per FR-004.</li>
 *   <li>{@code RuntimeIndexingSummaryBuilder.java} — the indexing-admin summary
 *       path legitimately iterates all links to compute statistics.
 *       Receiver type: {@code GraphSnapshot} on an indexing (not retrieval-call)
 *       path. Allowlisted per FR-004 (save + diagnostic paths MAY call it).</li>
 *   <li>{@code InMemoryGraphSnapshot.java} — the method definition itself.</li>
 * </ul>
 *
 * <p>Any post-feature addition to the allowlist requires an explicit comment
 * identifying the file, call site, and why it is a save or diagnostic path
 * (not a per-retrieval-call path).
 */
class GraphSnapshotLinksUnboundedScanCallSiteAuditTest {

    private static final Pattern UNBOUNDED_SCAN_PATTERN =
            Pattern.compile("\\.linksUnboundedScan\\(\\s*\\)");

    /**
     * Files explicitly allowed to call {@code linksUnboundedScan()}.
     * All entries are either save paths or admin/diagnostic paths per FR-004.
     * Any new entry requires a comment identifying the call purpose.
     */
    private static final List<String> ALLOWLIST = List.of(
            // Save path: GraphSnapshotStore.writeSnapshot() calls linksUnboundedScan()
            // to serialize all links to JSON. This is the designated save path per FR-004.
            "GraphSnapshotStore.java",

            // Admin/indexing summary path: RuntimeIndexingSummaryBuilder iterates all
            // links for indexing statistics. This is NOT a per-retrieval-call path;
            // it runs once at the end of index_project. Allowed per FR-004.
            "RuntimeIndexingSummaryBuilder.java",

            // Method definition — the implementation itself defines the method.
            "InMemoryGraphSnapshot.java",

            // GraphSnapshot interface — the Javadoc and method declaration.
            "GraphSnapshot.java"
    );

    /**
     * Files that are forbidden from calling {@code linksUnboundedScan()}.
     * These are the per-retrieval-call hot paths where O(totalLinks) scans
     * would be a performance regression.
     *
     * <p>The audit fails if any of these forbidden-file substrings matches the
     * absolute path of a file containing a {@code linksUnboundedScan()} call.
     */
    private static final List<String> FORBIDDEN_PATH_SUBSTRINGS = List.of(
            "/retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java",
            "/retrieval-graph-snapshot/src/main/java/io/effective/retrieval/graph/snapshot/GraphTraversalService.java",
            "/retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/FlowExplanationEngine.java",
            // Feature 204 (D15): the bounded query_graph engine. It never calls linksUnboundedScan by design
            // (uses neighborsOut/In + linksFrom/To + artifacts()); this entry is defense-in-depth against a
            // future regression that reaches for the audited scan on this per-call path.
            "/retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/GraphQueryEngine.java"
    );

    /**
     * MCP tool-handler package path — any class under this path is forbidden.
     * The tool handlers serve per-retrieval-call MCP requests.
     */
    private static final String FORBIDDEN_MCP_TOOL_PACKAGE =
            "/retrieval-mcp/src/main/java/io/effective/retrieval/mcp/tool/";

    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void retrievalCallHotPathsDoNotCallLinksUnboundedScan() throws IOException {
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
                                Matcher m = UNBOUNDED_SCAN_PATTERN.matcher(content);
                                if (!m.find()) {
                                    return; // No occurrence — fine.
                                }

                                // Found at least one occurrence — check if allowed
                                String filePath = file.toString();

                                // Allowlisted paths are OK
                                for (String allowed : ALLOWLIST) {
                                    if (filePath.contains(allowed)) {
                                        return;
                                    }
                                }

                                // Report all occurrences (reset and rescan for line numbers)
                                m.reset();
                                while (m.find()) {
                                    int lineNum = countNewlines(content, m.start()) + 1;
                                    violations.add(file + ":" + lineNum
                                            + " — unauthorized call to linksUnboundedScan() on a non-save/non-diagnostic path");
                                }
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to read " + file, e);
                            }
                        });
            }
        }

        assertThat(violations)
                .as("Per-retrieval-call paths (search, traverse, trace_path, flow_explain, impact) and MCP "
                        + "tool handlers MUST NOT call linksUnboundedScan(). Use linksFrom(id)/linksTo(id) "
                        + "for per-node access instead (FR-004 / SC-012). Only save paths (GraphSnapshotStore) "
                        + "and diagnostic/admin paths (RuntimeIndexingSummaryBuilder) are allowlisted. "
                        + "To allowlist a new site, add it to ALLOWLIST with an explicit comment citing "
                        + "the call purpose (save path or admin/diagnostic). "
                        + "Unauthorized references: %s", violations)
                .isEmpty();
    }

    /**
     * Spot-check: explicitly verify that the known forbidden hot-path files
     * do NOT contain a {@code linksUnboundedScan()} call. This catches a
     * regression where Phase B migration accidentally re-introduced a call.
     */
    @Test
    void forbiddenHotPathFilesHaveNoLinksUnboundedScanCall() throws IOException {
        Path repoRoot = projectRoot();

        List<Path> forbiddenFiles = new ArrayList<>();
        for (String pathSuffix : FORBIDDEN_PATH_SUBSTRINGS) {
            // Normalize: pathSuffix starts with '/' — build absolute path from repo root
            String relative = pathSuffix.startsWith("/") ? pathSuffix.substring(1) : pathSuffix;
            Path candidate = repoRoot.resolve(relative);
            if (Files.isRegularFile(candidate)) {
                forbiddenFiles.add(candidate);
            }
        }

        List<String> violations = new ArrayList<>();
        for (Path file : forbiddenFiles) {
            String content = Files.readString(file);
            Matcher m = UNBOUNDED_SCAN_PATTERN.matcher(content);
            while (m.find()) {
                // Comments are OK — only flag actual call sites
                int lineNum = countNewlines(content, m.start()) + 1;
                String line = extractLine(content, m.start()).trim();
                if (!line.startsWith("//") && !line.startsWith("*")) {
                    violations.add(file + ":" + lineNum + " — [" + line + "]");
                }
            }
        }

        assertThat(violations)
                .as("Known hot-path files must not call linksUnboundedScan() — Phase B migration "
                        + "should have replaced all such calls with linksFrom/linksTo per node. "
                        + "Regression references: %s", violations)
                .isEmpty();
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

    private static String extractLine(String content, int offset) {
        int start = content.lastIndexOf('\n', offset - 1) + 1;
        int end = content.indexOf('\n', offset);
        if (end == -1) {
            end = content.length();
        }
        return content.substring(start, end);
    }
}
