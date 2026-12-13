package io.effective.retrieval.distribution;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DependencyLicenseAuditTest {
    @Test
    void workflowFeatureDoesNotIntroduceNonApprovedRuntimeDependencies() throws Exception {
        Path root = root();
        String parentPom = Files.readString(root.resolve("pom.xml"));
        String runtimePom = Files.readString(root.resolve("retrieval-core-runtime/pom.xml"));
        String mcpPom = Files.readString(root.resolve("retrieval-mcp/pom.xml"));
        String cliPom = Files.readString(root.resolve("retrieval-cli/pom.xml"));

        assertThat(parentPom + runtimePom + mcpPom + cliPom)
                .contains("jackson-databind", "picocli")
                .doesNotContain("gpl", "agpl", "lgpl", "cddl");
    }

    private Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
