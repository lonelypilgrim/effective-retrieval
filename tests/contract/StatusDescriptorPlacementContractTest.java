package contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract test: verifies that no class in {@code retrieval-core-runtime} declares a
 * tool descriptor with {@code maxResponseSize == 262_144}.
 *
 * <p>The 262,144-byte budget for {@code index_project} and {@code index_status} is a
 * transport-layer concern (MCP-tool-specific). Per spec FR-010 and clarification Q3,
 * the helper that sets this value MUST live in {@code retrieval-mcp}, NOT in
 * {@code retrieval-core-runtime}. Placing it in core would import MCP-tool naming
 * knowledge into the shared runtime, violating constitution §I (plugin-first modularity).
 *
 * <p>This test catches drift the moment T039 lands the 262_144 constant anywhere in core.
 */
class StatusDescriptorPlacementContractTest {

    @Test
    void coreRuntimeContainsNoClassDeclaringStatusToolMaxResponseSize() throws Exception {
        // Given: the retrieval-core-runtime main-source tree
        Path repoRoot = repoRoot();
        Path coreMainJava = repoRoot.resolve("retrieval-core-runtime/src/main/java");
        assertThat(coreMainJava).as("retrieval-core-runtime main source directory").exists();

        // When: all .java files are scanned for the 262_144 constant alongside PluginToolDescriptor context
        List<Path> violatingFiles = findViolatingFiles(coreMainJava);

        // Then: no such file exists (the constant is transport-layer-only)
        assertThat(violatingFiles)
                .as("No class in retrieval-core-runtime should declare maxResponseSize = 262_144 "
                        + "(this value is MCP-transport-specific and must live in retrieval-mcp only). "
                        + "Violating files: %s", violatingFiles)
                .isEmpty();
    }

    private static List<Path> findViolatingFiles(Path sourceRoot) throws IOException {
        List<Path> violators = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .forEach(path -> {
                        try {
                            String content = Files.readString(path);
                            // A file violates the contract if it contains the literal
                            // 262_144 status-tool budget, REGARDLESS of whether it imports
                            // PluginToolDescriptor by name. Per REVIEW-5 §8 CRITICAL, the
                            // earlier stricter form (requiring co-occurrence with
                            // PluginToolDescriptor) could miss a violation where a core
                            // class declares the budget via a factory method that returns
                            // the descriptor type without importing it explicitly.
                            if (content.contains("262_144")) {
                                violators.add(path);
                            }
                        } catch (IOException ex) {
                            throw new RuntimeException("Failed to read " + path, ex);
                        }
                    });
        }
        return violators;
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }
}
